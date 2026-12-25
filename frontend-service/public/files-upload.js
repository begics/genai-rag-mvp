// Files page: the upload queue. Declarations only; files.js holds the shared state, wires the events and starts the page.

function renderUploadQueue() {
  const queue = document.getElementById("upload-queue");
  const uploadProgress = document.getElementById("upload-progress");
  const uploadPanel = document.getElementById("upload-panel");
  const list = document.getElementById("upload-list");
  const selected = Array.from(document.getElementById("file-input").files || []);
  const folderFiles = Array.from(document.getElementById("folder-input").files || []);
  const files = folderFiles.length ? folderFiles : selected;
  const totalBytes = files.reduce((total, file) => total + file.size, 0);
  list.replaceChildren();
  for (const file of files) {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.textContent = file.webkitRelativePath || file.name;
    const size = document.createElement("span");
    const fileTooLarge = file.size > maxUploadFileBytes;
    size.textContent = `${formatUploadBytes(file.size)} / ${formatUploadBytes(maxUploadFileBytes)} max`
      + (fileTooLarge ? " · exceeds limit" : "");
    size.classList.toggle("file-size-over-limit", fileTooLarge);
    item.append(name, size);
    list.append(item);
  }
  queue.hidden = files.length === 0;
  document.getElementById("queue-count").textContent =
    `${files.length} file${files.length === 1 ? "" : "s"} selected`;
  const batchTooLarge = totalBytes > maxUploadBatchBytes;
  const sizeSummary = document.getElementById("queue-size-summary");
  if (sizeSummary) {
    sizeSummary.textContent = `Batch total: ${formatUploadBytes(totalBytes)} / ${formatUploadBytes(maxUploadBatchBytes)} max`
      + (batchTooLarge ? " · exceeds limit" : "");
    sizeSummary.classList.toggle("over-limit", batchTooLarge);
  }
  const tooManyFiles = files.length > maxUploadBatchFiles;
  const uploadableBytes = files.filter(file => file.size <= maxUploadFileBytes)
    .reduce((total, file) => total + file.size, 0);
  const quotaExceeded = currentStorage
    && currentStorage.s3UsedBytes + uploadableBytes > currentStorage.s3LimitBytes;
  const oversizedCount = files.filter(file => file.size > maxUploadFileBytes).length;
  const canUpload = files.length > 0 && !oversizedCount && !tooManyFiles && !batchTooLarge
    && !quotaExceeded && !isUploading && isAuthenticated;
  const button = document.getElementById("upload-button");
  uploadProgress.hidden = !isUploading;
  uploadPanel.setAttribute("aria-busy", String(isUploading));
  button.disabled = !canUpload;
  button.textContent = isUploading ? "Uploading…" : quotaExceeded ? "Over storage limit"
    : tooManyFiles ? `Select at most ${maxUploadBatchFiles} files`
      : batchTooLarge ? `Batch exceeds ${formatBytes(maxUploadBatchBytes)}`
        : oversizedCount ? `${oversizedCount} file(s) exceed ${formatBytes(maxUploadFileBytes)}`
          : `Upload ${files.length} file${files.length === 1 ? "" : "s"}`;
}

const maxUploadRequestBytes = 80 * 1024 * 1024;
const uploadFileIds = new WeakMap();
const uploadBatchKeys = new WeakMap();
let nextUploadFileId = 0;

function uploadRequestBatches(files) {
  const batches = [];
  let batch = [];
  let batchBytes = 0;
  for (const file of files) {
    if (batch.length && batchBytes + file.size > maxUploadRequestBytes) {
      batches.push(batch);
      batch = [];
      batchBytes = 0;
    }
    batch.push(file);
    batchBytes += file.size;
  }
  if (batch.length) batches.push(batch);
  return batches;
}

function uploadRequestIdempotencyKey(files) {
  const fileIds = files.map(file => {
    let id = uploadFileIds.get(file);
    if (!id) {
      id = ++nextUploadFileId;
      uploadFileIds.set(file, id);
    }
    return id;
  });
  let keys = uploadBatchKeys.get(files[0]);
  if (!keys) {
    keys = new Map();
    uploadBatchKeys.set(files[0], keys);
  }
  const signature = fileIds.join(":");
  if (!keys.has(signature)) keys.set(signature, crypto.randomUUID());
  return keys.get(signature);
}

