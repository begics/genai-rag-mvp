package com.begics.rag.service;

import com.begics.rag.domain.IdempotencyKeys;
import com.begics.rag.service.WorkspaceAccessService.Workspace;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Creates workspaces and incident notes once per Idempotency-Key. A retry that carries the same key and the same
 * request returns the first result; the same key with a different request is a 409. Without a key the behaviour is
 * unchanged. The check, the create and the record share one transaction, and a per-key lock makes two simultaneous
 * retries wait for each other.
 */
@Service
public class IdempotentCreations {
  private static final Logger log = LoggerFactory.getLogger(IdempotentCreations.class);
  private static final String WORKSPACE = "WORKSPACE";

  private final JdbcTemplate jdbc;
  private final WorkspaceAccessService workspaces;
  private final OpsIncidentService incidents;

  public IdempotentCreations(JdbcTemplate jdbc, WorkspaceAccessService workspaces, OpsIncidentService incidents) {
    this.jdbc = jdbc;
    this.workspaces = workspaces;
    this.incidents = incidents;
  }

  @Transactional
  public Workspace workspace(Authentication authentication, String name, String idempotencyKey) {
    if (idempotencyKey == null) {
      return workspaces.create(authentication, name);
    }
    String subject = authentication.getName();
    String keyHash = keyHash(idempotencyKey);
    String fingerprint = IdempotencyKeys.fingerprint(WORKSPACE, name == null ? null : name.trim());
    lock(subject, WORKSPACE, keyHash);
    Optional<UUID> first = replay(subject, WORKSPACE, keyHash, fingerprint);
    if (first.isPresent()) {
      return jdbc.query("""
          select w.id, w.name, m.role from workspaces w
          join workspace_members m on m.workspace_id = w.id and m.subject = ?
          where w.id = ?
          """, (rs, row) -> new Workspace(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("role")),
          subject, first.get()).stream().findFirst()
          .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
              "The workspace created by this request no longer exists. Try again with a new request."));
    }
    Workspace created = workspaces.create(authentication, name);
    record(subject, WORKSPACE, keyHash, fingerprint, created.id());
    return created;
  }

  @Transactional
  public UUID incident(UUID workspace, String subject, OpsIncidentService.Request request, String idempotencyKey) {
    if (idempotencyKey == null) {
      return incidents.create(workspace, subject, request);
    }
    String scope = "INCIDENT:" + workspace;
    String keyHash = keyHash(idempotencyKey);
    String fingerprint = IdempotencyKeys.fingerprint("INCIDENT", workspace.toString(), request.toString());
    lock(subject, scope, keyHash);
    Optional<UUID> first = replay(subject, scope, keyHash, fingerprint);
    if (first.isPresent()) {
      return first.get();
    }
    UUID id = incidents.create(workspace, subject, request);
    record(subject, scope, keyHash, fingerprint, id);
    return id;
  }

  /** Forgets keys after a week; a retry that late is a new request. */
  @Scheduled(fixedDelay = 3_600_000)
  public void purgeOldKeys() {
    try {
      int removed = jdbc.update("delete from create_requests where created_at < now() - interval '7 days'");
      if (removed > 0) {
        log.info("Removed {} expired create-request keys", removed);
      }
    } catch (RuntimeException failure) {
      log.warn("Could not remove expired create-request keys ({})", failure.getClass().getSimpleName());
    }
  }

  private static String keyHash(String key) {
    try {
      return IdempotencyKeys.hash(key);
    } catch (IllegalArgumentException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, exception.getMessage(), exception);
    }
  }

  private void lock(String subject, String scope, String keyHash) {
    jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?, 2))::text", String.class,
        subject + "|" + scope + "|" + keyHash);
  }

  private Optional<UUID> replay(String subject, String scope, String keyHash, String fingerprint) {
    return jdbc.query("""
        select result_id, request_fingerprint from create_requests
        where subject = ? and scope = ? and key_hash = ?
        """, (rs, row) -> new Recorded(rs.getObject("result_id", UUID.class), rs.getString("request_fingerprint")),
        subject, scope, keyHash).stream().findFirst().map(recorded -> {
          if (!recorded.fingerprint().equals(fingerprint)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Idempotency-Key was already used with a different request");
          }
          return recorded.resultId();
        });
  }

  private void record(String subject, String scope, String keyHash, String fingerprint, UUID resultId) {
    jdbc.update("""
        insert into create_requests(subject, scope, key_hash, request_fingerprint, result_id)
        values (?, ?, ?, ?, ?)
        """, subject, scope, keyHash, fingerprint, resultId);
  }

  private record Recorded(UUID resultId, String fingerprint) {}
}
