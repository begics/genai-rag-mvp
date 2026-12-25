// Files page: file classification, status labels and the library list. Declarations only; files.js holds the shared state, wires the events and starts the page.

function extensionOf(name) {
  const dot = name.lastIndexOf(".");
  return dot < 0 ? "" : name.slice(dot + 1).toLowerCase();
}

function filenameOf(key) {
  return key.slice(key.lastIndexOf("/") + 1);
}

function classifyFile(file) {
  const extension = extensionOf(file.filename);
  if (documentExtensions.has(extension)) return "document";
  if (imageExtensions.has(extension)) return "image";
  if (audioExtensions.has(extension)) return "audio";
  if (videoExtensions.has(extension)) return "video";
  return "other";
}

function canSubmitForScreening(file) {
  const type = classifyFile(file);
  return (type === "document" || type === "image" || ((type === "audio" || type === "video") && file.indexable))
    && file.sizeBytes <= maxIndexFileBytes;
}

function formatBytes(bytes) {
  if (bytes < 1_000) return `${bytes} B`;
  if (bytes < 1_000_000) return `${(bytes / 1_000).toFixed(1)} kB`;
  if (bytes < storageLimitBytes) return `${(bytes / 1_000_000).toFixed(1)} MB`;
  return `${(bytes / storageLimitBytes).toFixed(2)} GB`;
}

function emptyRow(message) {
  const row = document.createElement("tr");
  const cell = document.createElement("td");
  cell.className = "empty-row";
  cell.colSpan = 7;
  cell.textContent = message;
  row.append(cell);
  return row;
}

function statusOf(file) {
  return file.status || (file.indexed ? "COMPLETED" : "UPLOADED");
}

function statusLabel(status, indexed, replaced = false) {
  if (status === "COMPLETED" && indexed) return replaced ? "Replaced" : "Searchable";
  if (status === "AWAITING_APPROVAL") return "Needs review";
  if (status === "RETRY_WAIT") return "Retry scheduled";
  if (status === "CANCELLED") return "Stopped";
  if (status === "DEAD_LETTER") return "Retries exhausted";
  if (status === "PROCESSING") return "Processing";
  if (status === "UPLOADED") return "Uploaded";
  return status.replaceAll("_", " ").toLowerCase().replace(/(^|\s)\S/g, value => value.toUpperCase());
}

// Per-source lookups are built once per jobs/documents array instead of scanning it for every row.
// The first match wins, which keeps the newest-job precedence of the API ordering.
const sourceIndexes = new WeakMap();

function sourceIndex(items, name, accept = () => true) {
  let byName = sourceIndexes.get(items);
  if (!byName) {
    byName = new Map();
    sourceIndexes.set(items, byName);
  }
  let index = byName.get(name);
  if (!index) {
    index = new Map();
    for (const item of items) {
      if (accept(item) && !index.has(item.source)) index.set(item.source, item);
    }
    byName.set(name, index);
  }
  return index;
}

function jobForFile(file) {
  return sourceIndex(currentJobs, "any").get(file.key);
}

function reviewJobForFile(file) {
  return sourceIndex(currentJobs, "review", job => job.status === "AWAITING_APPROVAL").get(file.key);
}

function indexedDocumentForFile(file) {
  return sourceIndex(currentDocuments, "any").get(file.key);
}

// A file whose indexed document was marked as replaced by a newer version: Ask no longer searches it.
function isReplaced(file) {
  return Boolean(indexedDocumentForFile(file)?.replacedBy);
}

function badgeClass(status, file) {
  return `status-badge status-${status.toLowerCase().replaceAll("_", "-")}${isReplaced(file) ? " status-replaced" : ""}`;
}

