// Recent questions for the side navigation, kept in this browser only and separately per workspace. Nothing is sent to
// the server. Storage can be missing or blocked (private mode), so every call fails soft.
(() => {
  const LIMIT = 50;
  const MAX_LENGTH = 300;

  function key(workspaceId) {
    return `rag-recent-questions:${workspaceId || "default"}`;
  }

  function list(workspaceId) {
    try {
      const stored = JSON.parse(localStorage.getItem(key(workspaceId)) || "[]");
      return Array.isArray(stored) ? stored.filter(item => typeof item === "string") : [];
    } catch {
      return [];
    }
  }

  function remember(workspaceId, question) {
    const text = String(question ?? "").trim().slice(0, MAX_LENGTH);
    if (!text) return;
    const next = [text, ...list(workspaceId).filter(item => item !== text)].slice(0, LIMIT);
    try {
      localStorage.setItem(key(workspaceId), JSON.stringify(next));
    } catch {
      // Storage full or blocked: the history is a convenience, so the question still goes ahead.
    }
  }

  function clear(workspaceId) {
    try {
      localStorage.removeItem(key(workspaceId));
    } catch {
      // Nothing stored that could be cleared.
    }
  }

  window.RecentQuestions = Object.freeze({ list, remember, clear });
})();
