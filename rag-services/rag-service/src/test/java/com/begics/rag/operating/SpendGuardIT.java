package com.begics.rag.operating;

import static org.assertj.core.api.Assertions.assertThat;

import com.begics.rag.MigratedDatabase;
import com.begics.rag.store.ProviderUsageStore;
import com.begics.rag.testsupport.PostgresDatabase;
import com.begics.rag.testsupport.SharedPostgres;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SpendGuardIT {
  static final PostgresDatabase POSTGRES = SharedPostgres.newDatabase();

  private JdbcTemplate jdbc;
  private OperatingModeStore modes;
  private ProviderUsageStore usage;
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

  @BeforeEach
  void setUp() {
    jdbc = new JdbcTemplate(MigratedDatabase.reset(POSTGRES, 3));
    modes = new OperatingModeStore(jdbc);
    usage = new ProviderUsageStore(jdbc);
  }

  /** Records a priced embedding call: CHF 0.07 per million tokens. */
  private void spend(long millionTokens) {
    UUID call = usage.start("embeddings", "Qwen/Qwen3-Embedding-8B", false);
    usage.finish(call, true, millionTokens * 1_000_000L, 0L, 1L);
  }

  private SpendGuard guard(String limit) {
    return new SpendGuard(jdbc, modes, new BigDecimal(limit), meters);
  }

  @Test
  void suspendsOnceWhenTheMonthsKnownSpendReachesTheLimit() {
    spend(10);
    assertThat(guard("1.00").check()).isFalse();
    assertThat(modes.current().mode()).isEqualTo(OperatingMode.NORMAL);

    spend(5);
    assertThat(guard("1.00").check()).isTrue();
    var state = modes.current();
    assertThat(state.mode()).isEqualTo(OperatingMode.SUSPENDED);
    assertThat(state.changedBy()).isEqualTo("spend-guard");
    assertThat(state.reason()).contains("CHF 1.05").contains("CHF 1.00");
    assertThat(meters.counter("rag.spend.suspensions").count()).isEqualTo(1.0);

    // An administrator who switches back after checking stays in charge for the rest of the month.
    modes.set(OperatingMode.NORMAL, "checked the bill", "admin");
    spend(5);
    assertThat(guard("1.00").check()).isFalse();
    assertThat(modes.current().mode()).isEqualTo(OperatingMode.NORMAL);
  }

  @Test
  void leavesAnAlreadySuspendedServiceAndItsReasonAlone() {
    modes.set(OperatingMode.SUSPENDED, "provider incident", "admin");
    spend(20);
    assertThat(guard("1.00").check()).isFalse();
    assertThat(modes.current().reason()).isEqualTo("provider incident");
  }

  @Test
  void aFailedScheduledCheckIsLoggedAndNotThrown() {
    JdbcTemplate broken = org.mockito.Mockito.mock(JdbcTemplate.class);
    org.mockito.Mockito.when(broken.queryForObject(
            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq(BigDecimal.class)))
        .thenThrow(new IllegalStateException("database down"));
    new SpendGuard(broken, modes, BigDecimal.ONE, meters).scheduledCheck();
    assertThat(modes.current().mode()).isEqualTo(OperatingMode.NORMAL);
    org.assertj.core.api.Assertions.assertThatIllegalArgumentException()
        .isThrownBy(() -> guard("-1"));
  }

  @Test
  void doesNothingWithoutALimit() {
    spend(100);
    assertThat(guard("0").check()).isFalse();
    assertThat(modes.current().mode()).isEqualTo(OperatingMode.NORMAL);
    assertThat(jdbc.queryForObject("select count(*) from spend_guard_suspensions", Integer.class)).isZero();
  }

  @Test
  void onlyCountsThisMonth() {
    spend(100);
    jdbc.update("update provider_usage_calls set started_at = started_at - interval '40 days'");
    assertThat(guard("1.00").check()).isFalse();
    assertThat(modes.current().mode()).isEqualTo(OperatingMode.NORMAL);
  }
}
