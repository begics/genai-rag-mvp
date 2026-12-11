(() => {
  const labels = new Map([
    ["/assistant", "Ask"],
    ["/how-it-works", "How it works"],
    ["/files", "Files"],
    ["/ops", "Ops"]
  ]);
  const currentPath = window.location.pathname === "/" ? "/assistant" : window.location.pathname;

  document.querySelectorAll(".app-nav a[href]").forEach((link) => {
    const path = new URL(link.href, window.location.href).pathname;
    const label = labels.get(path);
    if (!label) return;
    link.textContent = label;
    if (path === currentPath) {
      link.setAttribute("aria-current", "page");
    } else {
      link.removeAttribute("aria-current");
    }
  });
})();