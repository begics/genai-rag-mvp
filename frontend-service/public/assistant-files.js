// Ask page: whether this workspace has searchable documents, and what the empty chat says about it. Adding, screening
// and approving documents happens in the Library.
    function updateEmptyState(files) {
      const emptyState = document.getElementById("empty-state");
      if (!emptyState) return;
      const indexedCount = files.filter(file => file.indexed).length;
      const title = emptyState.querySelector("h3");
      const description = emptyState.querySelector("#empty-description");
      const suggestions = emptyState.querySelector("#suggestions");
      let pointer = emptyState.querySelector(".empty-link");
      if (indexedCount > 0) {
        title.textContent = "Ask about your documents";
        description.textContent = "Follow-up questions use the last turns of this chat. Check the source passages to verify an answer.";
        suggestions.hidden = false;
        pointer?.remove();
        return;
      }
      suggestions.hidden = true;
      if (files.length > 0) {
        title.textContent = "Your files are not searchable yet";
        description.textContent = "Screen and approve a file in the Library to add it to search.";
      } else {
        title.textContent = "Start with a file";
        description.textContent = "Add a document in the Library, then screen and approve it before asking questions.";
      }
      if (!pointer) {
        pointer = document.createElement("a");
        pointer.className = "empty-link";
        pointer.href = "/files";
        pointer.textContent = "Open the Library";
        emptyState.append(pointer);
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
        updateEmptyState(storage.files);
      } catch (error) {
        if (workspaceId !== activeWorkspaceId) return;
        console.error("Could not load the workspace files", error);
        const description = document.querySelector("#empty-state #empty-description");
        if (description) description.textContent = `Could not load your files: ${error.message}. Your workspace was not changed.`;
      }
    }
