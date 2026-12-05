// Assistant page: the file panel, storage usage, invoices and comparison. Declarations only; assistant.js holds the shared state, wires the events and starts the page.

    function updateFileSelection() {
      const files = selectedFiles;
      const selectedBytes = files.reduce((total, file) => total + file.size, 0);
      const exceedsQuota = currentStorage && currentStorage.s3UsedBytes + selectedBytes > currentStorage.s3LimitBytes;
      const exceedsFileLimit = files.some(file => file.size > maxIndexFileBytes);
      const exceedsBatch = files.length > maxUploadBatchFiles || selectedBytes > maxUploadBatchBytes;
      uploadButton.disabled = !isAuthenticated || files.length === 0 || exceedsQuota || exceedsFileLimit || exceedsBatch;
      uploadButton.textContent = exceedsQuota ? "Over storage limit"
        : exceedsFileLimit ? "A file exceeds 100 MiB"
          : files.length > maxUploadBatchFiles ? "Select at most 100 files"
            : selectedBytes > maxUploadBatchBytes ? "Batch exceeds 500 MiB"
              : files.length
        ? `Upload ${files.length} selected file${files.length === 1 ? "" : "s"}`
        : "Choose files first";
      if (exceedsQuota) {
        storageMessage.textContent = "These files exceed your remaining S3 space. Delete stored files before uploading.";
        storageMessage.classList.add("error");
      } else {
        storageMessage.textContent = "Each limit is 1 GB across all your workspaces.";
        storageMessage.classList.remove("error");
      }
      folderButton.disabled = !isAuthenticated || exceedsQuota;
      folderButton.title = exceedsQuota ? "Selected files exceed the remaining storage quota" : "Upload a directory";
    }

    function formatBytes(bytes) {
      if (bytes >= 1_000_000_000) return `${(bytes / 1_000_000_000).toFixed(2)} GB`;
      if (bytes >= 1_000_000) return `${(bytes / 1_000_000).toFixed(1)} MB`;
      if (bytes >= 1_000) return `${Math.round(bytes / 1_000)} KB`;
      return `${bytes} bytes`;
    }

    function isTranscribableName(name) {
      return /\.(aac|flac|m4a|mp3|mp4|ogg|opus|wav|webm|wma)$/i.test(name);
    }

    function renderInvoiceResult(result) {
      const details = document.createElement("details");
      details.className = "invoice-result";
      const summary = document.createElement("summary");
      summary.textContent = "Invoice fields · review before use";
      const fields = document.createElement("ul");
      fields.className = "invoice-fields";
      const labels = [
        ["Supplier", result.supplier],
        ["Invoice number", result.invoiceNumber],
        ["Invoice date", result.invoiceDate],
        ["Due date", result.dueDate],
        ["Currency", result.currency],
        ["Total", result.total]
      ];
      for (const [label, field] of labels) {
        const item = document.createElement("li");
        const title = document.createElement("strong");
        title.textContent = label;
        const value = document.createElement("span");
        value.textContent = field.value ?? "Not found";
        item.append(title, value);
        if (field.evidence) {
          const evidence = document.createElement("small");
          evidence.textContent = `Evidence: “${field.evidence}”`;
          item.append(evidence);
        }
        fields.append(item);
      }
      details.append(summary, fields);
      if (result.validationIssues?.length) {
        const issues = document.createElement("ul");
        issues.className = "invoice-validation";
        for (const issue of result.validationIssues) {
          const item = document.createElement("li");
          item.textContent = `${issue.field}: ${issue.message}`;
          issues.append(item);
        }
        details.append(issues);
      }
      return details;
    }

    function renderStorage(storage) {
      currentStorage = storage;
      updateCompareOptions(storage.files);
      s3UsageLabel.textContent = `${formatBytes(storage.s3UsedBytes)} / 1 GB`;
      s3UsageBar.value = storage.s3UsedBytes;
      indexUsageLabel.textContent = `${formatBytes(storage.indexUsedBytes)} / 1 GB`;
      indexUsageBar.value = storage.indexUsedBytes;
      fileCount.textContent = String(storage.files.length);
      fileCount.setAttribute("aria-label", `${storage.files.length} stored file${storage.files.length === 1 ? "" : "s"}`);
      indexedFileList.replaceChildren();
      if (!storage.files.length) {
        const empty = document.createElement("li");
        empty.className = "indexed-empty";
        empty.textContent = "No files have been uploaded to this workspace yet.";
        indexedFileList.append(empty);
        updateEmptyState(storage.files);
        updateFileSelection();
        return;
      }
      for (const file of storage.files) {
        const row = document.createElement("li");
        row.className = "file-row";
        const name = document.createElement("div");
        name.className = "file-name";
        name.textContent = file.filename;
        const details = document.createElement("div");
        details.className = "file-status";
        const activeJob = currentJobs.find(job => job.source === file.key
          && isJobActive(job));
        const reviewJob = currentJobs.find(job => job.source === file.key
          && job.status === "AWAITING_APPROVAL");
        if (activeJob) {
          details.textContent = `Indexing · ${stageLabels[activeJob.stage] || activeJob.stage}`;
        } else if (reviewJob) {
          details.textContent = "Awaiting approval · review the quoted findings and uncertainty";
        } else if (file.indexed) {
          details.textContent = `Indexed · ${file.chunks} chunks · ${formatBytes(file.indexedBytes)} index data`
            + (file.sizeBytes > maxIndexFileBytes ? " · re-indexing unavailable above 100 MiB" : "");
        } else if (file.indexable) {
          details.textContent = file.sizeBytes > maxIndexFileBytes
            ? "Stored in S3 · too large to index (100 MiB maximum)"
            : "Stored in S3 · ready to index";
        } else if (isTranscribableName(file.filename)) {
          details.textContent = "Stored in S3 · audio/video transcription is not configured in this mode";
        } else {
          details.textContent = "Stored in S3 · this format cannot be indexed";
        }
        const actions = document.createElement("div");
        const extractionSupported = /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(file.filename);
        if (file.indexable && file.sizeBytes <= maxIndexFileBytes) {
          const indexButton = document.createElement("button");
          const idempotencyKey = crypto.randomUUID();
          indexButton.type = "button";
          indexButton.className = "row-action";
          indexButton.textContent = file.indexed ? "Re-screen and re-index" : "Screen and request approval";
          indexButton.disabled = Boolean(activeJob || reviewJob);
          indexButton.addEventListener("click", async () => {
            indexButton.disabled = true;
            try {
              await responseJson(await apiFetch("/api/indexing-jobs/s3", {
                method: "POST",
                headers: { "Content-Type": "application/json", "Idempotency-Key": idempotencyKey },
                body: JSON.stringify({ key: file.key })
              }));
              await refreshIndexingJobs();
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
              indexButton.disabled = false;
            }
          });
          actions.append(indexButton);
        }
        if (extractionSupported && file.sizeBytes <= maxIndexFileBytes) {
          const extractButton = document.createElement("button");
          extractButton.type = "button";
          extractButton.className = "row-action";
          extractButton.textContent = "Extract invoice data";
          extractButton.disabled = Boolean(activeJob);
          extractButton.addEventListener("click", async () => {
            extractButton.disabled = true;
            extractButton.textContent = "Extracting…";
            try {
              const result = await responseJson(await apiFetch("/api/documents/extract-invoice", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ key: file.key })
              }));
              actions.querySelector(".invoice-result")?.remove();
              actions.append(renderInvoiceResult(result));
            } catch (error) {
              storageMessage.textContent = error.message;
              storageMessage.classList.add("error");
            } finally {
              extractButton.disabled = Boolean(activeJob);
              extractButton.textContent = "Extract invoice data";
            }
          });
          actions.append(extractButton);
        }
        const deleteButton = document.createElement("button");
        deleteButton.type = "button";
        deleteButton.className = "row-action danger";
        deleteButton.textContent = "Delete";
        deleteButton.disabled = Boolean(activeJob || reviewJob);
        deleteButton.title = activeJob || reviewJob
          ? "Finish or reject the review before deleting"
          : "Delete this file and its index";
        deleteButton.addEventListener("click", async () => {
          if (!window.confirm(`Delete "${file.filename}" from S3 and remove its indexed data?`)) return;
          deleteButton.disabled = true;
          try {
            await apiFetch(`/api/uploads?${new URLSearchParams({ key: file.key })}`, {
              method: "DELETE"
            });
            await loadStorage();
            await refreshIndexingJobs();
          } catch (error) {
            storageMessage.textContent = error.message;
            storageMessage.classList.add("error");
            deleteButton.disabled = false;
          }
        });
        actions.append(deleteButton);
        row.append(name, details, actions);
        indexedFileList.append(row);
      }
      updateEmptyState(storage.files);
      updateFileSelection();
    }

    function updateEmptyState(files) {
      const emptyState = document.getElementById("empty-state");
      if (!emptyState) return;
      const indexedCount = files.filter(file => file.indexed).length;
      const activeJob = currentJobs.some(isJobActive);
      const reviewPending = currentJobs.some(job => job.status === "AWAITING_APPROVAL");
      const title = emptyState.querySelector("h3");
      const description = emptyState.querySelector("#empty-description");
      const suggestions = emptyState.querySelector("#suggestions");
      if (indexedCount > 0) {
        title.textContent = "Ask about your documents";
        description.textContent = "Each question is searched independently. Check the source passages to verify an answer.";
        suggestions.hidden = false;
      } else if (reviewPending) {
        title.textContent = "Review your file to make it searchable";
        description.textContent = "Check the screening findings in Indexing and review, then approve the file before asking questions.";
        suggestions.hidden = true;
      } else if (activeJob) {
        title.textContent = "Your file is being prepared";
        description.textContent = "You can ask questions after screening and approval are complete.";
        suggestions.hidden = true;
      } else if (files.length > 0) {
        title.textContent = "Your files are not searchable yet";
        description.textContent = "Choose “Screen and request approval” next to a supported file. Review the findings and approve it to add it to search.";
        suggestions.hidden = true;
      } else {
        title.textContent = "Start with a file";
        description.textContent = "Upload a file in Your knowledge, then screen and approve it before asking questions.";
        suggestions.hidden = true;
      }
    }

    function updateCompareOptions(files) {
      const firstSelect = document.getElementById("compare-first");
      const secondSelect = document.getElementById("compare-second");
      for (const [select, label] of [[firstSelect, "First document…"], [secondSelect, "Second document…"]]) {
        const selected = select.value;
        select.replaceChildren(new Option(label, ""));
        for (const file of files.filter(item =>
          item.indexable && item.sizeBytes <= maxIndexFileBytes && /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(item.filename))) {
          select.add(new Option(file.filename, file.key));
        }
        if (Array.from(select.options).some(option => option.value === selected)) select.value = selected;
      }
      document.getElementById("compare-button").disabled =
        !isAuthenticated || files.filter(item =>
          item.indexable && item.sizeBytes <= maxIndexFileBytes && /\.(txt|md|csv|pdf|docx|xlsx|pptx)$/i.test(item.filename)).length < 2;
    }

    function renderComparison(comparison) {
      const panel = document.createElement("section");
      panel.className = "compare-results";
      const heading = document.createElement("strong");
      heading.textContent = `${comparison.firstFilename} → ${comparison.secondFilename}`;
      panel.append(heading);
      for (const [label, entries] of [
        ["Only in first document", comparison.removedParagraphs],
        ["Only in second document", comparison.addedParagraphs]
      ]) {
        const title = document.createElement("p");
        title.textContent = label;
        panel.append(title);
        const list = document.createElement("ul");
        for (const text of entries) {
          const item = document.createElement("li");
          item.textContent = text;
          list.append(item);
        }
        if (!entries.length) {
          const item = document.createElement("li");
          item.textContent = "No differences";
          list.append(item);
        }
        panel.append(list);
      }
      return panel;
    }

    function addFileRow(file) {
      const row = document.createElement("li");
      row.className = "file-row";
      const name = document.createElement("div");
      name.className = "file-name";
      name.textContent = file.name;
      const status = document.createElement("div");
      status.className = "file-status";
      status.textContent = "Uploading...";
      row.append(name, status);
      fileList.prepend(row);
      return { row, status };
    }

    async function uploadFiles(files) {
      const rows = files.map(addFileRow);
      try {
        const data = new FormData();
        const relativePaths = files.map(file => file.webkitRelativePath);
        for (const file of files) {
          data.append("files", file);
        }
        if (relativePaths.every(path => path)) {
          for (const relativePath of relativePaths) {
            data.append("relativePaths", relativePath);
          }
        }
        const uploadedFiles = await responseJson(await apiFetch("/api/uploads/batch", {
          method: "POST",
          headers: { "Idempotency-Key": crypto.randomUUID() },
          body: data
        }));
        uploadedFiles.forEach((uploaded, index) => {
          const status = rows[index].status;
          status.textContent = `Stored in private storage · ${(uploaded.sizeBytes / 1024 / 1024).toFixed(2)} MiB`;
          if (uploaded.indexable && uploaded.sizeBytes > maxIndexFileBytes) {
            status.textContent += " · Files over 100 MiB cannot be indexed.";
          } else if (!uploaded.indexable) {
            status.textContent += isTranscribableName(uploaded.filename)
              ? " · Audio/video transcription is not configured in this mode."
              : " · This format cannot be indexed.";
          } else if (isTranscribableName(uploaded.filename)) {
            status.textContent += " · Whisper transcription and AI screening run only after you submit it for review.";
          }
        });
        await loadStorage();
      } catch (error) {
        for (const { status } of rows) {
          status.textContent = `Batch upload failed: ${error.message}. Refresh the library to confirm the result.`;
          status.classList.add("error");
        }
      }
    }
