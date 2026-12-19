// Assistant page: pipeline routing and indexing-job panels. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

    async function loadPipelineInfo() {
      setCurrentModelsState("loading");
      try {
        const info = await responseJson(await apiFetch("/api/pipeline-info"));
        pipelineModels.transcriptionSummary.textContent = info.transcriptionService;
        pipelineModels.embeddingSummary.textContent =
          `${info.provider} · ${info.embeddingModel} · ${info.embeddingDimensions} dimensions`;
        const rerankProvider = info.provider;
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
        pipelineModels.documentScreeningSummary.textContent = info.provider === "Offline test mode"
          ? "Unavailable in offline mode; screening fails closed"
          : `${info.provider} · structured-output API · same configured model as the planner`;
        if (info.provider === "Infomaniak AI") {
          screeningPrivacyDescription.textContent =
            "Extracted text is sent to Infomaniak for evidence-based screening when you request indexing.";
          transcriptionPrivacyDescription.textContent =
            "Original audio/video sent for Whisper transcription is not redacted.";
          modelDataRouteDescription.textContent =
            "Destination: Infomaniak AI. Text requests (screening, embeddings, reranking, planning, and answers) use limited masking for detected emails, phone numbers, and Luhn-valid payment-card numbers. This does not cover every personal detail; original audio/video sent to Whisper is not redacted.";
        } else {
          screeningPrivacyDescription.textContent =
            "Document screening is unavailable in offline mode and fails closed.";
          transcriptionPrivacyDescription.textContent =
            info.transcriptionService + ".";
          modelDataRouteDescription.textContent =
            "Destination: no model endpoint for offline indexing, search, planning, or chat; these use deterministic test models. Screening is unavailable and fails closed.";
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
