package com.begics.rag.operating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

class OperatingModeStoreIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  @Test
  void startsNormalAndAChangeIsSeenAtOnceWithItsReasonAndAuthor() {
    JdbcTemplate jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    var store = new OperatingModeStore(jdbc);
    assertThat(store.current().mode()).isEqualTo(OperatingMode.NORMAL);
    assertThat(store.indexingPaused()).isFalse();

    var changed = store.set(OperatingMode.SUSPENDED, " Provider\nincident ", "admin");

    assertThat(changed.mode()).isEqualTo(OperatingMode.SUSPENDED);
    assertThat(changed.reason()).isEqualTo("Provider incident");
    assertThat(changed.changedBy()).isEqualTo("admin");
    assertThat(store.indexingPaused()).isTrue();
    assertThat(store.set(OperatingMode.READ_ONLY, "  ", "admin").reason()).isNull();
    assertThat(store.indexingPaused()).isFalse();
    assertThatThrownBy(() -> store.set(OperatingMode.WARN, "x".repeat(501), "admin"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> jdbc.update("insert into operating_mode(id, mode) values (2, 'NORMAL')"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> jdbc.update("update operating_mode set mode = 'OFF'"))
        .isInstanceOf(DataAccessException.class);
  }

  @Test
  void modeNamesAreParsedLeniently() {
    assertThat(OperatingMode.parse(" read-only ")).isEqualTo(OperatingMode.READ_ONLY);
    assertThatThrownBy(() -> OperatingMode.parse("off")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> OperatingMode.parse(null)).isInstanceOf(IllegalArgumentException.class);
  }
}