function statusDetail(file, job) {
  const status = statusOf(file);
  switch (status) {
    case "UPLOADED":
      if (file.sizeBytes > maxIndexFileBytes) return `Too large to process (${Math.round(maxIndexFileBytes / 1048576)} MiB maximum)`;
      if (canSubmitForScreening(file)) return "Stored · ready for screening";
      if ((classifyFile(file) === "audio" || classifyFile(file) === "video") && !file.indexable) {
        return "Transcription unavailable with the current provider";
      }
      return "Stored · this format cannot be processed";
    case "QUEUED":
      return "Waiting for a processing worker";
    case "PROCESSING":
      return stageLabels[file.stage] || "Processing";
    case "RETRY_WAIT": {
      const due = job?.nextAttemptAt ? new Date(job.nextAttemptAt).toLocaleTimeString() : "shortly";
      return `Retry ${job?.attemptCount || ""}/${maxProcessingAttempts} scheduled for ${due}`;
    }
    case "AWAITING_APPROVAL":
      return "Screening complete · review findings before approving";
    case "COMPLETED":
      return file.indexed ? `${file.chunks} searchable chunk${file.chunks === 1 ? "" : "s"}` : "Processing complete";
    case "FAILED":
      return file.indexed ? "Reprocessing failed · previous indexed version remains searchable" : "Processing failed";
    case "DEAD_LETTER":
      return "Automatic retries exhausted · review the error before trying again";
    case "REJECTED":
      return "Rejected · this content was not indexed";
    default:
      return "Status unavailable";
  }
}

function fileTypeLabel(file) {
  const type = classifyFile(file);
  const extension = extensionOf(file.filename).toUpperCase();
  const labels = { document: "Document", image: "Image", audio: "Audio", video: "Video", other: "File" };
  return extension ? `${labels[type]} · ${extension}` : labels[type];
}

function iconLabel(file) {
  const extension = extensionOf(file.filename).toUpperCase();
  return extension ? extension.slice(0, 4) : "FILE";
}

function makeButton(label, className, action, disabled = false, title = "") {
  const button = document.createElement("button");
  button.type = "button";
  button.className = className;
  button.textContent = label;
  button.disabled = disabled;
  if (title) button.title = title;
  button.addEventListener("click", action);
  return button;
}

function updateSelectedControls(visibleFiles) {
  const selected = currentStorage?.files.filter(file => selectedKeys.has(file.key)) || [];
  bulkToolbar.hidden = !isAuthenticated || !currentStorage?.files.length;
  document.getElementById("selected-count").textContent =
    `${selected.length} selected`;
  const visibleSelected = visibleFiles.filter(file => selectedKeys.has(file.key)).length;
  const selectAll = document.getElementById("select-all");
  selectAll.checked = visibleFiles.length > 0 && visibleSelected === visibleFiles.length;
  selectAll.indeterminate = visibleSelected > 0 && visibleSelected < visibleFiles.length;
  selectAll.disabled = bulkInProgress;
  const screenButton = document.getElementById("bulk-index-button");
  const approveButton = document.getElementById("bulk-approve-button");
  screenButton.disabled =
    bulkInProgress || !selected.some(file => canSubmitForScreening(file)
      && !activeStatuses.has(statusOf(file)) && statusOf(file) !== "AWAITING_APPROVAL");
  approveButton.disabled =
    bulkInProgress || !selected.some(file => approvableJob(file));
  const primary = !approveButton.disabled ? approveButton : !screenButton.disabled ? screenButton : null;
  for (const action of [screenButton, approveButton]) {
    action.classList.toggle("primary", action === primary);
    action.classList.toggle("secondary", action !== primary);
  }
  document.getElementById("bulk-delete-button").disabled =
    bulkInProgress || !selected.some(file => !activeStatuses.has(statusOf(file)) && statusOf(file) !== "AWAITING_APPROVAL");
  const stop = document.getElementById("bulk-stop-button");
  stop.textContent = bulkStopping ? "Stopping…" : bulkInProgress ? "Stop batch" : "Stop selected";
  stop.disabled = bulkStopping || (!bulkInProgress && !selected.some(file => stoppableJob(jobForFile(file))));
}

// Sorting is a view over the same list: the toolbar select and the column buttons share one state.
let librarySort = "default";
const statusRank = { AWAITING_APPROVAL: 0, QUEUED: 1, PROCESSING: 1, RETRY_WAIT: 1, FAILED: 2, DEAD_LETTER: 2,
  REJECTED: 3, CANCELLED: 3, UPLOADED: 4, COMPLETED: 5 };
const sortComparators = {
  "name-asc": (a, b) => a.filename.localeCompare(b.filename, undefined, { numeric: true, sensitivity: "base" }),
  "name-desc": (a, b) => b.filename.localeCompare(a.filename, undefined, { numeric: true, sensitivity: "base" }),
  "size-desc": (a, b) => (b.sizeBytes || 0) - (a.sizeBytes || 0),
  "size-asc": (a, b) => (a.sizeBytes || 0) - (b.sizeBytes || 0),
  status: (a, b) => (statusRank[statusOf(a)] ?? 9) - (statusRank[statusOf(b)] ?? 9)
};

