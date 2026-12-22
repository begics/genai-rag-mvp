// Ask page: whether this workspace has searchable documents, and what the empty chat says about it. Adding, screening
// and approving documents happens in the Library.
    function updateEmptyState(files) {
      const indexedCount = files.filter(file => file.indexed).length;
      const hasSearchableFiles = indexedCount > 0;
      document.getElementById("prepare-document").hidden = !hasSearchableFiles;
      document.getElementById("open-compare").hidden = !hasSearchableFiles;
      document.getElementById("open-memo").hidden = !hasSearchableFiles;
      document.getElementById("answers-panel").hidden = !hasSearchableFiles;
      document.getElementById("workspace")?.classList.toggle("is-empty-workspace", !hasSearchableFiles);
      const emptyState = document.getElementById("empty-state");
      if (!emptyState) return;
      const title = emptyState.querySelector("h3");
      const description = emptyState.querySelector("#empty-description");
      const suggestions = emptyState.querySelector("#suggestions");
      let pointer = emptyState.querySelector(".empty-link");
      if (hasSearchableFiles) {
        title.textContent = "Ask about your documents";
        description.textContent = "Follow-up questions use the last turns of this chat. Check the source passages to verify an answer.";
        suggestions.hidden = false;
        pointer?.remove();
        return;
      }
      suggestions.hidden = true;
      if (files.length > 0) {
        title.textContent = "Your uploads need review";
        description.textContent = "Files must be screened and approved before they become searchable. Review pending files in the Library.";
      } else {
        title.textContent = "Start with a file";
        description.textContent = "Upload a document in the Library. It will be screened, then wait for your review and approval before it becomes searchable.";
      }
      if (!pointer) {
        pointer = document.createElement("a");
        pointer.className = "empty-link";
        emptyState.append(pointer);
      }
      pointer.href = files.length ? "/files" : "/files#upload-panel";
      pointer.textContent = files.length ? "Review uploaded files" : "Add your first document";
    }

    function applyPendingSource(storage) {
      const key = "rag-pending-source-selection";
      const value = sessionStorage.getItem(key);
      if (!value) return;
      sessionStorage.removeItem(key);
      try {
        const pending = JSON.parse(value);
        if (pending?.workspaceId !== activeWorkspaceId || typeof pending.key !== "string") return;
        if (storage.files.some(file => file.key === pending.key && file.indexed)) AskScope.select(pending.key);
      } catch {
        // A malformed one-time handoff must not affect the active workspace.
      }
    }

    // Reads the workspace's files only to know whether anything is searchable; the Library lists and manages them.
    async function loadStorage() {
      const workspaceId = activeWorkspaceId;
      try {
        const storage = await responseJson(await apiFetch("/api/storage"));
        if (workspaceId !== activeWorkspaceId) return;
        currentStorage = storage;
        workspaceHasSearchableDocuments = storage.files.some(file => file.indexed);
        AskScope.refresh();
        applyPendingSource(storage);
        updateEmptyState(storage.files);
      } catch (error) {
        if (workspaceId !== activeWorkspaceId) return;
        console.error("Could not load the workspace files", error);
        const description = document.querySelector("#empty-state #empty-description");
        if (description) description.textContent = `Could not load your files: ${error.message}. Your workspace was not changed.`;
      }
    }
