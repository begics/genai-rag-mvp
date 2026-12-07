// Files page: the upload queue. Declarations only; files.js holds the shared state, wires the events and starts the page.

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
    size.textContent = file.size > maxUploadFileBytes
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
