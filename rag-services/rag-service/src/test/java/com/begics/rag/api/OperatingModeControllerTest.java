package com.begics.rag.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.begics.rag.operating.OperatingMode;
import com.begics.rag.operating.OperatingModeStore;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

class OperatingModeControllerTest {
  private final OperatingModeStore store = mock(OperatingModeStore.class);
  private final OperatingModeController controller = new OperatingModeController(store);
  private final TestingAuthenticationToken admin = new TestingAuthenticationToken("admin", "n/a");

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  "})
  void suspendingWithoutAReasonIsRefused(String reason) {
    var change = new OperatingModeController.ModeChange("SUSPENDED", reason);

    assertThatThrownBy(() -> controller.change(admin, change))
        .isInstanceOfSatisfying(ResponseStatusException.class, refused -> {
          assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(refused.getReason()).contains("needs a reason");
        });
    verifyNoInteractions(store);
  }

  @Test
  void suspendingWithAReasonAndReturningToNormalWithoutOneAreAccepted() {
    var suspended = new OperatingModeStore.State(OperatingMode.SUSPENDED, "Provider outage", "admin", Instant.EPOCH);
    when(store.set(OperatingMode.SUSPENDED, "Provider outage", "admin")).thenReturn(suspended);

    assertThat(controller.change(admin, new OperatingModeController.ModeChange("SUSPENDED", "Provider outage")))
        .isEqualTo(suspended);
    controller.change(admin, new OperatingModeController.ModeChange("NORMAL", null));

    verify(store).set(OperatingMode.NORMAL, null, "admin");
  }
}
