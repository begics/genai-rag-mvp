package com.begics.rag.model;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class EmbeddingDimensionCheckIntegrationTest {
  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("pgvector/pgvector:pg17")
          .withDatabaseName("rag")
          .withUsername("rag")
          .withPassword("rag");

  private JdbcTemplate jdbc;

  @BeforeEach
  void migrate() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 768));
  }

  @Test
  void acceptsConfiguredInfomaniakDimensionsMatchingTheColumn() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.embedding-dimensions", "768");

    assertThatCode(() -> new EmbeddingDimensionCheck(jdbc, environment).afterPropertiesSet())
        .doesNotThrowAnyException();
  }

  @Test
  void cleanSchemaStartsWithTheDeploymentConfiguredEmbeddingDimension() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3_584));
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.embedding-dimensions", "3584");

    assertThatCode(() -> new EmbeddingDimensionCheck(jdbc, environment).afterPropertiesSet())
        .doesNotThrowAnyException();
  }

  @Test
  void rejectsProviderWhoseDimensionsDifferFromTheColumn() {
    var environment = new MockEnvironment()
        .withProperty("rag.provider", "infomaniak")
        .withProperty("rag.embedding-dimensions", "3584");

    assertThatThrownBy(() -> new EmbeddingDimensionCheck(jdbc, environment).afterPropertiesSet())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("768-dimensional")
        .hasMessageContaining("3584 dimensions");
  }

  @Test
  void skipsTheCheckBeforeTheSchemaExists() {
    jdbc.execute("drop table chunks cascade");

    assertThatCode(() -> new EmbeddingDimensionCheck(jdbc, new MockEnvironment()).afterPropertiesSet())
        .doesNotThrowAnyException();
  }
}
