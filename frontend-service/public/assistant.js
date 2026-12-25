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
      startNewChat();
      questionInput.value = "";
      questionInput.focus();
    });

    function resetChatLog() {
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
      description.textContent = "Follow-up questions use the last turns of this chat. Check the source passages to verify an answer.";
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
      updateEmptyState(currentStorage?.files || []);
      chatStatus.textContent = "";
      chatStatus.classList.remove("error");
    }

    workspaceSelect.addEventListener("change", () => {
      activeWorkspaceId = workspaceSelect.value;
      sessionStorage.setItem("rag-workspace-id", activeWorkspaceId);
      currentStorage = undefined;
      workspaceHasSearchableDocuments = false;
      document.getElementById("source-filter").value = "";
      document.getElementById("document-type-filter").value = "";
      AskScope.reset();
      RagMemo.refresh();
      loadStorage();
      loadFeedbackSummary();
      openChat(ChatStore.current(activeWorkspaceId));
      window.dispatchEvent(new CustomEvent("rag:workspace-ready", { detail: { workspaceId: activeWorkspaceId } }));
    });

    let pendingWorkspace = null;
    document.getElementById("workspace-create").addEventListener("click", async () => {
      const name = await RagDialog.prompt({
        title: "New workspace", message: "A workspace keeps its own files, chats and answers.",
        label: "Name", confirmLabel: "Create workspace"
      });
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
      openChat(ChatStore.current(selected));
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
        // The Library is for every signed-in member; Admin needs full access.
        document.querySelectorAll("[data-signed-in]").forEach(link => { link.hidden = false; });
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

    // Saved chats (chat-store.js): the open chat, its turns as history for follow-up questions, and the actions on its
    // last turn. A turn is saved only once its answer has arrived.
    let currentChatId = null;
    let activeAsk = null;
    const stopButton = document.getElementById("stop-button");

    function startNewChat() {
      activeAsk?.abort();
      currentChatId = null;
      ChatStore.setCurrent(activeWorkspaceId, null);
      resetChatLog();
      window.dispatchEvent(new Event("rag-chats"));
    }

    function openChat(id) {
      const chat = id ? ChatStore.get(activeWorkspaceId, id) : null;
      if (!chat) {
        startNewChat();
        return;
      }
      activeAsk?.abort();
      currentChatId = chat.id;
      ChatStore.setCurrent(activeWorkspaceId, chat.id);
      resetChatLog();
      for (const turn of chat.turns) {
        addMessage(turn.question, "user");
        showTurn(turn, activeWorkspaceId);
      }
      updateTurnActions();
      window.dispatchEvent(new Event("rag-chats"));
    }

    AskScope.init(questionInput, () => currentStorage?.files || []);
    // Studio sections in the memo use the same scope as a question typed here: chosen sources, filters and mode.
    RagMemo.init(() => activeWorkspaceId, {
      generate: async question => responseJson(await apiFetch("/api/query", {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "application/json" },
        body: JSON.stringify({
          question,
          source: document.getElementById("source-filter").value.trim() || null,
          documentType: document.getElementById("document-type-filter").value || null,
          assistantMode: document.getElementById("assistant-mode").value,
          sources: AskScope.sources().length ? AskScope.sources() : null
        })
      })),
      verify: async text => responseJson(await apiFetch("/api/drafts/verify", {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "application/json" },
        body: JSON.stringify({ text })
      }))
    });
    window.addEventListener("rag:workspace-ready", () => RagMemo.refresh());
    // Compare: one question per document and column, each limited to that one document.
    window.RagCompare?.init({
      workspace: () => activeWorkspaceId,
      files: () => currentStorage?.files || [],
      mentioned: () => AskScope.sources(),
      ask: async (question, source, signal) => responseJson(await apiFetch("/api/query", {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "application/json" },
        body: JSON.stringify({ question, sources: [source], assistantMode: document.getElementById("assistant-mode").value }),
        signal
      })),
      addToMemo: (title, table) => RagMemo.add(title, table, [])
    });

    window.addEventListener("rag-open-chat", event => openChat(event.detail?.id));
    window.addEventListener("rag-new-chat", () => {
      startNewChat();
      questionInput.value = "";
      questionInput.focus();
    });

    function showTurn(turn, workspaceId) {
      const message = addMessage(turn.answer, "assistant", turn.sources, turn.question,
        turn.agentic ? { steps: turn.steps || [] } : null, turn.executionMetadata, turn.elapsedMs || 0, workspaceId);
      message.dataset.turn = "answer";
      return message;
    }

    // The last three answered turns, oldest first, as the server expects them.
    function chatHistory(dropLast) {
      const chat = currentChatId ? ChatStore.get(activeWorkspaceId, currentChatId) : null;
      const turns = chat ? chat.turns.slice(0, dropLast ? -1 : undefined) : [];
      return turns.slice(-3).map(turn => ({
        question: String(turn.question).slice(0, 2000),
        answer: String(turn.answer || "").slice(0, 2000)
      }));
    }

    // Copy on every answer; Regenerate on the last answer and Edit on the last question of a saved turn.
    function updateTurnActions() {
      chatLog.querySelectorAll(".turn-action-latest").forEach(button => button.remove());
      const answers = chatLog.querySelectorAll('.message.assistant[data-turn="answer"]');
      const users = chatLog.querySelectorAll(".message.user");
      const lastAnswer = answers[answers.length - 1];
      const lastUser = users[users.length - 1];
      if (!lastAnswer || !lastUser || lastAnswer.compareDocumentPosition(lastUser) & Node.DOCUMENT_POSITION_FOLLOWING) return;
      const regenerate = document.createElement("button");
      regenerate.type = "button";
      regenerate.className = "message-action turn-action-latest";
      regenerate.textContent = "Regenerate";
      regenerate.addEventListener("click", () => {
        const chat = ChatStore.get(activeWorkspaceId, currentChatId);
        const last = chat?.turns[chat.turns.length - 1];
        if (last) ask(last.question, { regenerate: true });
      });
      lastAnswer.querySelector(".message-actions")?.append(regenerate);
      const edit = document.createElement("button");
      edit.type = "button";
      edit.className = "message-action turn-action-latest";
      edit.textContent = "Edit";
      edit.setAttribute("aria-label", "Edit and resend this question");
      edit.addEventListener("click", () => {
        const question = lastUser.querySelector(".message-body").textContent;
        ChatStore.dropLastTurn(activeWorkspaceId, currentChatId);
        if (!ChatStore.get(activeWorkspaceId, currentChatId)) {
          currentChatId = null;
          ChatStore.setCurrent(activeWorkspaceId, null);
        }
        lastAnswer.remove();
        lastUser.remove();
        if (!chatLog.querySelector(".message")) resetChatLog();
        questionInput.value = question;
        questionInput.focus();
        updateTurnActions();
      });
      let userActions = lastUser.querySelector(".message-actions");
      if (!userActions) {
        userActions = document.createElement("div");
        userActions.className = "message-actions";
        lastUser.append(userActions);
      }
      userActions.append(edit);
    }

    stopButton.addEventListener("click", () => activeAsk?.abort());

    document.getElementById("ask-form").addEventListener("submit", event => {
      event.preventDefault();
      const question = questionInput.value.trim();
      if (!question || askButton.disabled) return;
      ask(question, { regenerate: false });
    });

    async function ask(question, { regenerate }) {
      const history = chatHistory(regenerate);
      const previousAnswer = regenerate
        ? [...chatLog.querySelectorAll('.message.assistant[data-turn="answer"]')].pop() : null;
      if (!regenerate) {
        addMessage(question, "user");
        questionInput.value = "";
      }
      chatLog.querySelectorAll(".turn-action-latest").forEach(button => button.remove());
      askButton.disabled = true;
      stopButton.hidden = false;
      chatStatus.classList.remove("error");
      chatStatus.textContent = "Searching your knowledge...";
      const agentic = AskScope.agentic(document.getElementById("agentic-enabled").checked);
      if (agentic) {
        chatStatus.textContent = "Agent is planning workspace tools, searching evidence, and preparing an answer…";
      }
      const thinking = addThinkingIndicator();
      const started = performance.now();
      const answerWorkspaceId = activeWorkspaceId;
      const controller = new AbortController();
      activeAsk = controller;
      // Suggested follow-up questions can arrive after the answer is shown.
      const suggested = {};
      try {
        const sourceFilter = document.getElementById("source-filter").value.trim();
        const documentTypeFilter = document.getElementById("document-type-filter").value;
        const result = await streamAnswer(agentic ? "/api/agent/query/stream" : "/api/query/stream", {
          question,
          source: sourceFilter || null,
          documentType: documentTypeFilter || null,
          assistantMode: document.getElementById("assistant-mode").value,
          history: history.length ? history : null,
          noCache: regenerate || null,
          sources: AskScope.sources().length ? AskScope.sources() : null,
          preset: AskScope.preset()
        }, {
          onStep: step => {
            if (step.tool === "planner") chatStatus.textContent = "Plan ready · searching your knowledge…";
          },
          onDraft: text => {
            showDraft(thinking, text);
            chatStatus.textContent = "Writing a draft · it is checked against your sources before it is shown as the answer…";
          },
          onFollowUps: questions => {
            suggested.questions = questions;
            suggested.show?.(questions);
          }
        }, controller.signal);
        thinking.remove();
        const turn = {
          question, answer: result.answer, sources: result.sources || [], executionMetadata: result.executionMetadata || null,
          agentic, steps: agentic ? result.steps || [] : [], elapsedMs: Math.round(performance.now() - started), at: Date.now()
        };
        if (answerWorkspaceId === activeWorkspaceId) {
          previousAnswer?.remove();
          const message = showTurn(turn, answerWorkspaceId);
          suggested.show = questions => showSuggestedQuestions(message, questions);
          if (suggested.questions) suggested.show(suggested.questions);
        }
        if (regenerate && currentChatId) {
          ChatStore.replaceLastTurn(answerWorkspaceId, currentChatId, turn);
        } else {
          currentChatId = ChatStore.appendTurn(answerWorkspaceId, currentChatId, turn);
          ChatStore.setCurrent(answerWorkspaceId, currentChatId);
        }
        updateTurnActions();
        chatStatus.textContent = agentic
          ? `Agent completed ${result.steps.length} trace steps. Review the plan, tools, and source passages below.`
          : "";
      } catch (error) {
        if (controller.signal.aborted) {
          stopAnswer(thinking, question, regenerate);
          return;
        }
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
        // A busy or unreachable model provider is temporary: offer to ask again, after the wait the server asks for.
        if (error.status === 503 && !String(error.code || "").startsWith("OPERATING_MODE_")) {
          errorMessageElement.querySelector(".message-body").append(retryButton(question, error.retryAfterSeconds));
        }
        chatStatus.textContent = authenticationRequired
          ? "Your question is still in the box. Sign in to continue."
          : "Your question is back in the box so you can edit it or try again.";
        chatStatus.classList.add("error");
        if (!regenerate) questionInput.value = question;
        updateTurnActions();
      } finally {
        if (activeAsk === controller) activeAsk = null;
        stopButton.hidden = true;
        askButton.disabled = false;
        questionInput.focus();
      }
    }

    // A stopped answer keeps what was drafted, marked as stopped and unchecked; it is not saved to the chat.
    function stopAnswer(thinking, question, regenerate) {
      const draft = thinking.querySelector(".draft-text");
      if (draft) {
        thinking.removeAttribute("aria-label");
        const note = thinking.querySelector(".draft-note");
        if (note) note.textContent = "Stopped · this draft was not checked against your sources";
        thinking.classList.add("stopped");
        thinking.querySelector(".message-body").removeAttribute("aria-hidden");
      } else {
        thinking.remove();
      }
      chatStatus.textContent = regenerate ? "Stopped. The earlier answer is kept." : "Stopped. Your question is back in the box.";
      if (!regenerate) questionInput.value = question;
      updateTurnActions();
    }
    loadAccount();

/** A "Try again" button for a temporary refusal; it counts down while the server asks the client to wait. */
function retryButton(question, retryAfterSeconds) {
  const button = document.createElement("button");
  button.type = "button";
  button.className = "chat-retry secondary";
  let remaining = Math.min(60, Math.max(0, Math.ceil(Number(retryAfterSeconds) || 0)));
  const label = () => {
    button.disabled = remaining > 0;
    button.textContent = remaining > 0 ? `Try again in ${remaining} s` : "Try again";
  };
  label();
  if (remaining > 0) {
    const timer = setInterval(() => {
      remaining -= 1;
      label();
      if (remaining <= 0) clearInterval(timer);
    }, 1_000);
  }
  button.addEventListener("click", () => {
    const input = document.getElementById("question");
    input.value = question;
    button.disabled = true;
    document.getElementById("ask-button").click();
  });
  return button;
}
