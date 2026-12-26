// Assistant page: streamed answers and the chat transcript. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

    // "Suggest questions" asks the server for next questions, only for an answer that passed the source check.
    function suggestQuestionsButton(message, metadata) {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "follow-up follow-up-suggest";
      button.textContent = "Suggest questions";
      button.addEventListener("click", async () => {
        button.disabled = true;
        button.textContent = "Finding questions…";
        try {
          const { questions } = await responseJson(await apiFetch(
            `/api/query-diagnostics/${encodeURIComponent(metadata.diagnosticId)}/follow-ups`, { method: "POST" }));
          const usable = (Array.isArray(questions) ? questions : []).filter(item => typeof item === "string").slice(0, 3);
          if (usable.length) {
            const focused = document.activeElement === button || document.activeElement === document.body;
            showSuggestedQuestions(message, usable);
            if (focused) message.querySelector(".follow-ups.suggested .follow-up")?.focus();
          } else {
            button.textContent = "No questions to suggest";
          }
        } catch (error) {
          // Records are kept for a limited time, so an old answer cannot be tried again.
          button.disabled = error.status === 404;
          button.textContent = error.status === 404 ? "No questions to suggest" : "Could not suggest questions. Try again";
        }
      });
      return button;
    }

    // Questions the server suggests replace the answer's own follow-ups, three in all.
    function showSuggestedQuestions(message, questions) {
      if (!message?.isConnected || !questions?.length || message.querySelector(".follow-ups.suggested")) return;
      const group = AnswerEvidence.followUpGroupWith(questions, message.ownFollowUps || []);
      const current = message.querySelector(".follow-ups");
      if (current) current.replaceWith(group);
      else message.querySelector(".message-actions")?.before(group);
    }

    // Reads a query as server-sent events. Steps and draft text are reported while it runs; the returned promise
    // settles with the verified result, which can differ from the draft.
    async function streamAnswer(url, payload, { onStep, onDraft }, signal) {
      const response = await apiFetch(url, {
        method: "POST",
        headers: { "Content-Type": "application/json", "Accept": "text/event-stream, application/json" },
        body: JSON.stringify(payload),
        signal
      });
      if (!response.ok || !response.body
          || !(response.headers.get("Content-Type") || "").startsWith("text/event-stream")) {
        return responseJson(response);
      }
      const reader = response.body.getReader();
      const decoder = new TextDecoder();
      return new Promise((resolve, reject) => {
        let settled = false;
        const settle = (complete, value) => {
          if (settled) return;
          settled = true;
          complete(value);
        };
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
          else if (event === "result") settle(resolve, value);
          else if (event === "error") {
            const reference = value.errorId ? ` Error reference: ${value.errorId}.` : "";
            const error = new Error((value.message || "The answer could not be completed.") + reference);
            error.status = value.status;
            if (value.code) error.code = value.code;
            throw error;
          }
        };
        (async () => {
          let buffer = "";
          try {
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
            settle(reject, new Error("The connection ended before the answer was complete. Try again."));
          } catch (error) {
            // After the result, a failed read only loses the optional suggestions.
            settle(reject, error);
            // Close the stream, so the server stops writing an answer nobody reads.
            reader.cancel().catch(() => {});
          }
        })();
      });
    }

    const actionIcons = {
      copy: "M9 9h10v11H9zM5 15V4h10",
      memo: "M6 3h9l4 4v14H6zM9 13h7M12.5 9.5v7",
      helpful: "M7 11v9H4v-9zM7 11l4-8c1.5 0 2.5 1 2.5 2.5V9H19l-1.5 11H7",
      unhelpful: "M7 13V4H4v9zM7 13l4 8c1.5 0 2.5-1 2.5-2.5V15H19L17.5 4H7",
      regenerate: "M20 11a8 8 0 1 0-2 6M20 4v7h-7"
    };

    // An action of the icon bar: a drawn icon with its name as tooltip and accessible name.
    function setAction(button, name, icon) {
      if (icon) {
        const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
        svg.setAttribute("viewBox", "0 0 24 24");
        svg.setAttribute("aria-hidden", "true");
        const path = document.createElementNS("http://www.w3.org/2000/svg", "path");
        path.setAttribute("d", actionIcons[icon]);
        svg.append(path);
        const label = document.createElement("span");
        label.className = "message-action-label";
        button.replaceChildren(svg, label);
        button.classList.add("is-icon");
      }
      button.title = name;
      button.querySelector(".message-action-label").textContent = name;
    }

    function actionButton(name, icon, onClick) {
      const button = document.createElement("button");
      button.type = "button";
      button.className = "message-action";
      setAction(button, name, icon);
      button.addEventListener("click", () => onClick(button));
      return button;
    }

    // Shows an outcome on the button for two seconds, then its name again.
    function flashAction(button, outcome, name) {
      setAction(button, outcome);
      button.classList.add("has-outcome");
      window.setTimeout(() => {
        setAction(button, name);
        button.classList.remove("has-outcome");
      }, 2000);
    }

    // An answer is its text, one trust badge, the sources, up to three follow-ups and a bar of actions. Everything
    // about how it was made is in one closed "Technical details".
    function addMessage(text, kind, sources, question, agentResult, executionMetadata, elapsedMs, answerWorkspaceId) {
      document.getElementById("empty-state")?.remove();
      const message = document.createElement("article");
      message.className = `message ${kind}`;
      const meta = document.createElement("div");
      meta.className = "message-meta";
      meta.textContent = kind === "user" ? "You" : "Assistant";
      const body = document.createElement("div");
      body.className = "message-body";
      message.append(meta, body);
      if (kind === "assistant") {
        fillAssistantAnswer(message, body, {
          text, sources: sources || [], question, agentResult, metadata: executionMetadata || {}, elapsedMs, answerWorkspaceId
        });
      } else {
        body.textContent = text;
      }
      chatLog.append(message);
      message.scrollIntoView({ behavior: "smooth", block: "nearest" });
      return message;
    }

    function fillAssistantAnswer(message, body, answer) {
      const { text, sources, question, metadata, answerWorkspaceId } = answer;
      const evidenceKey = AnswerEvidence.nextKey();
      const answerText = document.createElement("div");
      answerText.className = "answer-text";
      const cited = AnswerEvidence.fillAnswer(answerText, text, sources, evidenceKey);
      body.append(answerText);

      const refused = AnswerEvidence.refused(metadata, sources);
      const sendFeedback = async (isHelpful, commentText, sourceIds) => responseJson(await apiFetch("/api/feedback", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          question: question || "",
          answer: text,
          helpful: isHelpful,
          comment: commentText || null,
          sourceIds,
          diagnosticId: metadata.diagnosticId || null
        })
      }));
      if (sources.length) {
        body.append(AnswerEvidence.sourceSection(sources, evidenceKey, {
          cited,
          editions: libraryEditions(answerWorkspaceId),
          loadContext: async source => responseJson(await apiFetch(
            `/api/documents/${encodeURIComponent(source.documentId)}/content?${new URLSearchParams({ chunk: source.chunk, excerpt: source.excerpt })}`)),
          paperFor: source => {
            const paper = currentStorage?.paperSources?.find(item => item.key === source.source);
            return paper ? RagBibtex.fromPaperSource(paper) : null;
          },
          loadOriginal: async source => {
            const response = await apiFetch(`/api/documents/${encodeURIComponent(source.documentId)}/original`);
            if (!response.ok) throw new Error(`The original could not be loaded (${response.status})`);
            return response.blob();
          },
          reportWrong: (source, number) => sendFeedback(false,
            `Wrong source: [${number}] ${source.source}, passage ${source.chunk + 1}`, [source.documentId])
        }));
      }
      const badge = AnswerEvidence.trust(metadata, sources)
        || (refused ? { tone: "warning", text: "No supporting passages were found in your documents." } : null);
      if (badge) {
        const line = document.createElement("p");
        line.className = "answer-reliability";
        line.dataset.tone = badge.tone;
        line.textContent = badge.text;
        body.append(line);
      }
      if (refused) {
        body.append(AnswerEvidence.suggestionSection(metadata.retrieval?.suggestions, answerWorkspaceId)
          || refusalActions(question));
      }
      message.ownFollowUps = refused ? [] : AnswerEvidence.followUps(question, sources, cited);
      const canSuggest = sources.length && metadata.diagnosticId && ["SUPPORTED", "REUSED"].includes(metadata.grounding);
      if (message.ownFollowUps.length || canSuggest) {
        const group = AnswerEvidence.followUpGroupWith([], message.ownFollowUps);
        if (canSuggest) group.append(suggestQuestionsButton(message, metadata));
        message.append(group);
      }
      message.append(...answerActions(answer, sendFeedback), technicalDetails(answer));
    }

    // Reopened turns share one workspace request. A missing Library entry says nothing about the edition.
    const pendingEditions = new Map();
    function libraryEditions(workspaceId) {
      if (!workspaceId) return null;
      if (!pendingEditions.has(workspaceId)) {
        const lookup = RagApi.request("/api/documents", {}, workspaceId).then(responseJson)
          .then(documents => {
            const names = new Map(documents.map(doc => [doc.id, AnswerEvidence.fileName(doc)]));
            const labels = new Map();
            for (const doc of documents) {
              if (!doc.replacedBy) continue;
              labels.set(doc.id, `Replaced by ${names.get(doc.replacedBy) || "a newer edition"}`);
              if (!labels.has(doc.replacedBy)) labels.set(doc.replacedBy, "Replaces an earlier edition");
            }
            return labels;
          })
          .catch(() => null)
          .finally(() => pendingEditions.delete(workspaceId));
        pendingEditions.set(workspaceId, lookup);
      }
      return pendingEditions.get(workspaceId);
    }

    function refusalActions(question) {
      const group = document.createElement("div");
      group.className = "refusal-actions";
      const choose = document.createElement("button");
      choose.type = "button";
      choose.className = "follow-up";
      choose.textContent = "Choose files to search";
      choose.addEventListener("click", () => {
        if (!questionInput.value && question) questionInput.value = question;
        AskScope.openPicker();
      });
      group.append(choose);
      return group;
    }

    // Copy, memo and rating. "Not helpful" first asks what was wrong; the rating is sent once, with the comment.
    function answerActions({ text, sources, question }, sendFeedback) {
      const actions = document.createElement("div");
      actions.className = "message-actions";
      const copy = actionButton("Copy", "copy", async button => {
        const list = sources.map((source, index) =>
          `[${index + 1}] ${AnswerEvidence.fileName(source)}, passage ${source.chunk + 1}`
          + (Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? `, page ${source.pageNumber}` : ""));
        try {
          await navigator.clipboard.writeText(list.length ? `${text}\n\nSources:\n${list.join("\n")}` : text);
          flashAction(button, "Copied", "Copy");
        } catch {
          flashAction(button, "Copy not available", "Copy");
        }
      });
      copy.title = sources.length ? "Copy the answer with its sources" : "Copy the answer";
      const memo = actionButton("Add to memo", "memo", button => {
        const outcome = RagMemo.add(question, text, sources);
        flashAction(button,
          outcome === "added" ? "Added to memo" : outcome === "full" ? "Memo is full" : "Memo not saved", "Add to memo");
      });
      const form = document.createElement("form");
      form.className = "feedback-form";
      form.hidden = true;
      const label = document.createElement("label");
      label.textContent = "What was wrong? (optional)";
      const comment = document.createElement("input");
      comment.className = "feedback-comment";
      comment.maxLength = 2000;
      label.append(comment);
      const send = document.createElement("button");
      send.type = "submit";
      send.className = "follow-up";
      send.textContent = "Send feedback";
      form.append(label, send);
      const status = document.createElement("p");
      status.className = "feedback-status";
      status.setAttribute("role", "status");
      const rate = async isHelpful => {
        for (const button of [helpful, unhelpful, send]) button.disabled = true;
        try {
          await sendFeedback(isHelpful, isHelpful ? null : comment.value.trim(), sources.map(source => source.documentId));
          (isHelpful ? helpful : unhelpful).classList.add("selected");
          (isHelpful ? helpful : unhelpful).setAttribute("aria-pressed", "true");
          form.hidden = true;
          status.textContent = "Thank you. Your rating was saved.";
          await loadFeedbackSummary();
        } catch (error) {
          for (const button of [helpful, unhelpful, send]) button.disabled = false;
          status.textContent = `Your rating was not saved. ${error.message}`;
        }
      };
      const helpful = actionButton("Helpful", "helpful", () => rate(true));
      const unhelpful = actionButton("Not helpful", "unhelpful", () => {
        form.hidden = !form.hidden;
        if (!form.hidden) comment.focus();
      });
      form.addEventListener("submit", event => {
        event.preventDefault();
        rate(false);
      });
      actions.append(copy, memo, helpful, unhelpful);
      return [actions, form, status];
    }

    function technicalDetails({ sources, agentResult, metadata, elapsedMs, answerWorkspaceId }) {
      const technical = document.createElement("details");
      technical.className = "technical-details";
      const summary = document.createElement("summary");
      summary.textContent = "Technical details";
      technical.append(summary);
      const line = (className, text) => {
        const node = document.createElement("p");
        node.className = className;
        node.textContent = text;
        technical.append(node);
      };
      if (metadata.standaloneQuestion) line("answer-standalone", `Searched for: ${metadata.standaloneQuestion}`);
      const note = AnswerEvidence.retrievalNote(metadata);
      if (note?.tone === "corrected") line("answer-retrieval", note.text);
      const details = [`${(elapsedMs / 1000).toFixed(2)} s in browser`,
        `${sources.length} source passage${sources.length === 1 ? "" : "s"}`];
      if (metadata.preset) {
        const depth = String(metadata.preset).toLowerCase();
        details.push(`Answer depth: ${depth.charAt(0).toUpperCase()}${depth.slice(1)}`);
      }
      if (metadata.answerModelId) details.push(`Answer model: ${metadata.answerModelId}`);
      if (metadata.plannerModelId) details.push(`Planner model: ${metadata.plannerModelId}`);
      if (metadata.groundingModelId) details.push(`Grounding model: ${metadata.groundingModelId}`);
      if (metadata.retrieval?.verdict) {
        details.push(`Evidence check: ${metadata.retrieval.verdict.toLowerCase()}`
          + (metadata.retrieval.searchedAgain ? " after a second search" : ""));
      }
      if (metadata.traceId) details.push(`Trace: ${metadata.traceId}`);
      if (metadata.diagnosticId) {
        details.push(`Diagnostics: ${metadata.diagnosticId}`);
        details.push("Verification: inspect diagnostic");
      } else {
        details.push("Verification: not available here");
      }
      if (metadata.answerCacheHit !== null && metadata.answerCacheHit !== undefined) {
        details.push(`Answer cache: ${metadata.answerCacheHit ? "hit" : "miss"}`);
      }
      line("model-provenance", details.join(" · "));
      if (agentResult?.steps?.length) technical.append(agentSteps(agentResult.steps));
      if (metadata.diagnosticId && answerWorkspaceId) {
        technical.append(diagnosticTrace(metadata.diagnosticId, answerWorkspaceId));
      }
      return technical;
    }

    // What the application did, step by step; it is not raw model reasoning.
    function agentSteps(agentStepList) {
      const trace = document.createElement("section");
      trace.className = "agent-trace";
      const heading = document.createElement("h4");
      const completed = agentStepList.filter(step => step.status === "completed").length;
      heading.textContent = `How this answer was found · ${completed} completed step${completed === 1 ? "" : "s"}`;
      const steps = document.createElement("ol");
      for (const step of agentStepList) {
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
      trace.append(heading, steps);
      return trace;
    }

    function diagnosticTrace(diagnosticId, answerWorkspaceId) {
      const trace = document.createElement("details");
      trace.className = "diagnostic-trace";
      const summary = document.createElement("summary");
      summary.textContent = "Inspect recorded diagnostic";
      const status = document.createElement("p");
      status.textContent = "Open to load the workspace-scoped diagnostic.";
      const mapRoot = document.createElement("div");
      mapRoot.id = `diagnostic-map-${diagnosticId}`;
      trace.append(summary, status, mapRoot);
      let loaded = false;
      trace.addEventListener("toggle", async () => {
        if (!trace.open || loaded) return;
        loaded = true;
        status.textContent = "Loading diagnostic…";
        try {
          const id = encodeURIComponent(diagnosticId);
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
              || diagnostic.verification === "ACCEPTED_AFTER_RETRY_NOT_PROOF_OF_CORRECTNESS"
              || diagnostic.verification === "REJECTED") {
            observed.answer = "Draft recorded";
            observed.check = diagnostic.verification === "REJECTED" ? "Withheld"
              : diagnostic.verification === "ACCEPTED_NOT_PROOF_OF_CORRECTNESS" ? "Supported" : "Supported after a retry";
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
      return trace;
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
