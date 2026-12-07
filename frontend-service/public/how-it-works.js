(async function () {
  const status = document.getElementById("how-status");
  const retry = document.getElementById("how-retry");
  const accessStatus = document.getElementById("access-status");
  const mapElement = document.getElementById("how-map");
  const map = mapElement ? window.HowMap.mount(mapElement, { info: null }) : null;
  document.getElementById("logout-button").addEventListener("click", async () => {
    try {
      const response = await window.RagApi.request("/logout", {
        method: "POST", headers: { Accept: "application/json" }
      });
      if (!response.ok) await window.RagApi.responseJson(response);
      const location = response.headers.get("X-Logout-Location");
      if (!location) throw new Error("Logout response did not include the identity-provider destination.");
      window.location.assign(location);
    } catch (error) {
      document.getElementById("logout-status").textContent = `Logout failed: ${error.message}`;
    }
  });
  try {
    const response = await fetch("/api/me", { credentials: "same-origin", headers: { Accept: "application/json" } });
    if (response.ok) {
      const account = await response.json();
      if (Array.isArray(account.authorities) && account.authorities.includes("ROLE_FULL_ACCESS")) {
        document.querySelectorAll("[data-full-access]").forEach(element => { element.hidden = false; });
        document.querySelectorAll("[data-limited-access]").forEach(element => { element.hidden = true; });
      }
    } else if (response.status !== 401) {
      throw new Error(`Account request failed (${response.status})`);
    } else {
      accessStatus.textContent = "Sign in to see your account's access.";
    }
  } catch (error) {
    accessStatus.textContent = `Access information could not be loaded (${error.message}). Restricted links remain hidden.`;
  }
  if (!map) return;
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
