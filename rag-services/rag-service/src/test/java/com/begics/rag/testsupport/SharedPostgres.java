package com.begics.rag.testsupport;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One pgvector PostgreSQL container for the whole integration-test JVM.
 *
 * <p>The container starts on first use and is removed by Testcontainers when the JVM exits. Spring
 * application tests share the {@link #applicationDatabase() application database}; tests that reset
 * or reshape the schema take their own {@link #newDatabase() database} so they cannot disturb a cached
 * Spring context or another test class.
 *
 * <p>There is deliberately no "skip without Docker" switch: integration tests run in the failsafe
 * phase, and a missing Docker daemon must fail that phase instead of turning tests into skips.
 */
public final class SharedPostgres {
  private static final String IMAGE = "pgvector/pgvector:pg17";
  private static final String APPLICATION_DATABASE = "rag";
  private static final String USERNAME = "rag";
  private static final String PASSWORD = "rag";
  private static final AtomicInteger DATABASES = new AtomicInteger();

  private SharedPostgres() {}

  /** The database used by every Spring application context in this JVM. */
  public static PostgresDatabase applicationDatabase() {
    return database(APPLICATION_DATABASE);
  }

  /** Creates an empty database owned by the caller; nothing else in the JVM uses it. */
  public static PostgresDatabase newDatabase() {
    String name = "it_" + DATABASES.incrementAndGet();
    PostgreSQLContainer container = Holder.CONTAINER;
    try (var connection = DriverManager.getConnection(container.getJdbcUrl(), USERNAME, PASSWORD);
        var statement = connection.createStatement()) {
      statement.execute("create database " + name);
    } catch (SQLException exception) {
      throw new IllegalStateException("Could not create test database " + name, exception);
    }
    return database(name);
  }

  private static PostgresDatabase database(String name) {
    PostgreSQLContainer container = Holder.CONTAINER;
    String url = "jdbc:postgresql://" + container.getHost() + ":"
        + container.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/" + name;
    return new PostgresDatabase(url, USERNAME, PASSWORD);
  }

  /** Lazy holder: the container starts the first time an integration test asks for a database. */
  private static final class Holder {
    private static final PostgreSQLContainer CONTAINER = start();

    private static PostgreSQLContainer start() {
      var container = new PostgreSQLContainer(IMAGE)
          .withDatabaseName(APPLICATION_DATABASE)
          .withUsername(USERNAME)
          .withPassword(PASSWORD);
      container.start();
      return container;
    }
  }
}
