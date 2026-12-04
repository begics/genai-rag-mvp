package com.begics.rag.store;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.domain.FailureMode;
import com.begics.rag.domain.RetrievalConfig;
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
  void recordsAndReadsImprovementEvents() {
    store.recordEvent(workspaceId, "CYCLE_COMPLETED", "{\"classified\":1}");
    List<ImprovementStore.ImprovementEvent> events = store.improvementEvents(workspaceId, 10);
    assertThat(events).hasSize(1);
    assertThat(events.get(0).eventType()).isEqualTo("CYCLE_COMPLETED");
    assertThat(events.get(0).detail()).contains("classified");
  }
}
