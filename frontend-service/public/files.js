const workspaceSelect = document.getElementById("workspace-select");
const refreshButton = document.getElementById("refresh-button");
const pageStatus = document.getElementById("page-status");
const fileRows = document.getElementById("file-rows");
const lastUpdated = document.getElementById("last-updated");
const actionPanel = document.getElementById("action-panel");
const actionHeading = document.getElementById("action-heading");
const actionDescription = document.getElementById("action-description");
const signInLink = document.getElementById("sign-in-link");
const retryButton = document.getElementById("retry-button");
const searchInput = document.getElementById("search-input");
const statusFilter = document.getElementById("status-filter");
const typeFilter = document.getElementById("type-filter");
const bulkToolbar = document.getElementById("bulk-toolbar");
const selectedKeys = new Set();
const activeStatuses = new Set(["QUEUED", "PROCESSING", "RETRY_WAIT"]);
const maxIndexFileBytes = 100 * 1024 * 1024;
const maxUploadBatchFiles = 100;
const maxUploadBatchBytes = 500 * 1024 * 1024;
const storageLimitBytes = 1_000_000_000;
const stageLabels = {
  QUEUED: "Waiting to start",
  READING: "Scanning and extracting text",
  TRANSCRIBING: "Transcribing audio or video with the configured service",
  OCR: "Extracting scanned document text with Docling",
  VISUAL_ANALYSIS: "Extracting document text with Docling",
  ORIGINAL_REVIEW: "Extracting document text with Docling",
  SCREENING: "Screening extracted content",
  REVIEW_PENDING: "Waiting for your review",
  CHUNKING: "Preparing text chunks",
  EMBEDDING: "Creating search embeddings",
  SAVING: "Saving to the search index",
  REINDEXING: "Refreshing embeddings",
  RETRY_WAIT: "Automatic retry scheduled",
  COMPLETED: "Indexing complete",
  FAILED: "Indexing failed",
  DEAD_LETTER: "Automatic retries exhausted",
  REJECTED: "Not indexed",
  CANCELLED: "Stopped by user"
};
const documentExtensions = new Set(["txt", "md", "csv", "pdf", "docx", "pptx", "xlsx"]);
const imageExtensions = new Set(["png", "jpg", "jpeg"]);
const audioExtensions = new Set(["aac", "flac", "m4a", "mp3", "ogg", "opus", "wav", "wma"]);
const videoExtensions = new Set(["mp4", "webm"]);
let activeWorkspaceId = sessionStorage.getItem("rag-workspace-id");
let currentStorage;
let currentJobs = [];
let currentDocuments = [];
let refreshTimer;
let refreshInProgress = false;
let refreshPending = false;
let hasActiveJobs = false;
let isAuthenticated = false;
let isUploading = false;
let csrfToken;
let selectedFileKey;
let selectedChunk = 0;
let previewText;
let invoiceResult;
let activeLibraryView = "all";
let bulkInProgress = false;
let pendingBulkApproval;
let bulkController;
let bulkStopping = false;
let bulkJobs = new Map();
let bulkAttempted = new Set();
let budgetAdmin = false;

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

document.getElementById("budget-request-form").addEventListener("submit", async event => {
  event.preventDefault();
  const button = event.currentTarget.querySelector("button");
  const status = document.getElementById("budget-request-status");
  button.disabled = true;
  try {
    await apiRequest("/api/budget/requests", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ requestedChf: document.getElementById("budget-request-amount").value })
    });
    await refreshBudget();
  } catch (error) {
    status.textContent = `Request not confirmed: ${error.message}`;
  } finally {
    button.disabled = false;
  }
});

function stoppableJob(job) {
  return job && (activeStatuses.has(job.status) || job.status === "AWAITING_APPROVAL");
}

function beginBulk() {
  bulkInProgress = true;
  bulkStopping = false;
  bulkController = new AbortController();
  bulkJobs = new Map();
  bulkAttempted = new Set();
  workspaceSelect.disabled = true;
  updateSelectedControls(filteredFiles());
}

async function finishBulk(files) {
  try {
    if (bulkController.signal.aborted && isAuthenticated) {
      await cancelFiles(files.filter(file => bulkAttempted.has(file.key)), true);
    }
  } catch (error) {
    if (error.status === 401) handleActionError(error);
    else showNotice(`Stop could not be confirmed: ${error.message}. Refresh to check job statuses.`, true);
  } finally {
    bulkInProgress = false;
    bulkStopping = false;
    bulkController = undefined;
    bulkJobs.clear();
    bulkAttempted.clear();
    workspaceSelect.disabled = !isAuthenticated;
    updateSelectedControls(filteredFiles());
  }
}

async function cancelFiles(files, interrupted = false) {
  const jobs = await apiRequest("/api/indexing-jobs", { signal: AbortSignal.timeout(15_000) });
  currentJobs = jobs;
  for (const file of files) {
    const latest = jobs.find(job => job.source === file.key);
    if (latest) bulkJobs.set(file.key, latest);
  }
  let cancelled = 0;
  const failures = [];
  for (const file of files) {
    const job = bulkJobs.get(file.key);
    if (!job && interrupted) {
      failures.push(`${file.filename}: submission outcome unknown; refresh and stop it if processing appears`);
      continue;
    }
    if (!stoppableJob(job)) continue;
    try {
      const stopped = await apiRequest(`/api/indexing-jobs/${encodeURIComponent(job.id)}/cancel`,
        { method: "POST", signal: AbortSignal.timeout(15_000) });
      currentJobs = currentJobs.map(existing => existing.id === job.id ? stopped : existing);
      if (currentStorage) currentStorage.files = currentStorage.files.map(existing =>
        existing.key === file.key ? { ...existing, status: "CANCELLED", stage: "CANCELLED" } : existing);
      selectedKeys.add(file.key);
      cancelled++;
    } catch (error) {
      failures.push(`${file.filename}: ${error.message}`);
      if (error.status === 401) { showAuthenticationRequired(); break; }
    }
  }
  renderFiles();
  if (isAuthenticated) showNotice(
    `Stopped batch submissions; ${cancelled} jobs cancelled; ${failures.length} could not be stopped. `
    + "In-flight provider calls may finish. Completed indexing and original files are unchanged. "
    + failures.slice(0, 3).join(" · "), failures.length > 0);
}

