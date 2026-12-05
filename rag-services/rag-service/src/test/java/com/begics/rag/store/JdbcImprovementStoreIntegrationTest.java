package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.improvement.AnswerFeedbackService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class JdbcImprovementStoreIntegrationTest {

  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("rag")
          .withUsername("rag")
          .withPassword("rag");

  private JdbcTemplate jdbc;
  private JdbcImprovementStore store;
  private UUID workspaceId;

  @BeforeEach
  void migrateAndCreateStore() {
    DriverManagerDataSource dataSource = new DriverManagerDataSource(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of(
            "embeddingDimensions", "1536",
            "targetEmbeddingDimensions", "3584"))
        .load()
        .migrate();
    store = new JdbcImprovementStore(jdbc);
    workspaceId = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", workspaceId, "Improvement");
  }

  private long insertUnhelpfulFeedback(String question, String answer, String comment) {
    return jdbc.queryForObject("""
        insert into answer_feedback(workspace_id, subject, question, answer, helpful, comment)
        values (?, 'test', ?, ?, false, ?) returning id
        """, Long.class, workspaceId, question, answer, comment);
  }

  @Test
  void correlatesDiagnosticsWithFeedbackAndEnforcesIsolationExpiryAndDeletion() {
    var diagnostics = new QueryDiagnosticsStore(jdbc);
    UUID id = UUID.randomUUID();
    String trace = "0123456789abcdef0123456789abcdef";
    diagnostics.save(id, workspaceId, trace,
        "{\"question\":\"Q\",\"response\":{\"answer\":\"A\"},\"draft\":\"private draft\"}");
    assertThat(diagnostics.find(workspaceId, id)).isPresent();
    UUID otherWorkspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, 'Other')", otherWorkspace);
    assertThat(diagnostics.find(otherWorkspace, id)).isEmpty();
    var feedback = new AnswerFeedbackService(jdbc);
    var request = new ApiModels.AnswerFeedbackRequest("Q", "A", false, null, List.of(), id);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> feedback.save(request, otherWorkspace, "other"))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    org.assertj.core.api.Assertions.assertThatThrownBy(() -> feedback.save(
        new ApiModels.AnswerFeedbackRequest("Q", "tampered", false, null, List.of(), id), workspaceId, "user"))
        .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    feedback.save(request, workspaceId, "user");
    assertThat(store.improvementEvents(workspaceId, 10).getFirst().detail())
        .contains(id.toString(), trace).doesNotContain("private draft");
    jdbc.update("update query_diagnostics set created_at = now() - interval '8 days' where id = ?", id);
    assertThat(diagnostics.find(workspaceId, id)).isEmpty();
    assertThat(diagnostics.deleteExpired()).isEqualTo(1);
    assertThat(jdbc.queryForObject("select diagnostic_id from answer_feedback where workspace_id = ?",
        UUID.class, workspaceId)).isNull();
    diagnostics.save(UUID.randomUUID(), workspaceId, trace, "{}");
    jdbc.update("delete from workspaces where id = ?", workspaceId);
    assertThat(jdbc.queryForObject("select count(*) from query_diagnostics", Long.class)).isZero();
  }

  @Test
  void automaticallyCapturesUnhelpfulFeedbackAsPrivateWorkspaceGoldenCandidates() {
    var feedback = new AnswerFeedbackService(jdbc);
    var unhelpful = new ApiModels.AnswerFeedbackRequest(
        "Private question", "Unsupported answer", false, "Incorrect", List.of("source-id"));
    feedback.save(unhelpful, workspaceId, "subject");

    var events = store.improvementEvents(workspaceId, 10);
    assertThat(events).hasSize(1);
    assertThat(events.getFirst().eventType()).isEqualTo("GOLDEN_CANDIDATE_CAPTURED");
    assertThat(events.getFirst().detail())
        .contains("feedbackId", "REVIEW_REQUIRED", "UNHELPFUL_FEEDBACK")
        .doesNotContain("Private question", "Unsupported answer", "subject", "source-id");
    Long feedbackId = jdbc.queryForObject(
        "select (detail->>'feedbackId')::bigint from improvement_events where workspace_id = ?",
        Long.class, workspaceId);
    assertThat(jdbc.queryForObject(
        "select question from answer_feedback where id = ? and workspace_id = ?",
        String.class, feedbackId, workspaceId)).isEqualTo("Private question");
    assertThat(store.improvementEvents(UUID.randomUUID(), 10)).isEmpty();

    feedback.save(new ApiModels.AnswerFeedbackRequest(
        "Good question", "Good answer", true, null, List.of()), workspaceId, "subject");
    assertThat(store.improvementEvents(workspaceId, 10)).hasSize(1);
    assertThat(feedback.summary(workspaceId).totalResponses()).isEqualTo(2);
    jdbc.update("delete from workspaces where id = ?", workspaceId);
    assertThat(jdbc.queryForObject("select count(*) from improvement_events", Long.class)).isZero();
    assertThat(jdbc.queryForObject("select count(*) from answer_feedback", Long.class)).isZero();
  }

  @Test
  void classifiesUnhelpfulFeedbackAndCountsIt() {
    long id = insertUnhelpfulFeedback("What is the refund policy?", "I don't know.", "missing");
    assertThat(store.unclassifiedFeedback(workspaceId, 10)).hasSize(1);

    store.saveClassification(id, workspaceId, FailureMode.KNOWLEDGE_GAP, 0.9);

    assertThat(store.unclassifiedFeedback(workspaceId, 10)).isEmpty();
    assertThat(store.classifiedFeedbackCount(workspaceId)).isEqualTo(1);
  }

  @Test
  void upsertsKnowledgeGapsIncrementingCount() {
    store.recordKnowledgeGap(workspaceId, "refund-policy", "What is the refund policy?");
    store.recordKnowledgeGap(workspaceId, "refund-policy", "How do refunds work?");

    List<ImprovementStore.KnowledgeGap> gaps = store.topKnowledgeGaps(workspaceId, 10);
    assertThat(gaps).hasSize(1);
    assertThat(gaps.get(0).topic()).isEqualTo("refund-policy");
    assertThat(gaps.get(0).unhelpfulCount()).isEqualTo(2);
    assertThat(gaps.get(0).representativeQuestion()).isEqualTo("How do refunds work?");
  }

  @Test
  void returnsDefaultRetrievalConfigWhenUnset() {
    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(RetrievalConfig.defaults());
  }

  @Test
  void persistsAndReadsRetrievalConfig() {
    RetrievalConfig config = new RetrievalConfig(7, 40);
    store.saveRetrievalConfig(workspaceId, config);
    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(config);
  }

  @Test
  void cachesSettingsUntilLocalWriteEvictsThem() {
    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(RetrievalConfig.defaults());
    assertThat(store.activePrompt(workspaceId)).isNull();

    jdbc.update("""
        insert into retrieval_configs(workspace_id, max_results, candidate_results)
        values (?, 3, 9)
        """, workspaceId);
    jdbc.update("""
        insert into prompt_versions(workspace_id, version, instruction, status)
        values (?, 'v0', 'External.', 'ACTIVE')
        """, workspaceId);

    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(RetrievalConfig.defaults());
    assertThat(store.activePrompt(workspaceId)).isNull();

    store.saveRetrievalConfig(workspaceId, new RetrievalConfig(5, 25));
    store.savePrompt(workspaceId, "v1", "Draft.", "CHALLENGER");

    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(new RetrievalConfig(5, 25));
    assertThat(store.activePrompt(workspaceId)).isEqualTo("External.");
  }

  @Test
  void expiresCachedSettingsAfterTtl() throws InterruptedException {
    store = new JdbcImprovementStore(jdbc, java.time.Duration.ofMillis(50));
    assertThat(store.activePrompt(workspaceId)).isNull();
    jdbc.update("""
        insert into prompt_versions(workspace_id, version, instruction, status)
        values (?, 'v0', 'External.', 'ACTIVE')
        """, workspaceId);

    Thread.sleep(100);

    assertThat(store.activePrompt(workspaceId)).isEqualTo("External.");
  }

  @Test
  void managesPromptVersionsAndPromotion() {
    store.savePrompt(workspaceId, "v1", "Be concise.", "ACTIVE");
    store.savePrompt(workspaceId, "v2", "Be detailed.", "CHALLENGER");

    assertThat(store.activePrompt(workspaceId)).isEqualTo("Be concise.");

    store.promotePrompt(workspaceId, "v2");

    assertThat(store.activePrompt(workspaceId)).isEqualTo("Be detailed.");
    assertThat(store.promptVersions(workspaceId))
        .extracting(p -> p.status())
        .containsExactly("ACTIVE", "RETIRED");
  }

  @Test
  void resolvesPromptVersionsOnlyWithinWorkspaceWithoutChangingActivation() {
    UUID otherWorkspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", otherWorkspace, "Other");
    store.savePrompt(workspaceId, "v1", "Active instruction.", "ACTIVE");
    store.savePrompt(workspaceId, "v2", "Candidate instruction.", "CHALLENGER");
    store.savePrompt(otherWorkspace, "v2", "Other workspace instruction.", "CHALLENGER");

    assertThat(store.promptVersion(workspaceId, "v2"))
        .contains(new ImprovementStore.PromptVersion("v2", "Candidate instruction.", "CHALLENGER"));
    assertThat(store.promptVersion(workspaceId, "missing")).isEmpty();
    assertThat(store.promptVersion(otherWorkspace, "v2"))
        .contains(new ImprovementStore.PromptVersion("v2", "Other workspace instruction.", "CHALLENGER"));
    assertThat(store.activePrompt(workspaceId)).isEqualTo("Active instruction.");
    assertThat(store.promptVersions(workspaceId)).extracting(ImprovementStore.PromptVersion::status)
        .containsExactly("CHALLENGER", "ACTIVE");
  }

  @Test
  void recordsAndReadsImprovementEvents() {
    store.recordEvent(workspaceId, "CYCLE_COMPLETED", "{\"classified\":1}");
    List<ImprovementStore.ImprovementEvent> events = store.improvementEvents(workspaceId, 10);
    assertThat(events).hasSize(1);
    assertThat(events.get(0).eventType()).isEqualTo("CYCLE_COMPLETED");
    assertThat(events.get(0).detail()).contains("classified");
  }
}
