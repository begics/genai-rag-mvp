package com.begics.rag.service;

import com.begics.rag.store.UserBudgetStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Budget use cases; returns its own records because the API layer must not depend on store types. */
@Service
public class UserBudgetService {
  private final UserBudgetStore store;

  public UserBudgetService(UserBudgetStore store) {
    this.store = store;
  }

  public Summary summary(String user) {
    var summary = store.summary(user);
    return new Summary(summary.budgetChf(), summary.estimatedChf(), summary.calls(), summary.incompleteCalls());
  }

  public List<Request> requests(String user) {
    return store.requests(user).stream().map(request -> new Request(request.id(), request.userSubject(),
        request.requestedChf(), request.status(), request.createdAt(), request.decidedAt(), request.decidedBy()))
        .toList();
  }

  public void request(String user, BigDecimal amount) {
    if (amount == null || amount.signum() <= 0 || amount.scale() > 2
        || amount.compareTo(new BigDecimal("99999999999999.99")) > 0) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a positive CHF amount with at most two decimals");
    }
    BigDecimal budget = store.summary(user).budgetChf();
    if (budget != null && amount.compareTo(budget) <= 0) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Requested total must exceed the current budget");
    }
    try {
      store.request(user, amount);
    } catch (IllegalStateException exception) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
    }
  }

  public void decide(UUID id, String administrator, boolean approve) {
    if (!store.decide(id, administrator, approve)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Request is missing or already decided");
    }
  }

  public record Summary(BigDecimal budgetChf, BigDecimal estimatedChf, long calls, long incompleteCalls) {}
  public record Request(UUID id, String userSubject, BigDecimal requestedChf, String status,
                        Instant createdAt, Instant decidedAt, String decidedBy) {}
}
