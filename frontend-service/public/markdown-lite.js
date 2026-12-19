// A small Markdown renderer for answers: headings, paragraphs, lists, quotes, fenced code, tables, bold, italic,
// inline code and https links. It only creates DOM nodes and text nodes; markup in the text stays text, and links
// other than https become text. Plain text runs are handed to {@code inline} so callers can add citation links.
(() => {
  const FENCE = /^\s*```/;
  const HEADING = /^(#{1,6})\s+(.+)$/;
  const BULLET = /^\s*[-*+]\s+(.*)$/;
  const NUMBERED = /^\s*\d{1,3}[.)]\s+(.*)$/;
  const QUOTE = /^\s*>\s?(.*)$/;
  const RULE = /^\s*(?:-{3,}|\*{3,}|_{3,})\s*$/;
  const TABLE_SEPARATOR = /^\s*\|?\s*:?-{3,}:?\s*(?:\|\s*:?-{3,}:?\s*)*\|?\s*$/;
  // Code, bold, italic and links, in that order of precedence.
  const INLINE = /`([^`\n]+)`|\*\*([^*\n]+)\*\*|__([^_\n]+)__|\*([^*\n]+)\*|(?<![\w])_([^_\n]+)_(?![\w])|\[([^\]\n]+)\]\(([^)\s]+)\)/g;

  function plainText(parent, text) {
    parent.append(document.createTextNode(text));
  }

  function renderInline(parent, text, inline) {
    let last = 0;
    for (const match of text.matchAll(INLINE)) {
      if (match.index > last) inline(parent, text.slice(last, match.index));
      last = match.index + match[0].length;
      if (match[1] !== undefined) {
        const code = document.createElement("code");
        code.textContent = match[1];
        parent.append(code);
      } else if (match[2] !== undefined || match[3] !== undefined) {
        const strong = document.createElement("strong");
        renderInline(strong, match[2] ?? match[3], inline);
        parent.append(strong);
      } else if (match[4] !== undefined || match[5] !== undefined) {
        const em = document.createElement("em");
        renderInline(em, match[4] ?? match[5], inline);
        parent.append(em);
      } else {
        const url = safeUrl(match[7]);
        if (!url) {
          inline(parent, match[0]);
          continue;
        }
        const link = document.createElement("a");
        link.href = url;
        link.target = "_blank";
        link.rel = "noopener noreferrer";
        link.textContent = match[6];
        parent.append(link);
      }
    }
    if (last < text.length) inline(parent, text.slice(last));
  }

  function safeUrl(value) {
    try {
      const url = new URL(value);
      return url.protocol === "https:" && !url.username && !url.password ? url.href : null;
    } catch {
      return null;
    }
  }

  function cells(line) {
    let row = line.trim();
    if (row.startsWith("|")) row = row.slice(1);
    if (row.endsWith("|")) row = row.slice(0, -1);
    return row.split("|").map(cell => cell.trim());
  }

  function codeBlock(lines, language) {
    const wrapper = document.createElement("div");
    wrapper.className = "md-code";
    const pre = document.createElement("pre");
    const code = document.createElement("code");
    code.textContent = lines.join("\n");
    if (language) code.dataset.language = language;
    pre.append(code);
    const copy = document.createElement("button");
    copy.type = "button";
    copy.className = "md-copy";
    copy.textContent = "Copy code";
    copy.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(code.textContent);
        copy.textContent = "Copied";
      } catch {
        copy.textContent = "Copy not available";
      }
      window.setTimeout(() => { copy.textContent = "Copy code"; }, 2000);
    });
    wrapper.append(copy, pre);
    return wrapper;
  }

  function render(container, text, inline = plainText) {
    const lines = String(text ?? "").replace(/\r\n?/g, "\n").split("\n");
    let paragraph = [];
    const flush = () => {
      if (!paragraph.length) return;
      const p = document.createElement("p");
      paragraph.forEach((line, index) => {
        if (index > 0) p.append(document.createElement("br"));
        renderInline(p, line, inline);
      });
      container.append(p);
      paragraph = [];
    };
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (FENCE.test(line)) {
        flush();
        const language = line.trim().slice(3).trim().split(/\s+/)[0] || "";
        const body = [];
        i++;
        while (i < lines.length && !FENCE.test(lines[i])) body.push(lines[i++]);
        container.append(codeBlock(body, language));
        continue;
      }
      if (!line.trim()) {
        flush();
        continue;
      }
      const heading = line.match(HEADING);
      if (heading) {
        flush();
        // Shown as a styled paragraph, so an answer cannot disturb the page's heading order.
        const p = document.createElement("p");
        p.className = `md-heading md-h${heading[1].length}`;
        renderInline(p, heading[2], inline);
        container.append(p);
        continue;
      }
      if (RULE.test(line)) {
        flush();
        container.append(document.createElement("hr"));
        continue;
      }
      if (line.includes("|") && i + 1 < lines.length && TABLE_SEPARATOR.test(lines[i + 1])) {
        flush();
        const wrap = document.createElement("div");
        wrap.className = "md-table";
        const table = document.createElement("table");
        const head = document.createElement("thead");
        const headRow = document.createElement("tr");
        cells(line).forEach(cell => {
          const th = document.createElement("th");
          th.scope = "col";
          renderInline(th, cell, inline);
          headRow.append(th);
        });
        head.append(headRow);
        const bodyRows = document.createElement("tbody");
        i += 2;
        while (i < lines.length && lines[i].includes("|") && lines[i].trim()) {
          const tr = document.createElement("tr");
          cells(lines[i]).forEach(cell => {
            const td = document.createElement("td");
            renderInline(td, cell, inline);
            tr.append(td);
          });
          bodyRows.append(tr);
          i++;
        }
        i--;
        table.append(head, bodyRows);
        wrap.append(table);
        container.append(wrap);
        continue;
      }
      const bullet = line.match(BULLET);
      const numbered = !bullet && line.match(NUMBERED);
      if (bullet || numbered) {
        flush();
        const list = document.createElement(bullet ? "ul" : "ol");
        const pattern = bullet ? BULLET : NUMBERED;
        while (i < lines.length) {
          const item = lines[i].match(pattern);
          if (!item) break;
          const li = document.createElement("li");
          renderInline(li, item[1], inline);
          list.append(li);
          i++;
        }
        i--;
        container.append(list);
        continue;
      }
      const quote = line.match(QUOTE);
      if (quote) {
        flush();
        const blockquote = document.createElement("blockquote");
        const quoted = [];
        while (i < lines.length && QUOTE.test(lines[i])) quoted.push(lines[i++].match(QUOTE)[1]);
        i--;
        render(blockquote, quoted.join("\n"), inline);
        container.append(blockquote);
        continue;
      }
      paragraph.push(line);
    }
    flush();
    return container;
  }

  window.MarkdownLite = Object.freeze({ render, safeUrl });
})();
