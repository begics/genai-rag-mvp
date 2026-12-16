package com.begics.rag.testsupport;

import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** Connection details for one database inside the {@link SharedPostgres shared container}. */
public record PostgresDatabase(String jdbcUrl, String username, String password) {

  public String getJdbcUrl() {
    return jdbcUrl;
  }

  public String getUsername() {
    return username;
  }

  public String getPassword() {
    return password;
  }

  public DataSource dataSource() {
    return new DriverManagerDataSource(jdbcUrl, username, password);
  }
}