async function stopSelected() {
  if (bulkInProgress) {
    if (bulkStopping) return;
    bulkStopping = true;
    bulkController.abort();
    showNotice("Stopping submissions and cancelling jobs…");
    updateSelectedControls(filteredFiles());
    return;
  }
  const files = currentStorage?.files.filter(file => selectedKeys.has(file.key)) || [];
  if (!files.some(file => stoppableJob(jobForFile(file)))) return;
  beginBulk();
  bulkStopping = true;
  updateSelectedControls(filteredFiles());
  showNotice("Cancelling selected jobs…");
  try {
    await cancelFiles(files);
  } catch (error) {
    if (error.status === 401) handleActionError(error);
    else showNotice(`Stop could not be confirmed: ${error.message}. Refresh to check job statuses.`, true);
  } finally {
    await finishBulk([]);
  }
}

function approvableJob(file) {
  const job = reviewJobForFile(file);
  return job?.screenedAt && parsedFindings(job) !== null ? job : null;
}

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

function showNotice(message, isError = false) {
  pageStatus.textContent = message;
  pageStatus.classList.toggle("error", isError);
}

async function responseJson(response) {
  const body = await response.text();
  let payload = {};
  try {
    payload = body ? JSON.parse(body) : {};
  } catch {
    if (response.ok) throw new Error("The server returned an invalid response. No result was confirmed.");
    payload = {};
  }
  if (!response.ok) {
    const reference = payload.errorId ? ` Error reference: ${payload.errorId}.` : "";
    const error = new Error((payload.detail || payload.message || payload.error || `Request failed (${response.status})`) + reference);
    error.status = response.status;
    throw error;
  }
  return payload;
}

async function getCsrfToken(signal) {
  if (!csrfToken) {
    const response = await fetch("/api/csrf", { credentials: "same-origin", signal });
    csrfToken = (await responseJson(response)).token;
  }
  return csrfToken;
}

async function apiRequest(path, options = {}) {
  const method = (options.method || "GET").toUpperCase();
  const headers = new Headers(options.headers || {});
  if (activeWorkspaceId) headers.set("X-Workspace-ID", activeWorkspaceId);
  if (!["GET", "HEAD", "OPTIONS", "TRACE"].includes(method)) {
    headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal));
  }
  options.signal?.throwIfAborted();
  const response = await fetch(path, {
    ...options,
    method,
    headers,
    credentials: "same-origin"
  });
  if (response.status === 204) {
    if (!response.ok) await responseJson(response);
    return null;
  }
  return responseJson(response);
}

function handleActionError(error) {
  if (error.status === 401) {
    showAuthenticationRequired();
    return;
  }
  showNotice(error.message, true);
}

function showAuthenticationRequired() {
  stopPolling();
  isAuthenticated = false;
  budgetAdmin = false;
  document.getElementById("budget-admin").hidden = true;
  document.getElementById("budget-admin-requests").replaceChildren();
  document.getElementById("budget-amount").textContent = "Sign in";
  document.getElementById("budget-status").textContent = "Sign in to view your budget.";
  document.getElementById("budget-request-status").textContent = "";
  currentStorage = undefined;
  currentJobs = [];
  currentDocuments = [];
  selectedKeys.clear();
  bulkToolbar.hidden = true;
  selectedFileKey = undefined;
  invoiceResult = undefined;
  previewText = undefined;
  workspaceSelect.disabled = true;
  refreshButton.disabled = true;
  document.getElementById("file-input").disabled = true;
  document.getElementById("folder-button").disabled = true;
  document.getElementById("upload-button").disabled = true;
  pageStatus.textContent = "Sign in to view and manage private workspace files.";
  pageStatus.classList.remove("error");
  actionHeading.textContent = "Your library is private";
  actionDescription.textContent = "Sign in with your account to view files and manage the selected workspace.";
  signInLink.hidden = false;
  retryButton.hidden = true;
  actionPanel.hidden = false;
  fileRows.replaceChildren(emptyRow("Sign in to view workspace files."));
  renderStats(null);
  renderDetail(null);
}

function showLoadError(error) {
  showNotice(`Could not load your library: ${error.message}`, true);
  actionHeading.textContent = "Your files could not be loaded";
  actionDescription.textContent = "Check your connection and retry. No files have been changed.";
  signInLink.hidden = true;
  retryButton.hidden = false;
  actionPanel.hidden = false;
}

function emptyRow(message) {
  const row = document.createElement("tr");
  const cell = document.createElement("td");
  cell.className = "empty-row";
  cell.colSpan = 6;
  cell.textContent = message;
  row.append(cell);
  return row;
}

function statusOf(file) {
  return file.status || (file.indexed ? "COMPLETED" : "UPLOADED");
}

function statusLabel(status, indexed) {
  if (status === "COMPLETED" && indexed) return "Searchable";
  if (status === "AWAITING_APPROVAL") return "Needs review";
  if (status === "RETRY_WAIT") return "Retry scheduled";
  if (status === "CANCELLED") return "Stopped";
  if (status === "DEAD_LETTER") return "Retries exhausted";
  if (status === "PROCESSING") return "Processing";
  if (status === "UPLOADED") return "Uploaded";
  return status.replaceAll("_", " ").toLowerCase().replace(/(^|\s)\S/g, value => value.toUpperCase());
}

function jobForFile(file) {
  return currentJobs.find(job => job.source === file.key);
}

function reviewJobForFile(file) {
  return currentJobs.find(job => job.source === file.key && job.status === "AWAITING_APPROVAL");
}

function indexedDocumentForFile(file) {
  return currentDocuments.find(document => document.source === file.key);
}

