package com.begics.rag.admission;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "rag.demo.enabled", havingValue = "true")
public class DemoAdmission {
  private static final Logger log = LoggerFactory.getLogger(DemoAdmission.class);
  private static final int REQUEST_LOCK_NAMESPACE = 0x52414744;
  private static final int GLOBAL_LOCK_NAMESPACE = 0x52414745;
  private final DataSource dataSource;
  private final int maxUsers;
  private final int questionsPerMinute;
  private final int concurrentQuestions;
  private final int maxActiveRequests;
  private final long idleSeconds;

  public DemoAdmission(DataSource dataSource,
      @Value("${rag.demo.max-users:3}") int maxUsers,
      @Value("${rag.demo.idle-timeout:15m}") Duration idleTimeout,
      @Value("${rag.demo.questions-per-minute:10}") int questionsPerMinute,
      @Value("${rag.demo.concurrent-questions:1}") int concurrentQuestions,
      @Value("${rag.demo.max-active-requests:6}") int maxActiveRequests) {
    if (maxUsers < 1 || questionsPerMinute < 1 || concurrentQuestions < 1 || maxActiveRequests < 1
        || idleTimeout == null || idleTimeout.toSeconds() < 1) {
      throw new IllegalArgumentException("Demo admission limits must be positive");
    }
    this.dataSource = dataSource;
    this.maxUsers = maxUsers;
    this.idleSeconds = idleTimeout.toSeconds();
    this.questionsPerMinute = questionsPerMinute;
    this.concurrentQuestions = concurrentQuestions;
    this.maxActiveRequests = maxActiveRequests;
  }

  public Lease acquire(String subject, boolean question) throws SQLException {
    if (subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("An authenticated subject is required");
    }
    Connection connection = dataSource.getConnection();
    JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    int lockKey = ThreadLocalRandom.current().nextInt();
    boolean locked = false;
    try {
      while (!Boolean.TRUE.equals(jdbc.queryForObject(
          "select pg_try_advisory_lock(?, ?)", Boolean.class, REQUEST_LOCK_NAMESPACE, lockKey))) {
        lockKey = ThreadLocalRandom.current().nextInt();
      }
      locked = true;
      connection.setAutoCommit(false);
      jdbc.queryForObject("select pg_advisory_xact_lock(?, ?)::text", String.class, GLOBAL_LOCK_NAMESPACE, 0);
      jdbc.update("""
          delete from demo_active_requests r
           where not exists (
             select 1 from pg_locks l
              where l.locktype = 'advisory' and l.pid = r.backend_pid
                and l.database = (select oid from pg_database where datname = current_database())
                and l.classid::bigint = ? and l.objid::bigint = (r.lock_key::bigint & 4294967295)
                and l.objsubid = 2 and l.granted)
          """, REQUEST_LOCK_NAMESPACE);
      jdbc.update("""
          delete from demo_active_users u
           where u.last_seen < now() - (? * interval '1 second')
             and not exists (select 1 from demo_active_requests r where r.subject = u.subject)
             and not exists (select 1 from indexing_jobs j
               where j.submitted_by = u.subject and j.status = 'PROCESSING' and j.lease_expires_at > now())
          """, idleSeconds);
      jdbc.update("delete from demo_question_rates where window_start < now() - interval '2 minutes'");
      boolean known = Boolean.TRUE.equals(jdbc.queryForObject(
          "select exists(select 1 from demo_active_users where subject = ?)", Boolean.class, subject));
      if (!known && jdbc.queryForObject("select count(*) from demo_active_users", Integer.class) >= maxUsers) {
        throw new Rejected(503, 30,
            "The demo is full (" + maxUsers + " active users). Wait a moment and refresh the page or retry; "
                + "inactive slots are released after " + idleSeconds + " seconds.");
      }
      if (jdbc.queryForObject("select count(*) from demo_active_requests", Integer.class) >= maxActiveRequests) {
        throw new Rejected(503, 5, "The demo is handling its maximum of " + maxActiveRequests
            + " concurrent requests. Wait for current work to finish, then retry.");
      }
      jdbc.update("""
          insert into demo_active_users(subject, last_seen) values (?, now())
          on conflict (subject) do update set last_seen = now()
          """, subject);
      if (question) {
        int active = jdbc.queryForObject("""
            select count(*) from demo_active_requests where subject = ? and is_question
            """, Integer.class, subject);
        if (active >= concurrentQuestions) {
          throw new Rejected(429, 5, "You already have " + concurrentQuestions
              + " question(s) in progress. Wait for a response before asking another.");
        }
        jdbc.update("""
            insert into demo_question_rates(subject, window_start, request_count) values (?, now(), 0)
            on conflict (subject) do update set
              window_start = case when demo_question_rates.window_start <= now() - interval '1 minute'
                then now() else demo_question_rates.window_start end,
              request_count = case when demo_question_rates.window_start <= now() - interval '1 minute'
                then 0 else demo_question_rates.request_count end
            """, subject);
        var rate = jdbc.queryForMap("""
            select request_count, greatest(1, ceil(extract(epoch from
              window_start + interval '1 minute' - now())))::integer as retry
              from demo_question_rates where subject = ?
            """, subject);
        if (((Number) rate.get("request_count")).intValue() >= questionsPerMinute) {
          int retry = ((Number) rate.get("retry")).intValue();
          throw new Rejected(429, retry, "You have reached the limit of " + questionsPerMinute
              + " questions per minute. Wait " + retry + " seconds, then try again.");
        }
        jdbc.update("update demo_question_rates set request_count = request_count + 1 where subject = ?", subject);
      }
      UUID id = UUID.randomUUID();
      jdbc.update("""
          insert into demo_active_requests(id, subject, backend_pid, lock_key, is_question)
          values (?, ?, pg_backend_pid(), ?, ?)
          """, id, subject, lockKey, question);
      connection.commit();
      connection.setAutoCommit(true);
      return new Lease(connection, jdbc, id, subject, lockKey);
    } catch (RuntimeException | SQLException exception) {
      try {
        if (!connection.getAutoCommit()) connection.rollback();
        if (locked && !Boolean.TRUE.equals(jdbc.queryForObject(
            "select pg_advisory_unlock(?, ?)", Boolean.class, REQUEST_LOCK_NAMESPACE, lockKey))) {
          throw new SQLException("Demo advisory lock was not held during failed acquisition cleanup");
        }
      } catch (RuntimeException | SQLException cleanup) {
        exception.addSuppressed(cleanup);
        try {
          connection.abort(Runnable::run);
        } catch (SQLException abortFailure) {
          exception.addSuppressed(abortFailure);
        }
      }
      try {
        connection.close();
      } catch (SQLException cleanup) {
        exception.addSuppressed(cleanup);
      }
      throw exception;
    }
  }

