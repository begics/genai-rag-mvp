package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
import com.begics.rag.contract.ApiModels;
import com.begics.rag.improvement.AnswerFeedbackService;
import com.begics.rag.improvement.SelfImprovementService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
  void serializesConcurrentRetrievalChangesAndRecordsUncachedPreviousValues() throws Exception {
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var service = new SelfImprovementService(store, null, null, null);
    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(RetrievalConfig.defaults());
    jdbc.update("insert into retrieval_configs(workspace_id, max_results, candidate_results) values (?, 4, 15)",
        workspaceId);
    var ready = new CountDownLatch(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> transactions.execute(status -> {
        store.recordEvent(workspaceId, "CONCURRENT_SETUP", "{}");
        awaitOtherTransaction(ready);
        return service.updateRetrievalConfig(workspaceId, new ApiModels.RetrievalConfigRequest(6, 25));
      }));
      var second = executor.submit(() -> transactions.execute(status -> {
        store.recordEvent(workspaceId, "CONCURRENT_SETUP", "{}");
        awaitOtherTransaction(ready);
        return service.updateRetrievalConfig(workspaceId, new ApiModels.RetrievalConfigRequest(7, 30));
      }));
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    }

    var events = jdbc.queryForList("""
        select (detail->'from'->>'maxResults')::int as old_value,
               (detail->'to'->>'maxResults')::int as new_value,
               (detail->>'atomic')::boolean as atomic
        from improvement_events where workspace_id = ? and event_type = 'RETRIEVAL_CONFIG_SET'
        """, workspaceId);
    assertThat(events).hasSize(2).allSatisfy(event -> assertThat(event.get("atomic")).isEqualTo(true));
    var firstEvent = events.stream().filter(event -> event.get("old_value").equals(4)).findFirst().orElseThrow();
    var secondEvent = events.stream()
        .filter(event -> event.get("old_value").equals(firstEvent.get("new_value"))).findFirst().orElseThrow();
    assertThat(List.of(firstEvent.get("new_value"), secondEvent.get("new_value")))
        .containsExactlyInAnyOrder(6, 7);
    assertThat(jdbc.queryForObject("select max_results from retrieval_configs where workspace_id = ?",
        Integer.class, workspaceId)).isEqualTo(secondEvent.get("new_value"));
  }

  private static void awaitOtherTransaction(CountDownLatch ready) {
    ready.countDown();
    try {
      if (!ready.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent transaction did not start");
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted waiting for concurrent transaction", interrupted);
    }
  }

  @Test
  void rollsBackRetrievalChangeWhenItsEventCannotBeRecorded() {
    jdbc.execute("""
        alter table improvement_events add constraint reject_config_event
        check (event_type <> 'RETRIEVAL_CONFIG_SET')
        """);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var service = new SelfImprovementService(store, null, null, null);
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        transactions.execute(status -> service.updateRetrievalConfig(
            workspaceId, new ApiModels.RetrievalConfigRequest(7, 40))))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThat(jdbc.queryForObject("select count(*) from retrieval_configs where workspace_id = ?",
        Integer.class, workspaceId)).isZero();
    assertThat(store.improvementEvents(workspaceId, 10)).isEmpty();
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
  void serializesPromptPromotionsAndRecordsTheirActualPreviousVersion() throws Exception {
    store.savePrompt(workspaceId, "v1", "First.", "ACTIVE");
    store.savePrompt(workspaceId, "v2", "Second.", "CHALLENGER");
    store.savePrompt(workspaceId, "v3", "Third.", "CHALLENGER");
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    var ready = new CountDownLatch(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> transactions.executeWithoutResult(status -> {
        store.recordEvent(workspaceId, "CONCURRENT_SETUP", "{}");
        awaitOtherTransaction(ready);
        store.promotePrompt(workspaceId, "v2");
      }));
      var second = executor.submit(() -> transactions.executeWithoutResult(status -> {
        store.recordEvent(workspaceId, "CONCURRENT_SETUP", "{}");
        awaitOtherTransaction(ready);
        store.promotePrompt(workspaceId, "v3");
      }));
      first.get(10, TimeUnit.SECONDS);
      second.get(10, TimeUnit.SECONDS);
    }

    var events = jdbc.queryForList("""
        select detail->>'from' as old_value, detail->>'to' as new_value
        from improvement_events where workspace_id = ? and event_type = 'PROMPT_PROMOTED'
        """, workspaceId);
    assertThat(events).hasSize(2);
    var firstEvent = events.stream().filter(event -> "v1".equals(event.get("old_value"))).findFirst().orElseThrow();
    var secondEvent = events.stream()
        .filter(event -> event.get("old_value").equals(firstEvent.get("new_value"))).findFirst().orElseThrow();
    assertThat(List.of(firstEvent.get("new_value"), secondEvent.get("new_value")))
        .containsExactlyInAnyOrder("v2", "v3");
    assertThat(jdbc.queryForObject("""
        select version from prompt_versions where workspace_id = ? and status = 'ACTIVE'
        """, String.class, workspaceId)).isEqualTo(secondEvent.get("new_value"));
  }

  @Test
  void promotionRollsBackWhenEventFailsAndRejectsMissingVersion() {
    store.savePrompt(workspaceId, "v1", "First.", "ACTIVE");
    store.savePrompt(workspaceId, "v2", "Second.", "CHALLENGER");
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        transactions.executeWithoutResult(status -> store.promotePrompt(workspaceId, "missing")))
        .isInstanceOf(IllegalArgumentException.class);
    jdbc.execute("""
        alter table improvement_events add constraint reject_prompt_event
        check (event_type <> 'PROMPT_PROMOTED')
        """);
    org.assertj.core.api.Assertions.assertThatThrownBy(() ->
        transactions.executeWithoutResult(status -> store.promotePrompt(workspaceId, "v2")))
        .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    assertThat(store.promptVersions(workspaceId)).extracting(ImprovementStore.PromptVersion::status)
        .containsExactly("CHALLENGER", "ACTIVE");
    assertThat(store.improvementEvents(workspaceId, 10)).isEmpty();
  }

  @Test
  void recordsPromotionWithoutPriorActiveVersionAndKeepsWorkspaceIsolation() {
    String version = "version\"with-quote";
    store.savePrompt(workspaceId, version, "Draft.", "CHALLENGER");
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    transactions.executeWithoutResult(status -> store.promotePrompt(workspaceId, version));
    var details = jdbc.queryForMap("""
        select detail->'from' as old_value, detail->>'to' as new_value, detail->>'version' as version,
               (detail->>'atomic')::boolean as atomic
        from improvement_events where workspace_id = ? and event_type = 'PROMPT_PROMOTED'
        """, workspaceId);
    assertThat(details.get("old_value").toString()).isEqualTo("null");
    assertThat(details.get("new_value")).isEqualTo(version);
    assertThat(details.get("version")).isEqualTo(version);
    assertThat(details.get("atomic")).isEqualTo(true);
    assertThat(store.improvementEvents(UUID.randomUUID(), 10)).isEmpty();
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

  @Test
  void appliesWorkspaceScopedRecommendationsAndPersistsTheDecisionAudit() {
    UUID recommendationId = UUID.randomUUID();
    UUID otherWorkspace = UUID.randomUUID();
    jdbc.update("insert into workspaces(id, name) values (?, ?)", otherWorkspace, "Other");
    RetrievalConfig current = RetrievalConfig.defaults();
    RetrievalConfig proposed = new RetrievalConfig(6, 30);
    var transactions = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
    transactions.executeWithoutResult(status ->
        store.saveRetrievalRecommendation(workspaceId, recommendationId, current, proposed));

    var pending = store.retrievalRecommendations(workspaceId, 10).getFirst();
    assertThat(pending.id()).isEqualTo(recommendationId);
    assertThat(pending.current()).isEqualTo(current);
    assertThat(pending.proposed()).isEqualTo(proposed);
    assertThat(pending.status()).isEqualTo("PENDING");
    java.util.Optional<ImprovementStore.RetrievalRecommendation> outsideWorkspace = transactions.execute(
        status -> store.retrievalRecommendationForUpdate(otherWorkspace, recommendationId));
    assertThat(outsideWorkspace).isEmpty();

    transactions.executeWithoutResult(status -> {
      assertThat(store.retrievalRecommendationForUpdate(workspaceId, recommendationId)).isPresent();
      assertThat(store.retrievalConfigForUpdate(workspaceId)).isEqualTo(current);
      store.saveRetrievalConfig(workspaceId, proposed);
      store.decideRetrievalRecommendation(workspaceId, recommendationId, "APPLY", "reviewer");
    });

    assertThat(store.retrievalConfig(workspaceId)).isEqualTo(proposed);
    var decided = store.retrievalRecommendations(workspaceId, 10).getFirst();
    assertThat(decided.status()).isEqualTo("APPLIED");
    assertThat(decided.decidedBy()).isEqualTo("reviewer");
    assertThat(decided.decidedAt()).isNotNull();
    assertThat(store.improvementEvents(workspaceId, 10))
        .anySatisfy(event -> assertThat(event.detail()).contains(recommendationId.toString(), "APPLY", "reviewer"));

    org.assertj.core.api.Assertions.assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
        store.decideRetrievalRecommendation(workspaceId, recommendationId, "REJECT", "reviewer")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no longer pending");
  }
}
