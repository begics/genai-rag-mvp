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
  let uploadedFiles = 0;
  try {
    const batches = uploadRequestBatches(files);
    for (const [index, batch] of batches.entries()) {
      const form = new FormData();
      for (const file of batch) {
        form.append("files", file);
        form.append("relativePaths", file.webkitRelativePath || "");
      }
      showNotice(`Uploading request ${index + 1} of ${batches.length} · ${uploadedFiles} of ${files.length} files confirmed…`);
      await apiRequest("/api/uploads/batch", {
        method: "POST",
        headers: { "Idempotency-Key": uploadRequestIdempotencyKey(batch) },
        body: form
      });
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
    showNotice(`${outcome} ${error.message} Refresh the library to confirm the result.`, true);
    return;
  } finally {
    isUploading = false;
    renderUploadQueue();
  }
  fileInput.value = "";
  folderInput.value = "";
  showNotice(`${files.length} file${files.length === 1 ? "" : "s"} uploaded. Choose “Screen” on a supported file to start review.`);
  try {
    await refreshData();
  } catch (error) {
    showNotice(`Uploads completed, but the library could not be refreshed: ${error.message}`, true);
  }
}

function formatUploadBytes(bytes) {
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MiB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${bytes} B`;
}