  public static final class Rejected extends RuntimeException {
    private final int status;
    private final int retrySeconds;

    public Rejected(int status, int retrySeconds, String message) {
      super(message);
      this.status = status;
      this.retrySeconds = retrySeconds;
    }

    public int status() { return status; }
    public int retrySeconds() { return retrySeconds; }
  }

  public static final class Lease implements AutoCloseable {
    private final Connection connection;
    private final JdbcTemplate jdbc;
    private final UUID id;
    private final String subject;
    private final int lockKey;
    private boolean closed;

    Lease(Connection connection, JdbcTemplate jdbc, UUID id, String subject, int lockKey) {
      this.connection = connection;
      this.jdbc = jdbc;
      this.id = id;
      this.subject = subject;
      this.lockKey = lockKey;
    }

    @Override
    public synchronized void close() {
      if (closed) return;
      closed = true;
      try {
        jdbc.update("update demo_active_users set last_seen = now() where subject = ?", subject);
        jdbc.update("delete from demo_active_requests where id = ?", id);
      } catch (RuntimeException exception) {
        log.error("Failed to release demo request record", exception);
      } finally {
        try {
          if (!Boolean.TRUE.equals(jdbc.queryForObject(
              "select pg_advisory_unlock(?, ?)", Boolean.class, REQUEST_LOCK_NAMESPACE, lockKey))) {
            throw new IllegalStateException("Demo advisory lock was not held during release");
          }
        } catch (RuntimeException exception) {
          log.error("Failed to release demo advisory lock", exception);
          try {
            connection.abort(Runnable::run);
          } catch (SQLException abortFailure) {
            log.error("Failed to abort demo database connection", abortFailure);
          }
        }
        try {
          connection.close();
        } catch (SQLException exception) {
          log.error("Failed to close demo database connection", exception);
        }
      }
    }
  }
}
