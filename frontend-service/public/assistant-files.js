// Ask page: whether this workspace has searchable documents, and what the empty chat says about it. Adding, screening
// and approving documents happens in the Library.
    function nextLibraryStep(files) {
      if (!files.length) return {
        title: "Start with a file",
        description: "Upload a document for screening. Review the findings and approve it in the Library to make it searchable.",
        action: "Add your first document"
      };
      if (files.some(file => file.status === "AWAITING_APPROVAL")) return {
        title: "Waiting for your review",
        description: "Screening is complete. Review the findings and decide whether to approve the document for search.",
        action: "Review uploaded files"
      };
      if (files.some(file => file.status === "UPLOADED" && file.indexable)) return {
        title: "Ready for screening",
        description: "Start screening in the Library. Review the findings and approve the document before it becomes searchable.",
        action: "Open the Library"
      };
      if (files.some(file => file.status === "PROCESSING" && file.stage === "SCREENING")) return {
        title: "Screening in progress",
        description: "When screening finishes, review the findings in the Library before approving the document for search.",
        action: "Check progress"
      };
      if (files.some(file => file.status === "PROCESSING" && ["CHUNKING", "EMBEDDING", "SAVING", "REINDEXING"].includes(file.stage))) return {
        title: "Preparing documents for search",
        description: "You can ask questions once indexing finishes.",
        action: "Check progress"
      };
      return {
        title: "No searchable documents yet",
        description: "Check the status of your uploads in the Library to see what happens next.",
        action: "Open the Library"
      };
    }

    function updateEmptyState(files) {
      const hasSearchableFiles = files?.some(file => file.indexed) ?? false;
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
      if (!files) {
        title.textContent = storageError ? "Documents unavailable" : "Loading documents…";
        description.textContent = storageError;
        suggestions.hidden = true;
        pointer?.remove();
        return;
      }
      if (hasSearchableFiles) {
        title.textContent = "Ask about your documents";
        description.textContent = "Follow-up questions use the last turns of this chat. Check the source passages to verify an answer.";
        suggestions.hidden = false;
        pointer?.remove();
        return;
      }
      suggestions.hidden = true;
      const step = nextLibraryStep(files);
      title.textContent = step.title;
      description.textContent = step.description;
      if (!pointer) {
        pointer = document.createElement("a");
        pointer.className = "empty-link primary-link";
        emptyState.append(pointer);
      }
      pointer.href = files.length ? "/files" : "/files#upload-panel";
      pointer.textContent = step.action;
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
        storageError = "";
        AskScope.refresh();
        applyPendingSource(storage);
        updateEmptyState(storage.files);
      } catch (error) {
        if (workspaceId !== activeWorkspaceId) return;
        console.error("Could not load the workspace files", error);
        storageError = `Could not load your files: ${error.message}. Your workspace was not changed.`;
        if (!currentStorage) {
          AskScope.refresh("Source count unavailable");
          updateEmptyState();
        } else {
          const description = document.querySelector("#empty-state #empty-description");
          if (description) description.textContent = storageError;
        }
      }
    }
