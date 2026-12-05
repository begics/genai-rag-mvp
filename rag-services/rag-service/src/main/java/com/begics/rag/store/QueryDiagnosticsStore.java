package com.begics.rag.store;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class QueryDiagnosticsStore {
  private final JdbcTemplate jdbc;

  public QueryDiagnosticsStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public void save(UUID id, UUID workspace, String traceId, String detail) {
    jdbc.update("""
        delete from query_diagnostics
         where workspace_id = ? and created_at < now() - interval '7 days'
        """, workspace);
    jdbc.update("""
        insert into query_diagnostics(id, workspace_id, trace_id, detail)
        values (?, ?, ?, ?::jsonb)
        """, id, workspace, traceId, detail);
  }

  public Optional<String> find(UUID workspace, UUID id) {
    return jdbc.query("""
        select detail::text from query_diagnostics
         where workspace_id = ? and id = ? and created_at >= now() - interval '7 days'
        """, (rs, row) -> rs.getString(1), workspace, id).stream().findFirst();
  }

  public int deleteExpired() {
    return jdbc.update("delete from query_diagnostics where created_at < now() - interval '7 days'");
  }
}
