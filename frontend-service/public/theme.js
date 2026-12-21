// Colour theme: System (follows the device), Light or Dark, kept in this browser. Loaded in <head> without defer so
// the page is drawn in the chosen theme from the start; theme-dark.css holds the dark colours.
(() => {
  const KEY = "rag-theme";
  const CHOICES = ["system", "light", "dark"];
  const media = window.matchMedia("(prefers-color-scheme: dark)");
  const meta = document.querySelector('meta[name="theme-color"]');
  const lightColor = meta?.getAttribute("content");

  function choice() {
    try {
      const value = localStorage.getItem(KEY);
      return CHOICES.includes(value) ? value : "system";
    } catch {
      return "system";
    }
  }

  function apply() {
    const selected = choice();
    const effective = selected === "system" ? (media.matches ? "dark" : "light") : selected;
    document.documentElement.dataset.theme = effective;
    if (meta && lightColor) meta.setAttribute("content", effective === "dark" ? "#1f1c15" : lightColor);
    window.dispatchEvent(new CustomEvent("rag-theme", { detail: { choice: selected, effective } }));
  }

  function set(value) {
    try {
      if (value === "system") localStorage.removeItem(KEY);
      else if (CHOICES.includes(value)) localStorage.setItem(KEY, value);
    } catch {
      // Without storage the choice lasts for this page only.
    }
    apply();
  }

  media.addEventListener?.("change", () => { if (choice() === "system") apply(); });
  window.addEventListener("storage", event => { if (event.key === KEY) apply(); });
  apply();
  window.RagTheme = Object.freeze({ choice, set, CHOICES });
})();
