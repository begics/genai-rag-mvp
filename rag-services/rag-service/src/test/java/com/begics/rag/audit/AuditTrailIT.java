package com.begics.rag.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class AuditTrailIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();
  private JdbcTemplate jdbc;
  private AuditTrail trail;

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    trail = new AuditTrail(jdbc);
  }

  @Test
  void eachEventChainsToThePreviousOneAndTheChainVerifies() {
    trail.append("alice", "11111111-2222-3333-4444-555555555555", "POST", "/api/uploads", 201);
    trail.append("alice", null, "DELETE", "/api/uploads", 204);
    trail.append("bob", null, "GET", "/api/documents/x/original", 200);

    var events = trail.recent(10);
    assertThat(events).extracting(AuditTrail.Event::actor).containsExactly("bob", "alice", "alice");
    assertThat(events.get(2).previousHash()).isEqualTo(AuditTrail.GENESIS);
    assertThat(events.get(1).previousHash()).isEqualTo(events.get(2).hash());
    assertThat(events.get(0).previousHash()).isEqualTo(events.get(1).hash());
    assertThat(trail.verify()).isEqualTo(new AuditTrail.Verification(true, 3, null));
  }

  @Test
  void rowsCannotBeChangedOrRemoved() {
    trail.append("alice", null, "POST", "/api/query", 200);

    assertThatThrownBy(() -> jdbc.update("update audit_events set actor = 'mallory'"))
        .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.update("delete from audit_events"))
        .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
  }

  @Test
  void aForgedRowBreaksTheChainFromThatRowOn() {
    trail.append("alice", null, "POST", "/api/query", 200);
    String last = trail.recent(1).getFirst().hash();
    jdbc.update("""
        insert into audit_events(actor, action, target, status, previous_hash, hash)
        values ('mallory', 'POST', '/api/uploads', 201, ?, ?)
        """, last, "f".repeat(64));
    long forged = trail.recent(1).getFirst().id();
    trail.append("bob", null, "POST", "/api/query", 200);

    assertThat(trail.verify()).isEqualTo(new AuditTrail.Verification(false, 2, forged));
  }

  @Test
  void anEmptyTrailVerifiesAndControlCharactersAndLongTargetsAreBounded() {
    assertThat(trail.verify()).isEqualTo(new AuditTrail.Verification(true, 0, null));
    trail.append("ali\nce", null, "POST", "/api/" + "x".repeat(600), 200);
    var event = trail.recent(1).getFirst();
    assertThat(event.actor()).isEqualTo("ali ce");
    assertThat(event.target()).hasSize(500);
    assertThat(trail.verify().valid()).isTrue();
  }
}
