// Catalog search in the Library: asks public catalogs through /api/catalog/search/stream (full-access accounts only),
// shows each catalog's results as they arrive, then the merged and ranked list. Results with an arXiv id or a DOI can
// be imported through the paper import (which checks the licence); openly licensed texts (books, clinical studies,
// drug labels, EU acts) through the catalog-text import, which fetches them again by id; everything else opens at
// its source.
// Every value from a catalog is rendered as text.

let catalogResults = [];
let catalogFacet = "ALL";
let catalogPage = 1;
let catalogLastSearch = null;
let catalogAbort = null;
const catalogImported = new Set();

function configureCatalogSearch(enabled) {
  const section = document.getElementById("catalog-search");
  if (!section) return;
  section.hidden = !enabled;
  offerAddFilesTab("catalog", enabled);
  if (!enabled) {
    catalogAbort?.abort();
    catalogResults = [];
    renderCatalogResults();
  }
}

function catalogKey(result) {
  return result.importId ? `${result.importKind}:${result.importId.toLowerCase()}` : result.url;
}

function catalogCanImport(result) {
  if (result.importKind === "ARXIV") return paperImportAvailability.arxiv;
  if (result.importKind === "DOI") return paperImportAvailability.doi;
  if (result.importKind === "TEXT") return paperImportAvailability.catalogText;
  return false;
}

// Shows what is wrong at the field itself; an empty message clears it. Returns whether the field is fine.
function catalogFieldError(id, message) {
  const field = document.getElementById(id);
  document.getElementById(`${id}-error`).textContent = message;
  if (message) field.setAttribute("aria-invalid", "true");
  else field.removeAttribute("aria-invalid");
  return !message;
}

function catalogYear(id) {
  const text = document.getElementById(id).value.trim();
  const valid = !text || /^[12]\d{3}$/.test(text);
  catalogFieldError(id, valid ? "" : "Enter four digits, for example 2020.");
  return valid ? (text ? Number(text) : null) : undefined;
}

function chosenCatalogs() {
  return [...document.querySelectorAll("#catalog-single input:checked")].map(box => box.value);
}

function catalogGroup() {
  return document.querySelector("[data-catalog-group][aria-pressed=true]")?.dataset.catalogGroup;
}

// Either one group or a set of single catalogs is searched.
function chooseCatalogGroup(group) {
  document.querySelectorAll("[data-catalog-group]").forEach(chip =>
    chip.setAttribute("aria-pressed", String(chip.dataset.catalogGroup === group)));
  if (group) document.querySelectorAll("#catalog-single input:checked").forEach(box => { box.checked = false; });
  const count = chosenCatalogs().length;
  document.getElementById("catalog-choose-summary").textContent =
    count ? `Choose catalogs (${count} chosen)` : "Choose catalogs";
}

// The request of the form, or null after marking what is wrong; the first wrong field gets the focus.
function catalogRequest() {
  const topic = document.getElementById("catalog-topic").value.trim();
  const author = document.getElementById("catalog-author").value.trim();
  catalogFieldError("catalog-topic", topic || author ? "" : "Enter a topic or an author.");
  const yearFrom = catalogYear("catalog-year-from");
  const yearTo = catalogYear("catalog-year-to");
  if (yearFrom && yearTo && yearFrom > yearTo) catalogFieldError("catalog-year-to", "This is before the first year.");
  const wrong = document.querySelector("#catalog-form [aria-invalid=true]");
  if (wrong) {
    wrong.focus();
    return null;
  }
  return {
    topic, author, yearFrom, yearTo, sources: chosenCatalogs().join(",") || catalogGroup(),
    limit: Number(document.getElementById("catalog-limit").value), page: 1
  };
}

function webpageRequest() {
  const siteUrl = document.getElementById("catalog-site").value.trim();
  if (!catalogFieldError("catalog-site", /^https:\/\/[^\s/]+/i.test(siteUrl) ? "" : "Enter an address that starts with https://")) {
    document.getElementById("catalog-site").focus();
    return null;
  }
  return { sources: "webpage", siteUrl, limit: 10, page: 1 };
}

function setCatalogStatus(text, isError = false) {
  const status = document.getElementById("catalog-status");
  status.textContent = text;
  status.classList.toggle("error", isError);
}

