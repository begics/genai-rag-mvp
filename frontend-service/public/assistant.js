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
    const pipelineStatus = document.getElementById("pipeline-status");
    const pipelineSummaryStatus = document.getElementById("pipeline-summary-status");
    const currentModels = document.getElementById("current-models");
    const currentModelStatus = document.getElementById("current-model-status");
    const currentModelGroups = document.getElementById("current-model-groups");
    const currentModelRetry = document.getElementById("current-model-retry");
    const agentStatus = document.getElementById("agent-status");
    const pipelinePanel = document.querySelector(".pipeline-panel");
    const pipelineSteps = Array.from(document.querySelectorAll("[data-pipeline-node]"));
    const pipelineModels = {
      provider: document.querySelector('[data-pipeline-model="provider"]'),
      embeddingService: document.querySelector('[data-pipeline-service="embedding"]'),
      embedding: document.querySelector('[data-pipeline-model="embedding"]'),
      queryEmbedding: document.querySelector("[data-pipeline-query-embedding]"),
      rerankService: document.querySelector('[data-pipeline-service="rerank"]'),
      rerank: document.querySelector('[data-pipeline-model="rerank"]'),
      chatService: document.querySelector('[data-pipeline-service="chat"]'),
      chat: document.querySelector('[data-pipeline-model="chat"]'),
      agentPlanner: document.querySelector('[data-pipeline-model="agent-planner"]'),
      documentScreeningStep: document.querySelector('[data-pipeline-model="document-screening-step"]'),
      documentScreeningSummary: document.querySelector('[data-pipeline-model="document-screening-summary"]'),
      transcriptionSummary: document.querySelector('[data-pipeline-model="transcription-summary"]'),
      embeddingSummary: document.querySelector('[data-pipeline-model="embedding-summary"]'),
      rerankSummary: document.querySelector('[data-pipeline-model="rerank-summary"]'),
      chatSummary: document.querySelector('[data-pipeline-model="chat-summary"]'),
      groundingSummary: document.querySelector('[data-pipeline-model="grounding-summary"]'),
      plannerSummary: document.querySelector('[data-pipeline-model="planner-summary"]'),
      agentTools: document.querySelector('[data-pipeline-model="agent-tools"]'),
      agentSearchLimit: document.querySelector('[data-pipeline-model="agent-search-limit"]')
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
    const providerCapabilityNote = document.getElementById("provider-capability-note");
    const screeningPrivacyDescription = document.getElementById("screening-privacy-description");
    const transcriptionPrivacyDescription = document.getElementById("transcription-privacy-description");
    const modelDataRouteDescription = document.getElementById("model-data-route-description");
    const maxIndexFileBytes = 100 * 1024 * 1024;
    const maxUploadBatchFiles = 100;
    const maxUploadBatchBytes = 500 * 1024 * 1024;
    let activeWorkspaceId = sessionStorage.getItem("rag-workspace-id");
    let isAuthenticated = false;
    let indexingRefreshTimer;
    let currentStorage;
    let selectedFiles = [];
    let currentJobs = [];

    const stageLabels = {
      QUEUED: "Waiting in the database queue",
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

    function setAuthenticated(authenticated) {
      isAuthenticated = authenticated;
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
      if (!files.length || files.length > maxUploadBatchFiles
          || files.some(file => file.size > maxIndexFileBytes)
          || files.reduce((total, file) => total + file.size, 0) > maxUploadBatchBytes) return;
      uploadButton.disabled = true;
      uploadButton.textContent = `Uploading ${files.length} files...`;
      await uploadFiles(files);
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
      fileList.replaceChildren();
      refreshIndexingJobs();
      loadStorage();
      loadFeedbackSummary();
      chatLog.replaceChildren();
      document.getElementById("clear-chat").click();
    });

    document.getElementById("workspace-create").addEventListener("click", async () => {
      const name = window.prompt("Name for the workspace:");
      if (!name?.trim()) return;
      try {
        const created = await responseJson(await apiFetch("/api/workspaces", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ name: name.trim() })
        }));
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

    async function loadWorkspaces() {
      const workspaces = await responseJson(await apiFetch("/api/workspaces"));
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
      await loadStorage();
      await refreshIndexingJobs();
      await loadPipelineInfo();
      await loadModelChoices();
      await loadFeedbackSummary();
    }

    async function loadModelChoices() {
      const status = document.getElementById("model-selection-status");
      const chat = document.getElementById("chat-model");
      const planner = document.getElementById("planner-model");
      chat.disabled = true;
      planner.disabled = true;
      status.textContent = "Loading enabled models…";
      try {
        const catalog = await responseJson(await apiFetch("/api/models"));
        for (const [select, ids, defaultId] of [
          [chat, catalog.chatModels, catalog.defaultChatModel],
          [planner, catalog.plannerModels, catalog.defaultPlannerModel]
        ]) {
          if (!Array.isArray(ids) || !ids.every(id => typeof id === "string")) {
            throw new Error("The server returned an invalid model catalog.");
          }
          const previous = select.value;
          select.replaceChildren(new Option(defaultId ? `Server default · ${defaultId}` : "Server default", ""));
          for (const id of ids) select.add(new Option(id, id));
          select.value = ids.includes(previous) ? previous : "";
          select.disabled = ids.length === 0;
        }
        planner.disabled = planner.disabled || !document.getElementById("agentic-enabled").checked;
        const external = catalog.chatModels.some(id => id.startsWith("external/"));
        status.textContent = "Applies to your next question only; does not change other users. Only operator-enabled models are listed. Availability is not live-checked. Embedding, reranking and grounding stay fixed."
          + (external ? " Models starting with external/ send your question and the retrieved passages to an operator-configured endpoint outside Infomaniak, after the same limited masking; their cost is not priced." : "");
        status.classList.remove("error");
      } catch (error) {
        chat.disabled = true;
        planner.disabled = true;
        chat.replaceChildren(new Option("Server default", ""));
        planner.replaceChildren(new Option("Server default", ""));
        status.textContent = `Model selection unavailable: ${error.message} Using server defaults.`;
        status.classList.add("error");
      }
    }

    document.getElementById("agentic-enabled").addEventListener("change", event => {
      document.getElementById("planner-model").disabled = !event.target.checked
        || document.getElementById("planner-model").options.length <= 1;
    });

    async function loadStorage() {
      try {
        renderStorage(await responseJson(await apiFetch("/api/storage")));
      } catch (error) {
        console.error("Could not load storage usage", error);
        const failure = document.createElement("li");
        failure.className = "indexed-empty file-status error";
        failure.textContent = `Could not load storage usage: ${error.message}`;
        indexedFileList.replaceChildren();
        indexedFileList.append(failure);
        storageMessage.textContent = error.message;
        storageMessage.classList.add("error");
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
        setAuthenticated(true);
        accountName.textContent = account.displayName || account.subject;
        accountName.title = accountName.textContent;
        loginLink.hidden = true;
        document.getElementById("logout-button").hidden = false;
        await loadWorkspaces();
      } catch (error) {
        if (error.message.includes("(401)")) {
          setAuthenticated(false);
          loginLink.hidden = false;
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
      questionInput.value = "";
      askButton.disabled = true;
      chatStatus.classList.remove("error");
      chatStatus.textContent = "Searching your knowledge...";
      const agentic = document.getElementById("agentic-enabled").checked;
      if (agentic) {
        chatStatus.textContent = "Agent is planning workspace tools, searching evidence, and preparing an answer…";
        agentStatus.textContent = "Agent run in progress · planner, workspace-scoped tools, evidence ranking, and answer generation.";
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
          assistantMode: document.getElementById("assistant-mode").value,
          chatModel: document.getElementById("chat-model").value || null,
          ...(agentic ? { plannerModel: document.getElementById("planner-model").value || null } : {})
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
          ? `Agent completed ${result.steps.length} trace steps. Review the plan, tools, comparison, and source passages below.`
          : "";
        if (agentic) {
          const completedSteps = result.steps.filter(step => step.status === "completed").length;
          agentStatus.textContent = `Last run completed · ${completedSteps} completed steps out of at most ${result.maxSteps}. Expand the answer trace to inspect each tool and result.`;
        }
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
          signIn.href = "/oauth2/authorization/keycloak";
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
        if (agentic) {
          agentStatus.textContent = `Last run failed · ${error.message}`;
        }
      } finally {
        askButton.disabled = false;
        questionInput.focus();
      }
    });
    document.getElementById("compare-button").addEventListener("click", async () => {
      const firstKey = document.getElementById("compare-first").value;
      const secondKey = document.getElementById("compare-second").value;
      const results = document.getElementById("compare-results");
      if (!firstKey || !secondKey) return;
      results.textContent = "Comparing extracted text…";
      try {
        const comparison = await responseJson(await apiFetch("/api/documents/compare", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ firstKey, secondKey })
        }));
        results.replaceChildren(renderComparison(comparison));
      } catch (error) {
        results.textContent = error.message;
      }
    });
    loadAccount();
