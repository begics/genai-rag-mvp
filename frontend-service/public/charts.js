// Small, dependency-free charts for the Files and Operations pages, shared by both clients. Every chart is plain
// DOM built with textContent (never innerHTML), keeps its numbers as text, and has a "Show data table" toggle with
// the same figures, so no information depends on colour or on seeing the bars.
(() => {
  function node(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text !== undefined) element.textContent = text;
    return element;
  }

  // The table behind a chart: columns are labels, rows are arrays of cell values.
  function dataTable(host, title, columns, rows, tableId) {
    const toggle = node("button", "chart-table-toggle", "Show data table");
    toggle.type = "button";
    toggle.setAttribute("aria-expanded", "false");
    toggle.setAttribute("aria-controls", tableId);
    const wrap = node("div", "chart-table");
    wrap.id = tableId;
    wrap.hidden = true;
    const table = node("table");
    table.append(node("caption", "visually-hidden", title));
    const head = node("tr");
    for (const column of columns) {
      const th = node("th", "", column);
      th.scope = "col";
      head.append(th);
    }
    table.createTHead().append(head);
    const body = table.createTBody();
    for (const row of rows) {
      const tr = node("tr");
      row.forEach((cell, index) => tr.append(node(index === 0 ? "th" : "td", "", String(cell))));
      tr.firstChild.scope = "row";
      body.append(tr);
    }
    wrap.append(table);
    toggle.addEventListener("click", () => {
      const open = toggle.getAttribute("aria-expanded") !== "true";
      toggle.setAttribute("aria-expanded", String(open));
      toggle.textContent = open ? "Hide data table" : "Show data table";
      wrap.hidden = !open;
      host.dataset.tableOpen = String(open);
    });
    if (host.dataset.tableOpen === "true") toggle.click();
    return [toggle, wrap];
  }

  // Draws the figure once per distinct specification: a poll that finds nothing changed keeps the DOM, so focus
  // and an open data table survive.
  function draw(host, spec, build) {
    const signature = JSON.stringify(spec);
    if (host.dataset.signature === signature) return;
    host.dataset.signature = signature;
    const figure = node("figure", "chart");
    figure.append(node("figcaption", "chart-title", spec.title));
    if (spec.caption) figure.append(node("p", "chart-caption", spec.caption));
    build(figure);
    const id = `${host.id || "chart"}-table`;
    figure.append(...dataTable(host, spec.title, spec.columns, spec.tableRows, id));
    host.replaceChildren(figure);
    host.hidden = false;
  }

  // One bar split into parts of a whole. segments: [{ label, value, tone }], tone is 1 to 5.
  function stackedBar(host, spec) {
    const segments = spec.segments.filter(segment => segment.value > 0);
    const total = spec.segments.reduce((sum, segment) => sum + segment.value, 0);
    draw(host, {
      ...spec,
      tableRows: spec.segments.map(segment => [segment.label, segment.value,
        total ? `${Math.round(segment.value / total * 100)} %` : "0 %"]),
      columns: [spec.labelColumn || "Status", spec.valueColumn || "Files", "Share"]
    }, figure => {
      const bar = node("div", "chart-stack");
      bar.setAttribute("aria-hidden", "true");
      for (const segment of segments) {
        const part = node("span", `chart-segment chart-tone-${segment.tone}`);
        part.style.flexGrow = String(segment.value);
        bar.append(part);
      }
      const legend = node("ul", "chart-legend");
      for (const segment of spec.segments) {
        const item = node("li");
        item.append(node("span", `chart-swatch chart-tone-${segment.tone}`), `${segment.label} `,
          node("strong", "", String(segment.value)));
        legend.append(item);
      }
      figure.append(bar, legend);
    });
  }

  // Horizontal bars on a shared scale. rows: [{ label, value, text }] (text is the printed value).
  function barList(host, spec) {
    const max = spec.max || Math.max(1, ...spec.rows.map(row => row.value));
    draw(host, {
      ...spec,
      columns: spec.columns || ["Item", "Value"],
      tableRows: spec.tableRows || spec.rows.map(row => [row.label, row.text ?? row.value])
    }, figure => {
      const list = node("ul", "chart-bars");
      for (const row of spec.rows) {
        const item = node("li", "chart-bar");
        const track = node("span", "chart-track");
        track.setAttribute("aria-hidden", "true");
        const fill = node("span", "chart-fill");
        fill.style.width = `${Math.max(0, Math.min(100, row.value / max * 100))}%`;
        track.append(fill);
        item.append(node("span", "chart-bar-label", row.label), track,
          node("strong", "chart-bar-value", String(row.text ?? row.value)));
        list.append(item);
      }
      figure.append(list);
    });
  }

  function clear(host) {
    delete host.dataset.signature;
    host.replaceChildren();
    host.hidden = true;
  }

  // CSV for a spreadsheet: every field is quoted, and a field that would be read as a formula is made plain text.
  function csv(columns, rows) {
    const field = value => {
      let text = value === null || value === undefined ? "" : String(value);
      if (/^[=+\-@\t\r]/.test(text)) text = `'${text}`;
      return `"${text.replaceAll('"', '""')}"`;
    };
    return [columns, ...rows].map(row => row.map(field).join(",")).join("\r\n") + "\r\n";
  }

  function download(filename, text) {
    const url = URL.createObjectURL(new Blob(["﻿", text], { type: "text/csv;charset=utf-8" }));
    const link = node("a");
    link.href = url;
    link.download = filename;
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 0);
  }

  window.RagCharts = Object.freeze({ stackedBar, barList, clear, csv, download });
})();
