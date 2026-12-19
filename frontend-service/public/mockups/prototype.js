(() => {
  const concepts = {
    "answer-notebook": {
      name: "Answer Notebook",
      defaultView: "ask",
      theme: "/mockups/answer-notebook.css"
    },
    "search-library": {
      name: "Search Library",
      defaultView: "ask",
      theme: "/mockups/search-library.css"
    },
    "evidence-review-desk": {
      name: "Evidence Review Desk",
      defaultView: "files",
      theme: "/mockups/evidence-review-desk.css"
    }
  };
  const views = {
    ask: { title: "Ask" },
    files: { title: "Files" },
    ops: { title: "Ops" }
  };
  const concept = concepts[document.body.dataset.concept];
  const status = document.getElementById("prototype-status");
  const content = document.getElementById("prototype-content");
  const userLabel = document.getElementById("account-name");
  const loginLink = document.getElementById("login-link");
  const logoutButton = document.getElementById("logout-button");
  const fullAccessLinks = document.querySelectorAll("[data-full-access]");
  let hasFullAccess = false;

  if (!concept) {
    status.textContent = "This GUI concept is not available.";
    return;
  }

  const url = new URL(window.location.href);
  const view = views[url.searchParams.get("view")] ? url.searchParams.get("view") : concept.defaultView;
  document.title = `${concept.name} · ${views[view].title} · GUI concepts`;
  document.querySelector(".prototype-brand small").textContent = `${concept.name} concept`;
  loginLink.href = `/sign-in?returnTo=mockup-${document.body.dataset.concept}`;
  document.querySelectorAll("[data-view]").forEach((link) => {
    link.href = `${url.pathname}?view=${link.dataset.view}`;
    if (link.dataset.view === view) link.setAttribute("aria-current", "page");
  });

  async function responseJson(response) {
    return window.RagApi.responseJson(response);
  }

  async function loadIdentity() {
    try {
      const user = await responseJson(await window.RagApi.request("/api/me"));
      userLabel.textContent = user.displayName || user.subject || "Signed in";
      loginLink.hidden = true;
      logoutButton.hidden = false;
      hasFullAccess = Array.isArray(user.authorities) && user.authorities.includes("ROLE_FULL_ACCESS");
      fullAccessLinks.forEach((link) => { link.hidden = !hasFullAccess; });
      return true;
    } catch (error) {
      userLabel.textContent = "";
      loginLink.hidden = error.status !== 401;
      logoutButton.hidden = true;
      fullAccessLinks.forEach((link) => { link.hidden = true; });
      status.textContent = error.status === 401 ? "Sign in to open this live GUI concept." : "Your account could not be checked.";
      return false;
    }
  }

  async function loadStyles(sourceStyles) {
    const paths = [...new Set([...sourceStyles, "/mockups/prototype-shell.css", concept.theme])];
    for (const path of paths) {
      const link = document.createElement("link");
      link.rel = "stylesheet";
      link.href = path;
      link.dataset.conceptStyle = "true";
      document.head.append(link);
      await new Promise((resolve, reject) => {
        link.addEventListener("load", resolve, { once: true });
        link.addEventListener("error", () => reject(new Error(`Could not load ${path}`)), { once: true });
      });
    }
  }

  function appendSearchLibrary(main) {
    const heading = main.querySelector(".page-heading");
    const workspace = main.querySelector("#workspace");
    if (!heading || !workspace) return;
    heading.querySelector("h1").textContent = "Search your library";
    heading.querySelector("p").textContent = "Find a document by name, inspect its contents, then ask across the workspace.";

    const section = document.createElement("section");
    section.className = "prototype-document-search";
    section.setAttribute("aria-labelledby", "prototype-document-search-title");
    section.innerHTML = `
      <div class="prototype-search-heading">
        <div><p class="eyebrow">Browse first</p><h2 id="prototype-document-search-title">Find a source</h2></div>
        <span id="prototype-document-count" role="status">Loading documents…</span>
      </div>
      <label class="prototype-search-field" for="prototype-document-filter">Search file names</label>
      <input id="prototype-document-filter" type="search" autocomplete="off" placeholder="Type a document name…">
      <ul id="prototype-document-results" class="prototype-document-results" aria-label="Workspace documents"></ul>
      <div class="prototype-document-preview" id="prototype-document-preview" aria-live="polite">
        <p>Select a document to preview its first indexed passage.</p>
      </div>
      <p class="prototype-query-scope">Selected documents help you browse; questions below search the whole workspace.</p>
      <button class="button primary" id="prototype-ask-workspace" type="button">Ask the workspace</button>`;
    heading.after(section);

    const filter = section.querySelector("#prototype-document-filter");
    const results = section.querySelector("#prototype-document-results");
    const count = section.querySelector("#prototype-document-count");
    const preview = section.querySelector("#prototype-document-preview");
    const selected = new Set();
    let documents = [];
    let documentState = "loading";
    let latestPreviewRequest = 0;

    function showPreviewMessage(message) {
      const text = document.createElement("p");
      text.textContent = message;
      preview.replaceChildren(text);
    }

    function drawDocuments() {
      if (documentState !== "ready") return;
      const query = filter.value.trim().toLocaleLowerCase();
      const matching = documents.filter((document) => document.source.toLocaleLowerCase().includes(query));
      count.textContent = `${matching.length} of ${documents.length} searchable files`;
      results.replaceChildren();
      if (!matching.length) {
        const empty = document.createElement("li");
        empty.className = "prototype-search-empty";
        empty.textContent = documents.length ? "No file names match your search." : "No indexed documents are available in this workspace.";
        results.append(empty);
        return;
      }
      for (const indexedDocument of matching) {
        const item = document.createElement("li");
        const button = document.createElement("button");
        button.type = "button";
        button.className = "prototype-document-result";
        button.setAttribute("aria-pressed", String(selected.has(indexedDocument.id)));
        const name = document.createElement("strong");
        name.textContent = indexedDocument.source.split("/").at(-1) || indexedDocument.source;
        const detail = document.createElement("span");
        detail.textContent = `${indexedDocument.chunks} indexed passage${indexedDocument.chunks === 1 ? "" : "s"}`;
        button.append(name, detail);
        button.addEventListener("click", async () => {
          const deselected = selected.has(indexedDocument.id);
          if (deselected) selected.delete(indexedDocument.id);
          else selected.add(indexedDocument.id);
          button.setAttribute("aria-pressed", String(selected.has(indexedDocument.id)));
          const requestId = ++latestPreviewRequest;
          showPreviewMessage(deselected
            ? "Select a document to preview its first indexed passage."
            : "Loading the first indexed passage…");
          if (deselected) return;
          try {
            const response = await window.RagApi.request(
              `/api/documents/${encodeURIComponent(indexedDocument.id)}/content?chunk=0`,
              {}, indexedDocument.workspaceId);
            const result = await responseJson(response);
            if (requestId !== latestPreviewRequest) return;
            const title = document.createElement("strong");
            title.textContent = result.filename || name.textContent;
            const excerpt = document.createElement("pre");
            excerpt.textContent = result.text || "No passage text was returned.";
            preview.replaceChildren(title, excerpt);
          } catch (error) {
            if (requestId === latestPreviewRequest) {
              showPreviewMessage(`Preview could not be loaded: ${error.message}`);
            }
          }
        });
        item.append(button);
        results.append(item);
      }
    }

    let latestDocumentRequest = 0;

    async function refreshDocuments(workspaceId) {
      const requestId = ++latestDocumentRequest;
      latestPreviewRequest++;
      documents = [];
      selected.clear();
      documentState = workspaceId ? "loading" : "empty";
      count.textContent = workspaceId ? "Loading documents…" : "Select a workspace to browse files.";
      results.replaceChildren();
      showPreviewMessage("Select a document to preview its first indexed passage.");
      if (!workspaceId) return;
      const loading = document.createElement("li");
      loading.className = "prototype-search-loading";
      loading.textContent = "Loading indexed documents…";
      results.append(loading);
      try {
        const response = await window.RagApi.request("/api/documents", {}, workspaceId);
        const result = await responseJson(response);
        if (!Array.isArray(result)) throw new Error("The document list response was invalid.");
        if (requestId !== latestDocumentRequest) return;
        documents = result.map((item) => ({ ...item, workspaceId }));
        documentState = "ready";
        drawDocuments();
      } catch (error) {
        if (requestId !== latestDocumentRequest) return;
        documentState = "error";
        count.textContent = `Could not load documents: ${error.message}`;
        results.replaceChildren();
        const item = document.createElement("li");
        item.className = "prototype-search-error";
        item.setAttribute("role", "alert");
        const message = document.createElement("span");
        message.textContent = `Documents could not be loaded: ${error.message}`;
        const retry = document.createElement("button");
        retry.type = "button";
        retry.textContent = "Retry";
        retry.addEventListener("click", () => refreshDocuments(workspaceId));
        item.append(message, retry);
        results.append(item);
      }
    }

    filter.addEventListener("input", drawDocuments);
    window.addEventListener("rag:workspace-ready", (event) => {
      refreshDocuments(event.detail?.workspaceId);
    });
    const workspaceId = main.querySelector("#workspace-select")?.value;
    if (workspaceId) refreshDocuments(workspaceId);
    main.querySelector("#ask-form")?.addEventListener("submit", () => {
      const sourceFilter = main.querySelector("#source-filter");
      if (sourceFilter) sourceFilter.value = "";
    }, true);
    section.querySelector("#prototype-ask-workspace").addEventListener("click", () => {
      const question = main.querySelector("#question");
      question?.focus();
      question?.scrollIntoView({ behavior: "smooth", block: "center" });
    });
  }

  async function loadView() {
    if (view !== "ask" && !hasFullAccess) {
      status.textContent = "This destination is only available to accounts with full workspace access.";
      return;
    }
    const staticView = window.MockupViews?.[view];
    if (!staticView?.markup) throw new Error(`${views[view].title} view markup is unavailable.`);

    await loadStyles(staticView.styles);
    const template = document.createElement("template");
    template.innerHTML = staticView.markup;
    const importedMain = template.content.querySelector("main");
    if (!importedMain) throw new Error(`${views[view].title} view does not contain a main landmark.`);
    content.replaceChildren(importedMain);
    if (concept === concepts["search-library"] && view === "ask") appendSearchLibrary(importedMain);
    status.hidden = true;

    for (const path of staticView.scripts) {
      await new Promise((resolve, reject) => {
        const script = document.createElement("script");
        script.src = path;
        script.addEventListener("load", resolve, { once: true });
        script.addEventListener("error", () => reject(new Error(`Could not load ${path}`)), { once: true });
        document.body.append(script);
      });
    }
    window.__prototypeLoaded = true;
  }

  document.querySelector(".prototype-nav").addEventListener("click", (event) => {
    if (event.target.closest("a")?.getAttribute("aria-disabled") === "true") event.preventDefault();
  });
  logoutButton.addEventListener("click", async () => {
    try {
      const response = await window.RagApi.request("/logout", {
        method: "POST", headers: { Accept: "application/json" }
      });
      if (!response.ok) await responseJson(response);
      const destination = response.headers.get("X-Logout-Location");
      if (!destination) throw new Error("Logout response did not include the identity-provider destination.");
      window.location.assign(destination);
    } catch (error) {
      status.hidden = false;
      status.textContent = `Sign out failed: ${error.message}`;
    }
  });

  loadIdentity().then((authenticated) => {
    if (!authenticated) return;
    loadView().catch((error) => {
      status.hidden = false;
      status.textContent = error.message;
    });
  });
})();