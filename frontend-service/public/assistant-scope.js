// What a question on Ask covers: documents named with @ (shown as removable chips, at most ten, sent as `sources`)
// a file type (a chip as well), and the answer depth (Auto, Fast, Balanced or Deep, sent as `preset`). Deep plans
// several searches (Agent mode); Auto lets the server choose per question, and plans only when it chooses Deep.
// Document names come from the workspace's searchable files; everything is shown as text.
(() => {
  const MAX_MENTIONS = 10;
  const MAX_SUGGESTIONS = 8;
  const PRESET_KEY = "rag-preset";
  const PRESET_DESCRIPTIONS = {
    auto: "Chooses Fast, Balanced or Deep for each question.",
    fast: "One search and 3 passages. The quickest answer.",
    balanced: "The workspace's usual settings, with a second search when the first one misses.",
    deep: "Plans up to 3 searches and reads 8 passages with more surrounding text. Takes longest."
  };
  const PRESETS = Object.keys(PRESET_DESCRIPTIONS);

  let input;
  let files = () => [];
  let menu;
  let chips;
  let sourcePicker;
  let sourcePickerSummary;
  let sourcePickerSearch;
  let sourcePickerOptions;
  let sourcePickerNote;
  let sourceStatus = "Sign in to search your documents";
  let documentTypeFilter;
  let assistantMode;
  let presetDescription;
  let options = [];
  let active = -1;
  const mentioned = new Map();

  function storedPreset() {
    try {
      const value = localStorage.getItem(PRESET_KEY);
      return PRESETS.includes(value) ? value : "auto";
    } catch {
      return "auto";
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

  // Storage returns source keys, not document types. Match IndexedChunkStore.documentType.
  function matchesType(key, type) {
    const extension = key.split(".").pop().toLowerCase();
    if (type === "media") return /^(mp3|mp4|ogg|opus|wav|webm|wma|m4a|aac|flac)$/.test(extension);
    if (type === "html") return extension === "html" || extension === "htm";
    if (type === "markdown") return extension === "md";
    if (type === "text") return extension === "txt";
    return extension === type;
  }

  function updateSourcePickerSummary() {
    if (!sourcePickerSummary || !sourcePickerNote || !sourcePickerSearch || !sourcePickerOptions) return;
    const available = files().filter(file => file.indexed);
    const type = documentTypeFilter.value;
    const count = available.filter(file => (!mentioned.size || mentioned.has(file.key))
      && (!type || matchesType(file.key, type))).length;
    document.getElementById("source-count").textContent = sourceStatus || `${count} source${count === 1 ? "" : "s"}`;
    document.getElementById("comparison-hint").hidden = !mentioned.size && !type;
    const hasSearch = sourcePickerSearch.value.trim().length > 0;
    sourcePickerSummary.textContent = sourceStatus || (mentioned.size
      ? `${mentioned.size} selected file${mentioned.size === 1 ? "" : "s"}`
      : type ? `${count} matching file${count === 1 ? "" : "s"}`
        : available.length === 1 ? "The one searchable file"
          : available.length ? `All ${available.length} searchable files` : "No searchable files yet");
    const limitReached = mentioned.size >= MAX_MENTIONS;
    sourcePickerNote.textContent = sourceStatus ? "" : limitReached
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
    for (const [key, filename] of mentioned) {
      addChip(filename, `Stop searching only in ${filename}`, () => mentioned.delete(key));
    }
    if (documentTypeFilter?.value) {
      const type = documentTypeFilter.selectedOptions[0]?.textContent || documentTypeFilter.value;
      addChip(`${type} files only`, `Stop searching only ${type} files`, () => { documentTypeFilter.value = ""; });
    }
    chips.hidden = !chips.childElementCount;
  }

  function addChip(text, label, remove) {
    const chip = document.createElement("button");
    chip.type = "button";
    chip.className = "mention-chip";
    chip.textContent = `${text} ×`;
    chip.setAttribute("aria-label", label);
    chip.addEventListener("click", () => {
      remove();
      renderChips();
      input.focus();
    });
    chips.append(chip);
  }

  function renderPresets() {
    document.querySelectorAll("[data-preset]").forEach(button => {
      button.setAttribute("aria-pressed", String(button.dataset.preset === currentPreset));
      button.title = PRESET_DESCRIPTIONS[button.dataset.preset];
    });
    if (presetDescription) presetDescription.textContent = PRESET_DESCRIPTIONS[currentPreset];
    updateOptionsSummary();
  }

  function updateOptionsSummary() {
    const depth = document.querySelector("[data-preset][aria-pressed=true]").textContent;
    document.getElementById("options-summary").textContent = `${depth} · ${assistantMode.selectedOptions[0].textContent}`;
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
    documentTypeFilter = document.getElementById("document-type-filter");
    assistantMode = document.getElementById("assistant-mode");
    presetDescription = document.getElementById("preset-description");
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
    documentTypeFilter?.addEventListener("change", renderChips);
    assistantMode.addEventListener("change", updateOptionsSummary);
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
    sourceStatus = "Loading sources…";
    mentioned.clear();
    if (documentTypeFilter) documentTypeFilter.value = "";
    if (sourcePickerSearch) sourcePickerSearch.value = "";
    if (chips) renderChips();
    if (sourcePicker) renderSourcePicker();
    if (menu) closeMenu();
  }

  function refresh(status = "") {
    sourceStatus = status;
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

  // Limits the next questions to one file, named by its key or its file name, as an answer names its sources.
  function only(name) {
    const file = indexedFiles().find(candidate => candidate.key === name || candidate.filename === name);
    if (!file) return false;
    mentioned.clear();
    mentioned.set(file.key, file.filename);
    renderSourcePicker();
    renderChips();
    return true;
  }

  function openPicker() {
    if (!sourcePicker) return;
    sourcePicker.open = true;
    sourcePicker.scrollIntoView({ block: "nearest" });
    sourcePickerSearch.focus();
  }

  window.AskScope = Object.freeze({
    init,
    reset,
    refresh,
    select,
    only,
    openPicker,
    sources: () => [...mentioned.keys()],
    preset: () => currentPreset,
    // The Agent endpoint plans the searches for Deep, and for Auto when the server chooses Deep.
    agentic: () => currentPreset === "deep" || currentPreset === "auto"
  });
})();