function sortedFiles(files) {
  const compare = sortComparators[librarySort];
  if (!compare) return files;
  // Array.sort is stable, so equal rows keep the server's order; ties fall back to the name.
  return [...files].sort((a, b) => compare(a, b) || sortComparators["name-asc"](a, b));
}

function setLibrarySort(value) {
  librarySort = value in sortComparators ? value : "default";
  const select = document.getElementById("sort-select");
  if (select) select.value = librarySort;
  const [column, direction] = librarySort.split("-");
  document.querySelectorAll("[data-sort-column]").forEach(header => {
    header.setAttribute("aria-sort", header.dataset.sortColumn !== column ? "none"
      : direction === "desc" ? "descending" : "ascending");
  });
  resetShownFiles();
  renderFiles();
}

// A column button cycles that column through its orders and back to the server order.
function toggleLibrarySort(column) {
  const cycle = { name: ["name-asc", "name-desc", "default"], size: ["size-desc", "size-asc", "default"],
    status: ["status", "default"] }[column];
  const next = cycle[(cycle.indexOf(librarySort) + 1) % cycle.length];
  setLibrarySort(cycle.includes(librarySort) ? next : cycle[0]);
}

// Files by latest status, each file counted once. The cards above count by workflow step, so a searchable file whose
// latest run failed shows here as failed.
function renderStatusChart(storage) {
  const host = document.getElementById("status-chart");
  const files = storage?.files || [];
  if (!files.length) {
    RagCharts.clear(host);
    return;
  }
  const buckets = { searchable: 0, review: 0, active: 0, failed: 0, other: 0 };
  for (const file of files) {
    const status = statusOf(file);
    if (status === "COMPLETED" && file.indexed) buckets.searchable++;
    else if (status === "AWAITING_APPROVAL") buckets.review++;
    else if (activeStatuses.has(status)) buckets.active++;
    else if (["FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED"].includes(status)) buckets.failed++;
    else buckets.other++;
  }
  RagCharts.stackedBar(host, {
    title: "Files by status",
    caption: "Each file is counted once, by its latest status.",
    segments: [
      { label: "Searchable", value: buckets.searchable, tone: 1 },
      { label: "Needs review", value: buckets.review, tone: 2 },
      { label: "In progress", value: buckets.active, tone: 3 },
      { label: "Failed, rejected or stopped", value: buckets.failed, tone: 4 },
      { label: "Uploaded, not screened", value: buckets.other, tone: 5 }
    ]
  });
}

// Every file that matches the current filters and sort, not only the rows on screen.
function exportLibraryCsv() {
  const files = filteredFiles();
  const columns = ["File", "Status", "Type", "Size (bytes)", "Searchable", "Chunks", "Error"];
  RagCharts.download(`files-${new Date().toISOString().slice(0, 10)}.csv`, RagCharts.csv(columns,
    files.map(file => [file.filename, statusLabel(statusOf(file), file.indexed, isReplaced(file)), fileTypeLabel(file),
      file.sizeBytes ?? "", file.indexed && !isReplaced(file) ? "yes" : "no", file.chunks ?? "",
      file.errorMessage || ""])));
  showNotice(`Exported ${files.length} file${files.length === 1 ? "" : "s"} as CSV.`);
}

// What needs a person: a file not yet screened, findings waiting for a decision, or a failure to look at.
function needsYou(file) {
  const status = statusOf(file);
  return status === "UPLOADED" || status === "AWAITING_APPROVAL" || status === "FAILED" || status === "DEAD_LETTER";
}

function isFailed(file) {
  const status = statusOf(file);
  return status === "FAILED" || status === "DEAD_LETTER";
}

function filteredFiles() {
  const search = searchInput.value.trim().toLocaleLowerCase();
  const status = statusFilter.value;
  const type = typeFilter.value;
  const matching = sortedFiles((currentStorage?.files || []).filter(file => {
    const fileStatus = statusOf(file);
    const matchesView = activeLibraryView === "all"
      || (activeLibraryView === "needs-you" && (needsYou(file) || activeStatuses.has(fileStatus)))
      || (activeLibraryView === "active" && activeStatuses.has(fileStatus))
      || (activeLibraryView === "indexed" && file.indexed)
      || (activeLibraryView === "failed" && isFailed(file));
    const matchesSearch = !search || file.filename.toLocaleLowerCase().includes(search);
    const matchesStatus = status === "all" || (status === "active"
      ? activeStatuses.has(fileStatus) : fileStatus === status);
    const matchesType = type === "all" || classifyFile(file) === type;
    return matchesView && matchesSearch && matchesStatus && matchesType;
  }));
  // "Needs you" also lists what is still running, below the files waiting for a decision.
  return activeLibraryView === "needs-you"
    ? [...matching.filter(needsYou), ...matching.filter(file => !needsYou(file))] : matching;
}

