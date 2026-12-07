// Fills the shared map with the models and services configured for this installation.
(async function () {
  const status = document.getElementById("how-status");
  const retry = document.getElementById("how-retry");
  const map = window.HowMap.mount(document.getElementById("how-map"), { info: null });
  async function loadConfiguration() {
    retry.hidden = true;
    status.textContent = "Loading the configured components…";
    try {
      const response = await fetch("/api/pipeline-info", { credentials: "same-origin", headers: { Accept: "application/json" } });
      if (response.status === 401) {
        map.setInfo(null);
        status.textContent = "Showing the general map. ";
        const link = document.createElement("a");
        link.href = "/sign-in?returnTo=how-it-works";
        link.textContent = "Sign in to see the configured models.";
        status.append(link);
        return;
      }
      if (!response.ok) throw new Error(`Request failed (${response.status})`);
      const info = await response.json();
      if (typeof info.provider !== "string" || !info.provider.trim()
          || typeof info.chatModel !== "string" || !info.chatModel.trim()) {
        throw new Error("The server did not provide the configured answer model");
      }
      map.setInfo(info);
      status.textContent = `Configured provider: ${info.provider}. Answer model: ${info.chatModel}. Configuration does not indicate availability.`;
    } catch (error) {
      map.setInfo(null);
      status.textContent = `Showing the general map; the configuration could not be loaded (${error.message}).`;
      retry.hidden = false;
    }
  }
  retry.addEventListener("click", loadConfiguration);
  await loadConfiguration();
})();
