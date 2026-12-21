// The side navigation: area labels, the current page, section links, the phone menu, and the saved chats kept by
// chat-store.js in this browser.
(() => {
  const labels = new Map([
    ["/assistant", "Ask"],
    ["/files", "Library"],
    ["/ops", "Admin"],
    ["/how-it-works", "How it works"]
  ]);
  const currentPath = window.location.pathname === "/" ? "/assistant" : window.location.pathname;

  document.querySelectorAll(".app-nav a[href], .rail-foot a[href]").forEach((link) => {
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

  const header = document.querySelector("header.topbar");
  const menu = document.getElementById("rail-menu");
  const body = document.getElementById("app-rail-body");
  if (!header || !body) return;

  function setOpen(open) {
    header.classList.toggle("is-open", open);
    menu?.setAttribute("aria-expanded", String(open));
  }
  menu?.addEventListener("click", () => setOpen(menu.getAttribute("aria-expanded") !== "true"));
  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && menu?.getAttribute("aria-expanded") === "true") {
      setOpen(false);
      menu.focus();
    }
  });

  // A page lists its own sections under its link when they are marked with data-section-label (Admin does).
  const sections = [...document.querySelectorAll("main [data-section-label]")];
  const currentLink = body.querySelector(".app-nav a[aria-current='page']");
  if (sections.length && currentLink) {
    const nav = document.createElement("nav");
    nav.className = "rail-sections";
    nav.setAttribute("aria-label", `${currentLink.textContent} sections`);
    const list = document.createElement("ul");
    for (const section of sections) {
      const item = document.createElement("li");
      const link = document.createElement("a");
      link.href = `#${section.id}`;
      link.textContent = section.dataset.sectionLabel;
      link.addEventListener("click", () => setOpen(false));
      item.append(link);
      list.append(item);
    }
    nav.append(list);
    // Under the whole list of areas (not inside it), so the area links stay exactly Ask, Library and Admin.
    currentLink.closest(".app-nav").after(nav);
  }

  function workspaceId() {
    try {
      return sessionStorage.getItem("rag-workspace-id");
    } catch {
      return null;
    }
  }

  const onAskPage = () => window.location.pathname === "/assistant" || window.location.pathname === "/";

  // Opens a saved chat on Ask: directly when Ask is the page, otherwise by remembering it and going there.
  function openChat(id) {
    if (typeof ChatStore === "undefined") return;
    if (onAskPage()) {
      window.dispatchEvent(new CustomEvent("rag-open-chat", { detail: { id } }));
      setOpen(false);
      return;
    }
    ChatStore.setCurrent(workspaceId(), id);
    window.location.assign("/assistant");
  }

  // Saved chats (chat-store.js): kept in this browser only, per workspace.
  const chats = document.createElement("section");
  chats.className = "rail-chats";
  chats.setAttribute("aria-labelledby", "rail-chats-heading");
  // Not a heading: the navigation comes before the page's h1, and a heading there would break the heading order.
  const heading = document.createElement("p");
  heading.id = "rail-chats-heading";
  heading.className = "rail-heading";
  heading.textContent = "Chats";
  const newChat = document.createElement("a");
  newChat.className = "rail-new";
  newChat.href = "/assistant";
  newChat.textContent = "New chat";
  newChat.addEventListener("click", event => {
    if (typeof ChatStore === "undefined") return;
    if (onAskPage()) {
      event.preventDefault();
      window.dispatchEvent(new Event("rag-new-chat"));
      setOpen(false);
    } else {
      ChatStore.setCurrent(workspaceId(), null);
    }
  });
  const search = document.createElement("input");
  search.type = "search";
  search.className = "rail-search";
  search.placeholder = "Search chats";
  search.setAttribute("aria-label", "Search chats");
  search.maxLength = 100;
  const list = document.createElement("ul");
  list.className = "rail-chat-list";
  const empty = document.createElement("p");
  empty.className = "rail-empty";
  const note = document.createElement("p");
  note.className = "rail-note";
  note.textContent = "Saved in this browser only.";
  chats.append(heading, newChat, search, list, empty, note);
  body.insertBefore(chats, body.querySelector(".rail-foot"));

  function chatItem(chat, current) {
    const item = document.createElement("li");
    item.className = "rail-chat";
    const open = document.createElement("button");
    open.type = "button";
    open.className = "rail-chat-open";
    open.textContent = chat.title;
    open.title = chat.title;
    if (chat.id === current) open.setAttribute("aria-current", "true");
    open.addEventListener("click", () => openChat(chat.id));
    const rename = document.createElement("button");
    rename.type = "button";
    rename.className = "rail-chat-action";
    rename.textContent = "Rename";
    rename.setAttribute("aria-label", `Rename ${chat.title}`);
    rename.addEventListener("click", () => {
      const input = document.createElement("input");
      input.type = "text";
      input.className = "rail-chat-title";
      input.value = chat.title;
      input.maxLength = 80;
      input.setAttribute("aria-label", "Chat name");
      let done = false;
      const finish = save => {
        if (done) return;
        done = true;
        if (save) ChatStore.rename(workspaceId(), chat.id, input.value);
        render();
      };
      input.addEventListener("keydown", event => {
        if (event.key === "Enter") finish(true);
        if (event.key === "Escape") finish(false);
      });
      input.addEventListener("blur", () => finish(true));
      item.replaceChildren(input);
      input.focus();
      input.select();
    });
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "rail-chat-action";
    remove.textContent = "Delete";
    remove.setAttribute("aria-label", `Delete ${chat.title}`);
    remove.addEventListener("click", () => {
      if (remove.dataset.confirm !== "true") {
        remove.dataset.confirm = "true";
        remove.textContent = "Confirm delete";
        return;
      }
      ChatStore.remove(workspaceId(), chat.id);
      if (chat.id === current && onAskPage()) window.dispatchEvent(new Event("rag-new-chat"));
      search.focus();
    });
    item.append(open, rename, remove);
    return item;
  }

  function render() {
    if (typeof ChatStore === "undefined") return;
    const all = ChatStore.list(workspaceId());
    const shown = ChatStore.list(workspaceId(), search.value);
    const current = ChatStore.current(workspaceId());
    list.replaceChildren(...shown.map(chat => chatItem(chat, current)));
    empty.hidden = shown.length > 0;
    empty.textContent = all.length ? "No chats match." : "No chats yet";
    search.hidden = all.length < 2;
  }

  search.addEventListener("input", render);

  // Chats belong to the person signed in; signed out, the section is not shown.
  const logout = document.getElementById("logout-button");
  function showForSignedIn() {
    chats.hidden = Boolean(logout?.hidden);
    showOperatingMode();
  }

  // Colour theme (theme.js): one button in the rail foot cycles System, Light and Dark.
  if (window.RagTheme) {
    const names = { system: "System", light: "Light", dark: "Dark" };
    const theme = document.createElement("button");
    theme.type = "button";
    theme.className = "account-button theme-toggle";
    const label = () => {
      theme.textContent = `Theme: ${names[RagTheme.choice()]}`;
    };
    theme.addEventListener("click", () => {
      const order = RagTheme.CHOICES;
      RagTheme.set(order[(order.indexOf(RagTheme.choice()) + 1) % order.length]);
      label();
    });
    window.addEventListener("rag-theme", label);
    label();
    body.querySelector(".rail-foot")?.prepend(theme);
  }

  // The operator's kill switch: any mode but normal shows a banner at the top of every page, once signed in.
  let modeChecked = false;
  async function showOperatingMode() {
    if (modeChecked || !logout || logout.hidden) return;
    modeChecked = true;
    try {
      const response = await fetch("/api/operating-mode", { credentials: "same-origin", headers: { Accept: "application/json" } });
      if (!response.ok) return;
      const state = await response.json();
      if (!state || !state.mode || state.mode === "NORMAL") return;
      const labels = {
        WARN: "Notice from the operator",
        READ_ONLY: "Read-only: uploads, imports, catalog search and indexing are paused",
        SUSPENDED: "Suspended: questions, uploads and searches are paused"
      };
      const banner = document.createElement("div");
      banner.className = `operating-banner mode-${String(state.mode).toLowerCase()}`;
      banner.id = "operating-banner";
      banner.setAttribute("role", "status");
      banner.textContent = (labels[state.mode] || String(state.mode)) + (state.reason ? ` — ${state.reason}` : "");
      document.querySelector("main")?.prepend(banner);
    } catch {
      // The banner is a convenience; the server enforces the mode either way.
    }
  }
  if (logout) new MutationObserver(showForSignedIn).observe(logout, { attributes: true, attributeFilter: ["hidden"] });
  showForSignedIn();

  window.addEventListener("rag-chats", render);
  window.addEventListener("rag:workspace-ready", render);
  // Each workspace has its own chats; the page stores the new choice first, so render after it.
  document.addEventListener("change", (event) => {
    if (event.target?.id === "workspace-select") window.setTimeout(render);
  });
  window.addEventListener("storage", (event) => {
    if (!event.key || event.key.startsWith("rag-chats:")) render();
  });
  render();
})();
