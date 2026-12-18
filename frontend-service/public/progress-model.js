// What the Files page shows for a job that is being processed: the steps that apply to it, the one running now, how far it
// has got and how long it may still take. Pure functions of a job from /api/indexing-jobs; the pages only draw the result.
(() => {
  const screeningSteps = [["QUEUED", "Queued"], ["SCANNING", "Virus scan"], ["READING", "Reading the file"], ["SCREENING", "Screening"]];
  const indexingSteps = [["QUEUED", "Queued"], ["CHUNKING", "Chunking"], ["EMBEDDING", "Embedding"], ["SAVING", "Saving"]];
  const reembeddingSteps = [["REEMBED", "Re-embedding"]];
  // The ways a file is read all sit in one step; the active label says which one is really running.
  const readingLabels = {
    READING: "Docling text extraction", TRANSCRIBING: "Transcription", OCR: "Image text recognition",
    VISUAL_ANALYSIS: "Visual analysis", ORIGINAL_REVIEW: "Original review"
  };
  const stepOfStage = { TRANSCRIBING: "READING", OCR: "READING", VISUAL_ANALYSIS: "READING", ORIGINAL_REVIEW: "READING", REINDEXING: "REEMBED" };
  const units = { SCREENING: "part", EMBEDDING: "chunk" };

  function phaseOf(job) {
    if (job.jobType === "REEMBED" || job.stage === "REINDEXING") return "reembedding";
    return job.reviewedAt ? "indexing" : "screening";
  }

  function describe(job) {
    const phase = phaseOf(job);
    const list = phase === "reembedding" ? reembeddingSteps : phase === "indexing" ? indexingSteps : screeningSteps;
    const key = stepOfStage[job.stage] || job.stage;
    const found = list.findIndex(([name]) => name === key);
    const current = found < 0 ? 0 : found;
    const steps = list.map(([name, label], index) => ({
      key: name, label, state: index < current ? "done" : index === current ? "current" : "todo"
    }));
    const done = job.progressDone;
    const total = job.progressTotal;
    const determinate = Number.isInteger(done) && Number.isInteger(total) && total >= 1 && done >= 0 && done <= total;
    const elapsed = Number.isFinite(job.stageElapsedMillis) && job.stageElapsedMillis >= 0 ? job.stageElapsedMillis : null;
    const known = determinate && total >= 2 && done >= 1 && done < total && elapsed !== null && elapsed > 0;
    return {
      phase,
      steps,
      active: {
        key: list[current][0],
        label: list[current][0] === "READING" ? (readingLabels[job.stage] || readingLabels.READING) : list[current][1],
        determinate,
        done: determinate ? done : null,
        total: determinate ? total : null,
        unit: determinate ? (units[list[current][0]] || null) : null,
        percent: determinate ? Math.floor(done * 100 / total) : null,
        elapsedMillis: elapsed,
        remainingMillis: known ? Math.round(elapsed * (total - done) / done) : null
      }
    };
  }

  function formatElapsed(millis) {
    const seconds = Math.floor(millis / 1000);
    return seconds < 60 ? `${seconds} s` : `${Math.floor(seconds / 60)} min ${seconds % 60} s`;
  }

  function formatRemaining(millis) {
    if (millis < 10_000) return "a few seconds";
    if (millis < 90_000) return `about ${Math.round(millis / 1000)} s`;
    if (millis < 90 * 60_000) return `about ${Math.round(millis / 60_000)} min`;
    return `about ${Math.round(millis / 3_600_000)} h`;
  }

  // The three fields that change on every poll while a job runs. Comparing job lists without them tells whether
  // anything the file table shows has changed, so a poll does not rebuild the table once a second.
  function withoutProgress(jobs) {
    return jobs.map(({ progressDone, progressTotal, stageElapsedMillis, ...rest }) => rest);
  }

  function progressText(active) {
    if (active.determinate) {
      const unit = active.unit ? ` ${active.unit}${active.total === 1 ? "" : "s"}` : "";
      return `${active.done} of ${active.total}${unit} · ${active.percent} %`
        + (active.remainingMillis === null ? "" : ` · ${formatRemaining(active.remainingMillis)} left`);
    }
    if (active.key === "QUEUED") return "waiting for its turn";
    return active.elapsedMillis === null ? "running" : `running · ${formatElapsed(active.elapsedMillis)}`;
  }

  const rowsByList = new WeakMap();

  function element(tag, className) {
    const node = document.createElement(tag);
    node.className = className;
    return node;
  }

  function setText(node, text) {
    if (node.textContent !== text) node.textContent = text;
  }

  function createRow(id) {
    const item = element("li", "live-job");
    item.dataset.jobId = id;
    const file = element("strong", "live-file");
    const steps = element("ol", "live-steps");
    const active = element("div", "live-active");
    // Only the step's name is announced, and only when it changes; the bar and its text update silently.
    const name = element("span", "live-active-name");
    name.setAttribute("aria-live", "polite");
    name.setAttribute("aria-atomic", "true");
    const bar = element("progress", "live-bar");
    const text = element("span", "live-active-text");
    active.append(name, bar, text);
    item.append(file, steps, active);
    return { item, file, steps, name, bar, text, signature: "" };
  }

  function updateRow(row, job) {
    const model = describe(job);
    setText(row.file, String(job.source || "document").split("/").pop());
    const signature = model.steps.map(step => step.key).join("|");
    if (row.signature !== signature) {
      row.signature = signature;
      row.steps.replaceChildren(...model.steps.map(step => {
        const item = document.createElement("li");
        item.textContent = step.label;
        return item;
      }));
    }
    model.steps.forEach((step, index) => {
      const item = row.steps.children[index];
      if (item.dataset.state !== step.state) item.dataset.state = step.state;
      if (step.state === "current") item.setAttribute("aria-current", "step");
      else item.removeAttribute("aria-current");
    });
    const active = model.active;
    setText(row.name, active.label);
    row.bar.setAttribute("aria-label", `${active.label} progress`);
    if (active.determinate) {
      row.bar.max = active.total;
      row.bar.value = active.done;
    } else {
      row.bar.removeAttribute("value");
      row.bar.removeAttribute("max");
    }
    setText(row.text, progressText(active));
  }

  // Draws the given active jobs into {@code list}, keeping each job's elements between calls so a refresh every second
  // changes only what moved (focus, hover and screen-reader state are not disturbed).
  function render(list, jobs) {
    let rows = rowsByList.get(list);
    if (!rows) {
      rows = new Map();
      rowsByList.set(list, rows);
    }
    const seen = new Set();
    jobs.forEach((job, index) => {
      const id = String(job.id ?? job.source);
      seen.add(id);
      let row = rows.get(id);
      if (!row) {
        row = createRow(id);
        rows.set(id, row);
      }
      updateRow(row, job);
      if (list.children[index] !== row.item) list.insertBefore(row.item, list.children[index] || null);
    });
    for (const [id, row] of rows) {
      if (!seen.has(id)) {
        row.item.remove();
        rows.delete(id);
      }
    }
  }

  window.ProgressModel = Object.freeze({ describe, formatElapsed, formatRemaining, withoutProgress, render });
})();
