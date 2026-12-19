// What a question on Ask covers: documents named with @ (shown as removable chips, at most ten, sent as `sources`)
// and the answer depth preset (Fast, Balanced or Deep, sent as `preset`; Deep also uses Agent mode, Fast does not).
// Document names come from the workspace's searchable files; everything is shown as text.
(() => {
  const MAX_MENTIONS = 10;
  const MAX_SUGGESTIONS = 8;
  const PRESET_KEY = "rag-preset";
  const PRESETS = ["fast", "balanced", "deep"];

  let input;
  let files = () => [];
  let menu;
  let chips;
  let options = [];
  let active = -1;
  const mentioned = new Map();

  function storedPreset() {
    try {
      const value = localStorage.getItem(PRESET_KEY);
      return PRESETS.includes(value) ? value : "balanced";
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
  }

  function init(questionInput, filesProvider) {
    input = questionInput;
    files = filesProvider;
    menu = document.getElementById("mention-menu");
    chips = document.getElementById("mention-chips");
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
    renderChips();
  }

  function reset() {
    mentioned.clear();
    if (chips) renderChips();
    if (menu) closeMenu();
  }

  window.AskScope = Object.freeze({
    init,
    reset,
    sources: () => [...mentioned.keys()],
    preset: () => currentPreset,
    // Deep always uses Agent mode and Fast never does; Balanced follows the Agent switch.
    agentic: switchedOn => currentPreset === "deep" ? true : currentPreset === "fast" ? false : switchedOn
  });
})();