function statusDetail(file, job) {
  const status = statusOf(file);
  switch (status) {
    case "UPLOADED":
      if (file.sizeBytes > maxIndexFileBytes) return "Too large to process (100 MiB maximum)";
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
      return `Retry ${job?.attemptCount || ""}/4 scheduled for ${due}`;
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

function filteredFiles() {
  const search = searchInput.value.trim().toLocaleLowerCase();
  const status = statusFilter.value;
  const type = typeFilter.value;
  return (currentStorage?.files || []).filter(file => {
    const fileStatus = statusOf(file);
    const matchesView = activeLibraryView === "all"
      || (activeLibraryView === "review" && fileStatus === "AWAITING_APPROVAL")
      || (activeLibraryView === "active" && activeStatuses.has(fileStatus))
      || (activeLibraryView === "indexed" && file.indexed);
    const matchesSearch = !search || file.filename.toLocaleLowerCase().includes(search);
    const matchesStatus = status === "all" || (status === "active"
      ? activeStatuses.has(fileStatus) : fileStatus === status);
    const matchesType = type === "all" || classifyFile(file) === type;
    return matchesView && matchesSearch && matchesStatus && matchesType;
  });
}

function renderStats(storage) {
  const files = storage?.files || [];
  const uploaded = files.filter(file => statusOf(file) === "UPLOADED").length;
  const screenable = files.filter(file => statusOf(file) === "UPLOADED" && canSubmitForScreening(file)).length;
  const active = files.filter(file => activeStatuses.has(statusOf(file))).length;
  const review = files.filter(file => statusOf(file) === "AWAITING_APPROVAL").length;
  const searchable = files.filter(file => file.indexed).length;
  for (const [id, count] of Object.entries({
    "workflow-uploaded": uploaded, "workflow-active": active,
    "workflow-review": review, "workflow-searchable": searchable
  })) document.getElementById(id).textContent = storage ? String(count) : "—";
  document.getElementById("workflow-next").textContent = !storage
    ? "Load a workspace to see the next step."
    : review ? "Next: open Needs review, inspect the evidence, and decide whether to approve."
    : screenable ? "Next: select supported uploaded files in the library and choose Screen selected."
    : active ? "Processing is in progress; refresh or wait for the next update."
    : searchable ? "Searchable files are ready to use in the Assistant."
    : files.length ? "Inspect file statuses in the library for available actions."
    : "Next: choose files to upload.";
  document.getElementById("total-count").textContent = storage ? String(files.length) : "—";
  document.getElementById("active-count").textContent =
    storage ? String(files.filter(file => activeStatuses.has(statusOf(file))).length) : "—";
  document.getElementById("approval-count").textContent =
    storage ? String(files.filter(file => statusOf(file) === "AWAITING_APPROVAL").length) : "—";
  document.getElementById("indexed-count").textContent =
    storage ? String(files.filter(file => file.indexed).length) : "—";
  document.getElementById("review-tab-count").textContent =
    storage ? String(files.filter(file => statusOf(file) === "AWAITING_APPROVAL").length) : "—";
  document.getElementById("active-tab-count").textContent =
    storage ? String(files.filter(file => activeStatuses.has(statusOf(file))).length) : "—";
  document.getElementById("indexed-tab-count").textContent =
    storage ? String(files.filter(file => file.indexed).length) : "—";
  document.getElementById("s3-usage-label").textContent = storage
    ? `${formatBytes(storage.s3UsedBytes)} / 1 GB` : "—";
  document.getElementById("index-usage-label").textContent = storage
    ? `${formatBytes(storage.indexUsedBytes)} / 1 GB` : "—";
  document.getElementById("s3-usage-bar").value = storage?.s3UsedBytes || 0;
  document.getElementById("index-usage-bar").value = storage?.indexUsedBytes || 0;
}

function renderFiles() {
  const files = currentStorage?.files || [];
  const visibleFiles = filteredFiles();
  selectedKeys.forEach(key => {
    if (!files.some(file => file.key === key)) selectedKeys.delete(key);
  });
  fileRows.replaceChildren();
  document.getElementById("visible-count").textContent =
    visibleFiles.length === files.length
      ? `${files.length} file${files.length === 1 ? "" : "s"}`
      : `${visibleFiles.length} of ${files.length} files`;

  if (!visibleFiles.length) {
    const message = files.length
      ? "No files match these filters."
      : "No files yet. Upload a document, image, or supported audio/video file to get started.";
    fileRows.append(emptyRow(message));
  }

  for (const file of visibleFiles) {
    const status = statusOf(file);
    const job = jobForFile(file);
    const reviewJob = reviewJobForFile(file);
    const row = document.createElement("tr");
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
    selectCell.append(checkbox);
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
    badge.className = `status-badge status-${status.toLowerCase().replaceAll("_", "-")}`;
    badge.textContent = statusLabel(status, file.indexed);
    statusCell.append(badge);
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

    const actionsCell = document.createElement("td");
    actionsCell.className = "actions-cell";
    const actions = document.createElement("div");
    actions.className = "row-actions";
    actions.append(makeButton("Details", "row-action", () => selectFile(file.key)));
    if (canSubmitForScreening(file)) {
      const busy = activeStatuses.has(status) || status === "AWAITING_APPROVAL";
      const indexLabel = status === "FAILED" || status === "DEAD_LETTER" || status === "CANCELLED"
        ? "Try again" : file.indexed ? "Re-screen" : "Screen";
      actions.append(makeButton(indexLabel, "row-action primary-action",
        () => submitForScreening(file), busy || bulkInProgress, busy ? "Wait for the current review or job to finish" : ""));
    }
    actionsCell.append(actions);
    row.append(actionsCell);
    fileRows.append(row);
  }
  updateSelectedControls(visibleFiles);
  if (selectedFileKey && files.some(file => file.key === selectedFileKey)) {
    renderDetail(files.find(file => file.key === selectedFileKey));
  } else if (selectedFileKey) {
    selectedFileKey = undefined;
    renderDetail(null);
  }
  updateCompareOptions(files);
}

function renderDetail(file) {
  const empty = document.getElementById("detail-empty");
  const content = document.getElementById("detail-content");
  content.replaceChildren();
  if (!file) {
    empty.hidden = false;
    content.hidden = true;
    return;
  }
  empty.hidden = true;
  content.hidden = false;

  const status = statusOf(file);
  const job = jobForFile(file);
  const reviewJob = reviewJobForFile(file);
  const indexedDocument = indexedDocumentForFile(file);
  const header = document.createElement("div");
  header.className = "detail-header";
  const top = document.createElement("div");
  top.className = "detail-header-top";
  const title = document.createElement("h2");
  title.id = "detail-heading";
  title.textContent = file.filename;
  const badge = document.createElement("span");
  badge.className = `status-badge status-${status.toLowerCase().replaceAll("_", "-")}`;
  badge.textContent = statusLabel(status, file.indexed);
  top.append(title, badge);
  const type = document.createElement("p");
  type.className = "detail-type";
  type.textContent = `${fileTypeLabel(file)} · ${formatBytes(file.sizeBytes)} · ${formatBytes(file.indexedBytes)} indexed`;
  header.append(top, type);
  content.append(header);

  const actionsSection = detailSection("Available actions");
  const actions = document.createElement("div");
  actions.className = "detail-actions";
  if (canSubmitForScreening(file)
      && !activeStatuses.has(status) && status !== "AWAITING_APPROVAL") {
    const label = status === "FAILED" || status === "DEAD_LETTER"
      ? "Try again" : file.indexed ? "Re-screen and re-index" : "Screen and request approval";
    actions.append(makeButton(label, "row-action primary-action", () => submitForScreening(file)));
  }
  if (reviewJob) {
    actions.append(
      makeButton("Approve and index", "row-action primary-action",
        () => reviewJobAction(reviewJob, "approve")),
      makeButton("Reject", "row-action danger-action",
        () => reviewJobAction(reviewJob, "reject"))
    );
  }
  if (documentExtensions.has(extensionOf(file.filename)) && file.sizeBytes <= maxIndexFileBytes) {
    actions.append(makeButton("Extract invoice data", "row-action",
      () => extractInvoice(file), activeStatuses.has(status)));
  }
  const canDelete = !activeStatuses.has(status) && status !== "AWAITING_APPROVAL";
  actions.append(makeButton("Delete file", "row-action danger-action",
    () => deleteFile(file), !canDelete,
    canDelete ? "Delete the original and its indexed data" : "Finish or reject the active job before deleting"));
  actionsSection.append(actions);
  content.append(actionsSection);

  const capabilitySection = detailSection("What you can do with this file");
  capabilitySection.append(renderCapabilities(file));
  content.append(capabilitySection);

  const findingsSection = detailSection("Screening and review");
  findingsSection.append(renderScreening(job));
  content.append(findingsSection);

  const previewSection = detailSection("Searchable text");
  if (indexedDocument) {
    const statistics = document.createElement("p");
    statistics.setAttribute("role", "status");
    const statisticsButton = makeButton("Load document statistics", "row-action", async () => {
      statisticsButton.disabled = true;
      statistics.textContent = "Loading document statistics...";
      try {
        const result = await apiRequest(`/api/documents/${encodeURIComponent(indexedDocument.id)}/statistics`);
        const layoutAvailable = result.physicalPages != null || result.slideCount != null
          || result.detectedPictures != null || result.detectedTables != null;
        statistics.textContent = result.available || layoutAvailable
          ? (result.available
            ? `${result.words} words · ${result.letters} letters · ${result.characters} characters. `
              + "Text counts use approved extracted text; formatting and OCR affect the result. "
            : "Text counts are unavailable. ")
            + `PDF pages reported by converter: ${result.physicalPages ?? "unknown"} · `
            + `Presentation slides reported by converter: ${result.slideCount ?? "unknown"} · `
            + `Detected pictures: ${result.detectedPictures ?? "unknown"} · `
            + `Detected tables: ${result.detectedTables ?? "unknown"}. `
            + "Pictures and tables are converter detections, not necessarily every graphic or table."
          : "Statistics are unavailable for this indexed document.";
      } catch (error) {
        statistics.textContent = `Could not load document statistics: ${error.message}`;
      } finally {
        statisticsButton.disabled = false;
      }
    });
    previewSection.append(statisticsButton, statistics);
    const toolbar = document.createElement("div");
    toolbar.className = "preview-toolbar";
    const position = document.createElement("span");
    position.textContent = previewText === undefined
      ? `${indexedDocument.chunks} indexed chunk${indexedDocument.chunks === 1 ? "" : "s"}`
      : `Chunk ${selectedChunk + 1} of ${indexedDocument.chunks}`;
    const controls = document.createElement("div");
    controls.className = "detail-actions";
    controls.append(makeButton("Load text", "row-action", () => loadTextChunk(file, indexedDocument, 0)));
    if (previewText !== undefined && indexedDocument.chunks > 1) {
      controls.append(makeButton("Previous", "row-action",
        () => loadTextChunk(file, indexedDocument, Math.max(0, selectedChunk - 1)), selectedChunk === 0));
      controls.append(makeButton("Next", "row-action",
        () => loadTextChunk(file, indexedDocument, Math.min(indexedDocument.chunks - 1, selectedChunk + 1)),
        selectedChunk >= indexedDocument.chunks - 1));
    }
    toolbar.append(position, controls);
    previewSection.append(toolbar);
    if (previewText !== undefined) {
      const preview = document.createElement("pre");
      preview.className = "preview-text";
      preview.textContent = previewText;
      previewSection.append(preview);
    } else {
      const note = document.createElement("p");
      note.textContent = "Load an indexed text chunk to inspect the text currently available to search.";
      previewSection.append(note);
    }
  } else {
    const note = document.createElement("p");
    note.textContent = "Searchable text appears here after screening, approval, and indexing. Original file preview and playback are not yet available in this library.";
    previewSection.append(note);
  }
  content.append(previewSection);

  const activitySection = detailSection("Latest activity");
  activitySection.append(renderActivity(file, job));
  content.append(activitySection);

  if (invoiceResult && invoiceResult.key === file.key) {
    const invoiceSection = detailSection("Invoice extraction result");
    invoiceSection.append(renderInvoiceResult(invoiceResult.result));
    content.append(invoiceSection);
  }
}

function detailSection(title) {
  const section = document.createElement("section");
  section.className = "detail-section";
  const heading = document.createElement("h3");
  heading.textContent = title;
  section.append(heading);
  return section;
}

function renderCapabilities(file) {
  const list = document.createElement("p");
  const type = classifyFile(file);
  if (type === "document") {
    list.textContent = "Text extraction and document screening are available. PDF, Office, and image files are parsed locally by Docling. You can compare documents or extract invoice fields.";
  } else if (type === "image") {
    list.textContent = "Docling locally extracts text from images. Screening and your approval are required before indexing.";
  } else if (type === "audio" || type === "video") {
    list.textContent = file.indexable
      ? "This media can be transcribed, screened, and indexed after your approval. The original media sent for Whisper transcription is not redacted."
      : "This media format is supported by the upload flow, but transcription is unavailable with the current provider configuration.";
  } else {
    list.textContent = "This file is stored, but its format is not supported for text extraction or indexing.";
  }
  return list;
}

function parsedFindings(job) {
  if (!job?.reviewFindings) return [];
  try {
    const findings = typeof job.reviewFindings === "string"
      ? JSON.parse(job.reviewFindings) : job.reviewFindings;
    return Array.isArray(findings) ? findings : [];
  } catch {
    return null;
  }
}

function renderScreening(job) {
  const wrapper = document.createElement("div");
  if (!job?.screenedAt) {
    const note = document.createElement("p");
    note.textContent = "Screening has not completed for this file.";
    wrapper.append(note);
    return wrapper;
  }
  const findings = parsedFindings(job);
  if (findings === null) {
    const note = document.createElement("p");
    note.textContent = "Screening details could not be read. Do not approve this item until you can inspect the findings.";
    wrapper.append(note);
    return wrapper;
  }
  if (!findings.length) {
    const note = document.createElement("p");
    note.className = "no-findings";
    note.textContent = "No specific indicators were cited. This is not a finding that the document is safe; inspect the original and verify important claims independently.";
    wrapper.append(note);
    return wrapper;
  }
  const list = document.createElement("ul");
  list.className = "detail-finding-list";
  for (const finding of findings) {
    const item = document.createElement("li");
    item.className = "detail-finding";
    const category = document.createElement("strong");
    category.textContent = `${finding.category || "Review indicator"} · ${finding.location || "Location unavailable"}`;
    const evidence = document.createElement("p");
    evidence.textContent = `“${finding.evidence || "No quoted evidence"}”`;
    const uncertainty = document.createElement("small");
    uncertainty.textContent = `Uncertainty / missing information: ${finding.uncertainty || "Not specified"}`;
    item.append(category, evidence, uncertainty);
    list.append(item);
  }
  wrapper.append(list);
  const caution = document.createElement("p");
  caution.className = "privacy-note";
  caution.textContent = "These are model-generated review cues, not a fraud or safety verdict.";
  wrapper.append(caution);
  return wrapper;
}

function renderActivity(file, job) {
  const wrapper = document.createElement("div");
  const status = document.createElement("p");
  status.textContent = statusDetail(file, job);
  wrapper.append(status);
  if ((statusOf(file) === "FAILED" || statusOf(file) === "DEAD_LETTER") && file.errorMessage) {
    const error = document.createElement("p");
    error.className = "file-error";
    error.textContent = file.errorMessage;
    wrapper.append(error);
  }
  const events = [
    ["Uploaded", file.uploadedAt],
    ["Screened", job?.screenedAt],
    ["Reviewed", job?.reviewedAt],
    ["Indexed", job?.indexedAt]
  ].filter(([, timestamp]) => timestamp);
  if (events.length) {
    const list = document.createElement("p");
    list.textContent = events.map(([label, timestamp]) =>
      `${label}: ${new Date(timestamp).toLocaleString()}`).join(" · ");
    wrapper.append(list);
  }
  if (job?.attemptCount > 0) {
    const attempts = document.createElement("p");
    attempts.textContent = `Processing attempt ${job.attemptCount} of 4`;
    wrapper.append(attempts);
  }
  return wrapper;
}

async function loadTextChunk(file, indexedDocument, chunk) {
  try {
    showNotice("Loading indexed text…");
    const query = new URLSearchParams({ chunk: String(chunk) });
    const response = await apiRequest(
      `/api/documents/${encodeURIComponent(indexedDocument.id)}/content?${query}`);
    if (selectedFileKey !== file.key) return;
    selectedChunk = chunk;
    previewText = response.text;
    renderDetail(file);
    showNotice(`Loaded indexed text from ${file.filename}.`);
  } catch (error) {
    handleActionError(error);
  }
}

function renderInvoiceResult(result) {
  const list = document.createElement("ul");
  list.className = "invoice-fields";
  const fields = [
    ["Supplier", result.supplier],
    ["Invoice number", result.invoiceNumber],
    ["Invoice date", result.invoiceDate],
    ["Due date", result.dueDate],
    ["Currency", result.currency],
    ["Total", result.total]
  ];
  for (const [label, field] of fields) {
    const item = document.createElement("li");
    const title = document.createElement("strong");
    title.textContent = label;
    const value = document.createElement("span");
    value.textContent = field?.value ?? "Not found";
    item.append(title, value);
    if (field?.evidence) {
      const evidence = document.createElement("small");
      evidence.textContent = `Evidence: “${field.evidence}”`;
      item.append(evidence);
    }
    list.append(item);
  }
  for (const issue of result.validationIssues || []) {
    const item = document.createElement("li");
    item.className = "invoice-issue";
    item.textContent = `${issue.field}: ${issue.message}`;
    list.append(item);
  }
  return list;
}

function selectFile(key) {
  selectedFileKey = key;
  selectedChunk = 0;
  previewText = undefined;
  invoiceResult = undefined;
  renderFiles();
  document.getElementById("detail-panel").scrollIntoView({ behavior: "smooth", block: "nearest" });
}

async function submitForScreening(file) {
  if (bulkInProgress) return;
  try {
    showNotice(`Submitting ${file.filename} for screening…`);
    await apiRequest("/api/indexing-jobs/s3", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ key: file.key })
    });
    showNotice(`${file.filename} was submitted. Review it after screening completes.`);
    await refreshData();
  } catch (error) {
    handleActionError(error);
  }
}