async function searchCatalogs(request) {
  if (!request) return;
  const page = request.page;
  catalogAbort?.abort();
  const controller = new AbortController();
  catalogAbort = controller;
  catalogLastSearch = request;
  catalogPage = page;
  if (page === 1) {
    catalogResults = [];
    catalogFacet = "ALL";
  }
  const before = catalogResults.length;
  const arrived = [];
  const failures = [];
  const submit = document.getElementById("catalog-submit");
  const more = document.getElementById("catalog-more");
  submit.disabled = true;
  more.hidden = true;
  setCatalogStatus("Searching the catalogs…");
  renderCatalogResults();
  try {
    const response = await RagApi.request("/api/catalog/search/stream", {
      method: "POST",
      headers: { "Content-Type": "application/json", Accept: "text/event-stream" },
      body: JSON.stringify(request),
      signal: controller.signal
    }, activeWorkspaceId);
    if (!response.ok) await RagApi.responseJson(response);
    let done = null;
    await readCatalogEvents(response, (event, data) => {
      if (event === "results") {
        arrived.push(...data.results);
        catalogResults = mergeCatalog(catalogResults.slice(0, before), arrived);
        setCatalogStatus(`${data.sourceLabel}: ${data.results.length} result${data.results.length === 1 ? "" : "s"}…`);
        renderCatalogResults();
      } else if (event === "failed") {
        failures.push(`${data.sourceLabel} (${data.reason})`);
      } else if (event === "done") {
        done = data;
      }
    });
    if (!done) throw new Error("The search ended before all catalogs answered. Try again.");
    catalogResults = mergeCatalog(catalogResults.slice(0, before), done.results);
    const added = catalogResults.length - before;
    const route = typeof done.route === "string" && done.route ? `Automatic chose ${done.route}: ${done.asked.join(", ")}. ` : "";
    setCatalogStatus(route + (added === 0 && before === 0 ? "No results." : `${catalogResults.length} result${catalogResults.length === 1 ? "" : "s"}`
      + ` from ${done.asked.length} catalog${done.asked.length === 1 ? "" : "s"}.`)
      + (failures.length ? ` Not answered: ${failures.join(", ")}.` : ""));
    more.hidden = added === 0 || request.sources === "webpage";
  } catch (error) {
    if (controller.signal.aborted) return;
    if (error.status === 401) {
      showAuthenticationRequired();
      return;
    }
    setCatalogStatus(`The search failed. ${error.message || ""}`.trim(), true);
  } finally {
    if (catalogAbort === controller) {
      catalogAbort = null;
      submit.disabled = false;
    }
  }
  renderCatalogResults();
}

async function readCatalogEvents(response, onEvent) {
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  for (;;) {
    const { value, done } = await reader.read();
    buffer += decoder.decode(value || new Uint8Array(), { stream: !done }).replace(/\r\n/g, "\n");
    let end;
    while ((end = buffer.indexOf("\n\n")) >= 0) {
      const frame = buffer.slice(0, end);
      buffer = buffer.slice(end + 2);
      let event = "message";
      const data = [];
      for (const line of frame.split("\n")) {
        if (line.startsWith("event:")) event = line.slice(6).trim();
        else if (line.startsWith("data:")) data.push(line.slice(5).trimStart());
      }
      if (data.length) onEvent(event, JSON.parse(data.join("\n")));
    }
    if (done) break;
  }
}

/** Earlier results first; a later one for the same work only adds the catalogs it was also found in. */
function mergeCatalog(existing, incoming) {
  const merged = [...existing];
  const index = new Map(merged.map((result, position) => [catalogKey(result), position]));
  for (const result of incoming) {
    const key = catalogKey(result);
    if (!index.has(key)) {
      index.set(key, merged.length);
      merged.push(result);
    } else {
      const known = merged[index.get(key)];
      const also = new Set([...(known.alsoIn || []), ...(result.alsoIn || [])]);
      if (result.sourceLabel !== known.sourceLabel) also.add(result.sourceLabel);
      also.delete(known.sourceLabel);
      merged[index.get(key)] = { ...known, alsoIn: [...also], score: Math.max(known.score || 0, result.score || 0) };
    }
  }
  return merged;
}

function visibleCatalogResults() {
  const fullTextOnly = document.getElementById("catalog-full-text").checked;
  const list = catalogResults.filter(result => (catalogFacet === "ALL" || result.sourceLabel === catalogFacet)
    && (!fullTextOnly || result.fullText));
  if (document.getElementById("catalog-sort").value === "newest") {
    return [...list].sort((a, b) => (b.year || 0) - (a.year || 0));
  }
  return list;
}

function renderCatalogChips() {
  const chips = document.getElementById("catalog-chips");
  const counts = new Map();
  catalogResults.forEach(result => counts.set(result.sourceLabel, (counts.get(result.sourceLabel) || 0) + 1));
  if (catalogFacet !== "ALL" && !counts.has(catalogFacet)) catalogFacet = "ALL";
  const chip = (value, label) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "catalog-chip";
    button.textContent = label;
    button.setAttribute("aria-pressed", String(catalogFacet === value));
    button.addEventListener("click", () => {
      catalogFacet = value;
      renderCatalogResults();
    });
    return button;
  };
  chips.replaceChildren(chip("ALL", `All ${catalogResults.length}`),
    ...[...counts].map(([label, count]) => chip(label, `${label} ${count}`)));
}

