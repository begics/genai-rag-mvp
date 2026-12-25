// Files page: search inside the text of the searchable files. Declarations only; files.js wires the events.
// The passages come from the same retrieval Ask uses, without writing an answer.

let passageSearchRun = 0;

function closePassageSearch() {
  passageSearchRun++;
  document.getElementById("passage-results").hidden = true;
  document.querySelector(".files-panel").classList.remove("is-passage-search");
  document.getElementById("passage-search-button").disabled = false;
}

async function searchPassages() {
  const query = searchInput.value.trim();
  const status = document.getElementById("passage-status");
  const list = document.getElementById("passage-list");
  const button = document.getElementById("passage-search-button");
  if (!activeWorkspaceId || !isAuthenticated) return;
  if (!query) {
    showNotice("Enter what to look for, then choose “Search inside files”.");
    searchInput.focus();
    return;
  }
  const run = ++passageSearchRun;
  document.getElementById("passage-results").hidden = false;
  document.querySelector(".files-panel").classList.add("is-passage-search");
  document.getElementById("passage-heading").textContent = `Passages for “${query}”`;
  status.classList.remove("error");
  status.textContent = "Searching inside your files…";
  list.replaceChildren();
  button.disabled = true;
  try {
    const found = await apiRequest("/api/search", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ query })
    });
    if (run !== passageSearchRun) return;
    const results = Array.isArray(found?.results) ? found.results : [];
    status.textContent = results.length
      ? `${results.length} passage${results.length === 1 ? "" : "s"}, best match first.`
      : "No passage found. Only files marked Searchable are searched.";
    list.replaceChildren(...results.map(passageItem));
  } catch (error) {
    if (run !== passageSearchRun) return;
    if (error.status === 401) {
      closePassageSearch();
      showAuthenticationRequired();
      return;
    }
    status.classList.add("error");
    status.textContent = `The search failed. ${error.message}`;
  } finally {
    if (run === passageSearchRun) button.disabled = false;
  }
}

function passageItem(hit) {
  const item = document.createElement("li");
  const indexedDocument = (currentDocuments || []).find(document => document.id === hit.documentId);
  const file = indexedDocument && (currentStorage?.files || []).find(candidate => candidate.key === indexedDocument.source);
  const title = document.createElement("strong");
  title.textContent = file?.filename || hit.source;
  const place = document.createElement("span");
  place.className = "passage-place";
  place.textContent = `Passage ${hit.passage}` + (hit.page ? ` · page ${hit.page}` : "");
  const text = document.createElement("p");
  text.textContent = hit.text;
  item.append(title, place, text);
  if (file) {
    const actions = document.createElement("div");
    actions.className = "passage-actions";
    actions.append(
      makeButton("Open passage", "row-action", () => {
        selectFile(file.key);
        loadTextChunk(file, indexedDocument, hit.passage - 1);
      }, false, `Open passage ${hit.passage} of ${file.filename}`),
      makeButton("Ask about this file", "row-action", () => askAboutFile(file), false, `Ask about ${file.filename}`));
    item.append(actions);
  }
  return item;
}
