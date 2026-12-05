package com.begics.rag.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class JobContextTest {
  @Test
  void restoresBudgetSubjectAndUsageRunAndPutsBackThePreviousValues() {
    UsageContext outerUsage = new UsageContext(UUID.randomUUID(), "outer");
    UsageContext jobUsage = new UsageContext(UUID.randomUUID(), "rag-live");
    try (var outerBudget = BudgetUserContext.open("bob"); var outerRun = outerUsage.makeCurrent()) {
      try (var ignored = new JobContext("00-trace", "alice", jobUsage).open()) {
        assertThat(BudgetUserContext.current()).isEqualTo("alice");
        assertThat(UsageContext.current()).isEqualTo(jobUsage);
      }
      assertThat(BudgetUserContext.current()).isEqualTo("bob");
      assertThat(UsageContext.current()).isEqualTo(outerUsage);
    }
    assertThat(BudgetUserContext.current()).isNull();
    assertThat(UsageContext.current()).isNull();
  }

  @Test
  void anEmptyContextClearsTheBudgetSubjectAndKeepsTheCurrentUsageRun() {
    UsageContext outerUsage = new UsageContext(UUID.randomUUID(), "outer");
    try (var outerBudget = BudgetUserContext.open("bob"); var outerRun = outerUsage.makeCurrent()) {
      try (var ignored = JobContext.NONE.open()) {
        assertThat(BudgetUserContext.current()).isNull();
        assertThat(UsageContext.current()).isEqualTo(outerUsage);
      }
      assertThat(BudgetUserContext.current()).isEqualTo("bob");
    }
  }
}