async function uploadSelectedFiles() {
  const fileInput = document.getElementById("file-input");
  const folderInput = document.getElementById("folder-input");
  const files = Array.from(folderInput.files || []).length
    ? Array.from(folderInput.files) : Array.from(fileInput.files || []);
  if (!files.length || files.length > maxUploadBatchFiles || isUploading
      || files.some(file => file.size > maxUploadFileBytes)
      || files.reduce((total, file) => total + file.size, 0) > maxUploadBatchBytes) return;
  isUploading = true;
  renderUploadQueue();
  showNotice(`Uploading ${files.length} files (${formatUploadBytes(files.reduce((total, file) => total + file.size, 0))})…`);
  const workspaceId = activeWorkspaceId;
  let uploadedFiles = 0;
  let failure = "";
  const duplicates = [];
  const added = [];
  try {
    const batches = uploadRequestBatches(files);
    for (const [index, batch] of batches.entries()) {
      const form = new FormData();
      for (const file of batch) {
        form.append("files", file);
        form.append("relativePaths", file.webkitRelativePath || "");
      }
      showNotice(`Uploading request ${index + 1} of ${batches.length} · ${uploadedFiles} of ${files.length} files confirmed…`);
      const stored = await apiRequest("/api/uploads/batch", {
        method: "POST",
        headers: { "Idempotency-Key": uploadRequestIdempotencyKey(batch) },
        body: form
      });
      // Files whose bytes are already in the workspace are not stored again; the server names the existing file.
      for (const upload of Array.isArray(stored) ? stored : []) {
        if (upload?.duplicateOf) duplicates.push(`${upload.filename} (already here as ${upload.duplicateOf})`);
        else if (upload?.key) added.push(upload);
      }
      uploadedFiles += batch.length;
    }
  } catch (error) {
    if (error.status === 401) {
      isUploading = false;
      showAuthenticationRequired();
      return;
    }
    const outcome = uploadedFiles
      ? `Upload partially completed: ${uploadedFiles} of ${files.length} files were confirmed.`
      : "Upload batch failed.";
    failure = `${outcome} ${error.message} Refresh the library to confirm the result.`;
    showNotice(failure, true);
    if (!added.length) return;
  } finally {
    isUploading = false;
    renderUploadQueue();
  }
  if (!failure) {
    fileInput.value = "";
    folderInput.value = "";
    renderUploadQueue();
    closeAddFiles();
  }
  const stored = files.length - duplicates.length;
  const outcome = failure || (`${stored} file${stored === 1 ? "" : "s"} uploaded.` + (duplicates.length
    ? ` Not stored again because the same file is already in this workspace: ${duplicates.slice(0, 5).join(", ")}${
      duplicates.length > 5 ? ` and ${duplicates.length - 5} more` : ""}.` : ""));
  showNotice(outcome, Boolean(failure));
  // The refresh reports the file count; the outcome is announced after it, where it stays readable.
  await refreshData();
  if (pageStatus.classList.contains("error") && !failure) return;
  await screenAddedFiles(added, workspaceId, outcome, Boolean(failure));
}

function formatUploadBytes(bytes) {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${bytes} B`;
}

// Paper import: shown only when /api/limits reports it, so servers without it look unchanged.
let paperImportAvailability = { arxiv: false, doi: false, catalogText: false };
let paperImportInProgress = false;
const DOI_INPUT = /^\s*(?:doi:|https?:\/\/(?:dx\.)?doi\.org\/)?10\.\d{4,9}\//i;
// arXiv registers a DOI for each paper; the server imports those from arXiv, without Unpaywall.
const ARXIV_DOI_INPUT = /10\.48550\/arxiv\./i;

function configurePaperImport(availability) {
  paperImportAvailability = {
    arxiv: availability?.arxiv === true, doi: availability?.doi === true, catalogText: availability?.catalogText === true
  };
  document.getElementById("paper-import-form").hidden = !paperImportAvailability.arxiv;
  offerAddFilesTab("import", paperImportAvailability.arxiv);
  document.getElementById("paper-import-help").textContent = (paperImportAvailability.doi
    ? "An arXiv identifier such as 2401.01234, or a DOI such as 10.1371/journal.pone.0000308."
    : "An arXiv identifier such as 2401.01234.")
    + " Only papers with an open licence are imported, and they are screened like any upload.";
}

async function importPaper(event) {
  event.preventDefault();
  const input = document.getElementById("paper-import-id");
  const button = document.getElementById("paper-import-button");
  const value = input.value.trim();
  if (!value || paperImportInProgress) return;
  const isDoi = DOI_INPUT.test(value);
  if (isDoi && !paperImportAvailability.doi && !ARXIV_DOI_INPUT.test(value)) {
    showNotice("DOI import is not set up on this server. Enter an arXiv identifier instead.", true);
    return;
  }
  paperImportInProgress = true;
  button.disabled = true;
  showNotice("Importing the paper. This can take up to a minute…");
  const workspaceId = activeWorkspaceId;
  let outcome;
  let added = [];
  try {
    const response = await RagApi.request(isDoi ? "/api/uploads/doi" : "/api/uploads/arxiv", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(isDoi ? { doi: value } : { arxivId: value })
    }, activeWorkspaceId);
    const upload = await RagApi.responseJson(response);
    input.value = "";
    if (response.status === 201) added = [upload];
    outcome = response.status === 201
      ? `Imported “${upload.filename}”.`
      : `“${upload.filename}” is already in this workspace.`;
  } catch (error) {
    if (error.status === 401) {
      showAuthenticationRequired();
      return;
    }
    // Without a status the answer was lost; the import may still have finished, and repeating it is safe.
    showNotice(error.status
      ? `The paper was not imported. ${error.message}`
      : "The answer did not arrive. Refresh the library to see whether the paper was imported; importing it again is safe.",
    true);
    return;
  } finally {
    paperImportInProgress = false;
    button.disabled = false;
  }
  // The refresh rewrites the status line, so the outcome is shown after it, unless the refresh failed.
  await refreshData();
  if (!pageStatus.classList.contains("error")) await screenAddedFiles(added, workspaceId, outcome);
}
