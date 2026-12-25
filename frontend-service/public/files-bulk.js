// Files page: bulk index, approve, stop and delete. Declarations only; files.js holds the shared state, wires the events and starts the page.

function stoppableJob(job) {
  return job && (activeStatuses.has(job.status) || job.status === "AWAITING_APPROVAL");
}

// The server allows only a few approvals or screenings per minute per client. When it asks the client to wait,
// a bulk loop waits (at most this long) and sends the same request once more instead of failing the file.
const maxRateLimitWaitSeconds = 60;

function waitSeconds(seconds, signal) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(resolve, seconds * 1000);
    signal?.addEventListener("abort", () => {
      clearTimeout(timer);
      reject(signal.reason ?? new DOMException("Aborted", "AbortError"));
    }, { once: true });
  });
}

async function requestWithRateLimitRetry(path, options, progress) {
  try {
    return await apiRequest(path, options);
  } catch (error) {
    const seconds = error.retryAfterSeconds;
    if (error.status !== 429 || !seconds || seconds > maxRateLimitWaitSeconds) throw error;
    showNotice(`${progress}: the server limits how fast files are handled. Waiting ${Math.ceil(seconds)} s, then trying again…`);
    await waitSeconds(seconds, options.signal);
    return apiRequest(path, options);
  }
}

