// Admin: the operating mode (kill switch). Reads the current mode and changes it; the server enforces it.
(function () {
  const form = document.getElementById("operating-mode-form");
  if (!form) return;
  const select = document.getElementById("operating-mode-select");
  const reason = document.getElementById("operating-mode-reason");
  const apply = document.getElementById("operating-mode-apply");
  const status = document.getElementById("operating-mode-status");
  const names = { NORMAL: "Normal", WARN: "Warn", READ_ONLY: "Read-only", SUSPENDED: "Suspended" };

  function describe(state) {
    const when = state.changedAt && state.changedBy ? ` Set by ${state.changedBy} on ${new Date(state.changedAt).toLocaleString()}.` : "";
    return `Current mode: ${names[state.mode] || state.mode}.${when}`;
  }

  async function load() {
    try {
      const response = await fetch("/api/operating-mode", { credentials: "same-origin", headers: { Accept: "application/json" } });
      const state = await RagApi.responseJson(response);
      select.value = state.mode;
      reason.value = state.reason || "";
      status.textContent = describe(state);
    } catch (error) {
      status.textContent = `Could not read the operating mode. ${error.message || ""}`.trim();
    }
  }

  form.addEventListener("submit", async event => {
    event.preventDefault();
    apply.disabled = true;
    status.textContent = "Applying…";
    try {
      const response = await RagApi.request("/api/ops/operating-mode", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mode: select.value, reason: reason.value.trim() || null })
      });
      status.textContent = describe(await RagApi.responseJson(response));
    } catch (error) {
      status.textContent = `Not changed. ${error.message || ""}`.trim();
    } finally {
      apply.disabled = false;
    }
  });
  load();
})();
