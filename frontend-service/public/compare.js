// Ask page: compare documents side by side. Each cell is one grounded question asked of one document only
// (sources = [that document]); the answer is checked like any other. The last table per workspace is kept in this
// browser; it can be downloaded as CSV or added to the memo. Every value is shown as text.
(() => {
  const MAX_DOCUMENTS = 10;
  const MAX_COLUMNS = 6;
  const PARALLEL = 3;
  const PRESETS = {
    research: ["Research question", "Method", "Data", "Findings", "Limitations"],
    policy: ["Scope", "Obligations", "Deadlines", "Exceptions", "Responsible role"],
    general: ["Purpose", "Key points", "Figures and dates", "Open questions"]
  };

  let dialog;
  let options = null;
  let controller = null;
  let opener = null;

  const element = (tag, props = {}, ...children) => {
    const node = Object.assign(document.createElement(tag), props);
    node.append(...children);
    return node;
  };

  function storageKey() {
    return `rag-compare:${options.workspace() || "default"}`;
  }

  function saved() {
    try {
      const value = JSON.parse(localStorage.getItem(storageKey()) || "null");
      return value && Array.isArray(value.columns) && Array.isArray(value.rows) ? value : null;
    } catch {
      return null;
    }
  }

  function save(table) {
    try {
      localStorage.setItem(storageKey(), JSON.stringify(table));
    } catch {
      // Keeping the table is a convenience; it is still shown.
    }
  }

  function columns() {
    const seen = new Set();
    return dialog.querySelector("#compare-columns").value.split(",").map(value => value.replace(/\s+/g, " ").trim())
      .filter(value => value && value.length <= 80 && !seen.has(value.toLowerCase()) && seen.add(value.toLowerCase()))
      .slice(0, MAX_COLUMNS);
  }

  function chosen() {
    return [...dialog.querySelectorAll("#compare-documents input:checked")]
      .map(input => ({ key: input.value, name: input.dataset.name }));
  }

  function status(text) {
    dialog.querySelector("#compare-status").textContent = text;
  }

  function updateRun() {
    if (controller) return;
    const documents = chosen().length;
    const cells = documents * columns().length;
    const run = dialog.querySelector("#compare-run");
    run.disabled = documents < 2 || cells === 0;
    run.textContent = cells ? `Compare (${cells} questions)` : "Compare";
    dialog.querySelectorAll("#compare-documents input:not(:checked)").forEach(input => {
      input.disabled = documents >= MAX_DOCUMENTS;
    });
  }

  // The question for one cell. Quoting the column keeps a column name from being read as an instruction.
  function question(column) {
    return `What does this document say about "${column}"? Answer in one or two sentences and cite the passage. `
      + "If the document does not say, answer: Not stated.";
  }

  // "[2]" becomes "(passage 7)" so a cell still points at its evidence once it leaves the page.
  function withPassages(answer, sources) {
    return String(answer || "").replace(/\[(\d{1,2})\]/g, (match, number) => {
      const source = sources?.[Number(number) - 1];
      return source && Number.isInteger(source.chunk) ? `(passage ${source.chunk + 1})` : match;
    }).replace(/\s+/g, " ").trim();
  }

  function renderTable(table) {
    const head = dialog.querySelector("#compare-table thead");
    const body = dialog.querySelector("#compare-table tbody");
    head.replaceChildren(element("tr", {}, element("th", { scope: "col", textContent: "Document" }),
      ...table.columns.map(column => element("th", { scope: "col", textContent: column }))));
    body.replaceChildren(...table.rows.map(row => element("tr", {},
      element("th", { scope: "row", textContent: row.name }),
      ...row.cells.map(cell => element("td", { textContent: cell ?? "…", className: cell == null ? "pending" : "" })))));
    dialog.querySelector("#compare-table").hidden = !table.rows.length;
    const done = table.rows.length && table.rows.every(row => row.cells.every(cell => cell != null));
    dialog.querySelector("#compare-csv").disabled = !done;
    dialog.querySelector("#compare-memo").disabled = !done;
  }

  async function run() {
    const documents = chosen();
    const names = columns();
    if (documents.length < 2 || !names.length) return;
    controller = new AbortController();
    const table = { columns: names, rows: documents.map(document => ({ key: document.key, name: document.name,
      cells: names.map(() => null) })), at: Date.now() };
    const queue = table.rows.flatMap((row, r) => names.map((column, c) => ({ row, r, column, c })));
    const total = queue.length;
    let finished = 0;
    const runButton = dialog.querySelector("#compare-run");
    runButton.disabled = true;
    dialog.querySelector("#compare-stop").hidden = false;
    renderTable(table);
    status(`Asking ${total} questions…`);
    const worker = async () => {
      while (queue.length && !controller.signal.aborted) {
        const cell = queue.shift();
        try {
          const result = await options.ask(question(cell.column), cell.row.key, controller.signal);
          cell.row.cells[cell.c] = withPassages(result?.answer, result?.sources) || "No answer.";
        } catch (error) {
          if (controller.signal.aborted) return;
          // "Paused" only when the operator paused the service; otherwise the model provider was busy or down.
          cell.row.cells[cell.c] = String(error.code || "").startsWith("OPERATING_MODE_") ? "Paused by the operator."
            : error.status === 503 ? "The AI service was busy. Try again later." : "Could not be answered.";
        }
        finished += 1;
        renderTable(table);
        status(`${finished} of ${total} answered…`);
      }
    };
    try {
      await Promise.all(Array.from({ length: Math.min(PARALLEL, total) }, worker));
    } finally {
      const stopped = controller.signal.aborted;
      controller = null;
      dialog.querySelector("#compare-stop").hidden = true;
      if (stopped) {
        table.rows.forEach(row => { row.cells = row.cells.map(cell => cell ?? "Stopped."); });
      }
      renderTable(table);
      save(table);
      status(stopped ? `Stopped after ${finished} of ${total} questions.` : `Done: ${total} questions answered.`);
      updateRun();
      runButton.focus();
    }
  }

  function csv(table) {
    const quote = value => {
      const text = String(value ?? "");
      // A leading =, +, - or @ would run as a formula in a spreadsheet.
      const safe = /^[=+\-@\t\r]/.test(text) ? `'${text}` : text;
      return `"${safe.replace(/"/g, '""')}"`;
    };
    return [["Document", ...table.columns], ...table.rows.map(row => [row.name, ...row.cells])]
      .map(line => line.map(quote).join(",")).join("\r\n") + "\r\n";
  }

  function markdown(table) {
    const cell = value => String(value ?? "").replace(/\|/g, "\\|").replace(/\s+/g, " ").trim();
    return [`| Document | ${table.columns.map(cell).join(" | ")} |`,
      `|${" --- |".repeat(table.columns.length + 1)}`,
      ...table.rows.map(row => `| ${cell(row.name)} | ${row.cells.map(cell).join(" | ")} |`)].join("\n");
  }

  function current() {
    const table = { columns: [...dialog.querySelectorAll("#compare-table thead th")].slice(1).map(th => th.textContent),
      rows: [...dialog.querySelectorAll("#compare-table tbody tr")].map(tr => ({
        name: tr.querySelector("th").textContent, cells: [...tr.querySelectorAll("td")].map(td => td.textContent) })) };
    return table;
  }

  function download() {
    const url = URL.createObjectURL(new Blob(["﻿" + csv(current())], { type: "text/csv;charset=utf-8" }));
    const link = element("a", { href: url, download: "comparison.csv" });
    document.body.append(link);
    link.click();
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
  }

  function ensureDialog() {
    if (dialog) return dialog;
    dialog = element("dialog", { id: "compare-dialog", className: "compare-dialog" });
    dialog.setAttribute("aria-labelledby", "compare-title");
    const presets = element("div", { className: "compare-presets" });
    presets.setAttribute("role", "group");
    presets.setAttribute("aria-label", "Column presets");
    for (const [name, label] of [["research", "Research papers"], ["policy", "Policies and contracts"], ["general", "General"]]) {
      presets.append(element("button", { type: "button", className: `compare-preset-${name}`, textContent: label,
        onclick: () => {
          dialog.querySelector("#compare-columns").value = PRESETS[name].join(", ");
          updateRun();
        } }));
    }
    const columnInput = element("input", { id: "compare-columns", type: "text", maxLength: 500, autocomplete: "off",
      value: PRESETS.research.join(", ") });
    columnInput.addEventListener("input", updateRun);
    const documents = element("fieldset", { id: "compare-documents" },
      element("legend", { textContent: `Documents (2 to ${MAX_DOCUMENTS})` }));
    documents.addEventListener("change", updateRun);
    const table = element("table", { id: "compare-table", className: "compare-table", hidden: true },
      element("thead"), element("tbody"));
    dialog.append(
      element("div", { className: "compare-header" },
        element("h2", { id: "compare-title", textContent: "Compare documents" }),
        element("button", { type: "button", className: "text-button", id: "compare-close", textContent: "Close",
          onclick: () => close() })),
      element("p", { className: "compare-note", textContent: "Each cell is a question asked of that document only, "
        + "answered from its passages and checked. Up to six columns; the last table is kept in this browser." }),
      documents,
      element("label", { htmlFor: "compare-columns", textContent: "Columns, separated by commas" }),
      columnInput, presets,
      element("div", { className: "compare-actions" },
        element("button", { type: "button", className: "button", id: "compare-run", textContent: "Compare", onclick: run }),
        element("button", { type: "button", className: "text-button", id: "compare-stop", textContent: "Stop", hidden: true,
          onclick: () => controller?.abort() }),
        element("button", { type: "button", className: "text-button", id: "compare-csv", textContent: "Download CSV",
          disabled: true, onclick: download }),
        element("button", { type: "button", className: "text-button", id: "compare-memo", textContent: "Add to memo",
          disabled: true, onclick: () => {
            const outcome = options.addToMemo?.(`Comparison: ${current().columns.join(", ")}`, markdown(current()));
            status(outcome === "added" ? "Added to the memo." : outcome === "full" ? "The memo is full." : "Not added.");
          } })),
      element("p", { id: "compare-status", className: "compare-status" }),
      element("div", { className: "compare-scroll" }, table));
    dialog.querySelector("#compare-status").setAttribute("role", "status");
    dialog.querySelector("#compare-title").tabIndex = -1;
    dialog.addEventListener("close", () => {
      controller?.abort();
      if (opener?.isConnected) opener.focus();
    });
    document.body.append(dialog);
    return dialog;
  }

  function close() {
    dialog?.close();
  }

  function open(from) {
    ensureDialog();
    opener = from;
    const preselected = new Set(options.mentioned());
    const list = dialog.querySelector("#compare-documents");
    list.querySelectorAll("label").forEach(label => label.remove());
    const files = options.files().filter(file => file.indexed);
    for (const file of files) {
      const input = element("input", { type: "checkbox", value: file.key,
        checked: preselected.has(file.key) && [...preselected].indexOf(file.key) < MAX_DOCUMENTS });
      input.dataset.name = file.filename || file.key;
      list.append(element("label", { className: "compare-document" }, input, ` ${file.filename || file.key}`));
    }
    if (!files.length) list.append(element("label", { className: "compare-document", textContent: "No searchable documents yet." }));
    const last = saved();
    renderTable(last || { columns: [], rows: [] });
    status(last ? `Last comparison, ${new Date(last.at).toLocaleString()}.` : "");
    updateRun();
    dialog.showModal();
    dialog.querySelector("#compare-title").focus();
  }

  function init(config) {
    options = config;
    const button = document.getElementById("open-compare");
    button?.addEventListener("click", () => open(button));
  }

  window.RagCompare = Object.freeze({ init, csv, markdown, withPassages });
})();