// Sending the same screening request twice (a double click, or "Try again" after a lost response) must not create
// a second job. The key is derived from the file's latest job, so it stays the same until an attempt has produced a
// new job; a file that was never screened gets a fresh key (a repeat is blocked in the page instead).
function screeningIdempotencyKey(file) {
  const previous = jobForFile(file);
  return previous?.id ? `screen-after:${previous.id}` : crypto.randomUUID();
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
      const stopped = await requestWithRateLimitRetry(`/api/indexing-jobs/${encodeURIComponent(job.id)}/cancel`,
        { method: "POST", signal: AbortSignal.timeout(15_000) }, `Stopping ${file.filename}`);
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

async function bulkSubmit() {
  if (bulkInProgress) return;
  const files = currentStorage?.files.filter(file => selectedKeys.has(file.key)
    && canSubmitForScreening(file)
    && !activeStatuses.has(statusOf(file)) && statusOf(file) !== "AWAITING_APPROVAL") || [];
  if (!files.length) return;
  if (!await RagDialog.confirm({
    title: `Screen ${files.length} selected file${files.length === 1 ? "" : "s"}?`,
    message: "Each file will need your approval before it can be searched.", confirmLabel: "Start screening"
  }) || bulkInProgress) return;
  await submitBatchForScreening(files, ({ submitted, failures }) => showNotice(failures.length
    ? `${submitted} submitted; ${failures.length} failed. ${failures.slice(0, 3).join(" · ")}`
    : `${submitted} file${submitted === 1 ? "" : "s"} submitted for screening.`, failures.length > 0));
}

// Submits the files one after another. The outcome is announced after the refresh, which rewrites the status line;
// a stopped batch announces itself.
async function submitBatchForScreening(files, announce) {
  const failures = [];
  let submitted = 0;
  beginBulk();
  try {
    for (const file of files) {
      if (bulkController.signal.aborted) break;
      const progress = `Submitting ${submitted + failures.length + 1} of ${files.length} for screening`;
      showNotice(`${progress}…`);
      try {
        bulkAttempted.add(file.key);
        const job = await requestWithRateLimitRetry("/api/indexing-jobs/s3", {
          method: "POST",
          signal: bulkController.signal,
          headers: { "Content-Type": "application/json", "Idempotency-Key": screeningIdempotencyKey(file) },
          body: JSON.stringify({ key: file.key })
        }, progress);
        bulkJobs.set(file.key, job);
        screeningWatch.add(file.key);
        submitted++;
      } catch (error) {
        if (bulkController.signal.aborted) break;
        failures.push(`${file.filename}: ${error.message}`);
        if (error.status === 401) { showAuthenticationRequired(); break; }
      }
    }
    if (!bulkController.signal.aborted) {
      await refreshData();
      if (isAuthenticated) announce({ submitted, failures });
    }
  } finally {
    await finishBulk(files);
  }
}

// Files just added (the upload or import answers). Sends them to screening unless the person switched that off, and
// announces `outcome` together with what happens next. Files are taken from the answers, not from the library list,
// because a refresh may still be running.
async function screenAddedFiles(added, workspaceId, outcome, isError = false) {
  const files = added.map(file => ({ ...file, sizeBytes: file.sizeBytes ?? 0 })).filter(canSubmitForScreening);
  if (workspaceId !== activeWorkspaceId || !isAuthenticated) return;
  if (!files.length) {
    showNotice(added.length ? `${outcome} This format cannot be screened, so it is stored only.` : outcome, isError);
    return;
  }
  if (!RagApi.autoScreen.enabled() || bulkInProgress) {
    showNotice(`${outcome} Choose “Screen” on a supported file to start review.`, isError);
    return;
  }
  await submitBatchForScreening(files, ({ submitted, failures }) => showNotice(failures.length
    ? `${outcome} Screening could not start for ${failures.length} of ${files.length}: `
      + `${failures.slice(0, 3).join(" · ")}. Choose “Screen” to try again.`
    : `${outcome} Screening has started; you will be told here when ${submitted === 1 ? "it is" : "they are"} ready for review.`,
  isError || failures.length > 0));
}

// Files sent to screening from this page, until screening has ended. When the last one ends, one message says so.
const screeningWatch = new Set();
let screenedReady = 0;
let screenedFailed = 0;

function screeningFinishedNotice(files) {
  if (!screeningWatch.size) return "";
  const byKey = new Map(files.map(file => [file.key, file]));
  for (const key of [...screeningWatch]) {
    const file = byKey.get(key);
    const status = file ? statusOf(file) : null;
    // "Uploaded" here means the list was read before the new job was visible; the next one will show it.
    if (activeStatuses.has(status) || status === "UPLOADED") continue;
    screeningWatch.delete(key);
    if (status === "AWAITING_APPROVAL") screenedReady++;
    else if (status === "FAILED" || status === "DEAD_LETTER") screenedFailed++;
  }
  if (screeningWatch.size) return "";
  const parts = [];
  if (screenedReady) parts.push(`${screenedReady} file${screenedReady === 1 ? "" : "s"} ready for review.`);
  if (screenedFailed) parts.push(`${screenedFailed} could not be screened; see Failed.`);
  screenedReady = 0;
  screenedFailed = 0;
  return parts.join(" ");
}

// Files approved from this page, until indexing has ended; the last one announces that they are searchable.
const indexingWatch = new Set();
let indexedReady = 0;
let indexedFailed = 0;

function indexingFinishedNotice(files) {
  if (!indexingWatch.size) return "";
  const byKey = new Map(files.map(file => [file.key, file]));
  for (const key of [...indexingWatch]) {
    const file = byKey.get(key);
    const status = file ? statusOf(file) : null;
    // Still waiting for a decision means the list was read before the approval was visible.
    if (activeStatuses.has(status) || status === "AWAITING_APPROVAL") continue;
    indexingWatch.delete(key);
    if (status === "COMPLETED") indexedReady++;
    else if (status === "FAILED" || status === "DEAD_LETTER") indexedFailed++;
  }
  if (indexingWatch.size) return "";
  const parts = [];
  if (indexedReady) parts.push(`${indexedReady} file${indexedReady === 1 ? " is" : "s are"} now searchable.`);
  if (indexedFailed) parts.push(`${indexedFailed} could not be indexed; see Failed.`);
  indexedReady = 0;
  indexedFailed = 0;
  return parts.join(" ");
}

function watchedWorkRemains() {
  return screeningWatch.size > 0 || indexingWatch.size > 0;
}

// The tab title carries the message while the person is looking at another tab.
const pageTitle = document.title;

function markTitle(message) {
  document.title = message && document.visibilityState === "hidden" ? `✓ ${message}` : pageTitle;
}

function forgetScreeningWatch() {
  indexingWatch.clear();
  indexedReady = 0;
  indexedFailed = 0;
  screeningWatch.clear();
  screenedReady = 0;
  screenedFailed = 0;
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
        const updated = await requestWithRateLimitRetry(`/api/indexing-jobs/${encodeURIComponent(job.id)}/approve`,
          { method: "POST", signal: bulkController.signal },
          `Approving ${approved + failures.length + 1} of ${batch.jobs.length}`);
        bulkJobs.set(file.key, updated || job);
        selectedKeys.delete(file.key);
        approved++;
        indexingWatch.add(file.key);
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
  if (!await RagDialog.confirm({
    title: `Delete ${files.length} selected file${files.length === 1 ? "" : "s"}?`,
    message: "The files and their indexed data are removed permanently. This cannot be undone.",
    confirmLabel: files.length === 1 ? "Delete file" : `Delete ${files.length} files`, danger: true
  }) || bulkInProgress) return;
  let deleted = 0;
  const failures = [];
  for (const file of files) {
    try {
      await requestWithRateLimitRetry(`/api/uploads?${new URLSearchParams({ key: file.key })}`,
        { method: "DELETE" }, `Deleting ${file.filename}`);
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
