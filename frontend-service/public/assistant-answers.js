// Assistant page: streamed answers and the chat transcript. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

    // Questions the server suggests after a grounded answer, as chips that put the question in the box.
    function showSuggestedQuestions(message, questions) {
      if (!message?.isConnected || !questions?.length || message.querySelector(".follow-ups.suggested")) return;
      const group = AnswerEvidence.followUpGroup(
        questions.map(question => ({ kind: "ask", label: question, question })), "Suggested questions");
      group.classList.add("suggested");
      const body = message.querySelector(".message-body");
      const after = body?.querySelector(".follow-ups");
      if (after) after.after(group);
      else (body || message).append(group);
    }

    // Reads a query as server-sent events. Steps and draft text are reported while it runs; the returned promise
    // settles with the verified result, which can differ from the draft. Suggested follow-up questions may come
    // after the result; they are passed to {@code onFollowUps} while the answer is already shown.
    async function streamAnswer(url, payload, { onStep, onDraft, onFollowUps }, signal) {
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
          else if (event === "followups") {
            const questions = Array.isArray(value.questions) ? value.questions.filter(item => typeof item === "string") : [];
            if (settled && questions.length) onFollowUps?.(questions.slice(0, 3));
          } else if (event === "error") {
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

    function addMessage(text, kind, sources, question, agentResult, executionMetadata, elapsedMs, answerWorkspaceId) {
      document.getElementById("empty-state")?.remove();
      const message = document.createElement("article");
      message.className = `message ${kind}`;
      const meta = document.createElement("div");
      meta.className = "message-meta";
      meta.textContent = kind === "user" ? "You" : "Assistant";
      const body = document.createElement("div");
      body.className = "message-body";
      const evidenceKey = AnswerEvidence.nextKey();
      let cited = new Set();
      let technical;
      if (kind === "assistant") {
        const answerText = document.createElement("div");
        answerText.className = "answer-text";
        cited = AnswerEvidence.fillAnswer(answerText, text, sources || [], evidenceKey);
        body.append(answerText);
        const check = AnswerEvidence.reliability(executionMetadata, sources);
        if (check) {
          const line = document.createElement("p");
          line.className = "answer-reliability";
          line.dataset.tone = check.tone;
          line.textContent = check.text;
          body.append(line);
        }
        if (executionMetadata?.standaloneQuestion) {
          const line = document.createElement("p");
          line.className = "answer-reliability answer-standalone";
          line.dataset.tone = "corrected";
          line.textContent = `Searched for: ${executionMetadata.standaloneQuestion}`;
          body.append(line);
        }
        const note = AnswerEvidence.retrievalNote(executionMetadata);
        if (note) {
          const line = document.createElement("p");
          line.className = "answer-reliability answer-retrieval";
          line.dataset.tone = note.tone;
          line.textContent = note.text;
          body.append(line);
        }
      } else {
        body.textContent = text;
      }
      const sendFeedback = async (isHelpful, commentText, sourceIds) => responseJson(await apiFetch("/api/feedback", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          question: question || "",
          answer: text,
          helpful: isHelpful,
          comment: commentText || null,
          sourceIds,
          diagnosticId: executionMetadata?.diagnosticId || null
        })
      }));
      if (kind === "assistant" && (!sources || sources.length === 0)) {
        const notice = document.createElement("p");
        notice.className = "source-empty";
        notice.textContent = "No supporting passages were returned. Try rephrasing or check that the relevant files have been indexed.";
        body.append(notice);
        const papers = AnswerEvidence.suggestionSection(executionMetadata?.retrieval?.suggestions, answerWorkspaceId);
        if (papers) body.append(papers);
      }
      if (kind === "assistant") {
        const sourceCount = sources?.length ?? 0;
        const details = [`${(elapsedMs / 1000).toFixed(2)} s in browser`,
          `${sourceCount} source passage${sourceCount === 1 ? "" : "s"}`];
        executionMetadata ||= {};
        if (executionMetadata.preset) {
          const depth = String(executionMetadata.preset).toLowerCase();
          details.push(`Answer depth: ${depth.charAt(0).toUpperCase()}${depth.slice(1)}`);
        }
        if (executionMetadata.answerModelId) details.push(`Answer model: ${executionMetadata.answerModelId}`);
        if (executionMetadata.plannerModelId) details.push(`Planner model: ${executionMetadata.plannerModelId}`);
        if (executionMetadata.groundingModelId) details.push(`Grounding model: ${executionMetadata.groundingModelId}`);
        if (executionMetadata.retrieval?.verdict) {
          details.push(`Evidence check: ${executionMetadata.retrieval.verdict.toLowerCase()}`
            + (executionMetadata.retrieval.searchedAgain ? " after a second search" : ""));
        }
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
          // Model ids, timings and references are for checking and support, so they stay folded.
          technical = document.createElement("details");
          technical.className = "technical-details";
          const technicalSummary = document.createElement("summary");
          technicalSummary.textContent = "Technical details";
          const provenance = document.createElement("p");
          provenance.className = "model-provenance";
          provenance.textContent = details.join(" · ");
          technical.append(technicalSummary, provenance);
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
        message.append(trace);
      }
      if (agentResult) {
        const trace = document.createElement("details");
        trace.className = "agent-trace";
        const summary = document.createElement("summary");
        const completed = agentResult.steps.filter(step => step.status === "completed").length;
        summary.textContent = `How this answer was found · ${completed} completed step${completed === 1 ? "" : "s"}`;
        const searchSteps = agentResult.steps.filter(step => step.tool === "workspace-search");
        const planSummary = document.createElement("p");
        planSummary.className = "agent-summary";
        const planLabel = document.createElement("strong");
        planLabel.textContent = "Plan summary: ";
        const queries = searchSteps.map(step => step.detail
          .replace(/^Planned query: /, "")
          .replace(/\. Executed in the bounded combined search run\.$/, ""));
        planSummary.append(planLabel, document.createTextNode(
          queries.length ? `searched the workspace for ${queries.join("; ")}` : "no workspace searches were run"));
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
        message.append(trace);
      }
      if (sources && sources.length) {
        body.append(AnswerEvidence.sourceSection(sources, evidenceKey, {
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
      if (kind === "assistant") {
        const items = AnswerEvidence.followUps(question, sources || [], cited);
        if (items.length) body.append(AnswerEvidence.followUpGroup(items));
      }
      if (technical) body.append(technical);
      if (kind === "assistant") {
        // Visible by default: feedback hidden behind a disclosure is rarely given.
        const feedbackDetails = document.createElement("div");
        feedbackDetails.className = "feedback-details";
        const feedbackSummary = document.createElement("p");
        feedbackSummary.className = "feedback-question";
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
              await sendFeedback(isHelpful, comment.value.trim(), (sources || []).map(source => source.documentId));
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
      if (kind === "assistant") {
        const actions = document.createElement("div");
        actions.className = "message-actions";
        const copy = document.createElement("button");
        copy.type = "button";
        copy.className = "message-action";
        copy.textContent = "Copy";
        copy.addEventListener("click", async () => {
          const list = (sources || []).map((source, index) => `[${index + 1}] ${source.source}, passage ${source.chunk + 1}`);
          try {
            await navigator.clipboard.writeText(list.length ? `${text}\n\nSources:\n${list.join("\n")}` : text);
            copy.textContent = "Copied";
          } catch {
            copy.textContent = "Copy not available";
          }
          window.setTimeout(() => { copy.textContent = "Copy"; }, 2000);
        });
        const memo = document.createElement("button");
        memo.type = "button";
        memo.className = "message-action";
        memo.textContent = "Add to memo";
        memo.addEventListener("click", () => {
          const outcome = RagMemo.add(question, text, sources || []);
          memo.textContent = outcome === "added" ? "Added to memo" : outcome === "full" ? "Memo is full" : "Memo not saved";
          window.setTimeout(() => { memo.textContent = "Add to memo"; }, 2000);
        });
        actions.append(copy, memo);
        message.append(actions);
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
