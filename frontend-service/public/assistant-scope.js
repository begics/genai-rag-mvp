// What a question on Ask covers: documents named with @ (shown as removable chips, at most ten, sent as `sources`)
// and the answer depth preset (Auto, Fast, Balanced or Deep, sent as `preset`; Auto lets the server choose per
// question; Deep also uses Agent mode, Fast does not).
// Document names come from the workspace's searchable files; everything is shown as text.
(() => {
  const MAX_MENTIONS = 10;
  const MAX_SUGGESTIONS = 8;
  const PRESET_KEY = "rag-preset";
  const PRESETS = ["auto", "fast", "balanced", "deep"];

  let input;
  let files = () => [];
  let menu;
  let chips;
  let sourcePicker;
  let sourcePickerSummary;
  let sourcePickerSearch;
  let sourcePickerOptions;
  let sourcePickerNote;
  let scopeSummary;
  let sourceFilter;
  let documentTypeFilter;
  let agentToggle;
  let balancedAgentControl;
  let balancedAgentDescription;
  let effectiveResearch;
  let options = [];
  let active = -1;
  const mentioned = new Map();

  function storedPreset() {
    try {
      const value = localStorage.getItem(PRESET_KEY);
      return PRESETS.includes(value) ? value : "auto";
    } catch {
      return "balanced";
    }
  }

  let currentPreset = storedPreset();

  // The "@word" being typed just before the caret, or null.
  function pendingMention() {
    const before = input.value.slice(0, input.selectionStart ?? input.value.length);
    const match = before.match(/(^|\s)@([^\s@]{0,60})$/);
    return match ? { text: match[2], start: before.length - match[2].length - 1 } : null;
  }

  function searchable() {
    return files().filter(file => file.indexed && !mentioned.has(file.key));
  }

  function indexedFiles() {
    return files().filter(file => file.indexed).sort((left, right) => left.filename.localeCompare(right.filename));
  }

  function updateSourcePickerSummary() {
    if (!sourcePickerSummary || !sourcePickerNote || !sourcePickerSearch || !sourcePickerOptions
        || !scopeSummary || !sourceFilter || !documentTypeFilter) return;
    const available = indexedFiles();
    const hasSearch = sourcePickerSearch.value.trim().length > 0;
    sourcePickerSummary.textContent = mentioned.size
      ? `Sources · ${mentioned.size} selected${mentioned.size <= 3 ? `: ${[...mentioned.values()].join(", ")}` : ""}`
      : available.length ? `Sources · All ${available.length} searchable files` : "Sources · No searchable files";
    const limitReached = mentioned.size >= MAX_MENTIONS;
    sourcePickerNote.textContent = limitReached
      ? `${MAX_MENTIONS} files selected. Remove a file before choosing another.`
      : !available.length
        ? "No searchable files yet. Add and approve a file in the Library."
        : hasSearch && !sourcePickerOptions.childElementCount
          ? "No searchable file matches that name."
        : available.length > 50 && !sourcePickerSearch.value.trim()
          ? `Showing the first 50 of ${available.length} files. Search by file name to find more.`
          : "";
    sourcePickerOptions.querySelectorAll("input[type=checkbox]").forEach(checkbox => {
      checkbox.checked = mentioned.has(checkbox.value);
      checkbox.disabled = limitReached && !checkbox.checked;
    });
    updateScopeSummary(available);
  }

  function updateScopeSummary(available = indexedFiles()) {
    if (!scopeSummary || !sourceFilter || !documentTypeFilter) return;
    const parts = [mentioned.size
      ? `Sources: ${mentioned.size} selected${mentioned.size <= 3 ? ` (${[...mentioned.values()].join(", ")})` : ""}`
      : `Sources: all ${available.length} searchable files`];
    const name = sourceFilter.value.trim();
    if (name) parts.push(`Name filter: ${name}`);
    const type = documentTypeFilter.value;
    if (type) parts.push(`File type: ${documentTypeFilter.selectedOptions[0]?.textContent || type}`);
    scopeSummary.textContent = parts.join(" · ");
  }

  function renderSourcePicker() {
    if (!sourcePickerSearch || !sourcePickerOptions) return;
    const needle = sourcePickerSearch.value.trim().toLocaleLowerCase();
    const available = indexedFiles();
    const matches = available.filter(file => file.filename.toLocaleLowerCase().includes(needle)).slice(0, 50);
    sourcePickerOptions.replaceChildren();
    for (const file of matches) {
      const label = document.createElement("label");
      label.className = "source-picker-option";
      const checkbox = document.createElement("input");
      checkbox.type = "checkbox";
      checkbox.value = file.key;
      checkbox.checked = mentioned.has(file.key);
      checkbox.setAttribute("aria-label", `Search only in ${file.filename}`);
      checkbox.disabled = mentioned.size >= MAX_MENTIONS && !checkbox.checked;
      checkbox.addEventListener("change", () => {
        if (checkbox.checked) {
          if (mentioned.size >= MAX_MENTIONS) {
            checkbox.checked = false;
            return;
          }
          mentioned.set(file.key, file.filename);
        } else {
          mentioned.delete(file.key);
        }
        renderChips();
      });
      const name = document.createElement("span");
      name.textContent = file.filename;
      label.append(checkbox, name);
      sourcePickerOptions.append(label);
    }
    updateSourcePickerSummary();
  }

  function closeMenu() {
    menu.hidden = true;
    menu.replaceChildren();
    options = [];
    active = -1;
    input.setAttribute("aria-expanded", "false");
    input.removeAttribute("aria-activedescendant");
  }

  function setActive(index) {
    options.forEach((option, position) => option.setAttribute("aria-selected", String(position === index)));
    active = index;
    if (index >= 0) input.setAttribute("aria-activedescendant", options[index].id);
    else input.removeAttribute("aria-activedescendant");
  }

  function updateMenu() {
    const pending = pendingMention();
    if (!pending || mentioned.size >= MAX_MENTIONS) {
      closeMenu();
      return;
    }
    const needle = pending.text.toLowerCase();
    const matches = searchable()
      .filter(file => file.filename.toLowerCase().includes(needle))
      .slice(0, MAX_SUGGESTIONS);
    menu.replaceChildren();
    options = matches.map((file, index) => {
      const option = document.createElement("li");
      option.id = `mention-option-${index}`;
      option.className = "mention-option";
      option.setAttribute("role", "option");
      option.textContent = file.filename;
      option.title = file.key;
      option.addEventListener("mousedown", event => {
        event.preventDefault();
        choose(file);
      });
      menu.append(option);
      return option;
    });
    if (!matches.length) {
      const empty = document.createElement("li");
      empty.className = "mention-empty";
      empty.textContent = files().some(file => file.indexed) ? "No searchable document matches." : "No searchable documents yet.";
      menu.append(empty);
    }
    menu.hidden = false;
    input.setAttribute("aria-expanded", "true");
    setActive(matches.length ? 0 : -1);
    menu._matches = matches;
  }

  function choose(file) {
    const pending = pendingMention();
    if (pending) {
      const caret = input.selectionStart ?? input.value.length;
      input.value = input.value.slice(0, pending.start) + input.value.slice(caret);
      input.setSelectionRange(pending.start, pending.start);
    }
    if (mentioned.size < MAX_MENTIONS) mentioned.set(file.key, file.filename);
    closeMenu();
    renderChips();
    input.focus();
  }

  function renderChips() {
    chips.replaceChildren();
    updateSourcePickerSummary();
    if (!mentioned.size) {
      chips.hidden = true;
      return;
    }
    chips.hidden = false;
    const label = document.createElement("span");
    label.className = "mention-label";
    label.textContent = "Only in:";
    chips.append(label);
    for (const [key, filename] of mentioned) {
      const chip = document.createElement("button");
      chip.type = "button";
      chip.className = "mention-chip";
      chip.textContent = `${filename} ×`;
      chip.setAttribute("aria-label", `Stop searching only in ${filename}`);
      chip.addEventListener("click", () => {
        mentioned.delete(key);
        renderChips();
        input.focus();
      });
      chips.append(chip);
    }
  }

  function renderPresets() {
    document.querySelectorAll("[data-preset]").forEach(button => {
      button.setAttribute("aria-pressed", String(button.dataset.preset === currentPreset));
    });
    const forced = currentPreset === "fast" || currentPreset === "deep";
    if (agentToggle) agentToggle.disabled = forced;
    if (balancedAgentControl) balancedAgentControl.hidden = forced;
    if (effectiveResearch) effectiveResearch.hidden = false;
    if (balancedAgentDescription && agentToggle) {
      balancedAgentDescription.textContent = agentToggle.checked
        ? "On for this question. Plans focused, read-only searches."
        : "Off for this question. Uses one focused search.";
    }
    if (!effectiveResearch) return;
    effectiveResearch.textContent = currentPreset === "fast"
      ? "Fast preset · agent-assisted research is off."
      : currentPreset === "deep"
        ? "Deep preset · agent-assisted research is on for focused searches."
        : `${currentPreset === "auto" ? "Auto · the depth is chosen for each question" : "Balanced preset"} · agent-assisted research is ${agentToggle?.checked ? "on" : "off"}.`;
  }

  function init(questionInput, filesProvider) {
    input = questionInput;
    files = filesProvider;
    menu = document.getElementById("mention-menu");
    chips = document.getElementById("mention-chips");
    sourcePicker = document.getElementById("source-picker");
    sourcePickerSummary = document.getElementById("source-picker-status");
    sourcePickerSearch = document.getElementById("source-picker-search");
    sourcePickerOptions = document.getElementById("source-picker-options");
    sourcePickerNote = document.getElementById("source-picker-note");
    scopeSummary = document.getElementById("scope-summary");
    sourceFilter = document.getElementById("source-filter");
    documentTypeFilter = document.getElementById("document-type-filter");
    agentToggle = document.getElementById("agentic-enabled");
    balancedAgentControl = document.getElementById("agent-balanced-control");
    balancedAgentDescription = document.getElementById("agent-balanced-description");
    effectiveResearch = document.getElementById("effective-research");
    input.setAttribute("role", "combobox");
    input.setAttribute("aria-autocomplete", "list");
    input.setAttribute("aria-controls", "mention-menu");
    input.setAttribute("aria-expanded", "false");
    input.addEventListener("input", updateMenu);
    input.addEventListener("blur", () => window.setTimeout(closeMenu, 100));
    // Runs before the page's own Enter handler, so choosing a document does not send the question.
    input.addEventListener("keydown", event => {
      if (menu.hidden) return;
      if (event.key === "ArrowDown" || event.key === "ArrowUp") {
        if (!options.length) return;
        event.preventDefault();
        const step = event.key === "ArrowDown" ? 1 : -1;
        setActive((active + step + options.length) % options.length);
      } else if ((event.key === "Enter" || event.key === "Tab") && active >= 0) {
        event.preventDefault();
        event.stopImmediatePropagation();
        choose(menu._matches[active]);
      } else if (event.key === "Escape") {
        event.preventDefault();
        closeMenu();
      }
    }, true);
    sourcePickerSearch?.addEventListener("input", renderSourcePicker);
    sourceFilter?.addEventListener("input", () => updateScopeSummary());
    documentTypeFilter?.addEventListener("change", () => updateScopeSummary());
    agentToggle?.addEventListener("change", renderPresets);
    document.querySelectorAll("[data-preset]").forEach(button => {
      button.addEventListener("click", () => {
        currentPreset = button.dataset.preset;
        try {
          localStorage.setItem(PRESET_KEY, currentPreset);
        } catch {
          // The choice still applies on this page.
        }
        renderPresets();
      });
    });
    renderPresets();
    renderSourcePicker();
    renderChips();
  }

  function reset() {
    mentioned.clear();
    if (sourcePickerSearch) sourcePickerSearch.value = "";
    if (chips) renderChips();
    if (sourcePicker) renderSourcePicker();
    if (menu) closeMenu();
  }

  function refresh() {
    const available = new Set(indexedFiles().map(file => file.key));
    mentioned.forEach((_, key) => { if (!available.has(key)) mentioned.delete(key); });
    if (sourcePicker) renderSourcePicker();
    if (chips) renderChips();
  }

  function select(key) {
    const file = files().find(candidate => candidate.key === key && candidate.indexed);
    if (!file || (!mentioned.has(key) && mentioned.size >= MAX_MENTIONS)) return false;
    mentioned.set(file.key, file.filename);
    renderChips();
    return true;
  }

  window.AskScope = Object.freeze({
    init,
    reset,
    refresh,
    select,
    sources: () => [...mentioned.keys()],
    preset: () => currentPreset,
    // Deep always uses Agent mode and Fast never does; Auto and Balanced follow the Agent switch.
    agentic: switchedOn => currentPreset === "deep" ? true : currentPreset === "fast" ? false : switchedOn
  });
})();
