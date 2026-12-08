const liveSteps = [
  ["QUEUED", "Queued"],
  ["SCANNING", "Virus scan"],
  ["READING", "Docling text extraction"],
  ["SCREENING", "Screening"],
  ["CHUNKING", "Chunking"],
  ["EMBEDDING", "Embedding"],
  ["SAVING", "Saving"]
];
const stageAliases = { TRANSCRIBING: "READING", OCR: "READING", VISUAL_ANALYSIS: "READING", ORIGINAL_REVIEW: "READING", REINDEXING: "EMBEDDING" };
const stageSeen = new Map();

function renderLiveProgress(jobs) {
  const panel = document.getElementById("live-progress");
  const list = document.getElementById("live-progress-list");
  if (!panel || !list) return;
  const active = jobs.filter(job => ["QUEUED", "PROCESSING"].includes(job.status));
  const now = Date.now();
  const ids = new Set(active.map(job => job.id ?? job.source));
  for (const key of [...stageSeen.keys()]) if (!ids.has(key.split("|")[0])) stageSeen.delete(key);
  panel.hidden = active.length === 0;
  list.replaceChildren(...active.map(job => {
    const id = job.id ?? job.source;
    const stage = stageAliases[job.stage] || job.stage;
    const seenKey = `${id}|${stage}`;
    if (!stageSeen.has(seenKey)) stageSeen.set(seenKey, now);
    const current = Math.max(0, liveSteps.findIndex(([name]) => name === stage));
    const item = document.createElement("li");
    item.className = "live-job";
    const title = document.createElement("strong");
    title.textContent = String(job.source || "document").split("/").pop();
    const elapsed = document.createElement("span");
    elapsed.className = "live-elapsed";
    elapsed.textContent = `${liveSteps[current][1]} · ${Math.round((now - stageSeen.get(seenKey)) / 1000)}s`;
    const steps = document.createElement("ol");
    steps.className = "live-steps";
    liveSteps.forEach(([, label], index) => {
      const step = document.createElement("li");
      step.textContent = label;
      step.dataset.state = index < current ? "done" : index === current ? "current" : "todo";
      if (index === current) step.setAttribute("aria-current", "step");
      steps.append(step);
    });
    item.append(title, elapsed, steps);
    return item;
  }));
}
