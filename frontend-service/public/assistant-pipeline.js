// Assistant page: pipeline routing and indexing-job panels. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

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