const inProgressRow = document.createElement("tr");

function inProgressHeading(count) {
  if (!inProgressRow.firstChild) {
    inProgressRow.className = "group-row";
    const heading = document.createElement("th");
    heading.colSpan = 7;
    heading.scope = "colgroup";
    inProgressRow.append(heading);
  }
  const text = `In progress (${count}). Nothing to do yet.`;
  if (inProgressRow.firstChild.textContent !== text) inProgressRow.firstChild.textContent = text;
  return inProgressRow;
}

function renderStats(storage) {
  const files = storage?.files || [];
  let uploaded = 0;
  let screenable = 0;
  let active = 0;
  let review = 0;
  let searchable = 0;
  let attention = 0;
  let failed = 0;
  for (const file of files) {
    if (needsYou(file)) attention++;
    if (isFailed(file)) failed++;
    const status = statusOf(file);
    if (status === "UPLOADED") {
      uploaded++;
      if (canSubmitForScreening(file)) screenable++;
    }
    if (activeStatuses.has(status)) active++;
    if (status === "AWAITING_APPROVAL") review++;
    if (file.indexed) searchable++;
  }
  for (const [id, count] of Object.entries({
    "workflow-uploaded": uploaded, "workflow-active": active,
    "workflow-review": review, "workflow-searchable": searchable
  })) document.getElementById(id).textContent = storage ? String(count) : "—";
  document.getElementById("workflow-next").textContent = !storage
    ? "Load a workspace to see the next step."
    : review ? "Next: open Needs review, inspect the evidence, and decide whether to approve."
    : screenable ? "Next: select the uploaded files in the library and choose Screen selected."
    : active ? "Nothing to do now. Files being screened appear under Needs you when they are ready for review."
    : searchable ? "Searchable files are ready to use in Ask."
    : files.length ? "Inspect file statuses in the library for available actions."
    : "Next: choose files to upload.";
  document.getElementById("total-count").textContent = storage ? String(files.length) : "—";
  document.getElementById("active-count").textContent =
    storage ? String(active) : "—";
  document.getElementById("approval-count").textContent =
    storage ? String(review) : "—";
  document.getElementById("indexed-count").textContent =
    storage ? String(searchable) : "—";
  document.getElementById("all-tab-count").textContent = storage ? String(files.length) : "—";
  document.getElementById("needs-you-tab-count").textContent = storage ? String(attention) : "—";
  document.getElementById("failed-tab-count").textContent = storage ? String(failed) : "—";
  document.getElementById("active-tab-count").textContent =
    storage ? String(active) : "—";
  document.getElementById("indexed-tab-count").textContent =
    storage ? String(searchable) : "—";
  document.getElementById("s3-usage-label").textContent = storage
    ? `${formatBytes(storage.s3UsedBytes)} / ${formatBytes(storage.s3LimitBytes)}` : "—";
  document.getElementById("index-usage-label").textContent = storage
    ? `${formatBytes(storage.indexUsedBytes)} / ${formatBytes(storage.indexLimitBytes)}` : "—";
  const s3Bar = document.getElementById("s3-usage-bar");
  const indexBar = document.getElementById("index-usage-bar");
  s3Bar.max = storage?.s3LimitBytes || 1;
  indexBar.max = storage?.indexLimitBytes || 1;
  s3Bar.value = storage?.s3UsedBytes || 0;
  indexBar.value = storage?.indexUsedBytes || 0;
  renderStatusChart(storage);
  document.getElementById("export-csv").disabled = !files.length;
  const papers = storage?.paperSources || [];
  const bibtex = document.getElementById("export-bibtex");
  bibtex.hidden = !papers.length;
  bibtex.textContent = `Export BibTeX (${papers.length} paper${papers.length === 1 ? "" : "s"})`;
}

// Every imported paper of the workspace as one .bib file.
function exportLibraryBibtex() {
  const papers = currentStorage?.paperSources || [];
  if (!papers.length) return;
  RagBibtex.download("workspace-papers.bib", RagBibtex.file(papers.map(RagBibtex.fromPaperSource)));
}

