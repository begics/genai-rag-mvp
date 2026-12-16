package com.begics.rag.testsupport;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base for {@code @SpringBootTest} integration tests that start the real application against the
 * shared PostgreSQL container with the {@code test} profile.
 *
 * <p>Subclasses that add no further configuration share one cached Spring context. Adding
 * {@code @MockitoBean}, extra properties or another {@code @DynamicPropertySource} creates a separate
 * context, so do that only when the test needs it.
 */
@ActiveProfiles("test")
public abstract class AbstractApplicationIT {
  private static final PostgresDatabase DATABASE = SharedPostgres.applicationDatabase();

  @DynamicPropertySource
  static void databaseProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
    registry.add("spring.datasource.username", DATABASE::getUsername);
    registry.add("spring.datasource.password", DATABASE::getPassword);
  }
}
