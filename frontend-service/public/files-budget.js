// Files page: the advisory API budget panel. Declarations only; files.js holds the shared state, wires the events and starts the page.

function chf(value) {
  return `CHF ${Number(value).toFixed(2)}`;
}

function estimatedChf(value) {
  return `CHF ${Number(value).toLocaleString("en-CH", {
    useGrouping: false, minimumFractionDigits: 2, maximumFractionDigits: 12
  })}`;
}

async function refreshBudget() {
  const status = document.getElementById("budget-status");
  const amount = document.getElementById("budget-amount");
  try {
    const [budget, requests] = await Promise.all([
      apiRequest("/api/budget"), apiRequest("/api/budget/requests")
    ]);
    amount.textContent = budget.budgetChf == null ? "No budget set" : chf(budget.budgetChf);
    const warning = budget.budgetChf != null && Number(budget.estimatedChf) >= Number(budget.budgetChf);
    status.textContent = `${warning ? "Budget reached or exceeded. " : ""}Recorded estimated usage this month: ${estimatedChf(budget.estimatedChf)} · ${budget.calls} recorded calls · ${budget.incompleteCalls} calls with unknown cost or retries.`;
    const latest = requests[0];
    document.getElementById("budget-request-status").textContent = latest
      ? `Latest request: ${chf(latest.requestedChf)} · ${latest.status.toLowerCase()}.` : "";
    if (budgetAdmin) await refreshBudgetRequests();
  } catch (error) {
    amount.textContent = "Unavailable";
    status.textContent = `Budget could not be loaded: ${error.message}`;
  }
}

async function refreshBudgetRequests() {
  const requests = await apiRequest("/api/admin/budgets/requests");
  const container = document.getElementById("budget-admin-requests");
  container.replaceChildren();
  if (!requests.length) {
    container.textContent = "No pending requests.";
    return;
  }
  for (const request of requests) {
    const row = document.createElement("p");
    const description = document.createElement("span");
    description.textContent = `${request.userSubject} · ${chf(request.requestedChf)} `;
    row.append(description);
    for (const action of ["approve", "reject"]) {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "button secondary";
      button.textContent = action === "approve" ? "Approve" : "Reject";
      button.addEventListener("click", async () => {
        button.disabled = true;
        try {
          await apiRequest(`/api/admin/budgets/requests/${encodeURIComponent(request.id)}/${action}`, { method: "POST" });
          await refreshBudget();
        } catch (error) {
          document.getElementById("budget-status").textContent = `Decision not confirmed: ${error.message}`;
          button.disabled = false;
        }
      });
      row.append(button);
    }
    container.append(row);
  }
}
