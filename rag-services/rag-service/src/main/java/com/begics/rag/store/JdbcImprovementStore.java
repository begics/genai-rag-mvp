package com.begics.rag.store;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
public class JdbcImprovementStore implements ImprovementStore {
  static final Duration DEFAULT_SETTINGS_TTL = Duration.ofSeconds(30);
  private static final int MAX_CACHED_WORKSPACES = 10_000;
  private final JdbcTemplate jdbc;
  // Retrieval config and the active prompt are read on every query but change rarely; a short TTL
  // bounds staleness for writes made by other replicas, and local writes evict after commit.
  private final Cache<UUID, RetrievalConfig> retrievalConfigs;
  private final Cache<UUID, Optional<String>> activePrompts;

  public JdbcImprovementStore(JdbcTemplate jdbc) {
    this(jdbc, DEFAULT_SETTINGS_TTL);
  }

  @Autowired
  public JdbcImprovementStore(
      JdbcTemplate jdbc, @Value("${rag.improvement.settings-cache-ttl:30s}") Duration settingsTtl) {
    this.jdbc = jdbc;
    this.retrievalConfigs = settingsCache(settingsTtl);
    this.activePrompts = settingsCache(settingsTtl);
  }

  private static <V> Cache<UUID, V> settingsCache(Duration ttl) {
    return Caffeine.newBuilder()
        .maximumSize(MAX_CACHED_WORKSPACES)
        .expireAfterWrite(ttl)
        .build();
  }