const rowCache = new Map();
const filesPageSize = 100;
let shownFileCount = filesPageSize;

function resetShownFiles() {
  shownFileCount = filesPageSize;
}

function showMoreFiles() {
  const before = fileRows.children.length;
  shownFileCount += filesPageSize;
  renderFiles();
  // Keyboard users keep their place: focus moves to the first row that was just added.
  fileRows.children[before]?.querySelector("input, button")?.focus();
  showNotice(`Showing ${fileRows.children.length} of ${filteredFiles().length} files.`);
}

// Brings the table body in line with `desired` while leaving every row that is already in the right place
// untouched, so unchanged rows keep focus and are not re-inserted.
function reconcileRows(desired) {
  const wanted = new Set(desired);
  Array.from(fileRows.children).forEach(child => { if (!wanted.has(child)) child.remove(); });
  desired.forEach((row, index) => {
    if (fileRows.children[index] !== row) fileRows.insertBefore(row, fileRows.children[index] || null);
  });
}

function buildFileRow(file, status, job) {
  const row = document.createElement("tr");
  row.dataset.key = file.key;
  row.classList.toggle("is-selected", file.key === selectedFileKey);

  const selectCell = document.createElement("td");
  selectCell.className = "file-select";
  const checkbox = document.createElement("input");
  checkbox.type = "checkbox";
  checkbox.checked = selectedKeys.has(file.key);
  checkbox.setAttribute("aria-label", `Select ${file.filename}`);
  checkbox.addEventListener("change", () => {
    if (checkbox.checked) selectedKeys.add(file.key);
    else selectedKeys.delete(file.key);
    updateSelectedControls(filteredFiles());
  });
  const selectLabel = document.createElement("label");
  selectLabel.className = "row-select";
  selectLabel.append(checkbox);
  selectCell.append(selectLabel);
  row.append(selectCell);

  const nameCell = document.createElement("td");
  nameCell.className = "file-cell";
  const primary = document.createElement("div");
  primary.className = "file-primary";
  const icon = document.createElement("span");
  icon.className = `file-type-icon type-${classifyFile(file)}`;
  icon.textContent = iconLabel(file);
  icon.setAttribute("aria-hidden", "true");
  const info = document.createElement("span");
  info.className = "file-info";
  const name = document.createElement("span");
  name.className = "file-name";
  name.textContent = file.filename;
  name.title = file.filename;
  const subtitle = document.createElement("span");
  subtitle.className = "file-subtitle";
  subtitle.textContent = fileTypeLabel(file);
  info.append(name, subtitle);
  primary.append(icon, info);
  nameCell.append(primary);
  row.append(nameCell);

  const statusCell = document.createElement("td");
  statusCell.className = "status-cell";
  const badge = document.createElement("span");
  badge.className = badgeClass(status, file);
  badge.textContent = statusLabel(status, file.indexed, isReplaced(file));
  statusCell.append(badge);
  if (job && (job.status === "QUEUED" || job.status === "PROCESSING")) {
    // The running step and its progress live in the row and are kept up to date by updateRowProgress.
    const progress = document.createElement("div");
    progress.className = "row-progress";
    ProgressModel.renderActive(progress, job);
    statusCell.append(progress);
  }
  row.append(statusCell);

  const sizeCell = document.createElement("td");
  sizeCell.className = "size-cell";
  sizeCell.textContent = formatBytes(file.sizeBytes);
  sizeCell.title = `${formatBytes(file.indexedBytes)} indexed data`;
  row.append(sizeCell);

  const detailCell = document.createElement("td");
  detailCell.className = "detail-cell";
  const detail = document.createElement("span");
  detail.className = "file-detail";
  detail.textContent = statusDetail(file, job);
  detailCell.append(detail);
  if ((status === "FAILED" || status === "DEAD_LETTER") && file.errorMessage) {
    const error = document.createElement("small");
    error.className = "file-error";
    error.textContent = file.errorMessage;
    detailCell.append(error);
  }
  row.append(detailCell);

  // One next step per file: screen what is new, decide what has findings, try again what failed. A file that is
  // running, already searchable or stopped has none; every other action stays in the details.
  const nextCell = document.createElement("td");
  nextCell.className = "next-action";
  const next = nextActionFor(file, status);
  if (next) nextCell.append(makeButton(next.label, "row-action primary-action", next.run, bulkInProgress));
  row.append(nextCell);

  const actionsCell = document.createElement("td");
  actionsCell.className = "actions-cell";
  const actions = document.createElement("div");
  actions.className = "row-actions";
  if (file.indexed) {
    const ask = makeButton("Ask about this file", "row-action ask-file-action", () => askAboutFile(file));
    ask.setAttribute("aria-label", `Ask about ${file.filename}`);
    actions.append(ask);
  }
  actions.append(makeButton("Details", "row-action", () => selectFile(file.key)));
  actionsCell.append(actions);
  row.append(actionsCell);
  return row;
}

