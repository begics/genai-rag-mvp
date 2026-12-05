// Shared request helpers for the static pages: JSON and error parsing, the CSRF token for
// state-changing requests and the workspace header. Load it before the page script.
(() => {
  const safeMethods = new Set(["GET", "HEAD", "OPTIONS", "TRACE"]);
  let csrfToken;

  async function responseJson(response) {
    const body = await response.text();
    let payload = {};
    try {
      payload = body ? JSON.parse(body) : {};
    } catch {
      if (response.ok) throw new Error("The server returned an invalid response. No result was confirmed.");
      payload = {};
    }
    if (!response.ok) {
      const reference = payload.errorId ? ` Error reference: ${payload.errorId}.` : "";
      const error = new Error((payload.detail || payload.message || payload.error || `Request failed (${response.status})`) + reference);
      error.status = response.status;
      throw error;
    }
    return payload;
  }

  async function getCsrfToken(signal) {
    if (!csrfToken) {
      const response = await fetch("/api/csrf", { credentials: "same-origin", signal });
      csrfToken = (await responseJson(response)).token;
    }
    return csrfToken;
  }

  // Returns the raw response, so callers can read a stream or handle 204 themselves.
  async function request(path, options = {}, workspaceId) {
    const method = (options.method || "GET").toUpperCase();
    const headers = new Headers(options.headers || {});
    if (workspaceId) headers.set("X-Workspace-ID", workspaceId);
    if (!safeMethods.has(method)) headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal));
    options.signal?.throwIfAborted();
    return fetch(path, { ...options, method, headers, credentials: "same-origin" });
  }

  window.RagApi = Object.freeze({ responseJson, getCsrfToken, request });
})();