async function reviewJobAction(job, action) {
  if (bulkInProgress) return;
  const isReject = action === "reject";
  if (isReject && !window.confirm("Reject this file? Its extracted text will be discarded and not indexed.")) return;
  try {
    showNotice(isReject ? "Rejecting file…" : "Approving file for indexing…");
    await apiRequest(`/api/indexing-jobs/${encodeURIComponent(job.id)}/${action}`, { method: "POST" });
    showNotice(isReject ? "File rejected; it was not indexed." : "Approved. Indexing has started.");
    await refreshData();
  } catch (error) {
    handleActionError(error);
  }
}

async function extractInvoice(file) {
  try {
    showNotice(`Extracting invoice fields from ${file.filename}…`);
    const result = await apiRequest("/api/documents/extract-invoice", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ key: file.key })
    });
    invoiceResult = { key: file.key, result };
    selectedFileKey = file.key;
    selectedChunk = 0;
    previewText = undefined;
    renderDetail(file);
    showNotice("Invoice fields extracted. Check the evidence and validation notes before using them.");
  } catch (error) {
    handleActionError(error);
  }
}

async function deleteFile(file) {
  if (!window.confirm(`Delete "${file.filename}" from storage and remove its indexed data? This cannot be undone.`)) return;
  try {
    await apiRequest(`/api/uploads?${new URLSearchParams({ key: file.key })}`, { method: "DELETE" });
    selectedKeys.delete(file.key);
    if (selectedFileKey === file.key) {
      selectedFileKey = undefined;
      invoiceResult = undefined;
      previewText = undefined;
    }
    showNotice(`${file.filename} was deleted.`);
    await refreshData();
  } catch (error) {
    handleActionError(error);
  }
}

