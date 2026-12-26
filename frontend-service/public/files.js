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
const accountName = document.getElementById("account-name");
const loginLink = document.getElementById("login-link");
const logoutButton = document.getElementById("logout-button");
const bulkToolbar = document.getElementById("bulk-toolbar");
const libraryLayout = document.querySelector(".library-layout");
const mainContent = document.querySelector("main");
const returnToApprovals = document.getElementById("return-to-approvals");
const filesHeading = document.getElementById("files-heading");
const mobileReviewMedia = window.matchMedia("(max-width: 760px)");
const selectedKeys = new Set();
const activeStatuses = new Set(["QUEUED", "PROCESSING", "RETRY_WAIT"]);
// Fallbacks until /api/limits answers; the server sends the real values (indexFileBytes, maxAttempts).
let maxIndexFileBytes = 50 * 1024 * 1024;
let maxProcessingAttempts = 4;
let maxUploadFileBytes = maxIndexFileBytes;
let maxUploadBatchFiles = 50;
let maxUploadBatchBytes = 250 * 1024 * 1024;
const storageLimitBytes = 1_000_000_000;
const stageLabels = {
  QUEUED: "Waiting to start",
  READING: "Extracting text with Docling",
  SCANNING: "Scanning for malware (ClamAV)",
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
const documentExtensions = new Set(["txt", "md", "csv", "pdf", "docx", "pptx", "xlsx", "epub", "rtf", "html", "htm", "json"]);
const imageExtensions = new Set(["png", "jpg", "jpeg"]);
const audioExtensions = new Set(["aac", "flac", "m4a", "mp3", "ogg", "opus", "wav", "wma"]);
const videoExtensions = new Set(["mp4", "webm"]);
let activeWorkspaceId = sessionStorage.getItem("rag-workspace-id");
let currentStorage;
let currentJobs = [];
let currentDocuments = [];
let refreshTimer;
let refreshInProgress = false;
// A refresh belongs to the workspace it started in. Switching workspace supersedes a slow one: its late answer is
// dropped and it must not clear the state of the refresh that replaced it.
let refreshRun = 0;
let refreshWorkspaceId = null;
let refreshPending = false;
let hasActiveJobs = false;
let isAuthenticated = false;
let isUploading = false;
let selectedFileKey;
let selectedChunk = 0;
let previewText;
let activeLibraryView = "needs-you";
let defaultLibraryView = true;
let bulkInProgress = false;
let pendingBulkApproval;
let bulkController;
let bulkStopping = false;
let bulkJobs = new Map();
let bulkAttempted = new Set();

function showNotice(message, isError = false) {
  pageStatus.textContent = message;
  pageStatus.classList.toggle("error", isError);
  pageStatus.classList.remove("is-idle");
  // The page behind an open dialog cannot be read, so the dialog repeats the message.
  const dialogStatus = document.getElementById("add-files-status");
  dialogStatus.textContent = addFilesIsDialog() ? message : "";
  dialogStatus.classList.toggle("error", isError);
}

function askAboutFile(file) {
  if (!activeWorkspaceId || !file?.indexed) return;
  sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
  sessionStorage.setItem("rag-pending-source-selection", JSON.stringify({ workspaceId: activeWorkspaceId, key: file.key }));
  window.location.assign("/assistant");
}

let uploadAnchorHandled = false;

// An empty library shows the "Add files" panel in the page; otherwise it is a dialog.
function arrangeFilesLanding(storage = currentStorage) {
  const library = document.querySelector(".library-layout");
  const upload = document.getElementById("upload-panel");
  const usage = document.querySelector(".usage-grid");
  const uploadHeading = document.getElementById("upload-heading");
  const empty = Boolean(storage && storage.files.length === 0);
  mainContent.classList.toggle("is-empty-library", empty);
  library.hidden = empty;
  usage.hidden = empty;
  document.getElementById("add-files").hidden = empty;
  document.getElementById("library-description").textContent = empty
    ? "Add a document to begin. It will be screened and reviewed before it becomes searchable."
    : "Review what needs you first, then manage the rest of your files.";
  uploadHeading.textContent = empty ? "Add your first document" : "Add files";
  placeAfterActionPanel(empty ? [upload, library, usage] : [library, upload, usage]);
  if (empty !== upload.classList.contains("is-inline")) {
    const hadFocus = upload.contains(document.activeElement);
    if (upload.open) upload.close();
    upload.classList.toggle("is-inline", empty);
    if (empty) upload.setAttribute("open", "");
    else if (hadFocus) filesHeading.focus();
  }
  if (storage && addFilesTabFor(location.hash) && !uploadAnchorHandled) {
    uploadAnchorHandled = true;
    if (empty) {
      selectAddFilesTab(addFilesTabFor(location.hash));
      focusUploadAnchor(upload, uploadHeading, 60);
    } else {
      openAddFiles(addFilesTabFor(location.hash));
    }
  }
}

function addFilesTabFor(hash) {
  return { "#upload-panel": "upload", "#catalog-search": "catalog" }[hash];
}

function selectAddFilesTab(name) {
  const wanted = document.getElementById(`add-tab-${name}`);
  const chosen = wanted && !wanted.hidden ? name : "upload";
  for (const tab of document.querySelectorAll("#add-files-tabs [role=tab]")) {
    const selected = tab.id === `add-tab-${chosen}`;
    tab.setAttribute("aria-selected", String(selected));
    tab.tabIndex = selected ? 0 : -1;
    document.getElementById(tab.getAttribute("aria-controls")).hidden = !selected;
  }
}

function openAddFiles(tab = "upload") {
  const panel = document.getElementById("upload-panel");
  selectAddFilesTab(tab);
  if (!panel.open) {
    document.getElementById("add-files-status").textContent = "";
    panel.showModal();
  }
  document.getElementById("upload-heading").focus();
}

// In an empty library the panel is part of the page and the page's own status line is visible.
function addFilesIsDialog() {
  const panel = document.getElementById("upload-panel");
  return panel.open && !panel.classList.contains("is-inline");
}

function closeAddFiles() {
  if (addFilesIsDialog()) document.getElementById("upload-panel").close();
}

// A tab is offered only where this account and server can use it.
function offerAddFilesTab(name, offered) {
  const tab = document.getElementById(`add-tab-${name}`);
  tab.hidden = !offered;
  if (!offered && tab.getAttribute("aria-selected") === "true") selectAddFilesTab("upload");
}

// The heading may not take focus at once (the page can still be settling); try again on the next frames, but never
// take focus back from something the person has chosen in the meantime.
function focusUploadAnchor(upload, heading, framesLeft) {
  heading.focus({ preventScroll: true });
  if (document.activeElement === heading) {
    requestAnimationFrame(() => upload.scrollIntoView({ block: "start" }));
    keepUploadAnchorFocus(upload, heading);
    return;
  }
  if (framesLeft > 0) {
    requestAnimationFrame(() => {
      const current = document.activeElement;
      if (current && current !== document.body && current !== upload && current !== heading) return;
      focusUploadAnchor(upload, heading, framesLeft - 1);
    });
  }
}

// During fragment navigation Chromium can move focus back to the dialog or body after the
// first render. Stop restoring as soon as the user interacts, including before a queued frame.
function keepUploadAnchorFocus(upload, heading) {
  let restoresLeft = 3;
  const stop = () => {
    restoresLeft = 0;
    heading.removeEventListener("blur", onBlur);
    document.removeEventListener("pointerdown", stop, true);
    document.removeEventListener("keydown", stop, true);
  };
  const onBlur = () => requestAnimationFrame(() => {
    const current = document.activeElement;
    if (!restoresLeft || !upload.classList.contains("is-inline")) return;
    if (current !== document.body && current !== upload) return;
    restoresLeft -= 1;
    heading.focus({ preventScroll: true });
  });
  heading.addEventListener("blur", onBlur);
  document.addEventListener("pointerdown", stop, true);
  document.addEventListener("keydown", stop, true);
  setTimeout(stop, 2_000);
}

// Moving a node blurs whatever is focused inside it, and every refresh arranges the page again, so the sections
// are moved only when their order changes.
function placeAfterActionPanel(sections) {
  const inOrder = sections.every((section, index) =>
    section.previousElementSibling === (index === 0 ? actionPanel : sections[index - 1]));
  if (!inOrder) actionPanel.after(...sections);
}

function updateMobileReviewView() {
  const focused = mobileReviewMedia.matches && Boolean(selectedFileKey);
  libraryLayout.classList.toggle("is-focused-review", focused);
  mainContent.classList.toggle("is-mobile-file-review", focused);
  returnToApprovals.hidden = !focused;
}

function updateDefaultLibraryView() {
  if (!defaultLibraryView || !currentStorage) return;
  activeLibraryView = currentStorage.files.some(needsYou) ? "needs-you" : "all";
  document.querySelectorAll("[data-library-view]").forEach(tab => {
    const selected = tab.dataset.libraryView === activeLibraryView;
    tab.classList.toggle("is-active", selected);
    tab.setAttribute("aria-pressed", String(selected));
  });
  updateLibraryHeading(activeLibraryView);
}

function updateLibraryHeading(view) {
  document.getElementById("files-heading").textContent = ({
    all: "All files",
    "needs-you": "Needs you",
    active: "In progress",
    indexed: "Searchable",
    failed: "Failed"
  })[view] || "Filtered files";
}

async function apiRequest(path, options = {}) {
  const response = await RagApi.request(path, options, activeWorkspaceId);
  if (response.status === 204) return null;
  return RagApi.responseJson(response);
}

function handleActionError(error) {
  if (error.status === 401) {
    showAuthenticationRequired();
    return;
  }
  showNotice(error.message, true);
}

function showAuthenticationRequired() {
  closeAddFiles();
  configurePaperImport(null);
  configureCatalogSearch(false);
  stopPolling();
  isAuthenticated = false;
  accountName.textContent = "";
  loginLink.hidden = false;
  logoutButton.hidden = true;
  document.querySelectorAll("[data-full-access], [data-signed-in]").forEach(link => { link.hidden = true; });
  currentStorage = undefined;
  currentJobs = [];
  renderLiveProgress([]);
  currentDocuments = [];
  selectedKeys.clear();
  bulkToolbar.hidden = true;
  selectedFileKey = undefined;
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
  updateMobileReviewView();
}

// After a failed first load nothing is loading any more: replace the placeholders that would otherwise say
// "Loading…" for ever. Data that was already loaded stays as it is.
function markNotLoaded() {
  const placeholders = {
    "visible-count": "Not loaded",
    "upload-limits": "Upload limits not loaded"
  };
  for (const [id, text] of Object.entries(placeholders)) {
    const element = document.getElementById(id);
    if (element && /^Loading/.test(element.textContent.trim())) element.textContent = text;
  }
  if (workspaceSelect.options.length === 1 && /^Loading/.test(workspaceSelect.options[0].text)) {
    workspaceSelect.options[0].text = "Workspaces not loaded";
  }
  if (fileRows.querySelector(".empty-row")?.textContent.startsWith("Loading")) {
    fileRows.replaceChildren(emptyRow("Files not loaded."));
  }
}

function showLoadError(error) {
  if (!currentStorage) markNotLoaded();
  showNotice(`Could not load your library: ${error.message}`, true);
  actionHeading.textContent = "Your files could not be loaded";
  actionDescription.textContent = "Check your connection and retry. No files have been changed.";
  signInLink.hidden = true;
  retryButton.hidden = false;
  actionPanel.hidden = false;
}

function stopPolling() {
  if (refreshTimer) {
    window.clearTimeout(refreshTimer);
    refreshTimer = undefined;
  }
}

// After a failed request the next poll waits 2, 4, 8 ... up to 30 seconds; one success resets it.
let pollFailures = 0;

function schedulePolling() {
  stopPolling();
  // A hidden tab is asked rarely, and only while it has a result to announce.
  const hidden = document.visibilityState !== "visible";
  if (!hasActiveJobs || !activeWorkspaceId || !isAuthenticated || (hidden && !watchedWorkRemains())) {
    return;
  }
  refreshTimer = window.setTimeout(() => {
    refreshTimer = undefined;
    if (document.visibilityState === "visible" || watchedWorkRemains()) {
      pollJobs();
    }
  }, hidden ? 15_000 : Math.min(1_000 * 2 ** pollFailures, 30_000));
}

/** A failed refresh or poll is retried with backoff, so one network blip does not stop live progress. */
function pollFailed() {
  pollFailures += 1;
  schedulePolling();
}

// Storage and document lists only change when a job changes status, so a timer poll reads the (small) job
// list alone and does a full refresh when a job appears, disappears or changes status. Every Nth poll
// is a full refresh anyway, to pick up changes made elsewhere (another tab, a deleted file).
// A poll is a second apart while something runs, so thirty of them keep the full refresh at about every 30 seconds.
const fullRefreshEveryPolls = 30;
let pollsSinceFullRefresh = 0;

function jobStatusSignature(jobs) {
  return jobs.map(job => `${job.id ?? job.source}:${job.status}`).sort().join("|");
}

async function pollJobs() {
  if (!activeWorkspaceId || !isAuthenticated) return;
  if (refreshInProgress && refreshWorkspaceId === activeWorkspaceId) {
    refreshPending = true;
    return;
  }
  pollsSinceFullRefresh += 1;
  if (!currentStorage || pollsSinceFullRefresh >= fullRefreshEveryPolls) {
    refreshData();
    return;
  }
  const workspaceId = activeWorkspaceId;
  const run = ++refreshRun;
  refreshInProgress = true;
  refreshWorkspaceId = workspaceId;
  let needsFullRefresh = false;
  try {
    const jobs = await apiRequest("/api/indexing-jobs");
    if (workspaceId !== activeWorkspaceId) return;
    if (jobStatusSignature(jobs) !== jobStatusSignature(currentJobs)) {
      needsFullRefresh = true;
      return;
    }
    // Elapsed time and counts change on every poll; only a change in what the table shows rebuilds it.
    const changed = JSON.stringify(ProgressModel.withoutProgress(jobs))
      !== JSON.stringify(ProgressModel.withoutProgress(currentJobs));
    currentJobs = jobs;
    if (changed) renderFiles();
    renderLiveProgress(jobs);
    lastUpdated.textContent = `Updated ${new Date().toLocaleTimeString()}`;
    pollFailures = 0;
    schedulePolling();
  } catch (error) {
    if (workspaceId === activeWorkspaceId) {
      if (error.status === 401) showAuthenticationRequired();
      else {
        showLoadError(error);
        pollFailed();
      }
    }
  } finally {
    if (run !== refreshRun) return;
    refreshInProgress = false;
    if (needsFullRefresh || refreshPending) {
      refreshPending = false;
      refreshData();
    }
  }
}

document.addEventListener("visibilitychange", () => {
  if (document.visibilityState === "visible") {
    markTitle("");
    if (hasActiveJobs && activeWorkspaceId && isAuthenticated) {
      refreshData();
    }
  } else {
    schedulePolling();
  }
});

async function refreshData() {
  if (!activeWorkspaceId || !isAuthenticated) return;
  if (refreshInProgress && refreshWorkspaceId === activeWorkspaceId) {
    refreshPending = true;
    return;
  }
  const workspaceId = activeWorkspaceId;
  const run = ++refreshRun;
  refreshInProgress = true;
  refreshWorkspaceId = workspaceId;
  pollsSinceFullRefresh = 0;
  refreshButton.disabled = true;
  fileRows.setAttribute("aria-busy", "true");
  try {
    const [storage, jobs, documents] = await Promise.all([
      apiRequest("/api/storage"),
      apiRequest("/api/indexing-jobs"),
      apiRequest("/api/documents")
    ]);
    if (workspaceId !== activeWorkspaceId) return;
    // An unchanged poll must not rebuild the table: that would drop keyboard focus, scroll and open details.
    const unchanged = Boolean(currentStorage)
      && JSON.stringify([currentStorage, ProgressModel.withoutProgress(currentJobs), currentDocuments])
        === JSON.stringify([storage, ProgressModel.withoutProgress(jobs), documents]);
    currentStorage = storage;
    currentJobs = jobs;
    currentDocuments = documents;
    arrangeFilesLanding(storage);
    updateDefaultLibraryView();
    if (!unchanged) {
      renderStats(storage);
      renderFiles();
    }
    renderLiveProgress(jobs);
    updateMobileReviewView();
    document.getElementById("folder-button").disabled = !isAuthenticated;
    lastUpdated.textContent = `Updated ${new Date().toLocaleTimeString()}`;
    actionPanel.hidden = true;
    const finished = [screeningFinishedNotice(storage.files), indexingFinishedNotice(storage.files)]
      .filter(Boolean).join(" ");
    if (finished) markTitle(finished);
    showNotice(finished || `${storage.files.length} file${storage.files.length === 1 ? "" : "s"} in this workspace.`);
    pageStatus.classList.toggle("is-idle", !finished);
    hasActiveJobs = storage.files.some(file => activeStatuses.has(statusOf(file)));
    pollFailures = 0;
    if (hasActiveJobs) {
      schedulePolling();
    } else {
      stopPolling();
    }
  } catch (error) {
    if (workspaceId === activeWorkspaceId) {
      if (error.status === 401) showAuthenticationRequired();
      else {
        showLoadError(error);
        pollFailed();
      }
    }
  } finally {
    if (run !== refreshRun) return;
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
    const [workspaces, user, limits] = await Promise.all([
      apiRequest("/api/workspaces"),
      apiRequest("/api/me"),
      apiRequest("/api/limits")
    ]);
    if (Number.isFinite(limits.indexFileBytes) && limits.indexFileBytes > 0) maxIndexFileBytes = limits.indexFileBytes;
    if (Number.isInteger(limits.maxAttempts) && limits.maxAttempts > 0) maxProcessingAttempts = limits.maxAttempts;
    maxUploadFileBytes = limits.fileBytes;
    maxUploadBatchFiles = limits.batchFiles;
    maxUploadBatchBytes = limits.batchBytes;
    document.getElementById("upload-limits").textContent =
      `${formatBytes(maxUploadFileBytes)}/file · ${formatBytes(maxUploadBatchBytes)}/batch · ${maxUploadBatchFiles} files`;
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
    accountName.textContent = user.displayName || user.subject;
    accountName.title = accountName.textContent;
    loginLink.hidden = true;
    logoutButton.hidden = false;
    const fullAccess = Array.isArray(user.authorities) && user.authorities.includes("ROLE_FULL_ACCESS");
    document.querySelectorAll("[data-full-access]").forEach(link => { link.hidden = !fullAccess; });
    document.querySelectorAll("[data-signed-in]").forEach(link => { link.hidden = false; });
    // The Library is for every signed-in user; paper import stays with full access (the server enforces it too).
    configurePaperImport(fullAccess ? limits.paperImport : null);
    configureCatalogSearch(fullAccess && limits.catalogSearch === true);
    workspaceSelect.disabled = false;
    refreshButton.disabled = false;
    document.getElementById("file-input").disabled = false;
    document.getElementById("folder-button").disabled = false;
    document.getElementById("add-samples").disabled = false;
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
  resetShownFiles();
  closePassageSearch();
  activeWorkspaceId = workspaceSelect.value;
  sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
  currentStorage = undefined;
  arrangeFilesLanding();
  currentJobs = [];
  renderLiveProgress([]);
  currentDocuments = [];
  defaultLibraryView = true;
  activeLibraryView = "needs-you";
  selectedKeys.clear();
  forgetScreeningWatch();
  selectedFileKey = undefined;
  previewText = undefined;
  stopPolling();
  renderStats(null);
  renderDetail(null);
  updateMobileReviewView();
  fileRows.replaceChildren(emptyRow("Loading files…"));
  refreshData();
});
refreshButton.addEventListener("click", refreshData);
retryButton.addEventListener("click", loadWorkspaces);
searchInput.addEventListener("input", () => { resetShownFiles(); renderFiles(); });
searchInput.addEventListener("keydown", event => {
  if (event.key === "Enter" && searchInput.value.trim()) searchPassages();
});
document.getElementById("passage-search-button").addEventListener("click", searchPassages);
document.getElementById("passage-close").addEventListener("click", () => {
  closePassageSearch();
  searchInput.focus();
});
document.getElementById("add-samples").addEventListener("click", addSampleFiles);
statusFilter.addEventListener("change", () => {
  closePassageSearch();
  resetShownFiles();
  activeLibraryView = "all";
  defaultLibraryView = false;
  updateLibraryHeading(activeLibraryView);
  document.querySelectorAll("[data-library-view]").forEach(tab => {
    const selected = tab.dataset.libraryView === activeLibraryView;
    tab.classList.toggle("is-active", selected);
    tab.setAttribute("aria-pressed", String(selected));
  });
  renderFiles();
});
typeFilter.addEventListener("change", () => { closePassageSearch(); resetShownFiles(); renderFiles(); });
document.getElementById("sort-select").addEventListener("change", event => setLibrarySort(event.target.value));
document.querySelectorAll("[data-sort-toggle]").forEach(button => {
  button.addEventListener("click", () => toggleLibrarySort(button.dataset.sortToggle));
});
document.getElementById("export-csv").addEventListener("click", exportLibraryCsv);
document.getElementById("export-bibtex").addEventListener("click", exportLibraryBibtex);
document.getElementById("show-more-files").addEventListener("click", showMoreFiles);
document.querySelectorAll("[data-library-view]").forEach(button => {
  button.addEventListener("click", () => {
    closePassageSearch();
    activeLibraryView = button.dataset.libraryView;
    resetShownFiles();
    defaultLibraryView = false;
    updateLibraryHeading(activeLibraryView);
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
document.getElementById("paper-import-form").addEventListener("submit", importPaper);
document.getElementById("add-files").addEventListener("click", event => {
  event.preventDefault();
  openAddFiles();
});
document.getElementById("add-files-close").addEventListener("click", closeAddFiles);
window.addEventListener("hashchange", () => {
  if (currentStorage && addFilesTabFor(location.hash)) openAddFiles(addFilesTabFor(location.hash));
});
document.getElementById("add-files-tabs").addEventListener("click", event => {
  const tab = event.target.closest("[role=tab]");
  if (tab) selectAddFilesTab(tab.id.replace("add-tab-", ""));
});
document.getElementById("add-files-tabs").addEventListener("keydown", event => {
  const tabs = [...event.currentTarget.querySelectorAll("[role=tab]:not([hidden])")];
  const step = { ArrowRight: 1, ArrowLeft: -1 }[event.key];
  if (!step) return;
  event.preventDefault();
  const next = tabs[(tabs.indexOf(document.activeElement) + step + tabs.length) % tabs.length];
  selectAddFilesTab(next.id.replace("add-tab-", ""));
  next.focus();
});
const autoScreenBox = document.getElementById("auto-screen");
autoScreenBox.checked = RagApi.autoScreen.enabled();
autoScreenBox.addEventListener("change", () => RagApi.autoScreen.set(autoScreenBox.checked));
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

logoutButton.addEventListener("click", async () => {
  try {
    const response = await RagApi.request("/logout", { method: "POST", headers: { Accept: "application/json" } });
    if (!response.ok) await RagApi.responseJson(response);
    const location = response.headers.get("X-Logout-Location");
    if (!location) throw new Error("Logout response did not include the identity-provider destination.");
    window.location.assign(location);
  } catch (error) {
    showNotice(`Logout failed: ${error.message}`, true);
  }
});

returnToApprovals.addEventListener("click", () => {
  selectedFileKey = undefined;
  selectedChunk = 0;
  previewText = undefined;
  renderFiles();
  renderDetail(null);
  updateMobileReviewView();
  filesHeading.focus();
});

mobileReviewMedia.addEventListener("change", updateMobileReviewView);
arrangeFilesLanding();
updateMobileReviewView();
renderUploadQueue();
loadWorkspaces();
