// Admin page: the advisory API budget, the request form, and administrators' decisions on requests. Moved here from the
// Files page so the Library needs no administrator-only API. The budget is advisory: it is not a spending cap.
(() => {
  const amount = document.getElementById("budget-amount");
  const status = document.getElementById("budget-status");
  const requestStatus = document.getElementById("budget-request-status");
  const admin = document.getElementById("budget-admin");
  const adminRequests = document.getElementById("budget-admin-requests");
  const form = document.getElementById("budget-request-form");
  if (!amount || !form) return;
  let isAdmin = false;

  async function api(path, options = {}) {
    const response = await RagApi.request(path, options, sessionStorage.getItem("rag-workspace-id") || undefined);
    if (response.status === 204) return null;
    return RagApi.responseJson(response);
  }

  function chf(value) {
    return `CHF ${Number(value).toFixed(2)}`;
  }

  function estimatedChf(value) {
    return `CHF ${Number(value).toLocaleString("en-CH", {
      useGrouping: false, minimumFractionDigits: 2, maximumFractionDigits: 12
    })}`;
  }

  async function refresh() {
    try {
      const [budget, requests] = await Promise.all([api("/api/budget"), api("/api/budget/requests")]);
      amount.textContent = budget.budgetChf == null ? "No budget set" : chf(budget.budgetChf);
      const warning = budget.budgetChf != null && Number(budget.estimatedChf) >= Number(budget.budgetChf);
      status.textContent = `${warning ? "Budget reached or exceeded. " : ""}Recorded estimated usage this month: `
        + `${estimatedChf(budget.estimatedChf)} · ${budget.calls} recorded calls · ${budget.incompleteCalls} calls with `
        + "unknown cost or retries.";
      const latest = requests[0];
      requestStatus.textContent = latest ? `Latest request: ${chf(latest.requestedChf)} · ${latest.status.toLowerCase()}.` : "";
      if (isAdmin) await refreshRequests();
    } catch (error) {
      amount.textContent = "Unavailable";
      status.textContent = error.status === 401 ? "Sign in to view your budget." : `Budget could not be loaded: ${error.message}`;
    }
  }

  async function refreshRequests() {
    const requests = await api("/api/admin/budgets/requests");
    adminRequests.replaceChildren();
    if (!requests.length) {
      adminRequests.textContent = "No pending requests.";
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
            await api(`/api/admin/budgets/requests/${encodeURIComponent(request.id)}/${action}`, { method: "POST" });
            await refresh();
          } catch (error) {
            status.textContent = `Decision not confirmed: ${error.message}`;
            button.disabled = false;
          }
        });
        row.append(button);
      }
      adminRequests.append(row);
    }
  }

  form.addEventListener("submit", async event => {
    event.preventDefault();
    const button = form.querySelector("button");
    button.disabled = true;
    try {
      await api("/api/budget/requests", {
        method: "POST", headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ requestedChf: document.getElementById("budget-request-amount").value })
      });
      await refresh();
    } catch (error) {
      requestStatus.textContent = `Request not confirmed: ${error.message}`;
    } finally {
      button.disabled = false;
    }
  });

  (async () => {
    try {
      const user = await api("/api/me");
      isAdmin = Array.isArray(user.authorities) && user.authorities.includes("ROLE_ADMIN");
      admin.hidden = !isAdmin;
    } catch {
      admin.hidden = true;
    }
    await refresh();
  })();
})();