function updateCompareOptions(files) {
  const eligible = files.filter(file =>
    documentExtensions.has(extensionOf(file.filename)) && file.sizeBytes <= maxIndexFileBytes);
  const first = document.getElementById("compare-first");
  const second = document.getElementById("compare-second");
  for (const [select, label] of [[first, "Choose first document…"], [second, "Choose second document…"]]) {
    const selected = select.value;
    select.replaceChildren(new Option(label, ""));
    for (const file of eligible) select.add(new Option(file.filename, file.key));
    if (eligible.some(file => file.key === selected)) select.value = selected;
  }
  document.getElementById("compare-button").disabled = !isAuthenticated || eligible.length < 2;
}

function renderComparison(result) {
  const host = document.getElementById("compare-results");
  host.replaceChildren();
  const columns = [
    ["Only in first document", result.removedParagraphs],
    ["Only in second document", result.addedParagraphs]
  ];
  const grid = document.createElement("div");
  grid.className = "compare-results";
  for (const [label, paragraphs] of columns) {
    const section = document.createElement("section");
    section.className = "compare-column";
    const heading = document.createElement("h3");
    heading.textContent = label;
    section.append(heading);
    if (!paragraphs.length) {
      const empty = document.createElement("p");
      empty.textContent = "No unique paragraphs found.";
      section.append(empty);
    } else {
      const list = document.createElement("ul");
      for (const paragraph of paragraphs) {
        const item = document.createElement("li");
        item.textContent = paragraph;
        list.append(item);
      }
      section.append(list);
    }
    grid.append(section);
  }
  host.append(grid);
}

