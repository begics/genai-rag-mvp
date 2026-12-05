package com.begics.rag.store;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class UserBudgetStore {
  private final JdbcTemplate jdbc;

  public UserBudgetStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public Summary summary(String user) {
    return jdbc.queryForObject("""
        select (select monthly_chf from user_api_budgets where user_subject = ?) as budget,
               coalesce(sum(estimated_cost), 0) as estimated,
               count(*) filter (where estimated_cost is null or retry_visibility = 'unknown') as incomplete,
               count(*) as calls
          from provider_usage_calls
         where user_subject = ?
           and started_at >= date_trunc('month', now() at time zone 'UTC') at time zone 'UTC'
           and started_at < (date_trunc('month', now() at time zone 'UTC') + interval '1 month') at time zone 'UTC'
        """, (rs, row) -> new Summary(rs.getBigDecimal("budget"), rs.getBigDecimal("estimated"),
            rs.getLong("calls"), rs.getLong("incomplete")), user, user);
  }

  public List<Request> requests(String user) {
    return jdbc.query("""
        select id, user_subject, requested_chf, status, created_at, decided_at, decided_by
          from user_api_budget_requests
         where (?::text is null and status = 'PENDING') or user_subject = ?
         order by created_at desc limit 100
        """, (rs, row) -> new Request(rs.getObject("id", UUID.class), rs.getString("user_subject"),
            rs.getBigDecimal("requested_chf"), rs.getString("status"), rs.getTimestamp("created_at").toInstant(),
            rs.getTimestamp("decided_at") == null ? null : rs.getTimestamp("decided_at").toInstant(),
            rs.getString("decided_by")), user, user);
  }

  public void request(String user, BigDecimal amount) {
    try {
      jdbc.update("""
          insert into user_api_budget_requests(id, user_subject, requested_chf, status)
          values (?, ?, ?, 'PENDING')
          """, UUID.randomUUID(), user, amount);
    } catch (DuplicateKeyException exception) {
      throw new IllegalStateException("A budget request is already pending", exception);
    }
  }

  @Transactional
  public boolean decide(UUID id, String administrator, boolean approve) {
    List<Request> rows = jdbc.query("""
        select id, user_subject, requested_chf, status, created_at, decided_at, decided_by
          from user_api_budget_requests where id = ? and status = 'PENDING' for update
        """, (rs, row) -> new Request(rs.getObject("id", UUID.class), rs.getString("user_subject"),
            rs.getBigDecimal("requested_chf"), rs.getString("status"), rs.getTimestamp("created_at").toInstant(),
            null, null), id);
    if (rows.isEmpty()) return false;
    Request request = rows.getFirst();
    if (approve) {
      jdbc.update("""
          insert into user_api_budgets(user_subject, monthly_chf, updated_by)
          values (?, ?, ?)
          on conflict (user_subject) do update
            set monthly_chf = greatest(user_api_budgets.monthly_chf, excluded.monthly_chf),
                updated_at = now(), updated_by = excluded.updated_by
          """, request.userSubject(), request.requestedChf(), administrator);
    }
    jdbc.update("""
        update user_api_budget_requests set status = ?, decided_at = now(), decided_by = ? where id = ?
        """, approve ? "APPROVED" : "REJECTED", administrator, id);
    return true;
  }

  public record Summary(BigDecimal budgetChf, BigDecimal estimatedChf, long calls, long incompleteCalls) {}
  public record Request(UUID id, String userSubject, BigDecimal requestedChf, String status,
                        Instant createdAt, Instant decidedAt, String decidedBy) {}
}
