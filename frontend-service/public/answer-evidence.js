// How an answer shows its evidence: numbered citations in the text, visible source cards, a plain sentence about how
// the answer was checked, and follow-up questions. Shared by both clients; every text from the server is set as text.
(() => {
  const MARKER = /\[(\d{1,3}(?:\s*,\s*\d{1,3})*)\]/g;
  const MAX_FOLLOW_UPS = 3;
  let answers = 0;

  // Splits answer text into text and citation parts. A marker cites only if every number in it names a source.
  function segments(text, sourceCount) {
    const parts = [];
    let last = 0;
    for (const match of String(text).matchAll(MARKER)) {
      const numbers = match[1].split(",").map(value => Number(value.trim()));
      if (!numbers.every(number => Number.isInteger(number) && number >= 1 && number <= sourceCount)) continue;
      if (match.index > last) parts.push({ text: text.slice(last, match.index) });
      numbers.forEach(number => parts.push({ cite: number }));
      last = match.index + match[0].length;
    }
    if (last < text.length) parts.push({ text: text.slice(last) });
    return parts;
  }

  function plural(count, word) {
    return `${count} ${word}${count === 1 ? "" : "s"}`;
  }

  // A source is named by its storage key; people know the file by its name.
  function fileName(source) {
    const name = String(source?.source ?? source ?? "");
    return name.slice(name.lastIndexOf("/") + 1) || name;
  }

  // The one trust badge of an answer: how it was checked and, when the evidence was weak, what was missing.
  function trust(metadata, sources) {
    const check = reliability(metadata, sources);
    const note = retrievalNote(metadata);
    if (note?.tone !== "warning") return check;
    if (!sources?.length || !check) return note;
    return { tone: "warning", text: `${check.text} ${note.text}` };
  }

  // True when the documents did not give an answer, so the person needs another way forward.
  function refused(metadata, sources) {
    return !sources?.length || metadata?.grounding === "NOT_SUPPORTED";
  }

  // One plain sentence about how this answer was checked; null when the server did not say.
  function reliability(metadata, sources) {
    const passages = sources?.length ?? 0;
    const documents = new Set((sources || []).map(source => source.documentId ?? source.source)).size;
    switch (metadata?.grounding) {
      case "SUPPORTED":
        return { tone: "checked", text: `Checked against ${plural(passages, "passage")} from ${plural(documents, "document")}. `
          + "This is not proof; open the sources to verify." };
      case "REUSED":
        return { tone: "reused", text: "Reused from an earlier answer to the same question, checked against "
          + `the same ${plural(passages, "passage")}.` };
      case "NOT_SUPPORTED":
        return { tone: "warning", text: "The passages found did not support a reliable answer, so none is shown." };
      default:
        return null;
    }
  }

  // Sends an imported paper to screening, as the Library does. False when it is switched off or could not start.
  async function startScreening(upload, workspaceId) {
    if (!RagApi.autoScreen.enabled() || !upload?.key) return false;
    try {
      await RagApi.responseJson(await RagApi.request("/api/indexing-jobs/s3", {
        method: "POST",
        headers: { "Content-Type": "application/json", "Idempotency-Key": crypto.randomUUID() },
        body: JSON.stringify({ key: upload.key })
      }, workspaceId));
      return true;
    } catch {
      return false;
    }
  }

  // One plain sentence about the evidence check before the answer was written; null when there is nothing to say.
  function retrievalNote(metadata) {
    const check = metadata?.retrieval;
    if (!check) return null;
    const queries = (check.rewrittenQueries || []).join("; ");
    const again = check.searchedAgain && queries ? ` It searched again with: ${queries}.` : "";
    switch (check.verdict) {
      case "INCORRECT":
        return { tone: "warning", text: "Your documents do not seem to cover this"
          + (check.missing ? `: ${check.missing}` : "") + "." + again };
      case "AMBIGUOUS":
        return { tone: "warning", text: "The passages found only partly answer the question." + again };
      case "CORRECT":
        return check.searchedAgain
          ? { tone: "corrected", text: `The first search did not match the question, so it searched again with: ${queries}.` }
          : null;
      default:
        return null;
    }
  }

  // Papers outside the workspace that may cover the question; importing one adds it to the Library for screening.
  function suggestionSection(suggestions, workspaceId) {
    if (!suggestions?.length) return null;
    const section = document.createElement("section");
    section.className = "paper-suggestions";
    const heading = document.createElement("h3");
    heading.textContent = "Not in your documents. Papers that may cover it";
    const note = document.createElement("p");
    note.className = "paper-suggestions-note";
    note.textContent = "Found on arXiv. Nothing here was used for the answer; import a paper to screen it in the Library.";
    const list = document.createElement("ul");
    for (const paper of suggestions) {
      const item = document.createElement("li");
      const title = document.createElement("span");
      title.className = "paper-title";
      title.textContent = paper.title;
      const details = document.createElement("span");
      details.className = "paper-details";
      const authors = (paper.authors || []).slice(0, 3).join(", ") + ((paper.authors || []).length > 3 ? " et al." : "");
      details.textContent = [authors, paper.year, `arXiv ${paper.arxivId}`].filter(Boolean).join(" · ");
      const status = document.createElement("span");
      status.className = "paper-status";
      status.setAttribute("role", "status");
      const importButton = button("Import to Library", "paper-import", async () => {
        importButton.disabled = true;
        status.textContent = "Importing…";
        try {
          const response = await RagApi.request("/api/uploads/arxiv", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ arxivId: paper.arxivId })
          }, workspaceId);
          const upload = await RagApi.responseJson(response);
          status.textContent = response.status !== 201 ? "Already in this workspace."
            : await startScreening(upload, workspaceId)
              ? "Imported and being screened. Approve it in the Library to make it searchable."
              : "Imported. Screen it in the Library to make it searchable.";
        } catch (error) {
          importButton.disabled = false;
          status.textContent = `Not imported. ${error.message || "Try again."}`;
        }
      });
      item.append(title, details, importButton, status);
      list.append(item);
    }
    const library = document.createElement("a");
    library.href = "/files";
    library.textContent = "Open the Library";
    section.append(heading, note, list, library);
    return section;
  }

  // Up to two "ask only in this file" suggestions (cited files first) and one "explain in more detail".
  function followUps(question, sources, cited) {
    const files = [];
    const add = name => { if (name && !files.includes(name) && files.length < 2) files.push(name); };
    [...(cited || [])].sort((a, b) => a - b).forEach(number => add(sources[number - 1]?.source));
    (sources || []).forEach(source => add(source.source));
    const items = files.map(file => ({ kind: "scope", file, label: `Ask only in ${fileName(file)}` }));
    if (question) items.push({ kind: "deeper", label: "Explain in more detail", question: `Explain in more detail: ${question}` });
    return items;
  }

  function cardId(key, number) {
    return `answer-${key}-source-${number}`;
  }

  // Fills {@code container} with the answer (Markdown, see markdown-lite.js) and a link per citation; returns the cited
  // source numbers. Citations are only recognised in text, never inside code.
  function fillAnswer(container, text, sources, key) {
    const cited = new Set();
    const inline = (parent, run) => appendCitations(parent, run, sources, key, cited);
    if (window.MarkdownLite) {
      window.MarkdownLite.render(container, text, inline);
    } else {
      inline(container, String(text));
    }
    return cited;
  }

  function appendCitations(parent, text, sources, key, cited) {
    for (const part of segments(text, sources?.length ?? 0)) {
      if (part.text !== undefined) {
        parent.append(document.createTextNode(part.text));
        continue;
      }
      cited.add(part.cite);
      parent.append(citationLink(sources[part.cite - 1], part.cite, key));
    }
  }

  let previews = 0;

  // A citation link with a short preview of its passage, shown on hover and keyboard focus.
  function citationLink(source, number, key) {
    const wrap = document.createElement("span");
    wrap.className = "citation-wrap";
    const link = document.createElement("a");
    link.className = "citation";
    link.href = `#${cardId(key, number)}`;
    link.textContent = String(number);
    link.setAttribute("aria-label", `Source ${number}: ${fileName(source)}`);
    const preview = document.createElement("span");
    preview.className = "citation-preview";
    preview.id = `citation-preview-${++previews}`;
    preview.setAttribute("role", "tooltip");
    preview.hidden = true;
    const title = document.createElement("strong");
    title.textContent = sourceLabel(source, number);
    const excerpt = document.createElement("span");
    const text = String(source.excerpt || "").replace(/\s+/g, " ").trim();
    excerpt.textContent = text.length > 220 ? `${text.slice(0, 220)}…` : text;
    preview.append(title, excerpt);
    link.setAttribute("aria-describedby", preview.id);
    const show = () => { preview.hidden = false; };
    const hide = () => { preview.hidden = true; };
    link.addEventListener("mouseenter", show);
    link.addEventListener("focus", show);
    link.addEventListener("mouseleave", hide);
    link.addEventListener("blur", hide);
    link.addEventListener("keydown", event => { if (event.key === "Escape") hide(); });
    link.addEventListener("click", event => {
      event.preventDefault();
      hide();
      const card = document.getElementById(cardId(key, number));
      if (card) {
        card.classList.add("is-highlighted");
        window.setTimeout(() => card.classList.remove("is-highlighted"), 2000);
      }
      if (answersByKey.has(key)) {
        openSource(key, number, link);
      } else if (card) {
        card.scrollIntoView({ block: "nearest" });
        card.focus({ preventScroll: true });
      }
    });
    wrap.append(link, preview);
    return wrap;
  }

  function button(label, className, onClick) {
    const node = document.createElement("button");
    node.type = "button";
    node.className = className;
    node.textContent = label;
    node.addEventListener("click", onClick);
    return node;
  }

  function isPdf(source) {
    return /\.pdf$/i.test(String(source?.source || ""));
  }

  function pdfLabel(source) {
    return Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? `Open PDF at page ${source.pageNumber}` : "Open PDF";
  }

  // Opens the stored original in a new tab at the cited page. The tab is opened at once, while the click still counts
  // as the person's action (pop-up blockers), and pointed at the downloaded file when it arrives.
  async function openOriginal(entry, source, node) {
    const tab = window.open("", "_blank");
    node.disabled = true;
    try {
      const blob = await entry.loadOriginal(source);
      const url = URL.createObjectURL(new Blob([blob], { type: "application/pdf" }));
      const page = Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? `#page=${source.pageNumber}` : "";
      if (tab) {
        tab.opener = null;
        tab.location.href = url + page;
      } else {
        window.open(url + page, "_blank", "noopener");
      }
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
      node.textContent = pdfLabel(source);
    } catch {
      tab?.close();
      node.textContent = "Could not open the PDF · try again";
    } finally {
      node.disabled = false;
    }
  }

  function statisticsText(statistics) {
    const known = value => value == null ? "unknown" : String(value);
    return `Document statistics: PDF pages reported by converter ${known(statistics.physicalPages)}; `
      + `presentation slides reported by converter ${known(statistics.slideCount)}; `
      + `detected pictures ${known(statistics.detectedPictures)}; detected tables ${known(statistics.detectedTables)}; `
      + `extracted text characters ${known(statistics.characters)}, letters ${known(statistics.letters)}, `
      + `words ${known(statistics.words)}. Counts are based on extracted text or converter detections, `
      + "which may be incomplete; citation and quotation counts are unknown.";
  }

  // Each answer's sources and callbacks, so a citation can open its own answer's passages.
  const answersByKey = new Map();

  function sourceLabel(source, number) {
    return `${number} ${fileName(source)} — passage ${source.chunk + 1}`
      + (Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? ` · PDF page ${source.pageNumber}` : "");
  }

  // One report per source and answer; the card's and the panel's buttons show the same state.
  async function report(key, number) {
    const entry = answersByKey.get(key);
    if (!entry || entry.reported.has(number)) return;
    await entry.reportWrong(entry.sources[number - 1], number);
    entry.reported.add(number);
    entry.cards.get(number)?.querySelectorAll(".source-wrong").forEach(button => {
      button.textContent = "Reported as wrong";
      button.disabled = true;
    });
    if (panelState.key === key && panelState.number === number) updateWrongButton();
  }

  // The source panel: beside the answer on wide screens, a sheet from the bottom on phones (placed by CSS). It is a
  // non-modal region: the answer stays usable, Escape or Close returns focus to what opened it.
  const panelState = { key: null, number: 0, opener: null, token: 0 };
  let panel;

  function panelButton(label, className, onClick) {
    return button(label, className, onClick);
  }

  function ensurePanel() {
    if (panel) return panel;
    panel = document.createElement("aside");
    panel.className = "source-panel";
    panel.id = "source-panel";
    panel.hidden = true;
    panel.setAttribute("aria-labelledby", "source-panel-title");
    const header = document.createElement("div");
    header.className = "source-panel-header";
    const title = document.createElement("h2");
    title.id = "source-panel-title";
    title.tabIndex = -1;
    header.append(title, panelButton("Close", "source-panel-close", closePanel));
    const position = document.createElement("p");
    position.className = "source-panel-position";
    const body = document.createElement("div");
    body.className = "source-panel-body";
    const actions = document.createElement("div");
    actions.className = "source-panel-actions";
    actions.append(
      panelButton("Previous", "source-panel-previous", () => showSource(panelState.number - 1)),
      panelButton("Next", "source-panel-next", () => showSource(panelState.number + 1)),
      panelButton("Open PDF", "source-original", () => {
        const entry = answersByKey.get(panelState.key);
        const source = entry?.sources[panelState.number - 1];
        if (source) openOriginal(entry, source, panel.querySelector(".source-panel-actions .source-original"));
      }),
      panelButton("Wrong source", "source-wrong", async () => {
        const wrong = panel.querySelector(".source-panel-actions .source-wrong");
        wrong.disabled = true;
        try {
          await report(panelState.key, panelState.number);
        } catch {
          wrong.disabled = false;
          wrong.textContent = "Could not report · try again";
        }
      }));
    panel.append(header, position, body, actions);
    window.RagPanelResize?.attach(panel);
    document.body.append(panel);
    document.addEventListener("keydown", event => {
      if (event.key === "Escape" && !panel.hidden) closePanel();
    });
    // Only one side panel at a time: the memo replaces the source panel without moving focus back.
    document.addEventListener("rag-panel-open", event => {
      if (event.detail !== "source" && !panel.hidden) {
        panel.hidden = true;
        panelState.token += 1;
      }
    });
    return panel;
  }

  function updateWrongButton() {
    const entry = answersByKey.get(panelState.key);
    const wrong = panel.querySelector(".source-panel-actions .source-wrong");
    const reported = entry?.reported.has(panelState.number);
    wrong.textContent = reported ? "Reported as wrong" : "Wrong source";
    wrong.disabled = Boolean(reported);
  }

  function showSource(number) {
    const entry = answersByKey.get(panelState.key);
    if (!entry || number < 1 || number > entry.sources.length) return;
    panelState.number = number;
    const source = entry.sources[number - 1];
    panel.querySelector("#source-panel-title").textContent = sourceLabel(source, number);
    panel.querySelector(".source-panel-position").textContent = `Source ${number} of ${entry.sources.length}`;
    panel.querySelector(".source-panel-previous").disabled = number <= 1;
    panel.querySelector(".source-panel-next").disabled = number >= entry.sources.length;
    updateWrongButton();
    const original = panel.querySelector(".source-panel-actions .source-original");
    original.hidden = !(entry.loadOriginal && isPdf(source));
    original.textContent = pdfLabel(source);
    const body = panel.querySelector(".source-panel-body");
    const loading = document.createElement("p");
    loading.className = "source-panel-loading";
    loading.textContent = "Loading the passage…";
    body.replaceChildren(loading);
    // A response for a source the person has already left is dropped.
    const token = ++panelState.token;
    Promise.resolve().then(() => entry.loadContext(source)).then(context => {
      if (token !== panelState.token) return;
      const preview = document.createElement("pre");
      preview.className = "source-context";
      const offset = context.matchOffset;
      if (offset >= 0 && source.excerpt) {
        const match = document.createElement("mark");
        match.className = "source-match";
        match.textContent = context.text.slice(offset, offset + source.excerpt.length);
        preview.append(document.createTextNode(context.text.slice(0, offset)), match,
          document.createTextNode(context.text.slice(offset + source.excerpt.length)));
      } else {
        preview.textContent = context.text;
      }
      body.replaceChildren(preview);
    }).catch(() => {
      if (token !== panelState.token) return;
      const error = document.createElement("p");
      error.className = "source-panel-error";
      error.textContent = "The passage could not be loaded.";
      body.replaceChildren(error, panelButton("Retry", "source-panel-retry", () => showSource(number)));
    });
  }

  function openSource(key, number, opener) {
    ensurePanel();
    document.dispatchEvent(new CustomEvent("rag-panel-open", { detail: "source" }));
    panelState.key = key;
    panelState.opener = opener || null;
    panel.hidden = false;
    document.body.classList.add("has-source-panel");
    showSource(number);
    panel.querySelector("#source-panel-title").focus();
  }

  function closePanel() {
    if (!panel || panel.hidden) return;
    panel.hidden = true;
    panelState.token += 1;
    document.body.classList.remove("has-source-panel");
    if (panelState.opener?.isConnected) panelState.opener.focus();
  }

  // Visible source cards, numbered like the citations. {@code loadContext(source)} resolves to the indexed text around
  // the passage; {@code reportWrong(source, number)} records that the source does not support the answer;
  // {@code loadOriginal(source)}, when given, resolves to the stored PDF so a cited page can be opened;
  // {@code paperFor(source)} gives the metadata of an imported paper, for its BibTeX.
  function sourceSection(sources, key, { cited, editions, loadContext, reportWrong, loadOriginal, paperFor }) {
    const entry = { sources, loadContext, reportWrong, loadOriginal, reported: new Set(), cards: new Map() };
    answersByKey.set(key, entry);
    const section = document.createElement("section");
    section.className = "answer-sources";
    const heading = document.createElement("h3");
    heading.className = "sources-heading";
    heading.textContent = "Sources";
    const list = document.createElement("ol");
    list.className = "sources";
    list.setAttribute("aria-label", "Retrieved source passages");
    sources.forEach((source, index) => {
      const number = index + 1;
      const item = document.createElement("li");
      const card = document.createElement("article");
      card.className = "source-reference";
      card.id = cardId(key, number);
      card.tabIndex = -1;
      entry.cards.set(number, card);
      const title = document.createElement("p");
      title.className = "source-title";
      const badge = document.createElement("span");
      badge.className = "source-number";
      badge.textContent = String(number);
      title.append(badge, document.createTextNode(` ${fileName(source)} — passage ${source.chunk + 1}`
        + (Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? ` · PDF page ${source.pageNumber}` : "")));
      const excerpt = document.createElement("blockquote");
      excerpt.className = "source-excerpt";
      excerpt.textContent = source.excerpt;
      const status = document.createElement("span");
      status.className = "citation-status";
      status.textContent = cited.has(number) ? "Cited in answer" : "Not cited";
      title.append(status);
      card.append(title);
      if (source.excerpt) card.append(excerpt);
      const paper = paperFor?.(source);
      // Publication year and Library replacement links do not establish when an edition was in force.
      if (Number.isInteger(paper?.year) && paper.year > 0) title.append(` · Published ${paper.year}`);
      editions?.then(labels => {
        const label = labels?.get(source.documentId);
        if (!label || !card.isConnected) return;
        const edition = document.createElement("span");
        edition.className = "source-edition";
        edition.textContent = label;
        title.append(" · ", edition);
      });
      if (source.statistics) {
        const more = document.createElement("details");
        more.className = "source-details";
        const summary = document.createElement("summary");
        summary.textContent = "Document statistics";
        const statistics = document.createElement("p");
        statistics.className = "source-statistics";
        statistics.textContent = statisticsText(source.statistics);
        more.append(summary, statistics);
        card.append(more);
      }
      const actions = document.createElement("div");
      actions.className = "source-actions";
      const open = button("Show in context", "source-open", () => openSource(key, number, open));
      const wrong = button("Wrong source", "source-wrong", async () => {
        wrong.disabled = true;
        try {
          await report(key, number);
        } catch (error) {
          wrong.disabled = false;
          wrong.textContent = "Could not report · try again";
        }
      });
      actions.append(open);
      if (loadOriginal && isPdf(source)) {
        const original = button(pdfLabel(source), "source-original", () => openOriginal(entry, source, original));
        actions.append(original);
      }
      if (paper && window.RagBibtex) actions.append(window.RagBibtex.copyButton(paper, "source-bibtex"));
      actions.append(wrong);
      card.append(actions);
      item.append(card);
      list.append(item);
    });
    section.append(heading, list);
    return section;
  }

  // Follow-up buttons. Scoping sets the page's file-name filter; nothing is asked until the person sends it.
  function followUpGroup(items, label = "Follow-up questions") {
    const group = document.createElement("div");
    group.className = "follow-ups";
    group.setAttribute("role", "group");
    group.setAttribute("aria-label", label);
    for (const item of items) {
      group.append(button(item.label, "follow-up", () => {
        const question = document.getElementById("question");
        if (item.kind === "scope") {
          // The file becomes a chip above the depth choice, where it can be removed again.
          AskScope.only(item.file);
        } else if (question) {
          question.value = item.question;
        }
        question?.focus();
      }));
    }
    return group;
  }

  // Questions suggested by the server come first; the answer's own follow-ups fill the group up to three.
  function followUpGroupWith(questions, items) {
    const suggested = questions.map(question => ({ kind: "ask", label: question, question }));
    const group = followUpGroup([...suggested, ...items].slice(0, MAX_FOLLOW_UPS),
      suggested.length ? "Suggested questions" : undefined);
    if (suggested.length) group.classList.add("suggested");
    return group;
  }

  function nextKey() {
    answers += 1;
    return String(answers);
  }

  window.AnswerEvidence = Object.freeze({
    segments, reliability, retrievalNote, trust, refused, fileName, suggestionSection, followUps, fillAnswer, sourceSection,
    followUpGroupWith,
    nextKey, openSource
  });
})();
