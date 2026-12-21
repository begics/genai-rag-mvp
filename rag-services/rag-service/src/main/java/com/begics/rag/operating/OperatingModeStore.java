package com.begics.rag.operating;

import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** The current operating mode, read at most every few seconds so every request can check it cheaply. */
@Repository
public class OperatingModeStore {
  static final Duration CACHE = Duration.ofSeconds(3);

  private final JdbcTemplate jdbc;
  private volatile State cached;
  private volatile long cachedAt;

  public OperatingModeStore(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** The mode, the operator's reason, who set it and when. */
  public record State(OperatingMode mode, String reason, String changedBy, Instant changedAt) {}

  public State current() {
    State state = cached;
    if (state != null && System.nanoTime() - cachedAt < CACHE.toNanos()) return state;
    state = jdbc.query("select mode, reason, changed_by, changed_at from operating_mode where id = 1", rs -> rs.next()
        ? new State(OperatingMode.valueOf(rs.getString(1)), rs.getString(2), rs.getString(3),
            rs.getTimestamp(4).toInstant())
        : new State(OperatingMode.NORMAL, null, null, Instant.EPOCH));
    cached = state;
    cachedAt = System.nanoTime();
    return state;
  }

  public State set(OperatingMode mode, String reason, String actor) {
    String text = reason == null ? null : reason.replaceAll("\\p{Cntrl}", " ").strip();
    if (text != null && text.length() > 500) throw new IllegalArgumentException("The reason is too long");
    jdbc.update("""
        insert into operating_mode(id, mode, reason, changed_by, changed_at) values (1, ?, ?, ?, now())
        on conflict (id) do update set mode = excluded.mode, reason = excluded.reason,
          changed_by = excluded.changed_by, changed_at = excluded.changed_at
        """, mode.name(), text == null || text.isEmpty() ? null : text, actor);
    cached = null;
    return current();
  }

  /** Indexing waits while the service is suspended. */
  public boolean indexingPaused() {
    return current().mode() == OperatingMode.SUSPENDED;
  }
}
