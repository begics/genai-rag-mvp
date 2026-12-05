package com.begics.rag.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.begics.rag.store.UserBudgetStore;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class UserBudgetServiceTest {
  private final UserBudgetStore store = mock(UserBudgetStore.class);
  private final UserBudgetService service = new UserBudgetService(store);

  @Test
  void acceptsOnlyPositiveIncreasesWithCurrencyPrecision() {
    when(store.summary("alice")).thenReturn(
        new UserBudgetStore.Summary(new BigDecimal("10.00"), BigDecimal.ZERO, 0, 0));
    assertThatThrownBy(() -> service.request("alice", null)).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> service.request("alice", new BigDecimal("0"))).isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> service.request("alice", new BigDecimal("11.001")))
        .isInstanceOf(ResponseStatusException.class);
    assertThatThrownBy(() -> service.request("alice", new BigDecimal("10.00")))
        .isInstanceOf(ResponseStatusException.class);
    service.request("alice", new BigDecimal("11.00"));
    verify(store).request("alice", new BigDecimal("11.00"));
  }
}
