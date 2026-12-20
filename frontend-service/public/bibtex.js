// BibTeX for papers and catalog results, built in the browser from metadata the pages already have. Titles and
// names come from outside sources, so every value is escaped and braces cannot end a field early.
(() => {
  const STOP_WORDS = new Set(["a", "an", "the", "on", "of", "in", "for", "and", "to", "der", "die", "das", "ein",
    "eine", "le", "la", "les", "un", "une", "des", "du"]);

  function ascii(value) {
    return String(value || "").normalize("NFD").replace(/[\u0300-\u036f]/g, "").replace(/ß/g, "ss")
      .toLowerCase().replace(/[^a-z0-9]+/g, "");
  }

  function names(authors) {
    const list = Array.isArray(authors) ? authors : String(authors || "").split(/\s*;\s*/);
    return list.map(name => String(name).trim()).filter(Boolean);
  }

  function lastName(name) {
    if (name.includes(",")) return name.split(",")[0];
    const parts = name.split(/\s+/);
    return parts[parts.length - 1];
  }

  // firstauthorYEARword, for example "vaswani2017attention".
  function keyFor(paper) {
    const first = names(paper.authors)[0];
    const word = String(paper.title || "").split(/\s+/).map(ascii).find(part => part && !STOP_WORDS.has(part));
    return (ascii(first ? lastName(first) : "") || "anon") + (Number.isInteger(paper.year) ? paper.year : "")
      + (word || "paper");
  }

  const SPECIAL = { "\\": "\\textbackslash{}", "{": "\\{", "}": "\\}", "&": "\\&", "%": "\\%", "#": "\\#",
    "_": "\\_", "$": "\\$", "~": "\\textasciitilde{}", "^": "\\textasciicircum{}" };

  function escape(value) {
    return String(value).replace(/[\u0000-\u001f]+/g, " ").replace(/[\\{}&%#_$~^]/g, c => SPECIAL[c]).trim();
  }

  // {title, authors (list or "a; b"), year, doi, arxivId, url}. A paper with a DOI is an article; one from arXiv or
  // a catalog without a DOI is a misc entry with its link.
  function entry(paper, key = keyFor(paper)) {
    const fields = [];
    const add = (name, value) => {
      if (value != null && String(value).trim() !== "") fields.push(`  ${name} = {${escape(value)}}`);
    };
    add("title", paper.title);
    const authors = names(paper.authors);
    if (authors.length) add("author", authors.join(" and "));
    if (Number.isInteger(paper.year)) add("year", paper.year);
    add("doi", paper.doi);
    if (paper.arxivId) {
      add("eprint", paper.arxivId);
      add("archivePrefix", "arXiv");
    }
    if (/^https?:\/\//i.test(String(paper.url || ""))) add("url", paper.url);
    const type = paper.doi ? "article" : "misc";
    return `@${type}{${key},\n${fields.join(",\n")}\n}\n`;
  }

  // Several entries with keys made unique by a letter: smith2020deep, smith2020deepa, smith2020deepb …
  function file(papers) {
    const used = new Map();
    return papers.map(paper => {
      const base = keyFor(paper);
      const count = used.get(base) || 0;
      used.set(base, count + 1);
      return entry(paper, count === 0 ? base : base + (count <= 26 ? String.fromCharCode(96 + count) : String(count)));
    }).join("\n");
  }

  function fromPaperSource(source) {
    return {
      title: source.title, authors: source.authors, year: source.publishedYear, url: source.url,
      arxivId: source.type === "ARXIV" ? source.externalId : null,
      doi: source.type === "UNPAYWALL_OA" ? source.externalId : null
    };
  }

  function fromCatalogResult(result) {
    return {
      title: result.title, authors: result.authors, year: result.year, url: result.url,
      arxivId: result.importKind === "ARXIV" ? result.importId : null,
      doi: result.importKind === "DOI" ? result.importId : null
    };
  }

  // A button that copies one entry and says whether it worked.
  function copyButton(paper, className) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = className;
    button.textContent = "Copy BibTeX";
    button.addEventListener("click", async () => {
      try {
        await navigator.clipboard.writeText(entry(paper));
        button.textContent = "BibTeX copied";
      } catch {
        button.textContent = "Copy not available";
      }
      window.setTimeout(() => { button.textContent = "Copy BibTeX"; }, 2000);
    });
    return button;
  }

  function download(filename, text) {
    const url = URL.createObjectURL(new Blob([text], { type: "application/x-bibtex;charset=utf-8" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = filename;
    document.body.append(link);
    link.click();
    link.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
  }

  window.RagBibtex = Object.freeze({ keyFor, entry, file, fromPaperSource, fromCatalogResult, copyButton, download });
})();