async function compareDocuments() {
  const firstKey = document.getElementById("compare-first").value;
  const secondKey = document.getElementById("compare-second").value;
  if (!firstKey || !secondKey || firstKey === secondKey) {
    showNotice("Choose two different documents to compare.", true);
    return;
  }
  const button = document.getElementById("compare-button");
  button.disabled = true;
  button.textContent = "Comparing…";
  try {
    const result = await apiRequest("/api/documents/compare", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ firstKey, secondKey })
    });
    renderComparison(result);
    showNotice("Comparison complete. Differences are exact paragraph matches, not a semantic review.");
  } catch (error) {
    handleActionError(error);
  } finally {
    button.textContent = "Compare";
    button.disabled = !isAuthenticated
      || document.getElementById("compare-first").value === ""
      || document.getElementById("compare-second").value === "";
  }
}

function renderUploadQueue() {
  const queue = document.getElementById("upload-queue");
  const uploadProgress = document.getElementById("upload-progress");
  const uploadPanel = document.getElementById("upload-panel");
  const list = document.getElementById("upload-list");
  const selected = Array.from(document.getElementById("file-input").files || []);
  const folderFiles = Array.from(document.getElementById("folder-input").files || []);
  const files = folderFiles.length ? folderFiles : selected;
  list.replaceChildren();
  for (const file of files) {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.textContent = file.webkitRelativePath || file.name;
    const size = document.createElement("span");
    size.textContent = file.size > maxIndexFileBytes
      ? `${formatBytes(file.size)} · over limit` : formatBytes(file.size);
    item.append(name, size);
    list.append(item);
  }
  queue.hidden = files.length === 0;
  document.getElementById("queue-count").textContent =
    `${files.length} file${files.length === 1 ? "" : "s"} selected`;
  const totalBytes = files.reduce((total, file) => total + file.size, 0);
  const batchTooLarge = totalBytes > maxUploadBatchBytes;
  const tooManyFiles = files.length > maxUploadBatchFiles;
  const uploadableBytes = files.filter(file => file.size <= maxIndexFileBytes)
    .reduce((total, file) => total + file.size, 0);
  const quotaExceeded = currentStorage
    && currentStorage.s3UsedBytes + uploadableBytes > currentStorage.s3LimitBytes;
  const oversizedCount = files.filter(file => file.size > maxIndexFileBytes).length;
  const canUpload = files.length > 0 && !oversizedCount && !tooManyFiles && !batchTooLarge
    && !quotaExceeded && !isUploading && isAuthenticated;
  const button = document.getElementById("upload-button");
  uploadProgress.hidden = !isUploading;
  uploadPanel.setAttribute("aria-busy", String(isUploading));
  button.disabled = !canUpload;
  button.textContent = isUploading ? "Uploading…" : quotaExceeded ? "Over storage limit"
    : tooManyFiles ? "Select at most 100 files"
      : batchTooLarge ? "Batch exceeds 500 MiB"
        : oversizedCount ? `${oversizedCount} file(s) exceed 100 MiB`
          : `Upload ${files.length} file${files.length === 1 ? "" : "s"}`;
}

async function uploadSelectedFiles() {
  const fileInput = document.getElementById("file-input");
  const folderInput = document.getElementById("folder-input");
  const files = Array.from(folderInput.files || []).length
    ? Array.from(folderInput.files) : Array.from(fileInput.files || []);
  if (!files.length || files.length > maxUploadBatchFiles || isUploading
      || files.some(file => file.size > maxIndexFileBytes)
      || files.reduce((total, file) => total + file.size, 0) > maxUploadBatchBytes) return;
  isUploading = true;
  renderUploadQueue();
  showNotice(`Uploading ${files.length} files (${formatBytes(files.reduce((total, file) => total + file.size, 0))})…`);
  try {
    const form = new FormData();
    for (const file of files) {
      form.append("files", file);
      form.append("relativePaths", file.webkitRelativePath || "");
    }
    await apiRequest("/api/uploads/batch", {
      method: "POST",
      headers: { "Idempotency-Key": crypto.randomUUID() },
      body: form
    });
    fileInput.value = "";
    folderInput.value = "";
    showNotice(`${files.length} file${files.length === 1 ? "" : "s"} uploaded. Choose “Screen” on a supported file to start review.`);
    await refreshData();
  } catch (error) {
    if (error.status === 401) {
      isUploading = false;
      showAuthenticationRequired();
      return;
    }
    showNotice(`Upload batch failed: ${error.message}. Refresh the library to confirm the result.`, true);
  } finally {
    isUploading = false;
    renderUploadQueue();
  }
}

