package com.begics.rag;

import java.util.Map;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Recreates the production schema in a test container by running the real Flyway migrations. */
public final class MigratedDatabase {
  private MigratedDatabase() {}

  public static DataSource reset(PostgreSQLContainer postgres, int embeddingDimensions) {
    var dataSource = new DriverManagerDataSource(
        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);
    jdbc.execute("drop schema public cascade");
    jdbc.execute("create schema public");
    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .placeholders(Map.of(
            "embeddingDimensions", "1536",
            "targetEmbeddingDimensions", Integer.toString(embeddingDimensions)))
        .load()
        .migrate();
    return dataSource;
  }
}
