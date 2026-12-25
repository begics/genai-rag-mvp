package com.begics.rag.database;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Runs the application under a database role that can read and write rows but not change the schema, and can only add
 * to the audit trail. The configured database account keeps owning the schema and is used by Flyway alone; after every
 * migration run it creates the role if needed and renews its password and rights.
 *
 * <p>The role's password is derived from the owner's, so there is no further secret to configure and all replicas
 * agree on it; the owner's password cannot be computed from it. An empty {@code rag.database.runtime-role} turns this
 * off, for a database whose account may not create roles.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("!'${rag.database.runtime-role:}'.isBlank() and ${spring.flyway.enabled:true}")
class RuntimeDatabaseRole {
  private static final long LOCK = 0x726f_6c65L; // "role"

  private final String role;
  private final String url;
  private final String password;

  RuntimeDatabaseRole(@Value("${rag.database.runtime-role}") String role, @Value("${spring.datasource.url}") String url,
      @Value("${spring.datasource.username}") String owner, @Value("${spring.datasource.password}") String ownerPassword) {
    if (!role.matches("[a-z_][a-z0-9_]{0,62}") || role.equals(owner)) {
      throw new IllegalArgumentException(
          "rag.database.runtime-role must be a lower-case name other than the database owner's");
    }
    this.role = role;
    this.url = url;
    this.password = derive(ownerPassword, role);
  }

  static String derive(String ownerPassword, String role) {
    if (ownerPassword == null || ownerPassword.isEmpty()) {
      throw new IllegalArgumentException("The runtime database role needs a database password to derive its own from");
    }
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(ownerPassword.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(("rag-runtime-role:" + role).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException impossible) {
      throw new IllegalStateException("HMAC-SHA256 is unavailable", impossible);
    }
  }

  @Bean
  JdbcConnectionDetails runtimeConnectionDetails() {
    return new JdbcConnectionDetails() {
      @Override
      public String getUsername() {
        return role;
      }

      @Override
      public String getPassword() {
        return password;
      }

      @Override
      public String getJdbcUrl() {
        return url;
      }
    };
  }

  @Bean
  Callback runtimeRoleCallback() {
    return new Callback() {
      @Override
      public boolean supports(Event event, Context context) {
        return event == Event.AFTER_MIGRATE;
      }

      @Override
      public boolean canHandleInTransaction(Event event, Context context) {
        return true;
      }

      @Override
      public void handle(Event event, Context context) {
        try (var statement = context.getConnection().createStatement()) {
          for (String sql : statements()) {
            statement.execute(sql);
          }
        } catch (SQLException failure) {
          // The statement holds the derived password, so only the state is passed on.
          throw new IllegalStateException("Could not set up the runtime database role " + role + " (SQLSTATE "
              + failure.getSQLState() + "); an empty RAG_DATABASE_RUNTIME_ROLE turns it off");
        }
      }

      @Override
      public String getCallbackName() {
        return "runtime-database-role";
      }
    };
  }

  private List<String> statements() {
    return List.of(
        // The lock keeps replicas that start together from altering the role at the same time.
        "do $$ begin perform pg_advisory_xact_lock(" + LOCK + "); "
            + "if not exists (select from pg_roles where rolname = '" + role + "') then create role " + role + "; end if; "
            + "alter role " + role + " login nosuperuser nocreatedb nocreaterole noreplication nobypassrls password '"
            + password + "'; end $$",
        "revoke create on schema public from public",
        "grant usage on schema public to " + role,
        "grant select, insert, update, delete on all tables in schema public to " + role,
        "grant usage, select on all sequences in schema public to " + role,
        "revoke update, delete, truncate on audit_events from " + role,
        "revoke insert, update, delete, truncate on flyway_schema_history from " + role);
  }
}
