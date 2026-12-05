package com.begics.rag.api;

import com.begics.rag.service.UserBudgetService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class UserBudgetController {
  private final UserBudgetService budgets;

  public UserBudgetController(UserBudgetService budgets) {
    this.budgets = budgets;
  }

  @GetMapping("/budget")
  public UserBudgetService.Summary summary(Authentication authentication) {
    return budgets.summary(authentication.getName());
  }

  @GetMapping("/budget/requests")
  public List<UserBudgetService.Request> ownRequests(Authentication authentication) {
    return budgets.requests(authentication.getName());
  }

  @PostMapping("/budget/requests")
  @ResponseStatus(HttpStatus.CREATED)
  public void request(Authentication authentication, @RequestBody BudgetRequest request) {
    budgets.request(authentication.getName(), request.requestedChf());
  }

  @GetMapping("/admin/budgets/requests")
  public List<UserBudgetService.Request> pending() {
    return budgets.requests(null);
  }

  @PostMapping("/admin/budgets/requests/{id}/approve")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void approve(Authentication authentication, @PathVariable UUID id) {
    budgets.decide(id, authentication.getName(), true);
  }

  @PostMapping("/admin/budgets/requests/{id}/reject")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void reject(Authentication authentication, @PathVariable UUID id) {
    budgets.decide(id, authentication.getName(), false);
  }

  public record BudgetRequest(BigDecimal requestedChf) {}
}
