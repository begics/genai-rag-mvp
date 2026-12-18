    const fileInput = document.getElementById("file-input");
    const folderInput = document.getElementById("folder-input");
    const folderButton = document.getElementById("folder-button");
    const uploadButton = document.getElementById("upload-button");
    const fileList = document.getElementById("file-list");
    const indexedFileList = document.getElementById("indexed-file-list");
    const storageMessage = document.getElementById("storage-message");
    const s3UsageLabel = document.getElementById("s3-usage-label");
    const s3UsageBar = document.getElementById("s3-usage-bar");
    const indexUsageLabel = document.getElementById("index-usage-label");
    const indexUsageBar = document.getElementById("index-usage-bar");
    const indexingJobList = document.getElementById("indexing-job-list");
    const currentModels = document.getElementById("current-models");
    const currentModelStatus = document.getElementById("current-model-status");
    const currentModelGroups = document.getElementById("current-model-groups");
    const currentModelRetry = document.getElementById("current-model-retry");
    const workspace = document.getElementById("workspace");
    const chatPanel = document.getElementById("chat-panel");
    const prepareDocumentButton = document.getElementById("prepare-document");
    const wizardReturnButton = document.getElementById("wizard-return");
    const wizardStatus = document.getElementById("wizard-status");
    const wizardScreeningStatus = document.getElementById("wizard-screening-status");
    const wizardIndexingStatus = document.getElementById("wizard-indexing-status");
    const wizardError = document.getElementById("wizard-error");
    const wizardRetryButton = document.getElementById("wizard-retry");
    const wizardLoadError = document.getElementById("wizard-load-error");
    const wizardLoadErrorText = document.getElementById("wizard-load-error-text");
    const wizardSteps = {
      upload: document.getElementById("wizard-upload-step"),
      screening: document.getElementById("wizard-screening-step"),
      review: document.getElementById("wizard-review-step"),
      indexing: document.getElementById("wizard-indexing-step"),
      ready: document.getElementById("wizard-ready-step"),
      error: document.getElementById("wizard-error-step")
    };
    const pipelineModels = {
      documentScreeningSummary: document.querySelector('[data-pipeline-model="document-screening-summary"]'),
      transcriptionSummary: document.querySelector('[data-pipeline-model="transcription-summary"]'),
      embeddingSummary: document.querySelector('[data-pipeline-model="embedding-summary"]'),
      rerankSummary: document.querySelector('[data-pipeline-model="rerank-summary"]'),
      chatSummary: document.querySelector('[data-pipeline-model="chat-summary"]'),
      groundingSummary: document.querySelector('[data-pipeline-model="grounding-summary"]'),
      plannerSummary: document.querySelector('[data-pipeline-model="planner-summary"]'),
    };
    const dropZone = document.getElementById("drop-zone");
    const chatLog = document.getElementById("chat-log");
    const questionInput = document.getElementById("question");
    const askButton = document.getElementById("ask-button");
    const chatStatus = document.getElementById("chat-status");
    const pendingQuestionKey = "rag-pending-question";
    const pendingQuestion = sessionStorage.getItem(pendingQuestionKey);
    if (pendingQuestion !== null) {
      questionInput.value = pendingQuestion;
      sessionStorage.removeItem(pendingQuestionKey);
    }
    const fileCount = document.getElementById("file-count");
    const workspaceSelect = document.getElementById("workspace-select");
    const loginLink = document.getElementById("login-link");
    const accountName = document.getElementById("account-name");
    const screeningPrivacyDescription = document.getElementById("screening-privacy-description");
    const transcriptionPrivacyDescription = document.getElementById("transcription-privacy-description");
    const modelDataRouteDescription = document.getElementById("model-data-route-description");
    // Indexing is capped by the extractor at 50 MiB whatever the configured upload limit is; the
    // upload limit comes from /api/limits and can be lower.
    // Fallbacks until /api/limits answers; the server sends the real values (indexFileBytes, maxAttempts).
    let maxIndexFileBytes = 50 * 1024 * 1024;
    let maxProcessingAttempts = 4;
    let maxUploadFileBytes = maxIndexFileBytes;
    let maxUploadBatchFiles = 50;
    let maxUploadBatchBytes = 250 * 1024 * 1024;
    let activeWorkspaceId = sessionStorage.getItem("rag-workspace-id");
    let isAuthenticated = false;
    let indexingRefreshTimer;
    let indexingRefreshPromise;
    let indexingRefreshWorkspace;
    let currentStorage;
    let selectedFiles = [];
    let wizardUploadError = "";
    let currentJobs = [];
    let wizardJobId = sessionStorage.getItem("rag-preparation-job-id");
    let wizardSourceKey = sessionStorage.getItem("rag-preparation-source-key");
    let wizardMode = Boolean(wizardJobId || wizardSourceKey);
    let wizardBusy = false;
    let wizardOperationInFlight = false;
    let workspaceHasSearchableDocuments = false;

    // Hiding or re-rendering the control that holds focus would leave focus on the page body, so a keyboard
    // user would start again from the top of the page. Remember the wizard control that last had focus; when
    // a step change finds focus on the body and that control is gone or hidden, move focus to the heading of
    // the new step. If the user left focus on purpose (they clicked on nothing focusable), it is not touched.
    let lastWizardFocus = null;
    document.addEventListener("focusin", event => {
      lastWizardFocus = event.target.closest?.("#preparation-panel") ? event.target : null;
    });
    // Clicking on nothing focusable moves focus to the body on purpose; do not take it back later.
    document.addEventListener("pointerdown", event => {
      if (!event.target.closest?.("button, a[href], input, select, textarea, summary, [tabindex]")) lastWizardFocus = null;
    });
    function wizardFocusWasLost() {
      const active = document.activeElement;
      if (active && active !== document.body && !active.closest("[hidden]")) return false;
      return Boolean(lastWizardFocus) && (!lastWizardFocus.isConnected || Boolean(lastWizardFocus.closest("[hidden]")));
    }
    function moveFocusTo(element) {
      if (element && !element.closest("[hidden]")) element.focus({ preventScroll: false });
    }

    function setWizardStep(step, message) {
      const changed = wizardSteps[step].hidden;
      Object.entries(wizardSteps).forEach(([name, panel]) => { panel.hidden = name !== step; });
      document.querySelectorAll("[data-wizard-step-item]").forEach(item => {
        if (item.dataset.wizardStepItem === step) {
          item.setAttribute("aria-current", "step");
        } else {
          item.removeAttribute("aria-current");
        }
      });
      if (message) wizardStatus.textContent = message;
      if (changed && wizardFocusWasLost()) moveFocusTo(wizardSteps[step].querySelector("h3"));
    }

    function setWizardLocked(locked) {
      wizardBusy = locked || wizardOperationInFlight;
      workspaceSelect.disabled = wizardBusy || !isAuthenticated;
      document.getElementById("workspace-create").disabled = wizardBusy || !isAuthenticated;
      document.querySelectorAll(".app-nav a[href]").forEach(link => {
        if (wizardBusy) {
          link.setAttribute("aria-disabled", "true");
          link.tabIndex = -1;
        } else {
          link.removeAttribute("aria-disabled");
          link.removeAttribute("tabindex");
        }
      });
      wizardReturnButton.disabled = wizardBusy;
      updateFileSelection();
    }

    function showPreparation() {
      workspace.dataset.view = "prepare";
      wizardMode = true;
      chatPanel.hidden = true;
      prepareDocumentButton.hidden = true;
      wizardReturnButton.hidden = !workspaceHasSearchableDocuments;
    }

    function showAsk() {
      if (!workspaceHasSearchableDocuments || wizardBusy) return;
      workspace.dataset.view = "ask";
      wizardMode = false;
      chatPanel.hidden = false;
      prepareDocumentButton.hidden = false;
      wizardReturnButton.hidden = true;
    }

    function updateWorkspaceView(files) {
      workspaceHasSearchableDocuments = files.some(file => file.indexed);
      if (!workspaceHasSearchableDocuments) {
        wizardMode = true;
        showPreparation();
      } else if (wizardMode) {
        showPreparation();
      } else {
        showAsk();
      }
      syncPreparationWizard(currentJobs);
    }

    function syncPreparationWizard(jobs) {
      if (!wizardMode) return;
      let job = jobs.find(candidate => wizardJobId && candidate.id === wizardJobId)
        || jobs.find(candidate => wizardSourceKey && candidate.source === wizardSourceKey);
      if (!job && !wizardJobId && !wizardSourceKey && !workspaceHasSearchableDocuments) {
        job = jobs.find(candidate => isJobActive(candidate) || candidate.status === "AWAITING_APPROVAL");
      }
      if (!job) {
        setWizardLocked(Boolean(wizardSourceKey));
        setWizardStep(wizardSourceKey ? "screening" : "upload",
          wizardSourceKey ? "Waiting for the screening job to appear…" : "Choose one document to begin.");
        return;
      }
      wizardJobId = job.id;
      wizardSourceKey = job.source;
      sessionStorage.setItem("rag-preparation-job-id", wizardJobId);
      sessionStorage.setItem("rag-preparation-source-key", wizardSourceKey);
      if (isJobActive(job)) {
        const indexing = ["CHUNKING", "EMBEDDING", "SAVING", "REINDEXING"].includes(job.stage);
        setWizardLocked(true);
        setWizardStep(indexing ? "indexing" : "screening", indexing
          ? "Approved content is being added to the search index. This can take a little while."
          : "Your original is being scanned and its extracted content is being screened.");
        wizardScreeningStatus.textContent = indexingStatus(job);
        wizardIndexingStatus.textContent = indexingStatus(job);
      } else if (job.status === "AWAITING_APPROVAL") {
        setWizardLocked(false);
        setWizardStep("review", "Screening is complete. Review the findings and choose whether to approve this document.");
      } else if (job.status === "COMPLETED") {
        workspaceHasSearchableDocuments = true;
        setWizardLocked(false);
        setWizardStep("ready", "This document is indexed and ready for a question.");
      } else if (["FAILED", "DEAD_LETTER", "REJECTED", "CANCELLED"].includes(job.status)) {
        setWizardLocked(false);
        setWizardStep("error", "This document was not added to search. Review the status and retry if appropriate.");
        wizardError.textContent = job.errorMessage || stageLabels[job.status] || "Preparation did not complete.";
        wizardRetryButton.hidden = job.status === "CANCELLED";
      }
    }

    async function submitWizardIndexingJob() {
      if (!wizardSourceKey) return;
      const ownsWizardOperation = !wizardOperationInFlight;
      if (ownsWizardOperation) wizardOperationInFlight = true;
      setWizardLocked(true);
      setWizardStep("screening", "Starting the document screening…");
      const requestKey = sessionStorage.getItem("rag-preparation-request-key") || crypto.randomUUID();
      sessionStorage.setItem("rag-preparation-request-key", requestKey);
      try {
        const job = await responseJson(await apiFetch("/api/indexing-jobs/s3", {
          method: "POST",
          headers: { "Content-Type": "application/json", "Idempotency-Key": requestKey },
          body: JSON.stringify({ key: wizardSourceKey })
        }));
        sessionStorage.removeItem("rag-preparation-request-key");
        wizardJobId = job.id;
        sessionStorage.setItem("rag-preparation-job-id", wizardJobId);
        await refreshIndexingJobs();
      } catch (error) {
        setWizardLocked(false);
        setWizardStep("error", "Screening could not be started. The uploaded file remains in your workspace.");
        wizardError.textContent = error.message;
        wizardRetryButton.hidden = false;
      } finally {
        if (ownsWizardOperation) {
          wizardOperationInFlight = false;
          const job = currentJobs.find(candidate => candidate.id === wizardJobId);
          setWizardLocked(Boolean(job && isJobActive(job)));
        }
      }
    }

    async function prepareSingleDocument(files) {
      if (files.length !== 1) return;
      showPreparation();
      wizardOperationInFlight = true;
      setWizardLocked(true);
      setWizardStep("screening", `Uploading ${files[0].name} before screening…`);
      try {
        const uploadedFiles = await uploadFiles(files);
        if (!uploadedFiles?.length) {
          setWizardStep("upload", "The upload did not complete. " + (wizardUploadError || "Check your connection and try again."));
          return;
        }
        wizardSourceKey = uploadedFiles[0].key;
        wizardJobId = null;
        sessionStorage.setItem("rag-preparation-source-key", wizardSourceKey);
        sessionStorage.removeItem("rag-preparation-job-id");
        sessionStorage.removeItem("rag-preparation-request-key");
        await submitWizardIndexingJob();
      } finally {
        wizardOperationInFlight = false;
        const job = currentJobs.find(candidate => candidate.id === wizardJobId);
        setWizardLocked(Boolean(job && isJobActive(job)));
      }
    }

    const stageLabels = {
      QUEUED: "Waiting in the database queue",
      SCANNING: "Scanning for malware with ClamAV",
      READING: "ClamAV scan passed; extracting text with Docling or UTF-8",
      TRANSCRIBING: "ClamAV scan passed; transcribing audio/video with configured service",
      OCR: "Extracting scanned document text with Docling",
      VISUAL_ANALYSIS: "Extracting document text with Docling",
      ORIGINAL_REVIEW: "Extracting document text with Docling",
      SCREENING: "Checking extracted content for evidence-based indicators with AI",
      REVIEW_PENDING: "Waiting for your approval before indexing",
      CHUNKING: "Splitting extracted text into chunks",
      EMBEDDING: "Creating search embeddings with the AI service",
      SAVING: "Saving chunks and embeddings to PostgreSQL pgvector",
      REINDEXING: "Refreshing embeddings",
      RETRY_WAIT: "Waiting for an automatic retry",
      REJECTED: "Rejected; content was not indexed",
      CANCELLED: "Stopped by user",
      COMPLETED: "Indexing complete",
      FAILED: "Indexing failed",
      DEAD_LETTER: "Automatic retries exhausted"
    };
    const activeJobStatuses = new Set(["QUEUED", "PROCESSING", "RETRY_WAIT"]);
    const isJobActive = job => Boolean(job && activeJobStatuses.has(job.status));

    function beginNewPreparation() {
      if (wizardBusy) return;
      const fromAsk = !chatPanel.hidden;
      wizardJobId = null;
      wizardSourceKey = null;
      sessionStorage.removeItem("rag-preparation-job-id");
      sessionStorage.removeItem("rag-preparation-source-key");
      sessionStorage.removeItem("rag-preparation-request-key");
      selectedFiles = [];
      fileInput.value = "";
      updateFileSelection();
      setWizardLocked(false);
      showPreparation();
      setWizardStep("upload", "Choose one document to begin.");
      if (fromAsk) moveFocusTo(wizardSteps.upload.querySelector("h3"));
    }

    prepareDocumentButton.addEventListener("click", beginNewPreparation);
    wizardReturnButton.addEventListener("click", () => {
      showAsk();
      if (!chatPanel.hidden) moveFocusTo(document.getElementById("chat-title"));
    });
    document.querySelector(".app-nav")?.addEventListener("click", event => {
      if (wizardBusy) event.preventDefault();
    });
    function finishPreparation(source) {
      document.getElementById("source-filter").value = source || "";
      wizardJobId = null;
      wizardSourceKey = null;
      sessionStorage.removeItem("rag-preparation-job-id");
      sessionStorage.removeItem("rag-preparation-source-key");
      sessionStorage.removeItem("rag-preparation-request-key");
      wizardMode = false;
      showAsk();
      questionInput.focus();
    }
    document.getElementById("scope-new-file").addEventListener("click", () => finishPreparation(wizardSourceKey));
    document.getElementById("scope-workspace").addEventListener("click", () => finishPreparation(""));
    wizardRetryButton.addEventListener("click", submitWizardIndexingJob);
    document.getElementById("wizard-load-refresh").addEventListener("click", () => {
      loadStorage();
      refreshIndexingJobs();
    });

    function setAuthenticated(authenticated) {
      isAuthenticated = authenticated;
      if (!authenticated) wizardLoadError.hidden = true;
      document.querySelectorAll("button, input, textarea, select").forEach(control => {
        control.disabled = !authenticated;
      });

      if (authenticated) {
        setCurrentModelsState("loading");
        workspaceSelect.disabled = true;
        updateFileSelection();
      } else {
        setCurrentModelsState("unauthenticated");
      }
    }

    function setCurrentModelsState(state, message) {
      currentModelGroups.hidden = state !== "loaded";
      currentModelRetry.hidden = state !== "error";
      currentModelStatus.hidden = state === "loaded";
      currentModelStatus.classList.toggle("error", state === "error");
      currentModelStatus.textContent = message || ({
        unauthenticated: "Sign in to view configured models.",
        loading: "Loading configured model routing…",
        loaded: "",
        error: "Couldn’t load model configuration. Check your connection and retry."
      })[state];
      if (state !== "loaded") {
        for (const element of [
          pipelineModels.embeddingSummary,
          pipelineModels.rerankSummary,
          pipelineModels.chatSummary,
          pipelineModels.groundingSummary,
          pipelineModels.plannerSummary,
          pipelineModels.documentScreeningSummary,
          pipelineModels.transcriptionSummary
        ]) {
          element.textContent = "";
        }
      }
    }

    currentModels.open = sessionStorage.getItem("rag-models-panel-open") === "true";
    currentModels.addEventListener("toggle", () => {
      sessionStorage.setItem("rag-models-panel-open", String(currentModels.open));
    });
    currentModelRetry.addEventListener("click", () => loadPipelineInfo());

    function apiFetch(url, options = {}) {
      return RagApi.request(url, options, activeWorkspaceId);
    }

    function responseJson(response) {
      return RagApi.responseJson(response);
    }

    fileInput.addEventListener("change", () => {
      selectedFiles = Array.from(fileInput.files || []);
      folderInput.value = "";
      updateFileSelection();
    });
    folderInput.addEventListener("change", () => {
      selectedFiles = Array.from(folderInput.files || []);
      fileInput.value = "";
      updateFileSelection();
    });
    folderButton.addEventListener("click", () => folderInput.click());
    uploadButton.addEventListener("click", async () => {
      const files = selectedFiles;
      if (files.length !== 1
          || files.some(file => file.size > maxUploadFileBytes)
          || files.reduce((total, file) => total + file.size, 0) > maxUploadBatchBytes) return;
      await prepareSingleDocument(files);
      fileInput.value = "";
      folderInput.value = "";
      selectedFiles = [];
      updateFileSelection();
    });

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
      if (!isAuthenticated) return;
      if (event.dataTransfer.files.length) {
        fileInput.files = event.dataTransfer.files;
        selectedFiles = Array.from(event.dataTransfer.files);
        updateFileSelection();
      }
    });

    document.querySelectorAll(".suggestion").forEach(button => {
      button.addEventListener("click", () => {
        questionInput.value = button.textContent;
        questionInput.focus();
      });
    });

    document.getElementById("clear-chat").addEventListener("click", () => {
      chatLog.replaceChildren();
      const emptyState = document.createElement("div");
      emptyState.className = "empty-state";
      emptyState.id = "empty-state";
      const icon = document.createElement("div");
      icon.className = "empty-icon";
      icon.setAttribute("aria-hidden", "true");
      icon.textContent = "✦";
      const title = document.createElement("h3");
      title.textContent = "Ask about your documents";
      const description = document.createElement("p");
      description.id = "empty-description";
      description.textContent = "Ask a standalone question about your indexed files. Earlier messages are not used as context; source passages help you verify the answer.";
      const suggestions = document.createElement("div");
      suggestions.className = "suggestions";
      suggestions.id = "suggestions";
      suggestions.setAttribute("role", "group");
      suggestions.setAttribute("aria-label", "Suggested questions");
      for (const text of ["Summarize my documents", "What are the key takeaways?", "Find important dates"]) {
        const suggestion = document.createElement("button");
        suggestion.type = "button";
        suggestion.className = "suggestion";
        suggestion.textContent = text;
        suggestion.addEventListener("click", () => {
          questionInput.value = text;
          questionInput.focus();
        });
        suggestions.append(suggestion);
      }
      emptyState.append(icon, title, description, suggestions);
      chatLog.append(emptyState);
      chatStatus.textContent = "";
      chatStatus.classList.remove("error");
      questionInput.value = "";
    });

    workspaceSelect.addEventListener("change", () => {
      activeWorkspaceId = workspaceSelect.value;
      sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
      wizardJobId = null;
      wizardSourceKey = null;
      sessionStorage.removeItem("rag-preparation-job-id");
      sessionStorage.removeItem("rag-preparation-source-key");
      sessionStorage.removeItem("rag-preparation-request-key");
      wizardMode = true;
      currentStorage = undefined;
      currentJobs = [];
      workspaceHasSearchableDocuments = false;
      setWizardLocked(false);
      wizardLoadError.hidden = true;
      setWizardStep("upload", "Loading this workspace’s documents…");
      fileList.replaceChildren();
      refreshIndexingJobs();
      loadStorage();
      loadFeedbackSummary();
      chatLog.replaceChildren();
      document.getElementById("clear-chat").click();
      window.dispatchEvent(new CustomEvent("rag:workspace-ready", { detail: { workspaceId: activeWorkspaceId } }));
    });

    let pendingWorkspace = null;
    document.getElementById("workspace-create").addEventListener("click", async () => {
      const name = window.prompt("Name for the workspace:");
      if (!name?.trim()) return;
      // A retry of the same name after a failure reuses the key, so a request that did reach the server
      // but whose answer was lost does not create a second workspace.
      if (pendingWorkspace?.name !== name.trim()) pendingWorkspace = { name: name.trim(), key: crypto.randomUUID() };
      try {
        const created = await responseJson(await apiFetch("/api/workspaces", {
          method: "POST",
          headers: { "Content-Type": "application/json", "Idempotency-Key": pendingWorkspace.key },
          body: JSON.stringify({ name: name.trim() })
        }));
        pendingWorkspace = null;
        activeWorkspaceId = created.id;
        sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
        await loadWorkspaces();
      } catch (error) {
        chatStatus.textContent = error.message;
        chatStatus.classList.add("error");
      }
    });

    document.getElementById("logout-button").addEventListener("click", async () => {
      try {
        const response = await apiFetch("/logout", { method: "POST", headers: { Accept: "application/json" } });
        if (!response.ok) await responseJson(response);
        const location = response.headers.get("X-Logout-Location");
        if (!location) throw new Error("Logout response did not include the identity-provider destination.");
        window.location.assign(location);
      } catch (error) {
        chatStatus.textContent = `Logout failed: ${error.message}`;
        chatStatus.classList.add("error");
      }
    });

    async function loadWorkspaces(availableWorkspaces) {
      const workspaces = availableWorkspaces || await responseJson(await apiFetch("/api/workspaces"));
      workspaceSelect.replaceChildren();
      for (const workspace of workspaces) {
        const option = document.createElement("option");
        option.value = workspace.id;
        option.dataset.role = workspace.role;
        option.textContent = `${workspace.name} · ${workspace.role.toLowerCase()}`;
        workspaceSelect.append(option);
      }
      if (!workspaces.length) throw new Error("No workspace is assigned to this account.");
      const selected = workspaces.some(workspace => workspace.id === activeWorkspaceId)
        ? activeWorkspaceId : workspaces[0].id;
      activeWorkspaceId = selected;
      workspaceSelect.value = selected;
      sessionStorage.setItem("rag-workspace-id", selected);
      workspaceSelect.disabled = false;
      document.getElementById("workspace-create").disabled = false;
      window.dispatchEvent(new CustomEvent("rag:workspace-ready", { detail: { workspaceId: selected } }));
      await Promise.all([
        loadStorage(),
        refreshIndexingJobs(),
        loadPipelineInfo(),
        loadFeedbackSummary()
      ]);
    }

    async function loadStorage() {
      const workspaceId = activeWorkspaceId;
      try {
        const storage = await responseJson(await apiFetch("/api/storage"));
        if (workspaceId === activeWorkspaceId) {
          wizardLoadError.hidden = true;
          renderStorage(storage);
        }
      } catch (error) {
        if (workspaceId !== activeWorkspaceId) return;
        console.error("Could not load storage usage", error);
        const failure = document.createElement("li");
        failure.className = "indexed-empty file-status error";
        failure.textContent = `Could not load storage usage: ${error.message}`;
        indexedFileList.replaceChildren();
        indexedFileList.append(failure);
        storageMessage.textContent = error.message;
        storageMessage.classList.add("error");
        // The storage details are collapsed, and without them the empty wizard would read as a new
        // workspace: show the failure where the user is looking.
        const loadErrorMessage = `Could not load your files: ${error.message}. Your workspace was not changed.`;
        if (wizardLoadErrorText.textContent !== loadErrorMessage) wizardLoadErrorText.textContent = loadErrorMessage;
        wizardLoadError.hidden = false;
      }
    }

    async function loadFeedbackSummary() {
      const summary = document.getElementById("feedback-summary");
      try {
        const result = await responseJson(await apiFetch("/api/feedback/summary"));
        summary.textContent = `Submitted ratings: ${result.totalResponses} · helpful ${result.helpfulResponses} (${result.helpfulRatePercent}%) · not helpful ${result.unhelpfulResponses}. This is user feedback, not a measure of answer accuracy.`;
      } catch (error) {
        summary.textContent = `Could not load feedback summary: ${error.message}`;
      }
    }

    async function loadAccount() {
      try {
        const account = await responseJson(await apiFetch("/api/me"));
        const limits = await responseJson(await apiFetch("/api/limits"));
        if (Number.isFinite(limits.indexFileBytes) && limits.indexFileBytes > 0) maxIndexFileBytes = limits.indexFileBytes;
        if (Number.isInteger(limits.maxAttempts) && limits.maxAttempts > 0) maxProcessingAttempts = limits.maxAttempts;
        maxUploadFileBytes = Math.min(limits.fileBytes, maxIndexFileBytes);
        maxUploadBatchFiles = limits.batchFiles;
        maxUploadBatchBytes = limits.batchBytes;
        document.getElementById("upload-limit").textContent =
          `This guided flow handles one file per run · ${formatBytes(maxUploadFileBytes)} maximum per file for indexing · ${limits.extractedCharacters.toLocaleString()} extracted characters maximum. Files retains batch and folder uploads.`;
        const fullAccess = Array.isArray(account.authorities) && account.authorities.includes("ROLE_FULL_ACCESS");
        accountName.textContent = account.displayName || account.subject;
        accountName.title = accountName.textContent;
        loginLink.hidden = true;
        const logoutButton = document.getElementById("logout-button");
        logoutButton.hidden = false;
        logoutButton.disabled = false;
        const workspaces = await responseJson(await apiFetch("/api/workspaces"));
        setAuthenticated(true);
        if (fullAccess) {
          document.querySelectorAll("[data-full-access]").forEach(link => { link.hidden = false; });
        }
        await loadWorkspaces(workspaces);
      } catch (error) {
        if (error.status === 401) {
          setAuthenticated(false);
          loginLink.hidden = false;
          document.getElementById("logout-button").hidden = true;
          accountName.textContent = "";
          return;
        }
        setCurrentModelsState("error");
        chatStatus.textContent = error.message;
        chatStatus.classList.add("error");
      }
    }

    setAuthenticated(false);

    questionInput.addEventListener("keydown", event => {
      if (event.key === "Enter" && !event.shiftKey && !event.isComposing) {
        event.preventDefault();
        document.getElementById("ask-form").requestSubmit();
      }
    });

    document.getElementById("ask-form").addEventListener("submit", async event => {
      event.preventDefault();
      const question = questionInput.value.trim();
      if (!question || askButton.disabled) return;
      addMessage(question, "user");
      // Kept in this browser only, for the side navigation's recent questions.
      if (typeof RecentQuestions !== "undefined") {
        RecentQuestions.remember(activeWorkspaceId, question);
        window.dispatchEvent(new Event("rag-recent-questions"));
      }
      questionInput.value = "";
      askButton.disabled = true;
      chatStatus.classList.remove("error");
      chatStatus.textContent = "Searching your knowledge...";
      const agentic = document.getElementById("agentic-enabled").checked;
      if (agentic) {
        chatStatus.textContent = "Agent is planning workspace tools, searching evidence, and preparing an answer…";
      }
      const thinking = addThinkingIndicator();
      const started = performance.now();
      const answerWorkspaceId = activeWorkspaceId;
      try {
        const sourceFilter = document.getElementById("source-filter").value.trim();
        const documentTypeFilter = document.getElementById("document-type-filter").value;
        const result = await streamAnswer(agentic ? "/api/agent/query/stream" : "/api/query/stream", {
          question,
          source: sourceFilter || null,
          documentType: documentTypeFilter || null,
          assistantMode: document.getElementById("assistant-mode").value
        }, {
          onStep: step => {
            if (step.tool === "planner") chatStatus.textContent = "Plan ready · searching your knowledge…";
          },
          onDraft: text => {
            showDraft(thinking, text);
            chatStatus.textContent = "Writing a draft · it is checked against your sources before it is shown as the answer…";
          }
        });
        thinking.remove();
        addMessage(result.answer, "assistant", result.sources, question, agentic ? result : null,
          result.executionMetadata, performance.now() - started, answerWorkspaceId);
        chatStatus.textContent = agentic
          ? `Agent completed ${result.steps.length} trace steps. Review the plan, tools, and source passages below.`
          : "";
      } catch (error) {
        thinking.remove();
        const authenticationRequired = error.status === 401;
        const errorMessage = authenticationRequired
          ? "Your session has expired. Sign in again to continue."
          : error.message;
        const errorMessageElement = addMessage(errorMessage, "assistant error");
        if (authenticationRequired) {
          const signIn = document.createElement("a");
          signIn.className = "chat-auth-link";
          signIn.href = "/sign-in?returnTo=assistant";
          signIn.textContent = "Sign in again";
          signIn.addEventListener("click", () => {
            sessionStorage.setItem(pendingQuestionKey, question);
          });
          errorMessageElement.querySelector(".message-body").append(signIn);
        }
        chatStatus.textContent = authenticationRequired
          ? "Your question is still in the box. Sign in to continue."
          : "Your question is back in the box so you can edit it or try again.";
        chatStatus.classList.add("error");
        questionInput.value = question;
      } finally {
        askButton.disabled = false;
        questionInput.focus();
      }
    });
    loadAccount();