async function bulkSubmit() {
  if (bulkInProgress) return;
  const files = currentStorage?.files.filter(file => selectedKeys.has(file.key)
    && canSubmitForScreening(file)
    && !activeStatuses.has(statusOf(file)) && statusOf(file) !== "AWAITING_APPROVAL") || [];
  if (!files.length) return;
  if (!window.confirm(`Submit ${files.length} selected file${files.length === 1 ? "" : "s"} for screening? Each will need your approval before indexing.`)) return;
  const failures = [];
  let submitted = 0;
  beginBulk();
  try {
  for (const file of files) {
    if (bulkController.signal.aborted) break;
    showNotice(`Submitting ${submitted + failures.length + 1} of ${files.length} for screening…`);
    try {
      bulkAttempted.add(file.key);
      const job = await apiRequest("/api/indexing-jobs/s3", {
        method: "POST",
        signal: bulkController.signal,
        headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ key: file.key })
      });
      bulkJobs.set(file.key, job);
      submitted++;
    } catch (error) {
      if (bulkController.signal.aborted) break;
      failures.push(`${file.filename}: ${error.message}`);
      if (error.status === 401) { showAuthenticationRequired(); break; }
    }
  }
  if (!bulkController.signal.aborted) {
  await refreshData();
  if (isAuthenticated) showNotice(failures.length
    ? `${submitted} submitted; ${failures.length} failed. ${failures.slice(0, 3).join(" · ")}`
    : `${submitted} file${submitted === 1 ? "" : "s"} submitted for screening.`, failures.length > 0);
  }
  } finally {
    await finishBulk(files);
  }
}

function reviewBulkApproval() {
  if (bulkInProgress) return;
  const files = currentStorage?.files.filter(file => selectedKeys.has(file.key)) || [];
  const eligible = files.filter(file => approvableJob(file));
  if (!eligible.length) return;
  pendingBulkApproval = { workspaceId: activeWorkspaceId,
    jobs: eligible.map(file => ({ file, job: approvableJob(file) })) };
  const results = document.getElementById("bulk-review-results");
  results.replaceChildren();
  const summary = document.createElement("p");
  summary.textContent = `${eligible.length} ready for approval; ${files.length - eligible.length} selected files skipped (not ready or screening unreadable).`;
  results.append(summary);
  for (const { file, job } of pendingBulkApproval.jobs) {
    const article = document.createElement("article");
    const heading = document.createElement("h3");
    heading.textContent = file.filename;
    article.append(heading, renderScreening(job));
    results.append(article);
  }
  document.getElementById("bulk-review-confirmation").checked = false;
  document.getElementById("bulk-review-submit").disabled = true;
  document.getElementById("bulk-review-dialog").showModal();
}

async function approveBulkReviewed() {
  if (bulkInProgress || !pendingBulkApproval
      || !document.getElementById("bulk-review-confirmation").checked) return;
  const batch = pendingBulkApproval;
  pendingBulkApproval = undefined;
  document.getElementById("bulk-review-dialog").close();
  if (batch.workspaceId !== activeWorkspaceId) {
    showNotice("Workspace changed. Select and review the files again.", true);
    return;
  }
  beginBulk();
  for (const { file, job } of batch.jobs) bulkJobs.set(file.key, job);
  let approved = 0;
  const failures = [];
  try {
    for (const { file, job } of batch.jobs) {
      if (bulkController.signal.aborted) break;
      showNotice(`Approving ${approved + failures.length + 1} of ${batch.jobs.length}…`);
      try {
        bulkAttempted.add(file.key);
        const updated = await apiRequest(`/api/indexing-jobs/${encodeURIComponent(job.id)}/approve`,
          { method: "POST", signal: bulkController.signal });
        bulkJobs.set(file.key, updated || job);
        selectedKeys.delete(file.key);
        approved++;
      } catch (error) {
        if (bulkController.signal.aborted) break;
        failures.push(`${file.filename}: ${error.message}`);
        if (error.status === 401) { showAuthenticationRequired(); break; }
      }
    }
    if (!bulkController.signal.aborted) {
      await refreshData();
      if (isAuthenticated) showNotice(`${approved} approved for indexing; ${failures.length} failed. ${failures.slice(0, 3).join(" · ")}`, failures.length > 0);
    }
  } finally {
    await finishBulk(batch.jobs.map(item => item.file));
  }
}

async function bulkDelete() {
  if (bulkInProgress) return;
  const files = currentStorage?.files.filter(file => selectedKeys.has(file.key)
    && !activeStatuses.has(statusOf(file)) && statusOf(file) !== "AWAITING_APPROVAL") || [];
  if (!files.length) return;
  if (!window.confirm(`Permanently delete ${files.length} selected file${files.length === 1 ? "" : "s"} and their indexed data?`)) return;
  let deleted = 0;
  const failures = [];
  for (const file of files) {
    try {
      await apiRequest(`/api/uploads?${new URLSearchParams({ key: file.key })}`, { method: "DELETE" });
      selectedKeys.delete(file.key);
      if (selectedFileKey === file.key) selectedFileKey = undefined;
      deleted++;
    } catch (error) {
      failures.push(`${file.filename}: ${error.message}`);
    }
  }
  showNotice(failures.length
    ? `${deleted} deleted; ${failures.length} failed. ${failures.slice(0, 3).join(" · ")}`
    : `${deleted} file${deleted === 1 ? "" : "s"} deleted.`);
  await refreshData();
}

function stopPolling() {
  if (refreshTimer) {
    window.clearTimeout(refreshTimer);
    refreshTimer = undefined;
  }
}

function schedulePolling() {
  stopPolling();
  if (!hasActiveJobs || !activeWorkspaceId || !isAuthenticated || document.visibilityState !== "visible") {
    return;
  }
  refreshTimer = window.setTimeout(() => {
    refreshTimer = undefined;
    if (document.visibilityState === "visible") {
      refreshData();
    }
  }, 3_000);
}

document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") {
    if (hasActiveJobs && activeWorkspaceId && isAuthenticated) {
      refreshData();
    }
  } else {
    stopPolling();
  }
});

async function refreshData() {
  if (!activeWorkspaceId || !isAuthenticated) return;
  if (refreshInProgress) {
    refreshPending = true;
    return;
  }
  refreshInProgress = true;
  const workspaceId = activeWorkspaceId;
  refreshButton.disabled = true;
  fileRows.setAttribute("aria-busy", "true");
  try {
    const [storage, jobs, documents] = await Promise.all([
      apiRequest("/api/storage"),
      apiRequest("/api/indexing-jobs"),
      apiRequest("/api/documents")
    ]);
    if (workspaceId !== activeWorkspaceId) return;
    currentStorage = storage;
    currentJobs = jobs;
    currentDocuments = documents;
    renderStats(storage);
    renderFiles();
    await refreshBudget();
    document.getElementById("folder-button").disabled = !isAuthenticated;
    lastUpdated.textContent = `Updated ${new Date().toLocaleTimeString()}`;
    actionPanel.hidden = true;
    showNotice(`${storage.files.length} file${storage.files.length === 1 ? "" : "s"} in this workspace.`);
    hasActiveJobs = storage.files.some(file => activeStatuses.has(statusOf(file)));
    if (hasActiveJobs) {
      schedulePolling();
    } else {
      stopPolling();
    }
  } catch (error) {
    if (workspaceId === activeWorkspaceId) {
      if (error.status === 401) showAuthenticationRequired();
      else showLoadError(error);
    }
  } finally {
    refreshInProgress = false;
    fileRows.setAttribute("aria-busy", "false");
    refreshButton.disabled = !activeWorkspaceId || !isAuthenticated;
    if (refreshPending) {
      refreshPending = false;
      refreshData();
    }
  }
}

