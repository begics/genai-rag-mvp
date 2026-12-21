// Ask page: a draft memo per workspace, kept in this browser (localStorage). Answers are added with their numbered
// sources; the memo can be edited, copied, downloaded as Markdown and cleared. The memo itself is never sent to the
// server; the Studio buttons ask one grounded question each, in the Ask page's current scope, and add the answer.
(() => {
  const MAX_CHARACTERS = 200_000;
  let panel;
  let workspaceOf = () => "default";
  let generate = null;
  let opener = null;

  // Each is an ordinary question: the answer is grounded and checked like any other, and names its sources.
  // "Summarize"/"overview" make it a broad question, which retrieves twice the passages.
  const STUDIO = [
    { kind: "briefing", label: "Briefing", title: "Briefing",
      question: "Summarize these documents as a briefing: the key takeaways, the most important facts and figures, "
        + "and the open risks they mention. Cite every claim." },
    { kind: "study-guide", label: "Study guide", title: "Study guide",
      question: "Give an overview of the core concepts and definitions in these documents, compare the methods or "
        + "approaches they describe, and end with five review questions answered from the documents. Cite every claim." },
    { kind: "gaps", label: "Open questions", title: "Open questions and gaps",
      question: "Summarize what these documents leave open: the limitations, missing evidence and unanswered "
        + "questions they state. Cite every claim and say so if the documents name none." }
  ];

  function storageKey() {
    return `rag-memo:${workspaceOf() || "default"}`;
  }

  function read() {
    try {
      return localStorage.getItem(storageKey()) || "";
    } catch {
      return "";
    }
  }

  function write(text) {
    try {
      if (text) {
        localStorage.setItem(storageKey(), text);
      } else {
        localStorage.removeItem(storageKey());
      }
      return true;
    } catch {
      return false;
    }
  }

  function entries(text) {
    return (text.match(/^## /gm) || []).length;
  }

  function updateCount() {
    const button = document.getElementById("open-memo");
    if (!button) return;
    const count = entries(read());
    button.textContent = count ? `Memo (${count})` : "Memo";
  }

  function status(message) {
    if (!panel) return;
    panel.querySelector(".memo-status").textContent = message;
  }

  function button(label, className, onClick) {
    const node = document.createElement("button");
    node.type = "button";
    node.className = className;
    node.textContent = label;
    node.addEventListener("click", onClick);
    return node;
  }

  function ensurePanel() {
    if (panel) return panel;
    panel = document.createElement("aside");
    panel.className = "source-panel memo-panel";
    panel.id = "memo-panel";
    panel.hidden = true;
    panel.setAttribute("aria-labelledby", "memo-title");
    const header = document.createElement("div");
    header.className = "source-panel-header";
    const title = document.createElement("h2");
    title.id = "memo-title";
    title.tabIndex = -1;
    title.textContent = "Draft memo";
    header.append(title, button("Close", "memo-close", close));
    const note = document.createElement("p");
    note.className = "source-panel-position";
    note.textContent = "Kept in this browser for this workspace. Clearing site data removes it.";
    const label = document.createElement("label");
    label.className = "visually-hidden";
    label.htmlFor = "memo-text";
    label.textContent = "Memo text (Markdown)";
    const text = document.createElement("textarea");
    text.id = "memo-text";
    text.className = "memo-text";
    text.maxLength = MAX_CHARACTERS;
    text.placeholder = "Add answers with “Add to memo”, then edit them here.";
    text.addEventListener("input", () => {
      status(write(text.value) ? "" : "The memo could not be saved in this browser.");
      updateCount();
    });
    const actions = document.createElement("div");
    actions.className = "source-panel-actions";
    actions.append(
      button("Copy", "memo-copy", async event => {
        try {
          await navigator.clipboard.writeText(text.value);
          status("Memo copied.");
        } catch {
          status("Copy is not available in this browser.");
        }
        event.target.focus();
      }),
      button("Download Markdown", "memo-download", () => {
        const url = URL.createObjectURL(new Blob([text.value], { type: "text/markdown;charset=utf-8" }));
        const link = document.createElement("a");
        link.href = url;
        link.download = "memo.md";
        document.body.append(link);
        link.click();
        link.remove();
        window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
      }),
      button("Clear", "memo-clear", () => {
        if (!text.value || !window.confirm("Clear the memo? This cannot be undone.")) return;
        text.value = "";
        write("");
        updateCount();
        status("Memo cleared.");
      }));
    const studio = document.createElement("div");
    studio.className = "memo-studio";
    studio.setAttribute("role", "group");
    studio.setAttribute("aria-label", "Write a section from your sources");
    studio.hidden = !generate;
    for (const item of STUDIO) {
      studio.append(button(item.label, `memo-studio-${item.kind}`, event => runStudio(item, event.currentTarget)));
    }
    const live = document.createElement("p");
    live.className = "memo-status";
    live.setAttribute("role", "status");
    panel.append(header, note, studio, label, text, live, actions);
    document.body.append(panel);
    document.addEventListener("keydown", event => {
      if (event.key === "Escape" && !panel.hidden) close();
    });
    document.addEventListener("rag-panel-open", event => {
      if (event.detail !== "memo") hide();
    });
    return panel;
  }

  function hide() {
    if (!panel || panel.hidden) return false;
    panel.hidden = true;
    document.body.classList.remove("has-source-panel");
    return true;
  }

  function close() {
    if (hide() && opener?.isConnected) opener.focus();
  }

  function open(from) {
    ensurePanel();
    document.dispatchEvent(new CustomEvent("rag-panel-open", { detail: "memo" }));
    opener = from || document.getElementById("open-memo");
    panel.querySelector(".memo-text").value = read();
    status("");
    panel.hidden = false;
    document.body.classList.add("has-source-panel");
    panel.querySelector("#memo-title").focus();
  }

  // Appends one answer as a Markdown section: the question as heading, the answer, its numbered sources.
  function add(question, answer, sources) {
    const lines = [`## ${String(question || "Answer").replace(/\s+/g, " ").trim()}`, "", String(answer || "").trim()];
    if (sources?.length) {
      lines.push("", "Sources:");
      sources.forEach((source, index) => lines.push(`[${index + 1}] ${source.source}, passage ${source.chunk + 1}`
        + (Number.isInteger(source.pageNumber) && source.pageNumber > 0 ? `, PDF page ${source.pageNumber}` : "")));
    }
    const current = read();
    const next = (current ? `${current.trimEnd()}\n\n` : "") + lines.join("\n") + "\n";
    if (next.length > MAX_CHARACTERS) return "full";
    if (!write(next)) return "failed";
    updateCount();
    if (panel && !panel.hidden) panel.querySelector(".memo-text").value = next;
    return "added";
  }

  // One Studio section: asks its question in the current scope and appends the answer with its sources.
  async function runStudio(item, trigger) {
    const buttons = [...panel.querySelectorAll(".memo-studio button")];
    buttons.forEach(node => { node.disabled = true; });
    status(`Writing the ${item.title.toLowerCase()} from your sources…`);
    try {
      const result = await generate(item.question);
      const answer = String(result?.answer || "").trim();
      if (!answer) {
        status("No answer came back; nothing was added.");
        return;
      }
      const outcome = add(item.title, answer, result.sources || []);
      status(outcome === "added" ? `${item.title} added to the memo.`
        : outcome === "full" ? "The memo is full; nothing was added." : "The memo could not be saved in this browser.");
    } catch (error) {
      status(error.status === 503 ? (error.message || "Answering is paused by the operator.")
        : `Could not write the ${item.title.toLowerCase()}. ${error.message || ""}`.trim());
    } finally {
      buttons.forEach(node => { node.disabled = false; });
      if (trigger?.isConnected) trigger.focus();
    }
  }

  function init(workspace, options = {}) {
    workspaceOf = workspace;
    generate = typeof options.generate === "function" ? options.generate : null;
    const openButton = document.getElementById("open-memo");
    openButton?.addEventListener("click", () => (panel && !panel.hidden ? close() : open(openButton)));
    updateCount();
  }

  // The workspace changed: show that workspace's memo.
  function refresh() {
    updateCount();
    if (panel && !panel.hidden) panel.querySelector(".memo-text").value = read();
  }

  window.RagMemo = Object.freeze({ init, add, open, refresh });
})();
