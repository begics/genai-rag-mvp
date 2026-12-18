    const currentModels = document.getElementById("current-models");
    const currentModelStatus = document.getElementById("current-model-status");
    const currentModelGroups = document.getElementById("current-model-groups");
    const currentModelRetry = document.getElementById("current-model-retry");
    const workspace = document.getElementById("workspace");
    const chatPanel = document.getElementById("chat-panel");
    const pipelineModels = {
      documentScreeningSummary: document.querySelector('[data-pipeline-model="document-screening-summary"]'),
      transcriptionSummary: document.querySelector('[data-pipeline-model="transcription-summary"]'),
      embeddingSummary: document.querySelector('[data-pipeline-model="embedding-summary"]'),
      rerankSummary: document.querySelector('[data-pipeline-model="rerank-summary"]'),
      chatSummary: document.querySelector('[data-pipeline-model="chat-summary"]'),
      groundingSummary: document.querySelector('[data-pipeline-model="grounding-summary"]'),
      plannerSummary: document.querySelector('[data-pipeline-model="planner-summary"]'),
    };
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
    const workspaceSelect = document.getElementById("workspace-select");
    const loginLink = document.getElementById("login-link");
    const accountName = document.getElementById("account-name");
    const screeningPrivacyDescription = document.getElementById("screening-privacy-description");
    const transcriptionPrivacyDescription = document.getElementById("transcription-privacy-description");
    const modelDataRouteDescription = document.getElementById("model-data-route-description");
    // Indexing is capped by the extractor at 50 MiB whatever the configured upload limit is; the
    // upload limit comes from /api/limits and can be lower.
    // Fallbacks until /api/limits answers; the server sends the real values (indexFileBytes, maxAttempts).
    let activeWorkspaceId = sessionStorage.getItem("rag-workspace-id");
    let isAuthenticated = false;
    let currentStorage;
    let workspaceHasSearchableDocuments = false;

    function setAuthenticated(authenticated) {
      isAuthenticated = authenticated;
      document.querySelectorAll("button, input, textarea, select").forEach(control => {
        control.disabled = !authenticated;
      });

      if (authenticated) {
        setCurrentModelsState("loading");
        workspaceSelect.disabled = true;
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
      currentStorage = undefined;
      workspaceHasSearchableDocuments = false;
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
        loadPipelineInfo(),
        loadFeedbackSummary()
      ]);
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
