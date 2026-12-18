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
      if (response.status === 429) {
        // How long the server asks the client to wait: the body field, else the standard header.
        const seconds = Number(payload.retryAfterSeconds ?? response.headers.get("Retry-After"));
        if (Number.isFinite(seconds) && seconds > 0) error.retryAfterSeconds = seconds;
      }
      throw error;
    }
    return payload;
  }

  async function getCsrfToken(signal, refresh = false) {
    if (refresh || !csrfToken) {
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
    const unsafe = !safeMethods.has(method);
    if (unsafe) headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal));
    options.signal?.throwIfAborted();
    const send = () => fetch(path, { ...options, method, headers, credentials: "same-origin" });
    const response = await send();
    // The CSRF cookie rotates on sign-in and is shared by both frontends on the same host,
    // so a cached token can go stale. Refresh once and replay replayable bodies.
    const replayable = options.body == null || typeof options.body === "string" || options.body instanceof FormData;
    if (response.status !== 403 || !unsafe || !replayable) return response;
    headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal, true));
    return send();
  }

  window.RagApi = Object.freeze({ responseJson, getCsrfToken, request });
})();
