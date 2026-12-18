// The Live processing panel: one row per file that is queued or processing, drawn by the shared progress model.
function renderLiveProgress(jobs) {
  const panel = document.getElementById("live-progress");
  const list = document.getElementById("live-progress-list");
  if (!panel || !list) return;
  const active = jobs.filter(job => ["QUEUED", "PROCESSING"].includes(job.status));
  panel.hidden = active.length === 0;
  ProgressModel.render(list, active);
}
