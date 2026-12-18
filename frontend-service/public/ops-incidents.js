(function () {
  const workspace = document.getElementById("ops-workspace");
  const period = document.getElementById("ops-period");
  const status = document.getElementById("incident-status");
  const signals = document.getElementById("incident-signals");
  const list = document.getElementById("incident-list");
  const jobsList = document.getElementById("incident-jobs");
  const debrief = document.getElementById("incident-debrief");
  const form = document.getElementById("incident-form");
  const saveStatus = document.getElementById("incident-save-status");
  const newButton = document.getElementById("incident-new");
  const map = window.HowMap.mount(document.getElementById("incident-map"), { unobservedAreUnknown: true });
  const guidance = {
    unknown: "Inspect the signal, available diagnostic and logs before assigning a stage; do not assume the cause.",
    upload: "Check file type, size and workspace storage limits before retrying the upload.",
    scan: "Inspect the scan result and scanner availability; do not bypass a detection.",
    extract: "Inspect the original and extraction result; check the configured OCR or transcription service.",
    screen: "Inspect the screening result and service availability; review the original before deciding.",
    review: "Review the original and findings in Files before approving, rejecting or stopping it.",
    chunk: "Inspect extracted text and chunk settings; reprocess affected files only after review.",
    embed: "Check the provider error and configuration; a dimension change requires a migration and reindexing.",
    index: "Check the job details, database availability and index limits before retrying.",
    access: "Check sign-in and workspace membership; do not weaken access controls.",
    plan: "Compare the recorded plan and tool results with the question; inspect planner configuration.",
    search: "Check that relevant files are approved and searchable, then inspect the retrieved passages and filters.",
    rerank: "Compare retrieved sources with the expected evidence; review reranker and retrieval settings.",
    answer: "Compare the answer and cited passages; inspect the diagnostic and provider error reference if available.",
    check: "Compare the withheld claims with their passages and inspect the grounding diagnostic.",
    respond: "Inspect the answer, citations and feedback before deciding which earlier stage needs attention."
  };
  let sequence = 0;
  let editing = null;
  let source = null;
  let saving = false;
  let formRevision = 0;
  // One id per opened form: an identical retry of a failed save reuses the key (so the server creates the
  // note once), while an edited note gets a new key.
  let formSession = crypto.randomUUID();
  const bodyKey = text => {
    let hash = 5381;
    for (let index = 0; index < text.length; index++) hash = ((hash * 33) ^ text.charCodeAt(index)) >>> 0;
    return hash.toString(36);
  };

  async function json(url, options = {}) {
    const response = await fetch(url, { credentials: "same-origin", ...options });
    // The shared parser shows the server's reason and error reference instead of only the status code.
    return response.status === 204 ? null : RagApi.responseJson(response);
  }

  function button(label, action) {
    const node = document.createElement("button");
    node.type = "button";
    node.textContent = label;
    node.addEventListener("click", action);
    return node;
  }

  function edit(note, signal) {
    formRevision++;
    formSession = crypto.randomUUID();
    editing = note?.id || null;
    source = signal ? { signalType: signal.type, signalId: signal.id } : null;
    form.reset();
    for (const name of ["stage", "symptom", "cause", "action", "verification", "followUp", "status"]) {
      if (note) form.elements[name].value = note[name];
    }
    if (signal) form.elements.symptom.value = signal.description.slice(0, 2000);
    updateGuidance();
    document.getElementById("incident-source").textContent = signal
      ? `${signal.type === "FEEDBACK" ? "Down-voted answer" : "Failed execution"} · ${new Date(signal.createdAt).toLocaleString()}`
      : note?.signalType ? `Linked to ${note.signalType} #${note.signalId}; source data may expire.` : "Manual note";
    document.getElementById("incident-form-title").textContent = note ? "Edit incident" : "New incident";
    saveStatus.textContent = "";
    form.hidden = false;
    form.elements.symptom.focus();
  }

  function updateGuidance() {
    document.getElementById("incident-guidance").textContent =
      `Suggested investigation: ${guidance[form.elements.stage.value] || guidance.unknown}`;
  }

  function renderSignals(items) {
    signals.replaceChildren();
    if (!items.length) signals.textContent = "No untriaged signals in this period.";
    for (const item of items) {
      const li = document.createElement("li");
      const text = document.createElement("span");
      text.textContent = `${item.type === "FEEDBACK" ? "Down-voted answer" : "Failed execution"} · ${new Date(item.createdAt).toLocaleString()} · ${item.description}${item.failureMode ? ` · Classification: ${item.failureMode}` : ""}${item.failureStage ? ` · Failed during ${item.failureStage} (${item.failureStageDurationMs} ms); cause not established` : ""} `;
      li.append(text, button("Create note", () => edit(null, item)));
      if (item.diagnosticId) {
        const detail = document.createElement("details");
        const title = document.createElement("summary");
        title.textContent = "Inspect recorded diagnostic";
        const message = document.createElement("p");
        const mapRoot = document.createElement("div");
        const selected = workspace.value;
        const request = sequence;
        let loaded = false;
        detail.append(title, message, mapRoot);
        detail.addEventListener("toggle", async () => {
          if (!detail.open || loaded) return;
          loaded = true;
          message.textContent = "Loading diagnostic…";
          try {
            const record = await json(`/api/query-diagnostics/${encodeURIComponent(item.diagnosticId)}`,
              { headers: { "X-Workspace-ID": selected } });
            if (request !== sequence) return;
            const path = {};
            if (Number.isFinite(record.plannerDurationMs) && record.plannerDurationMs >= 0) {
              path.plan = `Planner call · ${record.plannerDurationMs} ms`;
            }
            if (Number.isFinite(record.searchDurationMs) && record.searchDurationMs >= 0) {
              path.search = `Search including embedding · ${record.searchDurationMs} ms`;
            }
            if (Number.isFinite(record.rerankDurationMs) && record.rerankDurationMs >= 0) {
              path.rerank = `${record.rerankDurationMs} ms`;
            }
            if (record.verification === "CACHE_HIT_NO_NEW_VERIFICATION") path.answer = "Cached answer";
            if (record.verification === "ACCEPTED_NOT_PROOF_OF_CORRECTNESS" || record.verification === "REJECTED") {
              path.answer = "Draft recorded";
              path.check = record.verification === "REJECTED" ? "Withheld" : "Supported";
            }
            if (record.verification === "ERROR") {
              if (record.groundingDurationMs != null) {
                path.answer = "Draft recorded";
                path.check = "Grounding error";
              } else {
                path.answer = "Generation-stage error";
              }
            }
            if (path.answer && Number.isFinite(record.answerDurationMs) && record.answerDurationMs >= 0) {
              path.answer += ` · ${record.answerDurationMs} ms`;
            }
            if (path.check && Number.isFinite(record.groundingDurationMs) && record.groundingDurationMs >= 0) {
              path.check += ` · ${record.groundingDurationMs} ms`;
            }
            window.HowMap.mount(mapRoot, { path, unobservedAreUnknown: true });
            const models = [
              record.answerModelId && `Answer model: ${record.answerModelId}`,
              record.groundingModelId && `Grounding model: ${record.groundingModelId}`,
              record.plannerModelId && `Planner model: ${record.plannerModelId}`,
              record.errorType && `Recorded error type: ${record.errorType}`
            ].filter(Boolean).join(" · ");
            message.textContent = `Recorded verification: ${record.verification}. ${models ? models + ". " : ""}Unmarked stages are unknown, not necessarily skipped. `
              + "Some stage timings are unavailable; support is not proof of correctness. Diagnostics expire after seven days.";
          } catch (error) {
            if (request !== sequence) return;
            loaded = false;
            message.textContent = `Diagnostic could not be loaded: ${error.message}. Close and reopen to retry.`;
          }
        });
        li.append(detail);
      }
      signals.append(li);
    }
  }

  function renderNotes(items, untriaged, jobs) {
    list.replaceChildren();
    debrief.replaceChildren();
    if (!items.length) list.textContent = "No incident notes yet.";
    const groups = new Map();
    for (const note of items) {
      const li = document.createElement("li");
      const text = document.createElement("span");
      text.textContent = `${note.status} · ${note.stage} · ${note.symptom} · ${new Date(note.updatedAt).toLocaleString()} `;
      li.append(text, button("Open note", () => edit(note, null)));
      list.append(li);
      if (note.status === "OPEN") {
        if (!groups.has(note.stage)) groups.set(note.stage, []);
        groups.get(note.stage).push(note);
      }
    }
    jobsList.replaceChildren();
    const outcomes = jobs.filter(job => ["FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED"].includes(job.status));
    if (!outcomes.length) jobsList.textContent = "No recent failed, rejected or stopped jobs.";
    const jobStages = { SCREENING: "screen", CHUNKING: "chunk", EMBEDDING: "embed", SAVING: "index" };
    for (const job of outcomes) {
      const li = document.createElement("li");
      li.textContent = `${job.status} · ${job.source} · recorded stage: ${job.stage}. `;
      const link = document.createElement("a");
      link.href = "/files";
      link.textContent = "Open Files";
      li.append(link);
      jobsList.append(li);
      const stage = jobStages[job.stage] || "unknown";
      if (!groups.has(stage)) groups.set(stage, []);
      groups.get(stage).push({ job });
    }
    const markers = {};
    for (const [stage, notes] of groups) {
      const li = document.createElement("li");
      if (stage !== "unknown") markers[stage] = debrief.children.length + 1;
      const description = document.createElement("span");
      const noteCount = notes.filter(item => !item.job).length;
      const jobCount = notes.length - noteCount;
      description.textContent = `${stage === "unknown" ? "Unknown stage" : stage}: ${noteCount} open note(s), ${jobCount} file outcome(s). `
        + `${guidance[stage] || guidance.unknown} Verify any change on preprod. `;
      li.append(description);
      for (const note of notes) {
        if (!note.job) {
          li.append(button(note.symptom, () => edit(note, null)), " ");
        } else {
          const link = document.createElement("a");
          link.href = "/files";
          link.textContent = `Inspect ${note.job.source} in Files`;
          li.append(link, " ");
        }
      }
      debrief.append(li);
    }
    if (untriaged.length) {
      const li = document.createElement("li");
      li.textContent = `${untriaged.length} untriaged signal(s): stage unknown. Review the signals above before assigning a stage.`;
      debrief.append(li);
    }
    if (!groups.size && !untriaged.length) {
      const li = document.createElement("li");
      li.textContent = "No open incident notes.";
      debrief.append(li);
    }
    const stageChart = document.getElementById("incident-stage-chart");
    if (groups.size) {
      const rows = [...groups].map(([stage, items]) => {
        const noteCount = items.filter(item => !item.job).length;
        return { stage: stage === "unknown" ? "Unknown stage" : stage, noteCount, jobCount: items.length - noteCount };
      }).sort((a, b) => (b.noteCount + b.jobCount) - (a.noteCount + a.jobCount) || a.stage.localeCompare(b.stage));
      RagCharts.barList(stageChart, {
        title: "Open notes and file outcomes by stage",
        caption: "Counts open incident notes and recent failed, rejected or stopped files, by the stage they point to.",
        columns: ["Stage", "Open notes", "File outcomes", "Total"],
        rows: rows.map(row => ({ label: row.stage, value: row.noteCount + row.jobCount })),
        tableRows: rows.map(row => [row.stage, row.noteCount, row.jobCount, row.noteCount + row.jobCount])
      });
    } else {
      RagCharts.clear(stageChart);
    }
    map.setMarkers(markers, true);
  }

  async function load() {
    const request = ++sequence;
    const selected = workspace.value;
    signals.replaceChildren();
    list.replaceChildren();
    jobsList.replaceChildren();
    debrief.replaceChildren();
    RagCharts.clear(document.getElementById("incident-stage-chart"));
    map.setMarkers({});
    status.textContent = "Loading incident records…";
    if (!selected || workspace.disabled) {
      newButton.disabled = true;
      status.textContent = "Select an available workspace.";
      return;
    }
    newButton.disabled = false;
    try {
      const headers = { "X-Workspace-ID": selected };
      const [signalItems, notes, jobs] = await Promise.all([
        json(`/api/ops/signals?days=${encodeURIComponent(period.value)}`, { headers }),
        json("/api/ops/incidents", { headers }),
        json("/api/indexing-jobs", { headers })
      ]);
      if (request !== sequence) return;
      renderSignals(signalItems);
      renderNotes(notes, signalItems, jobs);
      status.textContent = "Showing up to 100 untriaged signals for the selected period and 100 notes, open first then recently updated.";
    } catch (error) {
      if (request === sequence) status.textContent = `Incident records could not be loaded: ${error.message}. Refresh to retry.`;
    }
  }

  form.addEventListener("submit", async event => {
    event.preventDefault();
    if (saving) return;
    const selected = workspace.value;
    if (workspace.disabled || !selected) {
      saveStatus.textContent = "Select an available workspace before saving.";
      return;
    }
    const revision = formRevision;
    const note = Object.fromEntries(new FormData(form).entries());
    Object.assign(note, source || { signalType: null, signalId: null });
    const id = editing;
    saving = true;
    form.querySelector('button[type="submit"]').disabled = true;
    saveStatus.textContent = "Saving…";
    try {
      const body = JSON.stringify(note);
      const response = await RagApi.request(id ? `/api/ops/incidents/${encodeURIComponent(id)}` : "/api/ops/incidents", {
        method: id ? "PUT" : "POST",
        headers: id ? { "Content-Type": "application/json" }
          : { "Content-Type": "application/json", "Idempotency-Key": `note-${formSession}-${bodyKey(body)}` },
        body
      }, selected);
      if (!response.ok) await RagApi.responseJson(response);
      if (revision !== formRevision || workspace.value !== selected) return;
      form.hidden = true;
      await load();
    } catch (error) {
      if (revision === formRevision && workspace.value === selected) {
        saveStatus.textContent = `Note could not be saved: ${error.message}. Try again.`;
      }
    } finally {
      saving = false;
      form.querySelector('button[type="submit"]').disabled = false;
    }
  });
  form.elements.stage.addEventListener("change", updateGuidance);
  newButton.addEventListener("click", () => edit(null, null));
  document.getElementById("incident-cancel").addEventListener("click", () => { formRevision++; form.hidden = true; });
  document.getElementById("incident-retry").addEventListener("click", load);
  workspace.addEventListener("change", () => { formRevision++; form.hidden = true; load(); });
  period.addEventListener("change", load);
  window.addEventListener("ops-workspaces-ready", load);
})();
