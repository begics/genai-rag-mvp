// Ask page: the side panels (source passage, memo) can be made wider or narrower on wide screens, by dragging their
// left edge or with the arrow keys on it. The width is kept in this browser and shared by both panels.
(() => {
  const KEY = "rag-panel-width";
  const MIN = 320;
  const STEP = 40;
  const max = () => Math.max(MIN, Math.min(960, Math.round(window.innerWidth * 0.7)));

  function stored() {
    try {
      const value = Number(localStorage.getItem(KEY));
      return Number.isFinite(value) && value >= MIN ? value : null;
    } catch {
      return null;
    }
  }

  const handles = new Set();

  function apply(width, keep) {
    const root = document.documentElement.style;
    if (width == null) {
      root.removeProperty("--source-panel-width");
    } else {
      width = Math.round(Math.min(max(), Math.max(MIN, width)));
      root.setProperty("--source-panel-width", `${width}px`);
    }
    if (keep) {
      try {
        if (width == null) localStorage.removeItem(KEY);
        else localStorage.setItem(KEY, String(width));
      } catch {
        // Without storage the width lasts for this page only.
      }
    }
    for (const handle of handles) {
      const current = handle.parentElement?.getBoundingClientRect().width || width || 420;
      handle.setAttribute("aria-valuemin", String(MIN));
      handle.setAttribute("aria-valuemax", String(max()));
      handle.setAttribute("aria-valuenow", String(Math.round(width ?? current)));
    }
  }

  function attach(panel) {
    if (!panel || panel.querySelector(":scope > .panel-resizer")) return;
    const handle = document.createElement("div");
    handle.className = "panel-resizer";
    handle.tabIndex = 0;
    handle.setAttribute("role", "separator");
    handle.setAttribute("aria-orientation", "vertical");
    handle.setAttribute("aria-label", "Panel width: drag, or use the arrow keys; Home resets");
    handle.title = "Drag to resize";
    handles.add(handle);
    const width = () => panel.getBoundingClientRect().width;
    handle.addEventListener("keydown", event => {
      const changes = { ArrowLeft: STEP, ArrowRight: -STEP, PageUp: STEP * 4, PageDown: -STEP * 4 };
      if (event.key in changes) {
        event.preventDefault();
        apply(width() + changes[event.key], true);
      } else if (event.key === "Home") {
        event.preventDefault();
        apply(null, true);
      } else if (event.key === "End") {
        event.preventDefault();
        apply(max(), true);
      }
    });
    handle.addEventListener("pointerdown", event => {
      if (event.button !== 0) return;
      event.preventDefault();
      handle.setPointerCapture(event.pointerId);
      document.body.classList.add("is-resizing-panel");
      const move = moved => apply(window.innerWidth - moved.clientX, false);
      const done = () => {
        handle.removeEventListener("pointermove", move);
        document.body.classList.remove("is-resizing-panel");
        apply(width(), true);
      };
      handle.addEventListener("pointermove", move);
      handle.addEventListener("pointerup", done, { once: true });
      handle.addEventListener("pointercancel", done, { once: true });
    });
    handle.addEventListener("dblclick", () => apply(null, true));
    panel.prepend(handle);
    apply(stored(), false);
  }

  apply(stored(), false);
  window.RagPanelResize = Object.freeze({ attach });
})();
