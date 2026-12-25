package com.begics.rag.api;

import com.begics.rag.operating.OperatingMode;
import com.begics.rag.operating.OperatingModeStore;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Every signed-in user may read the mode (for the banner); only full-access accounts may change it. */
@RestController
public class OperatingModeController {
  private final OperatingModeStore modes;

  public OperatingModeController(OperatingModeStore modes) {
    this.modes = modes;
  }

  public record ModeChange(@NotBlank @Size(max = 16) String mode, @Size(max = 500) String reason) {}

  @GetMapping("/api/operating-mode")
  public OperatingModeStore.State current() {
    return modes.current();
  }

  @PutMapping("/api/ops/operating-mode")
  public OperatingModeStore.State change(Authentication authentication,
      @jakarta.validation.Valid @RequestBody ModeChange change) {
    try {
      OperatingMode mode = OperatingMode.parse(change.mode());
      if (mode == OperatingMode.SUSPENDED && (change.reason() == null || change.reason().isBlank())) {
        throw new IllegalArgumentException("Suspending the service needs a reason; everyone sees it");
      }
      return modes.set(mode, change.reason(), authentication.getName());
    } catch (IllegalArgumentException invalid) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage());
    }
  }
}
