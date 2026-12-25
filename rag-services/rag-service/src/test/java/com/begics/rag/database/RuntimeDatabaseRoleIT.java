package com.begics.rag.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.audit.AuditTrail;
import com.begics.rag.testsupport.AbstractApplicationIT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** The running application's own connection: rows yes, schema no, audit trail only at its end. */
@SpringBootTest
class RuntimeDatabaseRoleIT extends AbstractApplicationIT {
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private AuditTrail audit;

  @Test
  void theApplicationDoesNotUseTheOwnerAccount() {
    assertThat(jdbc.queryForObject("select current_user", String.class)).isEqualTo("rag_app");
    assertThat(jdbc.queryForObject("""
        select rolsuper or rolcreaterole or rolcreatedb or rolbypassrls from pg_roles where rolname = current_user
        """, Boolean.class)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {
      "create table extra(id int)", "alter table documents add column extra int", "drop table chunks",
      "alter table audit_events disable trigger all", "drop trigger audit_events_no_update on audit_events",
      "update audit_events set actor = 'mallory'", "delete from audit_events", "truncate audit_events",
      "delete from flyway_schema_history", "set role rag"})
  void cannotChangeTheSchemaOrRewriteHistory(String sql) {
    assertThatThrownBy(() -> jdbc.execute(sql)).rootCause()
        .hasMessageMatching("(?s).*(permission denied|must be owner).*");
  }

  @Test
  void canReadAndWriteEveryOtherTableAndAppendToTheAuditTrail() {
    assertThat(jdbc.queryForList("""
        select c.relname::text from pg_class c
         where c.relnamespace = 'public'::regnamespace and c.relkind in ('r', 'p')
           and c.relname not in ('audit_events', 'flyway_schema_history')
           and not (has_table_privilege(c.oid, 'select') and has_table_privilege(c.oid, 'insert')
             and has_table_privilege(c.oid, 'update') and has_table_privilege(c.oid, 'delete'))
        """, String.class)).isEmpty();
    audit.append("alice", null, "POST", "/api/query", 200);
    assertThat(audit.recent(1).getFirst().actor()).isEqualTo("alice");
  }

  @Test
  void thePasswordIsDerivedPerRoleAndNeedsAnOwnerPassword() {
    assertThat(RuntimeDatabaseRole.derive("secret", "rag_app")).hasSize(64)
        .isEqualTo(RuntimeDatabaseRole.derive("secret", "rag_app"))
        .isNotEqualTo(RuntimeDatabaseRole.derive("secret", "other")).doesNotContain("secret");
    assertThatThrownBy(() -> RuntimeDatabaseRole.derive("", "rag_app")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RuntimeDatabaseRole("rag", "jdbc:x", "rag", "secret"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new RuntimeDatabaseRole("x; drop", "jdbc:x", "rag", "secret"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
