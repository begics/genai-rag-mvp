package com.begics.rag.audit;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The hash-chained audit trail. Appends are serialized with an advisory lock so each row chains to the one before it;
 * {@link #verify()} recomputes every hash from the first row.
 */
@Repository
public class AuditTrail {
  static final String GENESIS = "0".repeat(64);
  private static final long LOCK = 0x617564_6974L; // "audit"

  private final JdbcTemplate jdbc;

  public AuditTrail(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** One recorded request. {@code workspaceId} is null when the request named none. */
  public record Event(long id, Instant occurredAt, String actor, String workspaceId, String action, String target,
                      int status, String previousHash, String hash) {}

  /** Whether the chain is intact, how many rows were checked, and the first row that breaks it (null if none). */
  public record Verification(boolean valid, long checked, Long firstBrokenId) {}

  @Transactional
  public void append(String actor, String workspaceId, String action, String target, int status) {
    jdbc.queryForObject("select pg_advisory_xact_lock(?)::text", String.class, LOCK);
    String previous = jdbc.query("select hash from audit_events order by id desc limit 1",
        rs -> rs.next() ? rs.getString(1) : GENESIS);
    // Microseconds, as PostgreSQL stores them, so the hash can be recomputed from the stored value.
    Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
    String cleanActor = bounded(actor, 200);
    String cleanTarget = bounded(target, 500);
    String hash = hash(previous, now, cleanActor, workspaceId, action, cleanTarget, status);
    jdbc.update("""
        insert into audit_events(occurred_at, actor, workspace_id, action, target, status, previous_hash, hash)
        values (?, ?, ?, ?, ?, ?, ?, ?)
        """, Timestamp.from(now), cleanActor, workspaceId, action, cleanTarget, status, previous, hash);
  }

  /** The newest events first. */
  public List<Event> recent(int limit) {
    return jdbc.query("""
        select id, occurred_at, actor, workspace_id, action, target, status, previous_hash, hash
          from audit_events order by id desc limit ?
        """, (rs, row) -> new Event(rs.getLong(1), rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4),
        rs.getString(5), rs.getString(6), rs.getInt(7), rs.getString(8), rs.getString(9)),
        Math.min(1_000, Math.max(1, limit)));
  }

  /** Recomputes the whole chain in id order. */
  public Verification verify() {
    String[] previous = {GENESIS};
    long[] checked = {0};
    Long[] broken = {null};
    jdbc.query("""
        select id, occurred_at, actor, workspace_id, action, target, status, previous_hash, hash
          from audit_events order by id
        """, rs -> {
      if (broken[0] != null) return;
      checked[0]++;
      String expected = hash(previous[0], rs.getTimestamp(2).toInstant(), rs.getString(3), rs.getString(4),
          rs.getString(5), rs.getString(6), rs.getInt(7));
      if (!previous[0].equals(rs.getString(8)) || !expected.equals(rs.getString(9))) {
        broken[0] = rs.getLong(1);
        return;
      }
      previous[0] = rs.getString(9);
    });
    return new Verification(broken[0] == null, checked[0], broken[0]);
  }

  static String hash(String previous, Instant at, String actor, String workspaceId, String action, String target,
      int status) {
    String canonical = String.join("\n", previous, at.toString(), actor, workspaceId == null ? "" : workspaceId,
        action, target, Integer.toString(status));
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is unavailable", impossible);
    }
  }

  private static String bounded(String value, int max) {
    String text = value == null ? "" : value.replaceAll("\\p{Cntrl}", " ");
    return text.length() <= max ? text : text.substring(0, max);
  }
}
