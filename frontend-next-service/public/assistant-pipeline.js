// Assistant page: pipeline routing and indexing-job panels. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

    async function loadPipelineInfo() {
      setCurrentModelsState("loading");
      try {
        const info = await responseJson(await apiFetch("/api/pipeline-info"));
        pipelineModels.transcriptionSummary.textContent = info.transcriptionService;
        pipelineModels.embeddingSummary.textContent =
          `${info.provider} · ${info.embeddingModel} · ${info.embeddingDimensions} dimensions`;
        const rerankProvider = info.rerankService.startsWith("Infomaniak")
          ? "Infomaniak"
          : info.rerankService.startsWith("Local Ollama")
            ? "Local Ollama"
            : info.provider;
        pipelineModels.rerankSummary.textContent =
          `${rerankProvider} · ${info.rerankModel} · ${info.rerankService}`;
        const chatContext = Number.isInteger(info.chatContextTokens)
          ? ` · configured context: ${info.chatContextTokens.toLocaleString("en-US")} tokens`
          : "";
        pipelineModels.chatSummary.textContent =
          `${info.provider} · ${info.chatModel} · ${info.chatService}${chatContext}`;
        pipelineModels.groundingSummary.textContent = info.provider === "Offline test mode"
          ? "Deterministic local grounding check · no model call"
          : `${info.provider} · ${info.chatModel} · ${info.chatService}`;
        const documentScreening = info.provider === "Infomaniak AI"
          ? info.agentPlanner
          : "Unavailable in offline mode; screening fails closed";
        pipelineModels.documentScreeningSummary.textContent = info.provider === "Offline test mode"
          ? documentScreening
          : `${info.provider} · ${documentScreening} · ${info.provider === "Infomaniak AI"
            ? "Infomaniak structured-output API"
            : info.chatService}`;
        if (info.provider === "Infomaniak AI") {
          screeningPrivacyDescription.textContent =
            "Extracted text is sent to Infomaniak for evidence-based screening when you request indexing.";
          transcriptionPrivacyDescription.textContent =
            "Original audio/video sent for Whisper transcription is not redacted.";
          modelDataRouteDescription.textContent =
            "Destination: Infomaniak AI. Text requests (screening, embeddings, reranking, planning, and answers) use limited masking for detected emails, phone numbers, and Luhn-valid payment-card numbers. This does not cover every personal detail; original audio/video sent to Whisper is not redacted.";
        } else if (info.provider === "Local Ollama") {
          const localTranscription = info.transcriptionService === "Local Apple MLX Whisper";
          screeningPrivacyDescription.textContent =
            "Extracted text is screened locally by Ollama on this machine when you request indexing.";
          transcriptionPrivacyDescription.textContent =
            localTranscription
              ? "Original audio/video is sent to the local MLX Whisper service on the Mac host; no Infomaniak transcription call is made."
              : "Audio/video transcription is unavailable in this configuration.";
          const infomaniakReranking = info.rerankService.startsWith("Infomaniak");
          modelDataRouteDescription.textContent = infomaniakReranking
            ? `Destinations: embeddings, answers, planning, document screening, and grounding checks use the configured Ollama endpoint; reranking sends the question and candidate passages to Infomaniak after limited email/phone/payment-card pattern masking. ${localTranscription ? "Audio/video goes to local MLX Whisper on the Mac host." : "Audio/video transcription is unavailable."} Confirm the Ollama URL is trusted and local if you expect those other model calls to stay on your machine.`
            : `Destination: the configured Ollama endpoint, not Infomaniak. Embedding, reranking, answer, and planner requests send their listed text inputs to that endpoint; document screening applies limited email/phone/payment-card pattern masking only. ${localTranscription ? "Audio/video goes to local MLX Whisper on the Mac host." : "Audio/video transcription is unavailable."} Confirm the Ollama URL is trusted and local if you expect data to stay on your machine.`;
        } else {
          screeningPrivacyDescription.textContent =
            "Document screening is unavailable in offline mode and fails closed.";
          transcriptionPrivacyDescription.textContent =
            info.transcriptionService + ".";
          modelDataRouteDescription.textContent =
            "Destination: no model endpoint for ordinary offline indexing, search, or chat; these use hash-based test embeddings, pass-through ranking, and a canned response. Screening is unavailable and fails closed. If the optional Ollama planner is enabled, it sends the question and indexed-document metadata—not document contents—to its configured Ollama endpoint.";
        }
        const plannerContext = Number.isInteger(info.agentPlannerContextTokens)
          ? ` · configured context: ${info.agentPlannerContextTokens.toLocaleString("en-US")} tokens`
          : "";
        pipelineModels.plannerSummary.textContent = `${info.agentPlanner}${plannerContext}`;
        setCurrentModelsState("loaded");
      } catch (error) {
        if (error.message.includes("(401)")) {
          setAuthenticated(false);
          return;
        }
        setCurrentModelsState("error");
      }
    }

    function indexingStatus(job) {
      if (!job) return "No indexing jobs yet.";
      const fileName = job.source?.split("/").pop() || "document";
      const stage = job.stage || "QUEUED";
      return `Currently processing: ${fileName} — ${stageLabels[stage] || stage}.`;
    }

    function renderIndexingJobs(jobs) {
      indexingJobList.replaceChildren();
      const visibleJobs = wizardMode && wizardJobId
        ? jobs.filter(job => job.id === wizardJobId)
        : jobs;
      const activeJobs = visibleJobs.filter(isJobActive);
      if (!visibleJobs.length && document.getElementById("wizard-review-step").hidden === false) {
        const empty = document.createElement("li");
        empty.className = "indexed-empty";
        empty.textContent = "Screening details are not available yet. Refresh to check the job status.";
        indexingJobList.append(empty);
      }

      for (const job of visibleJobs) {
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
      if (indexingRefreshPromise) return indexingRefreshPromise;
      indexingRefreshPromise = (async () => {
        try {
          const jobs = await responseJson(await apiFetch("/api/indexing-jobs"));
          currentJobs = jobs;
          syncPreparationWizard(jobs);
          renderIndexingJobs(jobs);
          if (currentStorage) updateEmptyState(currentStorage.files);
          if (!jobs.some(isJobActive)) {
            await loadStorage();
          } else if (currentStorage) {
            renderStorage(currentStorage);
          }
        } catch (error) {
          storageMessage.textContent = `Could not load indexing status: ${error.message}`;
          storageMessage.classList.add("error");
          if (wizardMode) wizardStatus.textContent = storageMessage.textContent;
        }
      })();
      try {
        await indexingRefreshPromise;
      } finally {
        indexingRefreshPromise = undefined;
      }
    }