function renderCatalogResults() {
  const list = document.getElementById("catalog-results");
  const toolbar = document.getElementById("catalog-toolbar");
  if (!list) return;
  toolbar.hidden = catalogResults.length === 0;
  if (catalogResults.length) renderCatalogChips();
  const visible = visibleCatalogResults();
  list.replaceChildren(...visible.map(catalogItem));
  if (catalogResults.length && !visible.length) {
    const empty = document.createElement("li");
    empty.className = "catalog-empty";
    empty.textContent = "No results match these filters.";
    list.append(empty);
  }
}

function catalogItem(result) {
  const item = document.createElement("li");
  item.className = "catalog-result";
  const meta = document.createElement("p");
  meta.className = "catalog-meta";
  const badge = document.createElement("span");
  badge.className = "catalog-source";
  badge.textContent = result.sourceLabel;
  meta.append(badge);
  if (result.alsoIn?.length) {
    const also = document.createElement("span");
    also.textContent = `Also in ${result.alsoIn.join(", ")}`;
    meta.append(also);
  }
  const title = document.createElement("p");
  title.className = "catalog-title";
  title.textContent = result.title;
  const details = document.createElement("p");
  details.className = "catalog-details";
  const authors = (result.authors || []).slice(0, 3).join(", ") + ((result.authors || []).length > 3 ? " et al." : "");
  details.textContent = [authors, result.year].filter(Boolean).join(" · ");
  item.append(meta, title);
  if (details.textContent) item.append(details);
  if (result.snippet) {
    const snippet = document.createElement("p");
    snippet.className = "catalog-snippet";
    snippet.textContent = result.snippet;
    item.append(snippet);
  }
  const actions = document.createElement("div");
  actions.className = "catalog-actions";
  const status = document.createElement("span");
  status.className = "catalog-import-status";
  status.setAttribute("role", "status");
  if (catalogCanImport(result)) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "button secondary catalog-import";
    const imported = catalogImported.has(catalogKey(result));
    button.textContent = imported ? "Imported" : "Import";
    button.disabled = imported;
    button.addEventListener("click", () => importCatalogResult(result, button, status));
    actions.append(button);
  }
  const open = document.createElement("a");
  open.className = "catalog-open";
  open.href = result.url;
  open.target = "_blank";
  open.rel = "noopener noreferrer";
  open.textContent = "Open";
  open.setAttribute("aria-label", `Open ${result.title} at ${result.sourceLabel}`);
  actions.append(open, RagBibtex.copyButton(RagBibtex.fromCatalogResult(result), "catalog-bibtex"), status);
  item.append(actions);
  return item;
}

async function importCatalogResult(result, button, status) {
  button.disabled = true;
  status.textContent = "Importing…";
  const workspaceId = activeWorkspaceId;
  const request = result.importKind === "DOI" ? ["/api/uploads/doi", { doi: result.importId }]
    : result.importKind === "TEXT" ? ["/api/uploads/catalog-text", { source: result.source, id: result.importId }]
      : ["/api/uploads/arxiv", { arxivId: result.importId }];
  try {
    const response = await RagApi.request(request[0], {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(request[1])
    }, activeWorkspaceId);
    const upload = await RagApi.responseJson(response);
    catalogImported.add(catalogKey(result));
    button.textContent = "Imported";
    status.textContent = response.status === 201
      ? `Imported as “${upload.filename}”. Its progress is shown in the library.`
      : "Already in this workspace.";
    await refreshData();
    if (response.status === 201) await screenAddedFiles([upload], workspaceId, `Imported “${upload.filename}”.`);
  } catch (error) {
    if (error.status === 401) {
      showAuthenticationRequired();
      return;
    }
    button.disabled = false;
    status.textContent = error.status ? `Not imported. ${error.message}` : "The answer did not arrive. Refresh the library to check; importing again is safe.";
  }
}

document.getElementById("catalog-form")?.addEventListener("submit", event => {
  event.preventDefault();
  searchCatalogs(catalogRequest());
});
document.getElementById("webpage-form")?.addEventListener("submit", event => {
  event.preventDefault();
  searchCatalogs(webpageRequest());
});
document.querySelectorAll("[data-catalog-group]").forEach(chip =>
  chip.addEventListener("click", () => chooseCatalogGroup(chip.dataset.catalogGroup)));
document.getElementById("catalog-single")?.addEventListener("change", () =>
  chooseCatalogGroup(chosenCatalogs().length ? undefined : "auto"));
document.getElementById("catalog-more")?.addEventListener("click", () => searchCatalogs({ ...catalogLastSearch, page: catalogPage + 1 }));
document.getElementById("catalog-sort")?.addEventListener("change", renderCatalogResults);
document.getElementById("catalog-full-text")?.addEventListener("change", renderCatalogResults);
