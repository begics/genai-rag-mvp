// Admin: the hash-chained audit trail. Shows whether the chain verifies and the latest records; every value from the
// server is set as text.
(function () {
  const status = document.getElementById("audit-status");
  const table = document.getElementById("audit-table");
  const refresh = document.getElementById("audit-refresh");
  const download = document.getElementById("audit-download");
  if (!status || !table) return;
  const workspaces = document.getElementById("ops-workspace");
  let last = null;

  // The records hold workspace ids; the workspace list of the page knows the names. The id stays as a tooltip and
  // in the JSON download, and it is shown for a workspace this account cannot list.
  function workspaceCell(id) {
    const name = [...(workspaces?.options || [])].find(option => id && option.value === id)?.textContent;
    const td = cell(name || id || "–");
    if (name) td.title = id;
    return td;
  }

  function showEvents() {
    const events = last?.events || [];
    table.querySelector("tbody").replaceChildren(...events.map(event => {
      const row = document.createElement("tr");
      row.append(cell(new Date(event.occurredAt).toLocaleString()), cell(event.actor), workspaceCell(event.workspaceId),
        cell(`${event.action} ${event.target}`), cell(String(event.status)));
      return row;
    }));
    table.hidden = !events.length;
  }

  function cell(text) {
    const td = document.createElement("td");
    td.textContent = text;
    return td;
  }

  async function load() {
    refresh.disabled = true;
    status.textContent = "Checking the audit trail…";
    try {
      const response = await fetch("/api/ops/audit?limit=50", { credentials: "same-origin", headers: { Accept: "application/json" } });
      last = await RagApi.responseJson(response);
      const check = last.verification || {};
      status.textContent = check.valid
        ? `Chain intact: ${check.checked} record${check.checked === 1 ? "" : "s"} checked.`
        : `Chain broken at record ${check.firstBrokenId}: a record was changed or inserted outside the application.`;
      status.classList.toggle("error", !check.valid);
      showEvents();
      download.disabled = false;
    } catch (error) {
      status.textContent = error.status === 403 ? "The audit trail needs full access."
        : `Could not load the audit trail. ${error.message || ""}`.trim();
      status.classList.add("error");
    } finally {
      refresh.disabled = false;
    }
  }

  refresh.addEventListener("click", load);
  window.addEventListener("ops-workspaces-ready", showEvents);
  download.addEventListener("click", () => {
    if (!last) return;
    const url = URL.createObjectURL(new Blob([JSON.stringify(last, null, 2)], { type: "application/json" }));
    const link = document.createElement("a");
    link.href = url;
    link.download = "audit-trail.json";
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 10_000);
  });
  load();
})();
