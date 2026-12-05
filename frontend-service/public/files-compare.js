// Files page: document comparison. Declarations only; files.js holds the shared state, wires the events and starts the page.

function updateCompareOptions(files) {
  const eligible = files.filter(file =>
    documentExtensions.has(extensionOf(file.filename)) && file.sizeBytes <= maxIndexFileBytes);
  const first = document.getElementById("compare-first");
  const second = document.getElementById("compare-second");
  for (const [select, label] of [[first, "Choose first document…"], [second, "Choose second document…"]]) {
    const selected = select.value;
    select.replaceChildren(new Option(label, ""));
    for (const file of eligible) select.add(new Option(file.filename, file.key));
    if (eligible.some(file => file.key === selected)) select.value = selected;
  }
  document.getElementById("compare-button").disabled = !isAuthenticated || eligible.length < 2;
}

function renderComparison(result) {
  const host = document.getElementById("compare-results");
  host.replaceChildren();
  const columns = [
    ["Only in first document", result.removedParagraphs],
    ["Only in second document", result.addedParagraphs]
  ];
  const grid = document.createElement("div");
  grid.className = "compare-results";
  for (const [label, paragraphs] of columns) {
    const section = document.createElement("section");
    section.className = "compare-column";
    const heading = document.createElement("h3");
    heading.textContent = label;
    section.append(heading);
    if (!paragraphs.length) {
      const empty = document.createElement("p");
      empty.textContent = "No unique paragraphs found.";
      section.append(empty);
    } else {
      const list = document.createElement("ul");
      for (const paragraph of paragraphs) {
        const item = document.createElement("li");
        item.textContent = paragraph;
        list.append(item);
      }
      section.append(list);
    }
    grid.append(section);
  }
  host.append(grid);
}

async function compareDocuments() {
  const firstKey = document.getElementById("compare-first").value;
  const secondKey = document.getElementById("compare-second").value;
  if (!firstKey || !secondKey || firstKey === secondKey) {
    showNotice("Choose two different documents to compare.", true);
    return;
  }
  const button = document.getElementById("compare-button");
  button.disabled = true;
  button.textContent = "Comparing…";
  try {
    const result = await apiRequest("/api/documents/compare", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ firstKey, secondKey })
    });
    renderComparison(result);
    showNotice("Comparison complete. Differences are exact paragraph matches, not a semantic review.");
  } catch (error) {
    handleActionError(error);
  } finally {
    button.textContent = "Compare";
    button.disabled = !isAuthenticated
      || document.getElementById("compare-first").value === ""
      || document.getElementById("compare-second").value === "";
  }
}
