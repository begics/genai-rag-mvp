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
    let csrfToken;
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

    async function apiFetch(url, options = {}) {
      const method = (options.method || "GET").toUpperCase();
      const headers = new Headers(options.headers || {});
      if (activeWorkspaceId) headers.set("X-Workspace-ID", activeWorkspaceId);
      if (!["GET", "HEAD", "OPTIONS", "TRACE"].includes(method)) {
        if (!csrfToken) {
          csrfToken = (await responseJson(await fetch("/api/csrf"))).token;
        }
        headers.set("X-XSRF-TOKEN", csrfToken);
      }
      return fetch(url, { ...options, headers });
    }

    async function responseJson(response) {
      const body = await response.text();
      let payload;
      try { payload = body ? JSON.parse(body) : {}; } catch {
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

    // Reads a query as server-sent events. Steps and draft text are reported while it runs; the returned
    // result is the verified answer, which can differ from the draft.
    async function streamAnswer(url, payload, { onStep, onDraft }) {
      const response = await apiFetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "text/event-stream, application/json" },
        body: JSON.stringify(payload)
      });
      if (!response.ok || !response.body
          || !(response.headers.get("Content-Type") || "").startsWith("text/event-stream")) {
        return responseJson(response);
      }
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      let buffer = "";
      let result;
      const dispatch = frame => {
        let event = "message";
        const data = [];
        for (const line of frame.split("\n")) {
          if (line.startsWith("event:")) event = line.slice(6).trim();
          else if (line.startsWith("data:")) data.push(line.slice(5).replace(/^ /, ""));
        }
        if (!data.length) return;
        const value = JSON.parse(data.join("\n"));
        if (event === "step") onStep(value);
        else if (event === "draft") onDraft(value.text);
        else if (event === "result") result = value;
        else if (event === "error") {
          const reference = value.errorId ? ` Error reference: ${value.errorId}.` : "";
          const error = new Error((value.message || "The answer could not be completed.") + reference);
          error.status = value.status;
          throw error;
        }
      };
      for (;;) {
        const { done, value } = await reader.read();
        buffer += decoder.decode(value || new Uint8Array(), { stream: !done }).replace(/\r\n/g, "\n");
        let end;
        while ((end = buffer.indexOf("\n\n")) >= 0) {
          dispatch(buffer.slice(0, end));
          buffer = buffer.slice(end + 2);
        }
        if (done) break;
      }
      if (!result) throw new Error("The connection ended before the answer was complete. Try again.");
      return result;
    }

    function addMessage(text, kind, sources, question, agentResult, executionMetadata, elapsedMs, answerWorkspaceId) {
      document.getElementById("empty-state")?.remove();
      const message = document.createElement("article");
      message.className = `message ${kind}`;
      const meta = document.createElement("div");
      meta.className = "message-meta";
      meta.textContent = kind === "user" ? "You" : "Assistant";
      const body = document.createElement("div");
      body.className = "message-body";
      body.textContent = text;
      if (kind === "assistant" && (!sources || sources.length === 0)) {
        const notice = document.createElement("p");
        notice.className = "source-empty";
        notice.textContent = "No supporting passages were returned. Try rephrasing or check that the relevant files have been indexed.";
        body.append(notice);
      }
      if (kind === "assistant") {
        const sourceCount = sources?.length ?? 0;
        const details = [`${(elapsedMs / 1000).toFixed(2)} s in browser`,
          `${sourceCount} source passage${sourceCount === 1 ? "" : "s"}`];
        executionMetadata ||= {};
        if (executionMetadata.answerModelId) details.push(`Answer model: ${executionMetadata.answerModelId}`);
        if (executionMetadata.plannerModelId) details.push(`Planner model: ${executionMetadata.plannerModelId}`);
        if (executionMetadata.groundingModelId) details.push(`Grounding model: ${executionMetadata.groundingModelId}`);
        if (executionMetadata.traceId) details.push(`Trace: ${executionMetadata.traceId}`);
        if (executionMetadata.diagnosticId) {
          details.push(`Diagnostics: ${executionMetadata.diagnosticId}`);
          details.push("Verification: inspect diagnostic");
        } else {
          details.push("Verification: not available here");
        }
        if (executionMetadata.answerCacheHit !== null && executionMetadata.answerCacheHit !== undefined) {
          details.push(`Answer cache: ${executionMetadata.answerCacheHit ? "hit" : "miss"}`);
        }
        if (details.length) {
          const provenance = document.createElement("p");
          provenance.className = "model-provenance";
          provenance.textContent = details.join(" · ");
          body.append(provenance);
        }
      }
      message.append(meta, body);
      if (kind === "assistant" && executionMetadata.diagnosticId && answerWorkspaceId) {
        const trace = document.createElement("details");
        trace.className = "diagnostic-trace";
        const summary = document.createElement("summary");
        summary.textContent = "Inspect recorded diagnostic";
        const status = document.createElement("p");
        status.textContent = "Open to load the workspace-scoped diagnostic.";
        const mapRoot = document.createElement("div");
        mapRoot.id = `diagnostic-map-${executionMetadata.diagnosticId}`;
        trace.append(summary, status, mapRoot);
        let loaded = false;
        trace.addEventListener("toggle", async () => {
          if (!trace.open || loaded) return;
          loaded = true;
          status.textContent = "Loading diagnostic…";
          try {
            const id = encodeURIComponent(executionMetadata.diagnosticId);
            const response = await fetch(`/api/query-diagnostics/${id}`, {
              credentials: "same-origin", headers: { "X-Workspace-ID": answerWorkspaceId }
            });
            const diagnostic = await responseJson(response);
            const observed = {};
            if (Number.isFinite(diagnostic.plannerDurationMs) && diagnostic.plannerDurationMs >= 0) {
              observed.plan = `Planner call · ${diagnostic.plannerDurationMs} ms`;
            }
            if (Number.isFinite(diagnostic.searchDurationMs) && diagnostic.searchDurationMs >= 0) {
              observed.search = `Search including embedding · ${diagnostic.searchDurationMs} ms`;
            }
            if (Number.isFinite(diagnostic.rerankDurationMs) && diagnostic.rerankDurationMs >= 0) {
              observed.rerank = `${diagnostic.rerankDurationMs} ms`;
            }
            if (diagnostic.verification === "CACHE_HIT_NO_NEW_VERIFICATION") {
              observed.answer = "Cached answer";
            } else if (diagnostic.verification === "ACCEPTED_NOT_PROOF_OF_CORRECTNESS"
                || diagnostic.verification === "REJECTED") {
              observed.answer = "Draft recorded";
              observed.check = diagnostic.verification === "REJECTED" ? "Withheld" : "Supported";
            } else if (diagnostic.verification === "ERROR") {
              if (diagnostic.groundingDurationMs != null) {
                observed.answer = "Draft recorded";
                observed.check = "Grounding error";
              } else {
                observed.answer = "Generation-stage error";
              }
            }
            if (observed.answer && Number.isFinite(diagnostic.answerDurationMs) && diagnostic.answerDurationMs >= 0) {
              observed.answer += ` · ${diagnostic.answerDurationMs} ms`;
            }
            if (observed.check && Number.isFinite(diagnostic.groundingDurationMs) && diagnostic.groundingDurationMs >= 0) {
              observed.check += ` · ${diagnostic.groundingDurationMs} ms`;
            }
            window.HowMap.mount(mapRoot, { path: observed, unobservedAreUnknown: true });
            const observedModels = [
              diagnostic.answerModelId && `Answer model: ${diagnostic.answerModelId}`,
              diagnostic.groundingModelId && `Grounding model: ${diagnostic.groundingModelId}`,
              diagnostic.plannerModelId && `Planner model: ${diagnostic.plannerModelId}`,
              diagnostic.errorType && `Recorded error type: ${diagnostic.errorType}`
            ].filter(Boolean).join(" · ");
            status.textContent = `Recorded verification: ${diagnostic.verification}. ${observedModels ? observedModels + ". " : ""}`
              + "Unmarked steps were not recorded here, not necessarily skipped. Some stage timings are unavailable; "
              + "support is not proof of correctness. Diagnostics expire after seven days.";
          } catch (error) {
            loaded = false;
            status.textContent = `Diagnostic could not be loaded: ${error.message}. Close and reopen to retry.`;
          }
        });
        message.append(trace);
      }
      if (agentResult) {
        const trace = document.createElement("details");
        trace.className = "agent-trace";
        const summary = document.createElement("summary");
        const completed = agentResult.steps.filter(step => step.status === "completed").length;
        summary.textContent = `How this answer was found · ${completed} completed step${completed === 1 ? "" : "s"}`;
        const searchSteps = agentResult.steps.filter(step => step.tool === "workspace-search");
        const comparisonStep = agentResult.steps.find(step => step.tool === "document-compare");
        const planSummary = document.createElement("p");
        planSummary.className = "agent-summary";
        const planLabel = document.createElement("strong");
        planLabel.textContent = "Plan summary: ";
        const queries = searchSteps.map(step => step.detail
          .replace(/^Planned query: /, "")
          .replace(/\. Executed in the bounded combined search run\.$/, ""));
        planSummary.append(planLabel, document.createTextNode(
          queries.length ? `searched the workspace for ${queries.join("; ")}` : "no workspace searches were run"));
        if (comparisonStep?.status === "completed") {
          planSummary.append(document.createTextNode(" and compared the selected workspace documents"));
        }
        planSummary.append(document.createTextNode("."));

        const evidenceSummary = document.createElement("p");
        evidenceSummary.className = "agent-summary";
        const evidenceLabel = document.createElement("strong");
        evidenceLabel.textContent = "Evidence summary: ";
        const sourceCount = sources?.length ?? 0;
        const documentCount = new Set((sources ?? []).map(source => source.documentId)).size;
        evidenceSummary.append(evidenceLabel, document.createTextNode(sourceCount
          ? `returned ${sourceCount} source passage${sourceCount === 1 ? "" : "s"} from ${documentCount} document${documentCount === 1 ? "" : "s"}. Expand the source cards below to inspect them.`
          : "no source passages were returned for this answer."));
        const explanationNote = document.createElement("small");
        explanationNote.className = "agent-summary-note";
        explanationNote.textContent = "This summarizes application actions and returned sources; it is not raw model reasoning.";
        evidenceSummary.append(explanationNote);
        const steps = document.createElement("ol");
        for (const step of agentResult.steps) {
          const item = document.createElement("li");
          const title = document.createElement("strong");
          title.textContent = `${step.title} · ${step.status}`;
          const detail = document.createElement("div");
          detail.textContent = step.detail;
          item.append(title, detail);
          if (step.durationMillis > 0) {
            const duration = document.createElement("small");
            duration.textContent = `${step.durationMillis} ms`;
            item.append(duration);
          }
          steps.append(item);
        }
        trace.append(summary, planSummary, evidenceSummary, steps);
        if (agentResult.comparison) {
          const diff = renderComparison(agentResult.comparison);
          diff.classList.add("agent-comparison");
          trace.append(diff);
        }
        message.append(trace);
      }
      if (sources && sources.length) {
        const list = document.createElement("ul");
        list.className = "sources";
        for (const source of sources) {
          const item = document.createElement("li");
          const disclosure = document.createElement("details");
          disclosure.className = "source-reference";
          const summary = document.createElement("summary");
          summary.textContent = `${source.source} — passage ${source.chunk + 1}`
            + (Number.isInteger(source.pageNumber) && source.pageNumber > 0
              ? ` · PDF page ${source.pageNumber}` : "");
          const excerpt = document.createElement("p");
          excerpt.className = "source-excerpt";
          excerpt.textContent = source.excerpt;
          disclosure.append(summary, excerpt);
          if (source.statistics) {
            const statistics = source.statistics;
            const known = value => value == null ? "unknown" : String(value);
            const metadata = document.createElement("p");
            metadata.className = "source-statistics";
            metadata.textContent = `Document statistics: PDF pages reported by converter ${known(statistics.physicalPages)}; `
              + `presentation slides reported by converter ${known(statistics.slideCount)}; `
              + `detected pictures ${known(statistics.detectedPictures)}; detected tables ${known(statistics.detectedTables)}; `
              + `extracted text characters ${known(statistics.characters)}, letters ${known(statistics.letters)}, `
              + `words ${known(statistics.words)}. Counts are based on extracted text or converter detections, `
              + "which may be incomplete; citation and quotation counts are unknown.";
            disclosure.append(metadata);
          }
          const openSource = document.createElement("button");
          openSource.type = "button";
          openSource.className = "source-open";
          openSource.textContent = "Open indexed source context";
          openSource.addEventListener("click", async () => {
            openSource.disabled = true;
            try {
              const context = await responseJson(await apiFetch(
                `/api/documents/${encodeURIComponent(source.documentId)}/content?${new URLSearchParams({ chunk: source.chunk, excerpt: source.excerpt })}`));
              const preview = document.createElement("pre");
              preview.className = "source-context";
              const offset = context.matchOffset;
              if (offset >= 0 && source.excerpt) {
                preview.append(document.createTextNode(context.text.slice(0, offset)));
                const match = document.createElement("mark");
                match.className = "source-match";
                match.textContent = context.text.slice(offset, offset + source.excerpt.length);
                preview.append(match, document.createTextNode(context.text.slice(offset + source.excerpt.length)));
              } else {
                preview.textContent = context.text;
              }
              disclosure.querySelector(".source-context")?.remove();
              disclosure.append(preview);
              openSource.textContent = `${context.filename} · extracted text`;
            } catch (error) {
              openSource.textContent = error.message;
            } finally {
              openSource.disabled = false;
            }
          });
          disclosure.append(openSource);
          item.append(disclosure);
          list.append(item);
        }
        body.append(list);
      }
      if (kind === "assistant") {
        const feedbackDetails = document.createElement("details");
        feedbackDetails.className = "feedback-details";
        const feedbackSummary = document.createElement("summary");
        feedbackSummary.textContent = "Was this answer helpful?";
        const controls = document.createElement("div");
        controls.className = "feedback-controls";
        const helpful = document.createElement("button");
        helpful.type = "button";
        helpful.className = "feedback-button";
        helpful.textContent = "Helpful";
        const unhelpful = document.createElement("button");
        unhelpful.type = "button";
        unhelpful.className = "feedback-button";
        unhelpful.textContent = "Not helpful";
        const comment = document.createElement("input");
        comment.className = "feedback-comment";
        comment.maxLength = 2000;
        comment.setAttribute("aria-label", "Optional feedback comment");
        comment.placeholder = "Optional comment";
        controls.append(helpful, unhelpful, comment);
        feedbackDetails.append(feedbackSummary, controls);
        message.append(feedbackDetails);
        for (const [button, isHelpful] of [[helpful, true], [unhelpful, false]]) {
          button.addEventListener("click", async () => {
            button.disabled = true;
            try {
              await responseJson(await apiFetch("/api/feedback", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                  question: question || "",
                  answer: text,
                  helpful: isHelpful,
                  comment: comment.value.trim() || null,
                  sourceIds: (sources || []).map(source => source.documentId),
                  diagnosticId: executionMetadata?.diagnosticId || null
                })
              }));
              helpful.classList.toggle("selected", isHelpful);
              unhelpful.classList.toggle("selected", !isHelpful);
              comment.disabled = true;
              await loadFeedbackSummary();
            } catch (error) {
              button.disabled = false;
              chatStatus.textContent = error.message;
              chatStatus.classList.add("error");
            }
          });
        }
      }
      chatLog.append(message);
      message.scrollIntoView({ behavior: "smooth", block: "nearest" });
      return message;
    }

    function addThinkingIndicator() {
      const message = document.createElement("article");
      message.className = "message assistant";
      message.setAttribute("aria-label", "Assistant is thinking");
      const meta = document.createElement("div");
      meta.className = "message-meta";
      meta.textContent = "Assistant";
      const body = document.createElement("div");
      body.className = "message-body thinking";
      body.setAttribute("aria-hidden", "true");
      for (let i = 0; i < 3; i++) body.append(document.createElement("span"));
      message.append(meta, body);
      chatLog.append(message);
      message.scrollIntoView({ behavior: "smooth", block: "nearest" });
      return message;
    }

    // Replaces the dots with the text generated so far. It stays hidden from assistive technology:
    // only the verified answer is announced.
    function showDraft(thinking, text) {
      let draft = thinking.querySelector(".draft-text");
      if (!draft) {
        const body = thinking.querySelector(".message-body");
        body.classList.remove("thinking");
        body.classList.add("draft");
        body.replaceChildren();
        draft = document.createElement("div");
        draft.className = "draft-text";
        const note = document.createElement("p");
        note.className = "draft-note";
        note.textContent = "Draft · being checked against your sources";
        body.append(draft, note);
      }
      draft.textContent += text;
      thinking.scrollIntoView({ block: "nearest" });
    }

    function updateFileSelection() {
      const files = selectedFiles;
      const selectedBytes = files.reduce((total, file) => total + file.size, 0);
      const exceedsQuota = currentStorage && currentStorage.s3UsedBytes + selectedBytes > currentStorage.s3LimitBytes;
      const exceedsFileLimit = files.some(file => file.size > maxIndexFileBytes);
      const exceedsBatch = files.length > maxUploadBatchFiles || selectedBytes > maxUploadBatchBytes;
      uploadButton.disabled = !isAuthenticated || files.length === 0 || exceedsQuota || exceedsFileLimit || exceedsBatch;
      uploadButton.textContent = exceedsQuota ? "Over storage limit"
        : exceedsFileLimit ? "A file exceeds 100 MiB"
          : files.length > maxUploadBatchFiles ? "Select at most 100 files"
            : selectedBytes > maxUploadBatchBytes ? "Batch exceeds 500 MiB"
              : files.length
        ? `Upload ${files.length} selected file${files.length === 1 ? "" : "s"}`
        : "Choose files first";
      if (exceedsQuota) {
        storageMessage.textContent = "These files exceed your remaining S3 space. Delete stored files before uploading.";
        storageMessage.classList.add("error");
      } else {
        storageMessage.textContent = "Each limit is 1 GB across all your workspaces.";
        storageMessage.classList.remove("error");
      }
      folderButton.disabled = !isAuthenticated || exceedsQuota;
      folderButton.title = exceedsQuota ? "Selected files exceed the remaining storage quota" : "Upload a directory";
    }

    function formatBytes(bytes) {
      if (bytes >= 1_000_000_000) return `${(bytes / 1_000_000_000).toFixed(2)} GB`;
      if (bytes >= 1_000_000) return `${(bytes / 1_000_000).toFixed(1)} MB`;
      if (bytes >= 1_000) return `${Math.round(bytes / 1_000)} KB`;
      return `${bytes} bytes`;
    }

    function isTranscribableName(name) {
      return /\.(aac|flac|m4a|mp3|mp4|ogg|opus|wav|webm|wma)$/i.test(name);
    }

    function renderInvoiceResult(result) {
      const details = document.createElement("details");
      details.className = "invoice-result";
      const summary = document.createElement("summary");
      summary.textContent = "Invoice fields · review before use";
      const fields = document.createElement("ul");
      fields.className = "invoice-fields";
      const labels = [
        ["Supplier", result.supplier],
        ["Invoice number", result.invoiceNumber],
        ["Invoice date", result.invoiceDate],
        ["Due date", result.dueDate],
        ["Currency", result.currency],
        ["Total", result.total]
      ];
      for (const [label, field] of labels) {
        const item = document.createElement("li");
        const title = document.createElement("strong");
        title.textContent = label;
        const value = document.createElement("span");
        value.textContent = field.value ?? "Not found";
        item.append(title, value);
        if (field.evidence) {
          const evidence = document.createElement("small");
          evidence.textContent = `Evidence: “${field.evidence}”`;
          item.append(evidence);
        }
        fields.append(item);
      }
      details.append(summary, fields);
      if (result.validationIssues?.length) {
        const issues = document.createElement("ul");
        issues.className = "invoice-validation";
        for (const issue of result.validationIssues) {
          const item = document.createElement("li");
          item.textContent = `${issue.field}: ${issue.message}`;
          issues.append(item);
        }
        details.append(issues);
      }
      return details;
    }

    function renderStorage(storage) {
      currentStorage = storage;
      updateCompareOptions(storage.files);
      s3UsageLabel.textContent = `${formatBytes(storage.s3UsedBytes)} / 1 GB`;
      s3UsageBar.value = storage.s3UsedBytes;
      indexUsageLabel.textContent = `${formatBytes(storage.indexUsedBytes)} / 1 GB`;
      indexUsageBar.value = storage.indexUsedBytes;
      fileCount.textContent = String(storage.files.length);
      fileCount.setAttribute("aria-label", `${storage.files.length} stored file${storage.files.length === 1 ? "" : "s"}`);
      indexedFileList.replaceChildren();
      if (!storage.files.length) {
        const empty = document.createElement("li");
        empty.className = "indexed-empty";
        empty.textContent = "No files have been uploaded to this workspace yet.";
        indexedFileList.append(empty);
        updateEmptyState(storage.files);
        updateFileSelection();
        return;
      }
      for (const file of storage.files) {
        const row = document.createElement("li");
        row.className = "file-row";
        const name = document.createElement("div");
        name.className = "file-name";
        name.textContent = file.filename;
        const details = document.createElement("div");
        details.className = "file-status";
        const activeJob = currentJobs.find(job => job.source === file.key
          && isJobActive(job));
        const reviewJob = currentJobs.find(job => job.source === file.key
          && job.status === "AWAITING_APPROVAL");
        if (activeJob) {
          details.textContent = `Indexing · ${stageLabels[activeJob.stage] || activeJob.stage}`;
        } else if (reviewJob) {
          details.textContent = "Awaiting approval · review the quoted findings and uncertainty";
        } else if (file.indexed) {
          details.textContent = `Indexed · ${file.chunks} chunks · ${formatBytes(file.indexedBytes)} index data`
            + (file.sizeBytes > maxIndexFileBytes ? " · re-indexing unavailable above 100 MiB" : "");
        } else if (file.indexable) {
          details.textContent = file.sizeBytes > maxIndexFileBytes
            ? "Stored in S3 · too large to index (100 MiB maximum)"
            : "Stored in S3 · ready to index";
        } else if (isTranscribableName(file.filename)) {
          details.textContent = "Stored in S3 · audio/video transcription is not configured in this mode";
        } else {
          details.textContent = "Stored in S3 · this format cannot be indexed";
        }
        const actions = document.createElement("div");
        const extractionSupported = /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(file.filename);
        if (file.indexable && file.sizeBytes <= maxIndexFileBytes) {
          const indexButton = document.createElement("button");
          const idempotencyKey = crypto.randomUUID();
          indexButton.type = "button";
          indexButton.className = "row-action";
          indexButton.textContent = file.indexed ? "Re-screen and re-index" : "Screen and request approval";
          indexButton.disabled = Boolean(activeJob || reviewJob);
          indexButton.addEventListener("click", async () => {
            indexButton.disabled = true;
            try {
              await responseJson(await apiFetch("/api/indexing-jobs/s3", {
                method: "POST",
                headers: { "Content-Type": "application/json", "Idempotency-Key": idempotencyKey },
                body: JSON.stringify({ key: file.key })
              }));
              await refreshIndexingJobs();
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
              indexButton.disabled = false;
            }
          });
          actions.append(indexButton);
        }
        if (extractionSupported && file.sizeBytes <= maxIndexFileBytes) {
          const extractButton = document.createElement("button");
          extractButton.type = "button";
          extractButton.className = "row-action";
          extractButton.textContent = "Extract invoice data";
          extractButton.disabled = Boolean(activeJob);
          extractButton.addEventListener("click", async () => {
            extractButton.disabled = true;
            extractButton.textContent = "Extracting…";
            try {
              const result = await responseJson(await apiFetch("/api/documents/extract-invoice", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ key: file.key })
              }));
              actions.querySelector(".invoice-result")?.remove();
              actions.append(renderInvoiceResult(result));
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
            } finally {
              extractButton.disabled = Boolean(activeJob);
              extractButton.textContent = "Extract invoice data";
            }
          });
          actions.append(extractButton);
        }
        const deleteButton = document.createElement("button");
        deleteButton.type = "button";
        deleteButton.className = "row-action danger";
        deleteButton.textContent = "Delete";
        deleteButton.disabled = Boolean(activeJob || reviewJob);
        deleteButton.title = activeJob || reviewJob
          ? "Finish or reject the review before deleting"
          : "Delete this file and its index";
        deleteButton.addEventListener("click", async () => {
          if (!window.confirm(`Delete "${file.filename}" from S3 and remove its indexed data?`)) return;
          deleteButton.disabled = true;
          try {
            await apiFetch(`/api/uploads?${new URLSearchParams({ key: file.key })}`, {
              method: "DELETE"
            });
            await loadStorage();
            await refreshIndexingJobs();
          } catch (error) {
            storageMessage.textContent = error.message;
            storageMessage.classList.add("error");
            deleteButton.disabled = false;
          }
        });
        actions.append(deleteButton);
        row.append(name, details, actions);
        indexedFileList.append(row);
      }
      updateEmptyState(storage.files);
      updateFileSelection();
    }

    function updateEmptyState(files) {
      const emptyState = document.getElementById("empty-state");
      if (!emptyState) return;
      const indexedCount = files.filter(file => file.indexed).length;
      const activeJob = currentJobs.some(isJobActive);
      const reviewPending = currentJobs.some(job => job.status === "AWAITING_APPROVAL");
      const title = emptyState.querySelector("h3");
      const description = emptyState.querySelector("#empty-description");
      const suggestions = emptyState.querySelector("#suggestions");
      if (indexedCount > 0) {
        title.textContent = "Ask about your documents";
        description.textContent = "Each question is searched independently. Check the source passages to verify an answer.";
        suggestions.hidden = false;
      } else if (reviewPending) {
        title.textContent = "Review your file to make it searchable";
        description.textContent = "Check the screening findings in Indexing and review, then approve the file before asking questions.";
        suggestions.hidden = true;
      } else if (activeJob) {
        title.textContent = "Your file is being prepared";
        description.textContent = "You can ask questions after screening and approval are complete.";
        suggestions.hidden = true;
      } else if (files.length > 0) {
        title.textContent = "Your files are not searchable yet";
        description.textContent = "Choose “Screen and request approval” next to a supported file. Review the findings and approve it to add it to search.";
        suggestions.hidden = true;
      } else {
        title.textContent = "Start with a file";
        description.textContent = "Upload a file in Your knowledge, then screen and approve it before asking questions.";
        suggestions.hidden = true;
      }
    }

    function updateCompareOptions(files) {
      const firstSelect = document.getElementById("compare-first");
      const secondSelect = document.getElementById("compare-second");
      for (const [select, label] of [[firstSelect, "First document…"], [secondSelect, "Second document…"]]) {
        const selected = select.value;
        select.replaceChildren(new Option(label, ""));
        for (const file of files.filter(item =>
          item.indexable && item.sizeBytes <= maxIndexFileBytes && /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(item.filename))) {
          select.add(new Option(file.filename, file.key));
        }
        if (Array.from(select.options).some(option => option.value === selected)) select.value = selected;
      }
      document.getElementById("compare-button").disabled =
        !isAuthenticated || files.filter(item =>
          item.indexable && item.sizeBytes <= maxIndexFileBytes && /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(item.filename)).length < 2;
    }

    function renderComparison(comparison) {
      const panel = document.createElement("section");
      panel.className = "compare-results";
      const heading = document.createElement("strong");
      heading.textContent = `${comparison.firstFilename} → ${comparison.secondFilename}`;
      panel.append(heading);
      for (const [label, entries] of [
        ["Only in first document", comparison.removedParagraphs],
        ["Only in second document", comparison.addedParagraphs]
      ]) {
        const title = document.createElement("p");
        title.textContent = label;
        panel.append(title);
        const list = document.createElement("ul");
        for (const text of entries) {
          const item = document.createElement("li");
          item.textContent = text;
          list.append(item);
        }
        if (!entries.length) {
          const item = document.createElement("li");
          item.textContent = "No differences";
          list.append(item);
        }
        panel.append(list);
      }
      return panel;
    }

    function addFileRow(file) {
      const row = document.createElement("li");
      row.className = "file-row";
      const name = document.createElement("div");
      name.className = "file-name";
      name.textContent = file.name;
      const status = document.createElement("div");
      status.className = "file-status";
      status.textContent = "Uploading...";
      row.append(name, status);
      fileList.prepend(row);
      return { row, status };
    }

    async function uploadFiles(files) {
      const rows = files.map(addFileRow);
      try {
        const data = new FormData();
        const relativePaths = files.map(file => file.webkitRelativePath);
        for (const file of files) {
          data.append("files", file);
        }
        if (relativePaths.every(path => path)) {
          for (const relativePath of relativePaths) {
            data.append("relativePaths", relativePath);
          }
        }
        const uploadedFiles = await responseJson(await apiFetch("/api/uploads/batch", {
          method: "POST",
          headers: { "Idempotency-Key": crypto.randomUUID() },
          body: data
        }));
        uploadedFiles.forEach((uploaded, index) => {
          const status = rows[index].status;
          status.textContent = `Stored in private storage · ${(uploaded.sizeBytes / 1024 / 1024).toFixed(2)} MiB`;
          if (uploaded.indexable && uploaded.sizeBytes > maxIndexFileBytes) {
            status.textContent += " · Files over 100 MiB cannot be indexed.";
          } else if (!uploaded.indexable) {
            status.textContent += isTranscribableName(uploaded.filename)
              ? " · Audio/video transcription is not configured in this mode."
              : " · This format cannot be indexed.";
          } else if (isTranscribableName(uploaded.filename)) {
            status.textContent += " · Whisper transcription and AI screening run only after you submit it for review.";
          }
        });
        await loadStorage();
      } catch (error) {
        for (const { status } of rows) {
          status.textContent = `Batch upload failed: ${error.message}. Refresh the library to confirm the result.`;
          status.classList.add("error");
        }
      }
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
        status.textContent = "Applies to your next question only; does not change other users. Only operator-enabled models are listed. Availability is not live-checked. Embedding, reranking and grounding stay fixed.";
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

    async function loadPipelineInfo() {
      setCurrentModelsState("loading");
      try {
        const info = await responseJson(await apiFetch("/api/pipeline-info"));
        pipelineModels.transcriptionSummary.textContent = info.transcriptionService;
        pipelineModels.provider.textContent = info.provider;
        pipelineModels.embeddingService.textContent = `${info.provider} · ${info.embeddingService}`;
        pipelineModels.embedding.textContent = `${info.embeddingModel} · ${info.embeddingDimensions} dimensions`;
        pipelineModels.embeddingSummary.textContent =
          `${info.provider} · ${info.embeddingModel} · ${info.embeddingDimensions} dimensions`;
        pipelineModels.queryEmbedding.textContent = `${info.embeddingService} · ${info.embeddingModel}`;
        pipelineModels.rerankService.textContent = info.rerankService;
        pipelineModels.rerank.textContent = info.rerankModel;
        const rerankProvider = info.rerankService.startsWith("Infomaniak")
          ? "Infomaniak"
          : info.rerankService.startsWith("Local Ollama")
            ? "Local Ollama"
            : info.provider;
        pipelineModels.rerankSummary.textContent =
          `${rerankProvider} · ${info.rerankModel} · ${info.rerankService}`;
        pipelineModels.chatService.textContent = `${info.provider} · ${info.chatService}`;
        pipelineModels.chat.textContent = info.chatModel;
        const chatContext = Number.isInteger(info.chatContextTokens)
          ? ` · configured context: ${info.chatContextTokens.toLocaleString("en-US")} tokens`
          : "";
        pipelineModels.chatSummary.textContent =
          `${info.provider} · ${info.chatModel} · ${info.chatService}${chatContext}`;
        pipelineModels.groundingSummary.textContent = info.provider === "Offline demo mode"
          ? "Deterministic local grounding check · no model call"
          : `${info.provider} · ${info.chatModel} · ${info.chatService}`;
        pipelineModels.agentPlanner.textContent = info.agentPlanner;
        const documentScreening = info.provider === "Infomaniak AI"
          ? info.agentPlanner
          : info.provider === "Local Ollama"
            ? info.chatModel
            : "Unavailable in offline mode; screening fails closed";
        pipelineModels.documentScreeningStep.textContent = documentScreening;
        pipelineModels.documentScreeningSummary.textContent = info.provider === "Offline demo mode"
          ? documentScreening
          : `${info.provider} · ${documentScreening} · ${info.provider === "Infomaniak AI"
            ? "Infomaniak structured-output API"
            : info.chatService}`;
        if (info.provider === "Infomaniak AI") {
          providerCapabilityNote.textContent =
            `Infomaniak provides evidence screening; supported audio/video uses ${info.transcriptionService}.`;
          screeningPrivacyDescription.textContent =
            "Extracted text is sent to Infomaniak for evidence-based screening when you request indexing.";
          transcriptionPrivacyDescription.textContent =
            "Original audio/video sent for Whisper transcription is not redacted.";
          modelDataRouteDescription.textContent =
            "Destination: Infomaniak AI. Text requests (screening, embeddings, reranking, planning, answers, and optional extraction) use limited masking for detected emails, phone numbers, and Luhn-valid payment-card numbers. This does not cover every personal detail; original audio/video sent to Whisper is not redacted.";
        } else if (info.provider === "Local Ollama") {
          const localTranscription = info.transcriptionService === "Local Apple MLX Whisper";
          providerCapabilityNote.textContent =
            localTranscription
              ? "Local Ollama screens text; supported audio/video is transcribed by MLX Whisper on the Mac host."
              : "Local Ollama screens text; audio/video transcription is not configured.";
          screeningPrivacyDescription.textContent =
            "Extracted text is screened locally by Ollama on this machine when you request indexing.";
          transcriptionPrivacyDescription.textContent =
            localTranscription
              ? "Original audio/video is sent to the local MLX Whisper service on the Mac host; no Infomaniak transcription call is made."
              : "Audio/video transcription is unavailable in this configuration.";
          const infomaniakReranking = info.rerankService.startsWith("Infomaniak");
          modelDataRouteDescription.textContent = infomaniakReranking
            ? `Destinations: embeddings, answers, planning, document screening, invoice extraction, and grounding checks use the configured Ollama endpoint; reranking sends the question and candidate passages to Infomaniak after limited email/phone/payment-card pattern masking. ${localTranscription ? "Audio/video goes to local MLX Whisper on the Mac host." : "Audio/video transcription is unavailable."} Confirm the Ollama URL is trusted and local if you expect those other model calls to stay on your machine.`
            : `Destination: the configured Ollama endpoint, not Infomaniak. Embedding, reranking, answer, planner, and extraction requests send their listed text inputs to that endpoint; document screening applies limited email/phone/payment-card pattern masking only. ${localTranscription ? "Audio/video goes to local MLX Whisper on the Mac host." : "Audio/video transcription is unavailable."} Confirm the Ollama URL is trusted and local if you expect data to stay on your machine.`;
        } else {
          providerCapabilityNote.textContent = "Offline mode cannot screen or transcribe.";
          screeningPrivacyDescription.textContent =
            "Document screening is unavailable in offline mode and fails closed.";
          transcriptionPrivacyDescription.textContent =
            info.transcriptionService + ".";
          modelDataRouteDescription.textContent =
            "Destination: no model endpoint for ordinary offline indexing, search, or chat; these use hash-based demo embeddings, pass-through ranking, and a canned response. Screening is unavailable and fails closed. If the optional Ollama planner is enabled, it sends the question and indexed-document metadata—not document contents—to its configured Ollama endpoint.";
        }
        const plannerContext = Number.isInteger(info.agentPlannerContextTokens)
          ? ` · configured context: ${info.agentPlannerContextTokens.toLocaleString("en-US")} tokens`
          : "";
        pipelineModels.plannerSummary.textContent = `${info.agentPlanner}${plannerContext}`;
        pipelineModels.agentTools.textContent = info.agentTools;
        pipelineModels.agentSearchLimit.textContent = info.maxAgentSearches;
        setCurrentModelsState("loaded");
      } catch (error) {
        if (error.message.includes("(401)")) {
          setAuthenticated(false);
          return;
        }
        setCurrentModelsState("error");
      }
    }

    function renderPipeline(job) {
      const failed = job?.status === "FAILED" || job?.status === "DEAD_LETTER";
      pipelinePanel.classList.toggle("failed", failed);
      const active = isJobActive(job);
      const completed = job?.status === "COMPLETED";
      const stage = job?.stage || "QUEUED";
      const fileName = job?.source?.split("/").pop() || "document";
      if (!job) {
        pipelineStatus.textContent = "No indexing jobs yet. Upload a supported file and submit it for AI screening and approval.";
        pipelineSummaryStatus.textContent = pipelineStatus.textContent;
        pipelineSteps.forEach(step => step.classList.remove("current", "done", "failed"));
        return;
      }

      if (job.status === "AWAITING_APPROVAL") {
        pipelineStatus.textContent =
          `${fileName}: evidence review is ready; human approval is required before indexing.`;
        pipelineSummaryStatus.textContent = pipelineStatus.textContent;
        pipelineSteps.forEach(step => step.classList.remove("current", "done", "failed"));
        return;
      }

      const currentNode = {
        RETRY_WAIT: "queue",
        DEAD_LETTER: "queue",
        QUEUED: "queue",
        READING: "worker",
        TRANSCRIBING: "worker",
        SCREENING: "screening",
        REVIEW_PENDING: "review",
        CHUNKING: "chunks",
        EMBEDDING: "embeddings",
        REINDEXING: "embeddings",
        SAVING: "index",
        COMPLETED: "index"
      }[stage];
      const order = ["browser", "s3", "queue", "worker", "screening", "review", "chunks", "embeddings", "index"];
      const currentIndex = order.indexOf(currentNode);
      pipelineSteps.forEach((step, index) => {
        step.classList.remove("current", "done", "failed");
        if (failed && index === currentIndex) {
          step.classList.add("failed");
        } else if (active && index === currentIndex) {
          step.classList.add("current");
        } else if (completed || (active && index < currentIndex)
            || (failed && index < currentIndex)) {
          step.classList.add("done");
        }
      });

      if (failed) {
        pipelineStatus.textContent = `${fileName}: ${job.errorMessage || stageLabels[job.status]}`;
      } else if (completed) {
        pipelineStatus.textContent = `Last job: ${fileName} — complete, ${job.chunks} chunks stored in PostgreSQL.`;
      } else if (job.status === "REJECTED") {
        pipelineStatus.textContent = `${fileName}: review rejected; this content was not indexed.`;
      } else {
        pipelineStatus.textContent = `Currently processing: ${fileName} — ${stageLabels[stage] || stage}.`;
      }
      pipelineSummaryStatus.textContent = pipelineStatus.textContent;
    }

    function renderIndexingJobs(jobs) {
      indexingJobList.replaceChildren();
      const activeJobs = jobs.filter(isJobActive);
      const highlighted = activeJobs[0] || jobs[0];
      renderPipeline(highlighted);

      if (!jobs.length) {
        const empty = document.createElement("li");
        empty.className = "indexed-empty";
        empty.textContent = "No indexing jobs yet.";
        indexingJobList.append(empty);
      }

      for (const job of jobs) {
        const row = document.createElement("li");
        row.className = "job-row";
        const title = document.createElement("div");
        title.className = "job-title";
        title.textContent = job.source.split("/").pop() || job.source;
        const detail = document.createElement("div");
        detail.className = `job-detail${job.status === "FAILED" || job.status === "DEAD_LETTER" ? " error" : ""}`;
        if (job.status === "COMPLETED") {
          detail.textContent = `Complete · ${job.chunks} chunks indexed · ${job.indexedDocumentId || "document ID unavailable"}`;
        } else if (job.status === "AWAITING_APPROVAL") {
          detail.textContent = "Evidence review · inspect quoted indicators, source locations, and uncertainty before approval.";
        } else if (job.status === "RETRY_WAIT") {
          const due = job.nextAttemptAt ? new Date(job.nextAttemptAt).toLocaleTimeString() : "shortly";
          detail.textContent = `Retry ${job.attemptCount}/4 scheduled for ${due} · ${job.errorMessage || "temporary processing error"}`;
        } else if (job.status === "FAILED" || job.status === "DEAD_LETTER") {
          detail.textContent = job.errorMessage || stageLabels[job.status];
        } else if (job.status === "REJECTED") {
          detail.textContent = "Rejected; content was not indexed.";
        } else {
          detail.textContent = `${job.status === "QUEUED" ? "Queued" : "In progress"} · ${stageLabels[job.stage] || job.stage}`;
        }
        row.append(title, detail);
        const audit = [];
        if (job.uploadedBy) audit.push(`Uploaded by ${job.uploadedBy} at ${job.uploadedAt}`);
        if (job.submittedBy) audit.push(`Submitted by ${job.submittedBy}`);
        if (job.screenedAt) audit.push(`Screened at ${job.screenedAt}`);
        if (job.reviewedBy) audit.push(`${job.status === "REJECTED" ? "Rejected" : "Approved"} by ${job.reviewedBy} at ${job.reviewedAt}`);
        if (job.indexedAt) audit.push(`Indexed at ${job.indexedAt}`);
        if (audit.length) {
          const provenance = document.createElement("small");
          provenance.className = "job-detail";
          provenance.textContent = audit.join(" · ");
          row.append(provenance);
        }
        if (job.status === "AWAITING_APPROVAL") {
          try {
            const findings = JSON.parse(job.reviewFindings || "[]");
            if (findings.length) {
              const list = document.createElement("ul");
              list.className = "job-detail";
              for (const finding of findings) {
                const item = document.createElement("li");
                item.textContent =
                  `${finding.category} · ${finding.location}: “${finding.evidence}” · Uncertainty / missing information: ${finding.uncertainty}`;
                list.append(item);
              }
              row.append(list);
            } else {
              const empty = document.createElement("div");
              empty.className = "job-detail";
              empty.textContent =
                "No specific indicators were cited. This is not a finding that the document is safe; review the original before approving.";
              row.append(empty);
            }
          } catch {
            const invalid = document.createElement("div");
            invalid.className = "job-detail error";
            invalid.textContent = "Screening details could not be displayed; do not approve this item.";
            row.append(invalid);
          }
          const actions = document.createElement("div");
          const approve = document.createElement("button");
          approve.type = "button";
          approve.className = "row-action";
          approve.textContent = "Approve and index";
          approve.addEventListener("click", async () => {
            approve.disabled = true;
            try {
              await responseJson(await apiFetch(`/api/indexing-jobs/${job.id}/approve`, { method: "POST" }));
              await refreshIndexingJobs();
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
              approve.disabled = false;
            }
          });
          const reject = document.createElement("button");
          reject.type = "button";
          reject.className = "row-action danger";
          reject.textContent = "Reject";
          reject.addEventListener("click", async () => {
            if (!window.confirm("Reject this document? Its extracted text will be discarded and not indexed.")) return;
            reject.disabled = true;
            try {
              await responseJson(await apiFetch(`/api/indexing-jobs/${job.id}/reject`, { method: "POST" }));
              await refreshIndexingJobs();
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
              reject.disabled = false;
            }
          });
          actions.append(approve, reject);
          row.append(actions);
        }
        indexingJobList.append(row);
      }

      if (activeJobs.length && !indexingRefreshTimer) {
        indexingRefreshTimer = window.setInterval(refreshIndexingJobs, 3000);
      } else if (!activeJobs.length && indexingRefreshTimer) {
        window.clearInterval(indexingRefreshTimer);
        indexingRefreshTimer = undefined;
      }
    }

    async function refreshIndexingJobs() {
      if (!isAuthenticated || !activeWorkspaceId) return;
      try {
        const jobs = await responseJson(await apiFetch("/api/indexing-jobs"));
        currentJobs = jobs;
        renderIndexingJobs(jobs);
        if (currentStorage) updateEmptyState(currentStorage.files);
        if (!jobs.some(isJobActive)) {
          await loadStorage();
        } else if (currentStorage) {
          renderStorage(currentStorage);
        }
      } catch (error) {
        pipelineStatus.textContent = `Could not load indexing status: ${error.message}`;
      }
    }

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
