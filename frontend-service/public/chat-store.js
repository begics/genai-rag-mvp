// Saved chats, kept in this browser only and separately per workspace (nothing is sent to the server). At most
// MAX_CHATS chats of MAX_TURNS turns each; the oldest go first. Storage can be missing, blocked or full, so every
// call fails soft: a chat that cannot be saved still works on the page.
(() => {
  const MAX_CHATS = 30;
  const MAX_TURNS = 50;
  const TITLE_LENGTH = 80;
  const CURRENT = "rag-current-chat:";

  function key(workspaceId) {
    return `rag-chats:${workspaceId || "default"}`;
  }

  function read(workspaceId) {
    try {
      const stored = JSON.parse(localStorage.getItem(key(workspaceId)) || "[]");
      return Array.isArray(stored)
        ? stored.filter(chat => chat && typeof chat.id === "string" && Array.isArray(chat.turns))
        : [];
    } catch {
      return [];
    }
  }

  // Newest first; when storage is full the oldest chat is dropped and saving is tried again.
  function write(workspaceId, chats) {
    let list = [...chats].sort((a, b) => b.updatedAt - a.updatedAt).slice(0, MAX_CHATS);
    while (list.length) {
      try {
        localStorage.setItem(key(workspaceId), JSON.stringify(list));
        return true;
      } catch {
        if (list.length === 1) break;
        list = list.slice(0, -1);
      }
    }
    return false;
  }

  function changed() {
    window.dispatchEvent(new Event("rag-chats"));
  }

  function newId() {
    return `chat-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 8)}`;
  }

  function list(workspaceId, search = "") {
    const needle = search.trim().toLowerCase();
    return read(workspaceId)
      .sort((a, b) => b.updatedAt - a.updatedAt)
      .filter(chat => !needle || chat.title.toLowerCase().includes(needle)
        || chat.turns.some(turn => String(turn.question).toLowerCase().includes(needle)));
  }

  function get(workspaceId, id) {
    return read(workspaceId).find(chat => chat.id === id) || null;
  }

  /** Adds a finished turn to the chat (created when {@code id} is null) and returns the chat's id. */
  function appendTurn(workspaceId, id, turn) {
    const chats = read(workspaceId);
    let chat = id ? chats.find(item => item.id === id) : null;
    if (!chat) {
      chat = { id: id || newId(), title: String(turn.question).trim().slice(0, TITLE_LENGTH), turns: [], updatedAt: 0 };
      chats.push(chat);
    }
    chat.turns = [...chat.turns, turn].slice(-MAX_TURNS);
    chat.updatedAt = Date.now();
    write(workspaceId, chats);
    changed();
    return chat.id;
  }

  /** Replaces the last turn (after Regenerate). */
  function replaceLastTurn(workspaceId, id, turn) {
    const chats = read(workspaceId);
    const chat = chats.find(item => item.id === id);
    if (!chat || !chat.turns.length) return;
    chat.turns = [...chat.turns.slice(0, -1), turn];
    chat.updatedAt = Date.now();
    write(workspaceId, chats);
    changed();
  }

  /** Drops the last turn (Edit & resend puts its question back in the box). */
  function dropLastTurn(workspaceId, id) {
    const chats = read(workspaceId);
    const chat = chats.find(item => item.id === id);
    if (!chat) return;
    chat.turns = chat.turns.slice(0, -1);
    write(workspaceId, chat.turns.length ? chats : chats.filter(item => item.id !== id));
    changed();
  }

  function rename(workspaceId, id, title) {
    const text = String(title ?? "").trim().slice(0, TITLE_LENGTH);
    const chats = read(workspaceId);
    const chat = chats.find(item => item.id === id);
    if (!chat || !text) return;
    chat.title = text;
    write(workspaceId, chats);
    changed();
  }

  function remove(workspaceId, id) {
    write(workspaceId, read(workspaceId).filter(chat => chat.id !== id));
    if (current(workspaceId) === id) setCurrent(workspaceId, null);
    changed();
  }

  /** The chat open on Ask in this tab, per workspace. */
  function current(workspaceId) {
    try {
      return sessionStorage.getItem(CURRENT + (workspaceId || "default"));
    } catch {
      return null;
    }
  }

  function setCurrent(workspaceId, id) {
    try {
      if (id) sessionStorage.setItem(CURRENT + (workspaceId || "default"), id);
      else sessionStorage.removeItem(CURRENT + (workspaceId || "default"));
    } catch {
      // The open chat is only remembered for this tab.
    }
  }

  window.ChatStore = Object.freeze({
    list, get, appendTurn, replaceLastTurn, dropLastTurn, rename, remove, current, setCurrent,
    MAX_CHATS, MAX_TURNS
  });
})();
