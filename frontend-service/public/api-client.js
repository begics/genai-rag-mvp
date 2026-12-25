// Shared request helpers for the static pages: JSON and error parsing, the CSRF token for
// state-changing requests and the workspace header. Load it before the page script.
(() => {
  const safeMethods = new Set(["GET", "HEAD", "OPTIONS", "TRACE"]);
  let csrfToken;
  // The three list endpoints the pages poll. The server tags each answer with an ETag and answers 304 when the list
  // is unchanged. The answers stay no-store for the browser, so the last body is kept here, in memory, per workspace.
  const listPaths = new Set(["/api/storage", "/api/indexing-jobs", "/api/documents"]);
  const lastLists = new Map();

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
      if (payload.code) error.code = payload.code;
      if (response.status === 429 || response.status === 503) {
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

  // Turns a 304 into the 200 answer it stands for, and remembers the tag and body of a fresh list.
  async function rememberList(key, response, known) {
    if (response.status === 304 && known) {
      return new Response(known.body, { status: 200, headers: { "Content-Type": known.contentType } });
    }
    const etag = response.headers.get("ETag");
    if (response.ok && etag) {
      lastLists.set(key, {
        etag,
        body: await response.clone().text(),
        contentType: response.headers.get("Content-Type") || "application/json"
      });
    } else {
      lastLists.delete(key);
    }
    return response;
  }

  // Returns the raw response, so callers can read a stream or handle 204 themselves.
  async function request(path, options = {}, workspaceId) {
    const method = (options.method || "GET").toUpperCase();
    const headers = new Headers(options.headers || {});
    if (workspaceId) headers.set("X-Workspace-ID", workspaceId);
    const unsafe = !safeMethods.has(method);
    if (unsafe) headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal));
    options.signal?.throwIfAborted();
    const listKey = method === "GET" && listPaths.has(path) ? `${headers.get("X-Workspace-ID") || ""} ${path}` : null;
    const known = listKey && lastLists.get(listKey);
    if (known && !headers.has("If-None-Match")) headers.set("If-None-Match", known.etag);
    const send = () => fetch(path, { ...options, method, headers, credentials: "same-origin" });
    const response = await send();
    // The CSRF cookie rotates on sign-in and is shared by both frontends on the same host,
    // so a cached token can go stale. Refresh once and replay replayable bodies.
    const replayable = options.body == null || typeof options.body === "string" || options.body instanceof FormData;
    if (response.status !== 403 || !unsafe || !replayable) {
      return listKey ? rememberList(listKey, response, known) : response;
    }
    headers.set("X-XSRF-TOKEN", await getCsrfToken(options.signal, true));
    return send();
  }

  // Whether an added file is sent to screening straight away: on unless this browser switched it off in the Library.
  // Screening only prepares the review; a person still approves every file before it can be searched.
  const autoScreenKey = "rag-auto-screen";
  const autoScreen = Object.freeze({
    enabled() {
      try {
        return localStorage.getItem(autoScreenKey) !== "off";
      } catch {
        return true;
      }
    },
    set(on) {
      try {
        if (on) localStorage.removeItem(autoScreenKey);
        else localStorage.setItem(autoScreenKey, "off");
      } catch {
        // Without browser storage the choice lasts until the page is closed.
      }
    }
  });

  window.RagApi = Object.freeze({ responseJson, getCsrfToken, request, autoScreen });
})();