function nextActionFor(file, status) {
  if (status === "UPLOADED" && canSubmitForScreening(file)) {
    return { label: "Screen", run: () => submitForScreening(file) };
  }
  if (status === "AWAITING_APPROVAL") return { label: "Review", run: () => selectFile(file.key) };
  if ((status === "FAILED" || status === "DEAD_LETTER") && canSubmitForScreening(file)) {
    return { label: "Try again", run: () => submitForScreening(file) };
  }
  return null;
}

// Keeps the progress inside running rows current without rebuilding them.
function updateRowProgress(jobs) {
  for (const job of jobs) {
    if (job.status !== "QUEUED" && job.status !== "PROCESSING") continue;
    const container = fileRows.querySelector(`tr[data-key="${CSS.escape(job.source)}"] .row-progress`);
    if (container) ProgressModel.renderActive(container, job);
  }
}

function renderFiles() {
  const files = currentStorage?.files || [];
  const visibleFiles = filteredFiles();
  const knownKeys = new Set(files.map(file => file.key));
  selectedKeys.forEach(key => {
    if (!knownKeys.has(key)) selectedKeys.delete(key);
  });
  // Only a window of the matching files is rendered, so a library of thousands keeps a small DOM. Selection,
  // select-all and bulk actions still work on every matching file; the window grows on request.
  let limit = shownFileCount;
  const selectedIndex = selectedFileKey ? visibleFiles.findIndex(file => file.key === selectedFileKey) : -1;
  if (selectedIndex >= limit) limit = selectedIndex + 1;
  const shownFiles = visibleFiles.slice(0, limit);
  document.getElementById("visible-count").textContent =
    shownFiles.length < visibleFiles.length
      ? `Showing ${shownFiles.length} of ${visibleFiles.length} files`
      : visibleFiles.length === files.length
        ? `${files.length} file${files.length === 1 ? "" : "s"}`
        : `${visibleFiles.length} of ${files.length} files`;
  const remaining = visibleFiles.length - shownFiles.length;
  const more = document.getElementById("files-more");
  more.hidden = remaining === 0;
  document.getElementById("show-more-files").textContent =
    `Show ${Math.min(filesPageSize, remaining)} more (${remaining} not shown)`;

  const desired = [];
  const liveKeys = new Set();
  const running = activeLibraryView === "needs-you" ? visibleFiles.filter(file => !needsYou(file)) : [];
  for (const file of shownFiles) {
    if (file === running[0]) desired.push(inProgressHeading(running.length));
    const status = statusOf(file);
    const job = jobForFile(file);
    // A row is rebuilt only when something it shows or does has changed; otherwise the same element is kept,
    // so a refresh does not drop focus, hover or an open control on the other rows of a large library.
    const stableJob = job ? ProgressModel.withoutProgress([job])[0] : job;
    const signature = JSON.stringify([file, stableJob, reviewJobForFile(file)?.id, file.key === selectedFileKey,
      selectedKeys.has(file.key), bulkInProgress, isReplaced(file)]);
    let cached = rowCache.get(file.key);
    if (!cached || cached.signature !== signature) {
      cached = { signature, row: buildFileRow(file, status, job) };
      rowCache.set(file.key, cached);
    }
    liveKeys.add(file.key);
    desired.push(cached.row);
  }
  rowCache.forEach((_, key) => { if (!liveKeys.has(key)) rowCache.delete(key); });
  if (!visibleFiles.length) {
    desired.push(emptyRow(files.length
      ? "No files match these filters."
      : "No files yet. Upload a document, image, or supported audio/video file to get started."));
  }
  reconcileRows(desired);
  updateSelectedControls(visibleFiles);
  if (selectedFileKey && files.some(file => file.key === selectedFileKey)) {
    renderDetail(files.find(file => file.key === selectedFileKey));
  } else if (selectedFileKey) {
    selectedFileKey = undefined;
    renderDetail(null);
  }
}
