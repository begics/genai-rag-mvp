package com.begics.rag.operating;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Suspends the service when this UTC month's known provider spend reaches {@code rag.spend.suspend-at-chf}. Known
 * spend is the estimated cost of priced calls, so it is a lower bound of the bill. The guard acts once a month: an
 * administrator who switches back after checking stays in charge until the next month. Off when the limit is 0.
 */
@Component
public class SpendGuard {
  static final String ACTOR = "spend-guard";
  private static final Logger LOG = LoggerFactory.getLogger(SpendGuard.class);

  private final JdbcTemplate jdbc;
  private final OperatingModeStore modes;
  private final BigDecimal limit;
  private final Counter suspensions;

  @Autowired
  public SpendGuard(JdbcTemplate jdbc, OperatingModeStore modes,
      @Value("${rag.spend.suspend-at-chf:0}") BigDecimal limit, MeterRegistry meters) {
    if (limit.signum() < 0) throw new IllegalArgumentException("rag.spend.suspend-at-chf must not be negative");
    this.jdbc = jdbc;
    this.modes = modes;
    this.limit = limit;
    this.suspensions = Counter.builder("rag.spend.suspensions")
        .description("Times the spend guard suspended the service").register(meters);
  }

  @Scheduled(fixedDelayString = "${rag.spend.check-interval:5m}", initialDelayString = "${rag.spend.check-interval:5m}")
  public void scheduledCheck() {
    try {
      check();
    } catch (RuntimeException failure) {
      LOG.warn("Spend check failed: {}", failure.getClass().getSimpleName());
    }
  }

  /** Returns whether this check suspended the service. */
  public boolean check() {
    if (limit.signum() == 0) return false;
    BigDecimal spend = jdbc.queryForObject("""
        select coalesce(sum(estimated_cost), 0) from provider_usage_calls
         where started_at >= date_trunc('month', now() at time zone 'UTC') at time zone 'UTC'
        """, BigDecimal.class);
    if (spend == null || spend.compareTo(limit) < 0) return false;
    int first = jdbc.update("""
        insert into spend_guard_suspensions(month, known_spend, spend_limit)
        values ((date_trunc('month', now() at time zone 'UTC'))::date, ?, ?)
        on conflict (month) do nothing
        """, spend, limit);
    if (first == 0 || modes.current().mode() == OperatingMode.SUSPENDED) return false;
    String reason = "Known provider spend this month reached CHF " + chf(spend) + "; the limit is CHF " + chf(limit)
        + " (RAG_SPEND_SUSPEND_AT_CHF). Check the spending, then switch back here.";
    modes.set(OperatingMode.SUSPENDED, reason, ACTOR);
    suspensions.increment();
    LOG.warn("Suspended the service: known provider spend this month CHF {} reached the limit CHF {}",
        chf(spend), chf(limit));
    return true;
  }

  private static String chf(BigDecimal amount) {
    return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
  }
}
