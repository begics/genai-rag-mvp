(function () {
  const workspace = document.getElementById("ops-workspace");
  const form = document.getElementById("ragas-form");
  const fileInput = document.getElementById("ragas-file");
  const datasetInput = document.getElementById("ragas-dataset");
  const status = document.getElementById("ragas-status");
  const list = document.getElementById("ragas-jobs");
  const refresh = document.getElementById("ragas-refresh");
  const start = document.getElementById("ragas-start");
  const catalogForm = document.getElementById("evaluation-catalog-form");
  const catalogSelect = document.getElementById("evaluation-dataset");
  const paidConfirmed = document.getElementById("evaluation-paid-confirmed");
  const catalogStart = document.getElementById("evaluation-start");
  const catalogStatus = document.getElementById("evaluation-status");
  const catalogRuns = document.getElementById("evaluation-runs");
  let pollTimer = null;
  let catalogTimer = null;
  let jobsGeneration = 0;
  let catalogGeneration = 0;
  let jobsActive = false;
  let catalogActive = false;
  let catalogSubmitting = false;
  let catalogSignature = "";
  if ([workspace, form, fileInput, datasetInput, status, list, refresh, start,
    catalogForm, catalogSelect, paidConfirmed, catalogStart, catalogStatus, catalogRuns]
    .some(node => !node)) return;

  async function request(path, options = {}) {
    const response = await window.RagApi.request(path, options, workspace.value);
    return window.RagApi.responseJson(response);
  }

  function formatJob(job) {
    const item = document.createElement("li");
    const summary = document.createElement("strong");
    summary.textContent = `${job.dataset} · ${job.status} · ${job.recordCount} records`;
    item.append(summary);
    const events = document.createElement("ul");
    for (const event of job.events || []) {
      const line = document.createElement("li");
      line.textContent = `${new Date(event.at).toLocaleString()} · ${event.message}`;
      events.append(line);
    }
    item.append(events);
    if (job.report?.mean_scores) {
      const report = document.createElement("p");
      report.textContent = `Mean scores: ${Object.entries(job.report.mean_scores)
        .map(([name, value]) => `${name} ${value === null ? "n/a" : Number(value).toFixed(3)}`)
        .join(" · ")} · ${job.report.evaluator_model}`;
      item.append(report);
    }
    if (job.error) {
      const error = document.createElement("p");
      error.textContent = `Failure: ${job.error}`;
      item.append(error);
    }
    return item;
  }

  async function loadJobs() {
    if (!workspace.value) return;
    const requestedWorkspace = workspace.value;
    const generation = ++jobsGeneration;
    clearTimeout(pollTimer);
    try {
      const jobs = await request("/api/ops/ragas/jobs");
      if (generation !== jobsGeneration || requestedWorkspace !== workspace.value) return;
      list.replaceChildren(...jobs.map(formatJob));
      if (!jobs.length) {
        const empty = document.createElement("li");
        empty.textContent = "No RAGAS evaluation jobs for this workspace.";
        list.append(empty);
      }

      const active = jobs.some(job => job.status === "QUEUED" || job.status === "RUNNING");
      status.textContent = active ? "An Infomaniak evaluation is active." : `Showing ${jobs.length} recent jobs.`;
      jobsActive = active;
      if (active && !document.hidden) pollTimer = setTimeout(loadJobs, 3000);
    } catch (error) {
      if (generation !== jobsGeneration || requestedWorkspace !== workspace.value) return;
      status.textContent = `RAGAS jobs could not be loaded: ${error.message}`;
    }
  }

  function formatRun(run) {
    const item = document.createElement("li");
    item.append(document.createElement("strong"));
    item.firstElementChild.textContent =
      `${run.dataset} · ${run.status} · ${run.completedCases}/${run.totalCases} cases`;
    const detail = document.createElement("p");
    const golden = run.report?.golden;
    const retrieval = run.report?.source_retrieval;
    const ragas = run.report?.ragas?.mean_scores;
    const parts = [];
    if (golden) parts.push(`golden ${golden.passed} passed, ${golden.failed} failed`);
    if (retrieval?.cases > 0) {
      parts.push(`expected source ${retrieval.hits}/${retrieval.cases}, MRR ${Number(retrieval.mrr).toFixed(3)}`);
    }
    if (ragas) parts.push(`RAGAS ${Object.entries(ragas)
      .map(([name, value]) => `${name} ${Number(value).toFixed(3)}`).join(", ")}`);
    if (run.evaluatorModel) parts.push(`judge ${run.evaluatorModel}`);
    detail.textContent = parts.join(" · ")
      || (run.errorType ? `Failure: ${run.errorType}` : "Waiting for results.");
    item.append(detail);
    return item;
  }

  function datasetLabel(dataset) {
    return `${dataset.description} (${dataset.mode}, ${dataset.available ? "available" : "unavailable"})`;
  }

  function renderDatasets(datasets) {
    const signature = JSON.stringify(datasets.map(dataset => [dataset.id, datasetLabel(dataset), dataset.available]));
    if (signature === catalogSignature) return;
    // Before the first render the select only holds the "Loading" placeholder, which is not a choice.
    const previous = catalogSignature ? catalogSelect.value : "";
    catalogSignature = signature;
    catalogSelect.replaceChildren();
    for (const dataset of datasets) {
      const option = document.createElement("option");
      option.value = dataset.id;
      option.textContent = datasetLabel(dataset);
      option.disabled = !dataset.available;
      catalogSelect.append(option);
    }
    const kept = datasets.find(dataset => dataset.id === previous && dataset.available);
    if (previous && !kept) {
      // The chosen dataset disappeared or became unavailable: never fall back silently to another one.
      const placeholder = document.createElement("option");
      placeholder.value = "";
      placeholder.textContent = "Choose a dataset";
      catalogSelect.prepend(placeholder);
      catalogSelect.value = "";
      catalogStatus.textContent = "The selected dataset is no longer available. Choose a dataset before starting.";
    } else if (kept) {
      catalogSelect.value = kept.id;
    }
  }

  function syncCatalogControls() {
    catalogSelect.disabled = !catalogSignature || !JSON.parse(catalogSignature).some(item => item[2]);
    catalogStart.disabled = catalogSelect.disabled || catalogSubmitting;
  }

  async function loadCatalog() {
    if (!workspace.value) return;
    const requestedWorkspace = workspace.value;
    const generation = ++catalogGeneration;
    clearTimeout(catalogTimer);
    try {
      const [datasets, runs] = await Promise.all([
        request("/api/ops/evaluations/datasets"),
        request("/api/ops/evaluations")
      ]);
      if (generation !== catalogGeneration || requestedWorkspace !== workspace.value) return;
      renderDatasets(datasets);
      syncCatalogControls();
      catalogRuns.replaceChildren(...runs.map(formatRun));
      if (!catalogStatus.textContent.startsWith("The selected dataset is no longer")) {
        catalogStatus.textContent = `Showing ${runs.length} reusable evaluation runs.`;
      }
      catalogActive = runs.some(run => !["COMPLETED", "FAILED", "CANCELLED"].includes(run.status));
      if (catalogActive && !document.hidden) catalogTimer = setTimeout(loadCatalog, 5000);
    } catch (error) {
      if (generation !== catalogGeneration || requestedWorkspace !== workspace.value) return;
      catalogStatus.textContent = `Registered evaluations could not be loaded: ${error.message}`;
    }
  }

  function resetForWorkspaceChange() {
    // A different workspace has its own datasets and runs: drop the selection and any pending poll.
    catalogSignature = "";
    catalogActive = false;
    jobsActive = false;
    clearTimeout(catalogTimer);
    clearTimeout(pollTimer);
    catalogGeneration++;
    jobsGeneration++;
  }

  document.addEventListener("visibilitychange", () => {
    if (document.hidden) {
      clearTimeout(pollTimer);
      clearTimeout(catalogTimer);
      return;
    }
    if (jobsActive) loadJobs();
    if (catalogActive) loadCatalog();
  });

  form.addEventListener("submit", async event => {
    event.preventDefault();
    start.disabled = true;
    status.textContent = "Starting RAGAS evaluation…";
    try {
      const file = fileInput.files[0];
      if (!file) throw new Error("Choose a prepared records JSON file.");
      const payload = JSON.parse(await file.text());
      const records = Array.isArray(payload) ? payload : payload?.records;
      if (!Array.isArray(records)) throw new Error("The file must contain a records array.");
      const job = await request("/api/ops/ragas/jobs", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ dataset: datasetInput.value.trim(), records })
      });
      status.textContent = `Evaluation ${job.id} queued.`;
      await loadJobs();
    } catch (error) {
      status.textContent = `Evaluation could not be started: ${error.message}`;
    } finally {
      start.disabled = false;
    }
  });

  refresh.addEventListener("click", loadJobs);
  window.addEventListener("ops-workspaces-ready", loadJobs);
  catalogForm.addEventListener("submit", async event => {
    event.preventDefault();
    if (catalogSubmitting) return;
    if (!catalogSelect.value) {
      catalogStatus.textContent = "Choose a dataset before starting.";
      return;
    }
    if (!paidConfirmed.checked) {
      catalogStatus.textContent = "Confirm the paid Infomaniak run before starting.";
      return;
    }
    const dataset = catalogSelect.value;
    catalogSubmitting = true;
    catalogStart.disabled = true;
    catalogStatus.textContent = "Queuing reusable evaluation run…";
    try {
      const run = await request("/api/ops/evaluations", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ dataset, paidRunConfirmed: true })
      });
      catalogStatus.textContent = `Evaluation ${run.id} queued.`;
      await loadCatalog();
    } catch (error) {
      catalogStatus.textContent = `Evaluation could not be started: ${error.message}`;
    } finally {
      catalogSubmitting = false;
      syncCatalogControls();
    }
  });
  workspace.addEventListener("change", () => { resetForWorkspaceChange(); loadJobs(); loadCatalog(); });
  window.addEventListener("ops-workspaces-ready", loadCatalog);
})();