  private static void evictAfterCommit(Cache<UUID, ?> cache, UUID workspaceId) {
    cache.invalidate(workspaceId);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCompletion(int status) {
          cache.invalidate(workspaceId);
        }
      });
    }
  }

  @Override
  public List<UnhelpfulFeedback> unclassifiedFeedback(UUID workspaceId, int limit) {
    return jdbc.query("""
        select f.id, f.question, f.answer, f.comment
        from answer_feedback f
        left join feedback_classifications c on c.feedback_id = f.id
        where f.workspace_id = ? and f.helpful = false and c.feedback_id is null
        order by f.created_at asc
        limit ?
        """, (rs, i) -> new UnhelpfulFeedback(
            rs.getLong("id"), rs.getString("question"), rs.getString("answer"), rs.getString("comment")),
        workspaceId, limit);
  }

  @Override
  public void saveClassification(long feedbackId, UUID workspaceId, FailureMode mode, double confidence) {
    jdbc.update("""
        insert into feedback_classifications(feedback_id, workspace_id, failure_mode, confidence)
        values (?, ?, ?, ?)
        on conflict (feedback_id) do update
          set failure_mode = excluded.failure_mode, confidence = excluded.confidence,
              classified_at = now()
        """, feedbackId, workspaceId, mode.name(), confidence);
  }

  @Override
  public void recordKnowledgeGap(UUID workspaceId, String topic, String representativeQuestion) {
    jdbc.update("""
        insert into knowledge_gaps(workspace_id, topic, representative_question, unhelpful_count)
        values (?, ?, ?, 1)
        on conflict (workspace_id, topic) do update
          set unhelpful_count = knowledge_gaps.unhelpful_count + 1,
              representative_question = excluded.representative_question,
              last_seen_at = now()
        """, workspaceId, topic, representativeQuestion);
  }

  @Override
  public List<KnowledgeGap> topKnowledgeGaps(UUID workspaceId, int limit) {
    return jdbc.query("""
        select topic, representative_question, unhelpful_count
        from knowledge_gaps
        where workspace_id = ?
        order by unhelpful_count desc, last_seen_at desc
        limit ?
        """, (rs, i) -> new KnowledgeGap(
            rs.getString("topic"), rs.getString("representative_question"), rs.getInt("unhelpful_count")),
        workspaceId, limit);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void saveRetrievalRecommendation(
      UUID workspaceId, UUID id, RetrievalConfig current, RetrievalConfig proposed) {
    jdbc.update("""
        insert into retrieval_recommendations(
            id, workspace_id, base_max_results, base_candidate_results,
            proposed_max_results, proposed_candidate_results)
        values (?, ?, ?, ?, ?, ?)
        """, id, workspaceId, current.maxResults(), current.candidateResults(),
        proposed.maxResults(), proposed.candidateResults());
  }

  @Override
  public List<RetrievalRecommendation> retrievalRecommendations(UUID workspaceId, int limit) {
    return jdbc.query("""
        select id, base_max_results, base_candidate_results,
               proposed_max_results, proposed_candidate_results, status,
               created_at, decided_at, decided_by
        from retrieval_recommendations
        where workspace_id = ?
        order by created_at desc
        limit ?
        """, JdbcImprovementStore::retrievalRecommendation, workspaceId, limit);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<RetrievalRecommendation> retrievalRecommendationForUpdate(UUID workspaceId, UUID id) {
    return jdbc.query("""
        select id, base_max_results, base_candidate_results,
               proposed_max_results, proposed_candidate_results, status,
               created_at, decided_at, decided_by
        from retrieval_recommendations
        where workspace_id = ? and id = ?
        for update
        """, rs -> rs.next() ? Optional.of(retrievalRecommendation(rs, 0)) : Optional.empty(),
        workspaceId, id);
  }

  private static RetrievalRecommendation retrievalRecommendation(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    java.sql.Timestamp decidedAt = rs.getTimestamp("decided_at");
    return new RetrievalRecommendation(
        rs.getObject("id", UUID.class),
        new RetrievalConfig(rs.getInt("base_max_results"), rs.getInt("base_candidate_results")),
        new RetrievalConfig(rs.getInt("proposed_max_results"), rs.getInt("proposed_candidate_results")),
        rs.getString("status"), rs.getTimestamp("created_at").toInstant(),
        decidedAt == null ? null : decidedAt.toInstant(), rs.getString("decided_by"));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void decideRetrievalRecommendation(UUID workspaceId, UUID id, String decision, String actor) {
    String status = switch (decision) {
      case "APPLY" -> "APPLIED";
      case "REJECT" -> "REJECTED";
      default -> throw new IllegalArgumentException("Unknown retrieval recommendation decision");
    };
    int updated = jdbc.update("""
        update retrieval_recommendations
        set status = ?, decided_at = now(), decided_by = ?
        where workspace_id = ? and id = ? and status = 'PENDING'
        """, status, actor, workspaceId, id);
    if (updated != 1) {
      // A business refusal, not a fault: the client gets 409 with this reason instead of an anonymous 500.
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.CONFLICT, "Retrieval recommendation is no longer pending");
    }
    jdbc.update("""
        insert into improvement_events(workspace_id, event_type, detail)
        values (?, ?, jsonb_build_object('recommendationId', ?::text, 'decision', ?::text, 'actor', ?::text))
        """, workspaceId, "RETRIEVAL_RECOMMENDATION_" + status, id, decision, actor);
  }

  @Override
  public RetrievalConfig retrievalConfig(UUID workspaceId) {
    return retrievalConfigs.get(workspaceId, this::loadRetrievalConfig);
  }

  private RetrievalConfig loadRetrievalConfig(UUID workspaceId) {
    return jdbc.query("""
        select max_results, candidate_results from retrieval_configs where workspace_id = ?
        """, rs -> rs.next()
            ? new RetrievalConfig(rs.getInt("max_results"), rs.getInt("candidate_results"))
            : RetrievalConfig.defaults(),
        workspaceId);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public RetrievalConfig retrievalConfigForUpdate(UUID workspaceId) {
    lockWorkspace(workspaceId);
    return loadRetrievalConfig(workspaceId);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void lockWorkspace(UUID workspaceId) {
    jdbc.queryForObject("select id from workspaces where id = ? for no key update", UUID.class, workspaceId);
  }

  @Override
  @Transactional
  public void saveRetrievalConfig(UUID workspaceId, RetrievalConfig config) {
    lockWorkspace(workspaceId);
    jdbc.update("""
        insert into retrieval_configs(workspace_id, max_results, candidate_results)
        values (?, ?, ?)
        on conflict (workspace_id) do update
          set max_results = excluded.max_results,
              candidate_results = excluded.candidate_results,
              updated_at = now()
        """, workspaceId, config.maxResults(), config.candidateResults());
    evictAfterCommit(retrievalConfigs, workspaceId);
  }

  @Override
  public String activePrompt(UUID workspaceId) {
    return activePrompts.get(workspaceId, this::loadActivePrompt).orElse(null);
  }

  @Override
  public Optional<PromptVersion> promptVersion(UUID workspaceId, String version) {
    return jdbc.query("""
        select version, instruction, status from prompt_versions
        where workspace_id = ? and version = ?
        """, rs -> rs.next()
            ? Optional.of(new PromptVersion(
                rs.getString("version"), rs.getString("instruction"), rs.getString("status")))
            : Optional.empty(),
        workspaceId, version);
  }

  private Optional<String> loadActivePrompt(UUID workspaceId) {
    return Optional.ofNullable(jdbc.query("""
        select instruction from prompt_versions
        where workspace_id = ? and status = 'ACTIVE'
        order by id desc limit 1
        """, rs -> rs.next() ? rs.getString(1) : null, workspaceId));
  }

  @Override
  @Transactional
  public void savePrompt(UUID workspaceId, String version, String instruction, String status) {
    lockWorkspace(workspaceId);
    jdbc.update("""
        insert into prompt_versions(workspace_id, version, instruction, status)
        values (?, ?, ?, ?)
        on conflict (workspace_id, version) do update
          set instruction = excluded.instruction, status = excluded.status
        """, workspaceId, version, instruction, status);
    evictAfterCommit(activePrompts, workspaceId);
  }

  @Override
  @Transactional
  public void promotePrompt(UUID workspaceId, String version) {
    lockWorkspace(workspaceId);
    if (promptVersion(workspaceId, version).isEmpty()) {
      throw new org.springframework.web.server.ResponseStatusException(
          org.springframework.http.HttpStatus.NOT_FOUND, "Prompt version does not exist: " + version);
    }
    List<String> active = jdbc.queryForList("""
        select version from prompt_versions where workspace_id = ? and status = 'ACTIVE'
        """, String.class, workspaceId);
    if (active.size() > 1) {
      throw new IllegalStateException("Workspace has multiple active prompt versions");
    }
    jdbc.update("""
        update prompt_versions set status = 'RETIRED'
        where workspace_id = ? and status = 'ACTIVE'
        """, workspaceId);
    jdbc.update("""
        update prompt_versions set status = 'ACTIVE'
        where workspace_id = ? and version = ?
        """, workspaceId, version);
    jdbc.update("""
        insert into improvement_events(workspace_id, event_type, detail)
        values (?, 'PROMPT_PROMOTED',
            jsonb_build_object('atomic', true, 'from', ?::text, 'to', ?::text, 'version', ?::text))
        """, workspaceId, active.isEmpty() ? null : active.getFirst(), version, version);
    evictAfterCommit(activePrompts, workspaceId);
  }

  @Override
  public List<PromptVersion> promptVersions(UUID workspaceId) {
    return jdbc.query("""
        select version, instruction, status from prompt_versions
        where workspace_id = ?
        order by id desc
        """, (rs, i) -> new PromptVersion(
            rs.getString("version"), rs.getString("instruction"), rs.getString("status")),
        workspaceId);
  }

  @Override
  public List<ImprovementEvent> improvementEvents(UUID workspaceId, int limit) {
    return jdbc.query("""
        select event_type, detail::text, created_at from improvement_events
        where workspace_id = ?
        order by created_at desc
        limit ?
        """, (rs, i) -> new ImprovementEvent(
            rs.getString("event_type"), rs.getString("detail"),
            rs.getTimestamp("created_at").toInstant()),
        workspaceId, limit);
  }

  @Override
  public long classifiedFeedbackCount(UUID workspaceId) {
    Long count = jdbc.queryForObject(
        "select count(*) from feedback_classifications where workspace_id = ?", Long.class, workspaceId);
    return count == null ? 0 : count;
  }

  @Override
  public void recordEvent(UUID workspaceId, String eventType, String detailJson) {
    jdbc.update("""
        insert into improvement_events(workspace_id, event_type, detail)
        values (?, ?, ?::jsonb)
        """, workspaceId, eventType, detailJson);
  }
}