async function loadWorkspaces() {
  fileRows.setAttribute("aria-busy", "true");
  showNotice("Loading your workspaces…");
  try {
    const workspaces = await apiRequest("/api/workspaces");
    if (!workspaces.length) throw new Error("No workspace is assigned to this account.");
    workspaceSelect.replaceChildren();
    for (const workspace of workspaces) {
      workspaceSelect.add(new Option(workspace.name, workspace.id));
    }
    if (!workspaces.some(workspace => workspace.id === activeWorkspaceId)) {
      activeWorkspaceId = workspaces[0].id;
    }
    workspaceSelect.value = activeWorkspaceId;
    sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
    isAuthenticated = true;
    const user = await apiRequest("/api/me");
    budgetAdmin = user.authorities.includes("ROLE_ADMIN");
    document.getElementById("budget-admin").hidden = !budgetAdmin;
    workspaceSelect.disabled = false;
    refreshButton.disabled = false;
    document.getElementById("file-input").disabled = false;
    document.getElementById("folder-button").disabled = false;
    await refreshData();
  } catch (error) {
    fileRows.setAttribute("aria-busy", "false");
    if (error.status === 401) {
      showAuthenticationRequired();
    } else {
      showLoadError(error);
      workspaceSelect.disabled = true;
      refreshButton.disabled = true;
      fileRows.replaceChildren(emptyRow("Workspace files could not be loaded."));
    }
  }
}

workspaceSelect.addEventListener("change", () => {
  activeWorkspaceId = workspaceSelect.value;
  sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
  currentStorage = undefined;
  currentJobs = [];
  currentDocuments = [];
  selectedKeys.clear();
  selectedFileKey = undefined;
  invoiceResult = undefined;
  previewText = undefined;
  stopPolling();
  renderStats(null);
  renderDetail(null);
  fileRows.replaceChildren(emptyRow("Loading files…"));
  refreshData();
});
refreshButton.addEventListener("click", refreshData);
retryButton.addEventListener("click", loadWorkspaces);
searchInput.addEventListener("input", renderFiles);
statusFilter.addEventListener("change", () => {
  activeLibraryView = "all";
  document.querySelectorAll("[data-library-view]").forEach(tab => {
    const selected = tab.dataset.libraryView === activeLibraryView;
    tab.classList.toggle("is-active", selected);
    tab.setAttribute("aria-pressed", String(selected));
  });
  renderFiles();
});
typeFilter.addEventListener("change", renderFiles);
document.querySelectorAll("[data-library-view]").forEach(button => {
  button.addEventListener("click", () => {
    activeLibraryView = button.dataset.libraryView;
    statusFilter.value = "all";
    document.querySelectorAll("[data-library-view]").forEach(tab => {
      const selected = tab === button;
      tab.classList.toggle("is-active", selected);
      tab.setAttribute("aria-pressed", String(selected));
    });
    renderFiles();
  });
});
document.getElementById("select-all").addEventListener("change", event => {
  for (const file of filteredFiles()) {
    if (event.target.checked) selectedKeys.add(file.key);
    else selectedKeys.delete(file.key);
  }
  renderFiles();
});
document.getElementById("bulk-index-button").addEventListener("click", bulkSubmit);
document.getElementById("bulk-stop-button").addEventListener("click", () => stopSelected().catch(handleActionError));
document.getElementById("bulk-approve-button").addEventListener("click", reviewBulkApproval);
document.getElementById("bulk-review-confirmation").addEventListener("change", event => {
  document.getElementById("bulk-review-submit").disabled = !event.target.checked;
});
document.getElementById("bulk-review-cancel").addEventListener("click", () => {
  pendingBulkApproval = undefined;
  document.getElementById("bulk-review-dialog").close();
});
document.getElementById("bulk-review-submit").addEventListener("click", () => approveBulkReviewed().catch(handleActionError));
document.getElementById("bulk-delete-button").addEventListener("click", bulkDelete);
document.getElementById("compare-button").addEventListener("click", compareDocuments);
document.getElementById("compare-first").addEventListener("change", () => {
  document.getElementById("compare-button").disabled =
    !document.getElementById("compare-first").value || !document.getElementById("compare-second").value;
});
document.getElementById("compare-second").addEventListener("change", () => {
  document.getElementById("compare-button").disabled =
    !document.getElementById("compare-first").value || !document.getElementById("compare-second").value;
});
document.getElementById("file-input").addEventListener("change", event => {
  document.getElementById("folder-input").value = "";
  renderUploadQueue();
});
document.getElementById("folder-input").addEventListener("change", renderUploadQueue);
document.getElementById("folder-button").addEventListener("click", () =>
  document.getElementById("folder-input").click());
document.getElementById("clear-queue-button").addEventListener("click", () => {
  document.getElementById("file-input").value = "";
  document.getElementById("folder-input").value = "";
  renderUploadQueue();
});
document.getElementById("upload-button").addEventListener("click", uploadSelectedFiles);
const dropZone = document.getElementById("drop-zone");
for (const eventName of ["dragenter", "dragover"]) {
  dropZone.addEventListener(eventName, event => {
    event.preventDefault();
    dropZone.classList.add("dragging");
  });
}
for (const eventName of ["dragleave", "drop"]) {
  dropZone.addEventListener(eventName, event => {
    event.preventDefault();
    dropZone.classList.remove("dragging");
  });
}
dropZone.addEventListener("drop", event => {
  if (!isAuthenticated || !event.dataTransfer.files.length) return;
  const input = document.getElementById("file-input");
  input.files = event.dataTransfer.files;
  document.getElementById("folder-input").value = "";
  renderUploadQueue();
});

renderUploadQueue();
loadWorkspaces();
