(async function () {
  const workspace = document.getElementById("ops-workspace");
  const period = document.getElementById("ops-period");
  const status = document.getElementById("ops-status");
  const tiles = document.getElementById("ops-tiles");
  const login = document.getElementById("ops-login");
  const accountName = document.getElementById("account-name");
  const loginLink = document.getElementById("login-link");
  const logoutButton = document.getElementById("logout-button");
  const readinessState = document.getElementById("ops-readiness-state");
  const readinessCopy = document.getElementById("ops-readiness-copy");
  const readinessCheckedAt = document.getElementById("ops-readiness-checked-at");
  const changes = document.getElementById("ops-changes");
  const changesStatus = document.getElementById("ops-changes-status");
  let requestNumber = 0;
  let changesRequestNumber = 0;

  async function getJson(url, headers = {}) {
    const response = await fetch(url, { credentials: "same-origin", headers: { Accept: "application/json", ...headers } });
    // The shared parser shows the server's reason and error reference, and keeps error.status for the sign-in case.
    return RagApi.responseJson(response);
  }

  function renderReadiness(state, checkedAt) {
    const labels = {
      HEALTHY: "Healthy",
      DEGRADED: "Degraded",
      UNAVAILABLE: "Unavailable",
      UNKNOWN: "Unknown"
    };
    const explanations = {
      HEALTHY: "The application readiness signal is healthy. This does not test every provider or the end-to-end answer path.",
      DEGRADED: "The application readiness signal reports degraded readiness.",
      UNAVAILABLE: "The application readiness signal reports that the application is unavailable.",
      UNKNOWN: "The application readiness signal could not establish a known state."
    };
    readinessState.className = `readiness-state ${state.toLowerCase()}`;
    readinessState.dataset.state = state;
    readinessState.textContent = labels[state];
    readinessCopy.textContent = explanations[state];
    readinessCheckedAt.textContent = checkedAt
      ? `Last checked: ${checkedAt.toLocaleString()}` : "Last checked: not available";
  }

  function showUnknownReadiness() {
    renderReadiness("UNKNOWN", null);
    readinessCopy.textContent = "The readiness status could not be read.";
  }

  async function loadReadiness() {
    try {
      const result = await getJson("/api/ops/readiness");
      if (!result || !["HEALTHY", "DEGRADED", "UNAVAILABLE", "UNKNOWN"].includes(result.state)
          || typeof result.checkedAt !== "string") {
        showUnknownReadiness();
        return;
      }
      const checkedAt = new Date(result.checkedAt);
      if (Number.isNaN(checkedAt.getTime())) {
        showUnknownReadiness();
        return;
      }
      renderReadiness(result.state, checkedAt);
    } catch {
      showUnknownReadiness();
    }
  }

  async function loadAccount() {
    try {
      const user = await getJson("/api/me");
      accountName.textContent = user.displayName || user.subject;
      accountName.title = accountName.textContent;
      loginLink.hidden = true;
      logoutButton.hidden = false;
      const fullAccess = Array.isArray(user.authorities) && user.authorities.includes("ROLE_FULL_ACCESS");
      document.querySelectorAll("[data-full-access]").forEach(link => { link.hidden = !fullAccess; });
      document.querySelectorAll("[data-signed-in]").forEach(link => { link.hidden = false; });
    } catch (error) {
      accountName.textContent = "";
      loginLink.hidden = error.status !== 401;
      logoutButton.hidden = true;
      document.querySelectorAll("[data-full-access], [data-signed-in]").forEach(link => { link.hidden = true; });
    }
  }

  function showError(error) {
    tiles.hidden = true;
    login.hidden = error.status !== 401;
    if (error.status === 401) {
      status.textContent = "Sign in to see workspace metrics.";
    } else {
      status.textContent = `Metrics could not be loaded: ${error.message}`;
    }
  }

  function setMetric(id, value, format) {
    const node = document.getElementById(id);
    node.classList.toggle("not-measured", value === null);
    node.textContent = value === null ? "Not measured" : format(value);
  }

  function eventDetail(event) {
    if (event.eventType === "PROMPT_PROMOTED") {
      try {
        const detail = JSON.parse(event.detail);
        if (detail?.atomic === true && (typeof detail.from === "string" || detail.from === null)
            && typeof detail.to === "string") {
          return `Old: ${detail.from === null ? "no active version" : detail.from}. New: ${detail.to}.`;
        }
      } catch (error) {
        return `Previous value not recorded. Recorded details could not be parsed: ${event.detail}`;
      }
      return `Previous value not recorded. Recorded new value: ${event.detail}`;
    }
    if (event.eventType === "RETRIEVAL_RECOMMENDED") {
      try {
        const detail = JSON.parse(event.detail);
        const valid = config => config && Number.isInteger(config.maxResults)
          && Number.isInteger(config.candidateResults);
        const format = config => `maximum results ${config.maxResults}, candidates ${config.candidateResults}`;
        if (typeof detail.recommendationId === "string" && valid(detail.from) && valid(detail.to)) {
          return `Pending human review (${detail.recommendationId}). Current: ${format(detail.from)}. Proposed: ${format(detail.to)}.`;
        }
      } catch (error) {
        return `Recommendation details could not be parsed: ${event.detail}`;
      }
      return `Recommendation details are incomplete: ${event.detail}`;
    }
    if (event.eventType !== "RETRIEVAL_TUNED" && event.eventType !== "RETRIEVAL_CONFIG_SET") return event.detail;
    let detail;
    try {
      detail = JSON.parse(event.detail);
    } catch (error) {
      if (event.eventType === "RETRIEVAL_CONFIG_SET") {
        return `Previous value not recorded. Recorded new value: ${event.detail}`;
      }
      return `Recorded details could not be parsed: ${event.detail}`;
    }
    const valid = config => config && Number.isInteger(config.maxResults)
      && Number.isInteger(config.candidateResults);
    if (!valid(detail?.from) || !valid(detail?.to)) {
      return event.eventType === "RETRIEVAL_CONFIG_SET"
        ? `Previous value not recorded. Recorded new value: ${event.detail}`
        : `Incomplete recorded details: ${event.detail}`;
    }
    const format = config => `maximum results ${config.maxResults}, candidates ${config.candidateResults}`;
    if (detail.atomic === true) return `Old: ${format(detail.from)}. New: ${format(detail.to)}.`;
    return `Tuning input: ${format(detail.from)}. Proposed: ${format(detail.to)}. `
      + "Recorded values may not reflect concurrent changes.";
  }

  async function loadMetrics() {
    const request = ++requestNumber;
    tiles.hidden = true;
    status.textContent = "Loading workspace metrics…";
    try {
      const data = await getJson(`/api/ops/metrics?days=${encodeURIComponent(period.value)}`,
        { "X-Workspace-ID": workspace.value });
      if (request !== requestNumber) return;
      login.hidden = true;
      setMetric("ops-feedback", data.feedback.helpfulPercent, value => `${value.toFixed(1)}%`);
      document.getElementById("ops-feedback-note").textContent =
        `${data.feedback.helpful} helpful of ${data.feedback.sampleSize} ratings.`;
      const cost = data.cost;
      setMetric("ops-cost", cost.medianChf, value => `CHF ${Number(value).toFixed(5)}`);
      document.getElementById("ops-cost-note").textContent = cost.sampleSize === 0
        ? "No queries with recorded provider calls yet."
        : `Median of ${cost.pricedQueries} fully priced of ${cost.sampleSize} queries`
          + (cost.meanChf === null ? "." : `; mean CHF ${Number(cost.meanChf).toFixed(5)}.`)
          + ` Known total CHF ${Number(cost.knownTotalChf).toFixed(4)} from ${cost.calls} provider calls`
          + (cost.unpricedCalls > 0 ? `; ${cost.unpricedCalls} calls without a known price, so the true cost is higher.` : ".");
      setMetric("ops-speed", data.speed.medianMs, value => `${(value / 1000).toFixed(2)} s`);
      document.getElementById("ops-speed-note").textContent = data.speed.p95Ms === null
        ? "No recorded completed queries." : `Median; p95 ${(data.speed.p95Ms / 1000).toFixed(2)} s. ${data.speed.sampleSize} completed queries.`;
      setMetric("ops-answered", data.answered.completedPercent, value => `${value.toFixed(1)}%`);
      document.getElementById("ops-answered-note").textContent =
        `${data.answered.completed} completed of ${data.answered.sampleSize} recorded attempts.`;
      const quality = data.quality || { sampleSize: 0 };
      const scores = [quality.relevance, quality.groundedness, quality.citationSupport];
      const overall = quality.sampleSize > 0 && scores.every(Number.isFinite)
        ? scores.reduce((sum, score) => sum + score, 0) / scores.length : null;
      setMetric("ops-quality", overall, value => `${value.toFixed(2)} / 4`);
      document.getElementById("ops-quality-note").textContent = quality.sampleSize === 0
        ? "No AI-judged samples in this period."
        : `${quality.sampleSize} samples; relevance ${quality.relevance.toFixed(2)}, `
          + `groundedness ${quality.groundedness.toFixed(2)}, citations ${quality.citationSupport.toFixed(2)} / 4. `
          + `Judge tokens ${quality.inputTokens + quality.outputTokens}.`;
      const chart = document.getElementById("ops-quality-chart");
      if (quality.sampleSize > 0 && scores.every(Number.isFinite)) {
        RagCharts.barList(chart, {
          title: "AI-judged quality by criterion",
          caption: `Scores out of 4 from ${quality.sampleSize} judged sample${quality.sampleSize === 1 ? "" : "s"}. `
            + "The judge is a heuristic, not ground truth.",
          max: 4,
          columns: ["Criterion", "Score (out of 4)"],
          rows: [
            { label: "Relevance", value: quality.relevance, text: quality.relevance.toFixed(2) },
            { label: "Groundedness", value: quality.groundedness, text: quality.groundedness.toFixed(2) },
            { label: "Citation support", value: quality.citationSupport, text: quality.citationSupport.toFixed(2) }
          ]
        });
      } else {
        RagCharts.clear(chart);
      }
      status.textContent = `Period: ${new Date(data.from).toLocaleString()} to ${new Date(data.until).toLocaleString()}. Targets are not configured.`;
      tiles.hidden = false;
    } catch (error) {
      if (request === requestNumber) showError(error);
    }
  }

  async function loadChanges() {
    const request = ++changesRequestNumber;
    changes.hidden = true;
    changesStatus.textContent = "Loading workspace records…";
    const headers = { "X-Workspace-ID": workspace.value };
    try {
      const [retrieval, prompts, events] = await Promise.all([
        getJson("/api/self-improvement/retrieval-config", headers),
        getJson("/api/self-improvement/prompts", headers),
        getJson("/api/self-improvement/events?limit=50", headers)
      ]);
      if (request !== changesRequestNumber) return;
      document.getElementById("ops-retrieval").textContent =
        `Maximum results: ${retrieval.maxResults}; candidates: ${retrieval.candidateResults}.`;
      const promptList = document.getElementById("ops-prompts");
      promptList.replaceChildren();
      for (const prompt of prompts) {
        const item = document.createElement("li");
        item.textContent = `${prompt.version} · ${prompt.status}`;
        promptList.append(item);
      }
      if (!prompts.length) promptList.textContent = "No prompt versions recorded.";
      const eventList = document.getElementById("ops-events");
      eventList.replaceChildren();
      for (const event of events) {
        const item = document.createElement("li");
        item.textContent = `${new Date(event.createdAt).toLocaleString()} · ${event.eventType} · ${eventDetail(event)}`;
        eventList.append(item);
      }
      if (!events.length) eventList.textContent = "No improvement events recorded.";
      changesStatus.textContent = "Showing current settings and up to 50 recent events.";
      changes.hidden = false;
    } catch (error) {
      if (request !== changesRequestNumber) return;
      changesStatus.textContent = `Workspace records could not be loaded: ${error.message}`;
    }
  }

  window.HowMap.mount(document.getElementById("ops-guide-map"), {});
  loadReadiness();
  window.setInterval(loadReadiness, 15_000);
  loadAccount();

  logoutButton.addEventListener("click", async () => {
    try {
      const response = await RagApi.request("/logout", {
        method: "POST", headers: { Accept: "application/json" }
      });
      if (!response.ok) await RagApi.responseJson(response);
      const location = response.headers.get("X-Logout-Location");
      if (!location) {
        status.textContent = "Logout failed: response did not include the identity-provider destination.";
        return;
      }
      window.location.assign(location);
    } catch (error) {
      status.textContent = `Logout failed: ${error.message}`;
    }
  });

  workspace.addEventListener("change", () => {
    sessionStorage.setItem("rag-workspace-id", workspace.value);
    loadMetrics();
    loadChanges();
  });
  period.addEventListener("change", loadMetrics);
  try {
    const workspaces = await getJson("/api/workspaces");
    workspace.replaceChildren();
    for (const item of workspaces) {
      const option = document.createElement("option");
      option.value = item.id;
      option.textContent = item.name;
      workspace.append(option);
    }
    if (!workspaces.length) {
      status.textContent = "No workspace is available.";
      changesStatus.textContent = "No workspace is available.";
      window.dispatchEvent(new Event("ops-workspaces-ready"));
      return;
    }
    const selected = sessionStorage.getItem("rag-workspace-id");
    if (workspaces.some(item => item.id === selected)) workspace.value = selected;
    workspace.disabled = false;
    window.dispatchEvent(new Event("ops-workspaces-ready"));
    await Promise.all([loadMetrics(), loadChanges()]);
  } catch (error) {
    showError(error);
    changesStatus.textContent = "Workspace records are unavailable.";
    window.dispatchEvent(new Event("ops-workspaces-ready"));
  }
})();
