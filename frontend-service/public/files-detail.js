// Files page: the detail panel and single-file actions. Declarations only; files.js holds the shared state, wires the events and starts the page.

function renderDetail(file) {
  const empty = document.getElementById("detail-empty");
  const content = document.getElementById("detail-content");
  content.replaceChildren();
  if (!file) {
    empty.hidden = false;
    content.hidden = true;
    return;
  }
  empty.hidden = true;
  content.hidden = false;

  const status = statusOf(file);
  const job = jobForFile(file);
  const reviewJob = reviewJobForFile(file);
  const indexedDocument = indexedDocumentForFile(file);
  const header = document.createElement("div");
  header.className = "detail-header";
  const top = document.createElement("div");
  top.className = "detail-header-top";
  const title = document.createElement("h2");
  title.id = "detail-heading";
  title.tabIndex = -1;
  title.textContent = file.filename;
  const badge = document.createElement("span");
  badge.className = badgeClass(status, file);
  badge.textContent = statusLabel(status, file.indexed, isReplaced(file));
  top.append(title, badge);
  const type = document.createElement("p");
  type.className = "detail-type";
  type.textContent = `${fileTypeLabel(file)} · ${formatBytes(file.sizeBytes)} · ${formatBytes(file.indexedBytes)} indexed`;
  header.append(top, type);
  content.append(header);
  const paperSource = paperSourceFor(file);
  if (paperSource) content.append(renderPaperSource(paperSource));

  const actionsSection = detailSection("Available actions");
  const actions = document.createElement("div");
  actions.className = "detail-actions";
  if (canSubmitForScreening(file)
      && !activeStatuses.has(status) && status !== "AWAITING_APPROVAL") {
    const label = status === "FAILED" || status === "DEAD_LETTER"
      ? "Try again" : file.indexed ? "Re-screen and re-index" : "Screen";
    actions.append(makeButton(label, "row-action primary-action", () => submitForScreening(file)));
  }
  const canDelete = !activeStatuses.has(status) && status !== "AWAITING_APPROVAL";
  actions.append(makeButton("Delete file", "row-action danger-action",
    () => deleteFile(file), !canDelete,
    canDelete ? "Delete the original and its indexed data" : "Finish or reject the active job before deleting"));
  actionsSection.append(actions);
  const findingsSection = detailSection("Screening and review");
  findingsSection.append(renderScreening(job));

  if (reviewJob) {
    // Awaiting review: the findings first, then the decision, so the evidence is read before approving.
    content.append(findingsSection);
    const decisionSection = detailSection("Your decision");
    const lead = document.createElement("p");
    lead.textContent = "Approve only if the findings above are acceptable. Approved files become searchable in Ask.";
    const decision = document.createElement("div");
    decision.className = "detail-actions";
    decision.append(
      makeButton("Approve and make searchable", "row-action primary-action",
        () => reviewJobAction(reviewJob, "approve")),
      makeButton("Reject", "row-action danger-action",
        () => reviewJobAction(reviewJob, "reject"))
    );
    decisionSection.append(lead, decision);
    content.append(decisionSection, actionsSection);
  } else {
    content.append(actionsSection);
  }

  if (indexedDocument) content.append(renderVersions(file, indexedDocument));

  const capabilitySection = detailSection("What you can do with this file");
  capabilitySection.append(renderCapabilities(file));
  content.append(capabilitySection);
  if (!reviewJob) content.append(findingsSection);

  const previewSection = detailSection("Searchable text");
  if (indexedDocument) {
    const statistics = document.createElement("p");
    statistics.setAttribute("role", "status");
    const statisticsButton = makeButton("Load document statistics", "row-action", async () => {
      statisticsButton.disabled = true;
      statistics.textContent = "Loading document statistics...";
      try {
        const result = await apiRequest(`/api/documents/${encodeURIComponent(indexedDocument.id)}/statistics`);
        const layoutAvailable = result.physicalPages != null || result.slideCount != null
          || result.detectedPictures != null || result.detectedTables != null;
        statistics.textContent = result.available || layoutAvailable
          ? (result.available
            ? `${result.words} words · ${result.letters} letters · ${result.characters} characters. `
              + "Text counts use approved extracted text; formatting and OCR affect the result. "
            : "Text counts are unavailable. ")
            + `PDF pages reported by converter: ${result.physicalPages ?? "unknown"} · `
            + `Presentation slides reported by converter: ${result.slideCount ?? "unknown"} · `
            + `Detected pictures: ${result.detectedPictures ?? "unknown"} · `
            + `Detected tables: ${result.detectedTables ?? "unknown"}. `
            + "Pictures and tables are converter detections, not necessarily every graphic or table."
          : "Statistics are unavailable for this indexed document.";
      } catch (error) {
        statistics.textContent = `Could not load document statistics: ${error.message}`;
      } finally {
        statisticsButton.disabled = false;
      }
    });
    previewSection.append(statisticsButton, statistics);
    const toolbar = document.createElement("div");
    toolbar.className = "preview-toolbar";
    const position = document.createElement("span");
    position.textContent = previewText === undefined
      ? `${indexedDocument.chunks} indexed chunk${indexedDocument.chunks === 1 ? "" : "s"}`
      : `Chunk ${selectedChunk + 1} of ${indexedDocument.chunks}`;
    const controls = document.createElement("div");
    controls.className = "detail-actions";
    controls.append(makeButton("Load text", "row-action", () => loadTextChunk(file, indexedDocument, 0)));
    if (previewText !== undefined && indexedDocument.chunks > 1) {
      controls.append(makeButton("Previous", "row-action",
        () => loadTextChunk(file, indexedDocument, Math.max(0, selectedChunk - 1)), selectedChunk === 0));
      controls.append(makeButton("Next", "row-action",
        () => loadTextChunk(file, indexedDocument, Math.min(indexedDocument.chunks - 1, selectedChunk + 1)),
        selectedChunk >= indexedDocument.chunks - 1));
    }
    toolbar.append(position, controls);
    previewSection.append(toolbar);
    if (previewText !== undefined) {
      const preview = document.createElement("pre");
      preview.className = "preview-text";
      preview.textContent = previewText;
      previewSection.append(preview);
    } else {
      const note = document.createElement("p");
      note.textContent = "Load an indexed text chunk to inspect the text currently available to search.";
      previewSection.append(note);
    }
  } else {
    const note = document.createElement("p");
    note.textContent = "Searchable text appears here after screening, approval, and indexing. Original file preview and playback are not yet available in this library.";
    previewSection.append(note);
  }
  content.append(previewSection);

  const activitySection = detailSection("Latest activity");
  activitySection.append(renderActivity(file, job));
  content.append(activitySection);

}

// Where an imported paper came from. The text is reported by the source, so it is only ever set as text.
const paperSourceTypes = {
  ARXIV: "arXiv", UNPAYWALL_OA: "DOI (open access, found through Unpaywall)", GUTENBERG: "Project Gutenberg book",
  INTERNET_ARCHIVE: "Internet Archive text", CLINICAL_TRIALS: "ClinicalTrials.gov study", OPENFDA: "openFDA drug label",
  EUR_LEX: "EUR-Lex act", FEDLEX: "Fedlex (Swiss federal law)"
};

function paperSourceFor(file) {
  return currentStorage?.paperSources?.find(source => source.key === file.key);
}

function licenseLabel(code) {
  if (!code) return "Not recorded";
  if (code === "cc0") return "CC0 (public domain dedication)";
  if (code === "public-domain") return "Public domain";
  if (code === "arxiv-nonexclusive-distrib") return "arXiv non-exclusive licence";
  return /^cc-[a-z-]+$/.test(code) ? `CC ${code.slice(3).toUpperCase()}` : code;
}

function renderPaperSource(source) {
  const section = detailSection("Source");
  const facts = document.createElement("dl");
  facts.className = "detail-source";
  const add = (name, value) => {
    if (value == null || value === "") return;
    const term = document.createElement("dt");
    term.textContent = name;
    const description = document.createElement("dd");
    description.textContent = value;
    facts.append(term, description);
  };
  add("Imported from", `${paperSourceTypes[source.type] ?? source.type} ${source.externalId}`);
  add("Title", source.title);
  add("Authors", source.authors);
  add("Year", source.publishedYear);
  add("Licence", licenseLabel(source.license));
  section.append(facts, RagBibtex.copyButton(RagBibtex.fromPaperSource(source), "button secondary detail-bibtex"));
  let page;
  try {
    page = new URL(source.url);
  } catch {
    page = null;
  }
  if (page && (page.protocol === "https:" || page.protocol === "http:")) {
    const paragraph = document.createElement("p");
    const link = document.createElement("a");
    link.href = page.href;
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    link.textContent = `Open the paper's page at ${page.hostname}`;
    paragraph.append(link);
    section.append(paragraph);
  }
  return section;
}

function detailSection(title) {
  const section = document.createElement("section");
  section.className = "detail-section";
  const heading = document.createElement("h3");
  heading.textContent = title;
  section.append(heading);
  return section;
}

function renderCapabilities(file) {
  const list = document.createElement("p");
  const type = classifyFile(file);
  if (type === "document") {
    list.textContent = "Text extraction and document screening are available. PDF, Office, and image files are parsed locally by Docling.";
  } else if (type === "image") {
    list.textContent = "Docling locally extracts text from images. Screening and your approval are required before indexing.";
  } else if (type === "audio" || type === "video") {
    list.textContent = file.indexable
      ? "This media can be transcribed, screened, and indexed after your approval. The original media sent for Whisper transcription is not redacted."
      : "This media format is supported by the upload flow, but transcription is unavailable with the current provider configuration.";
  } else {
    list.textContent = "This file is stored, but its format is not supported for text extraction or indexing.";
  }
  return list;
}

function parsedFindings(job) {
  if (!job?.reviewFindings) return [];
  try {
    const findings = typeof job.reviewFindings === "string"
      ? JSON.parse(job.reviewFindings) : job.reviewFindings;
    return Array.isArray(findings) ? findings : [];
  } catch {
    return null;
  }
}

function renderScreening(job) {
  const wrapper = document.createElement("div");
  if (!job?.screenedAt) {
    const note = document.createElement("p");
    note.textContent = "Screening has not completed for this file.";
    wrapper.append(note);
    return wrapper;
  }
  const findings = parsedFindings(job);
  if (findings === null) {
    const note = document.createElement("p");
    note.textContent = "Screening details could not be read. Do not approve this item until you can inspect the findings.";
    wrapper.append(note);
    return wrapper;
  }
  if (!findings.length) {
    const note = document.createElement("p");
    note.className = "no-findings";
    note.textContent = "No specific indicators were cited. This is not a finding that the document is safe; inspect the original and verify important claims independently.";
    wrapper.append(note);
    return wrapper;
  }
  const list = document.createElement("ul");
  list.className = "detail-finding-list";
  for (const finding of findings) {
    const item = document.createElement("li");
    item.className = "detail-finding";
    const category = document.createElement("strong");
    category.textContent = `${finding.category || "Review indicator"} · ${finding.location || "Location unavailable"}`;
    const evidence = document.createElement("p");
    evidence.textContent = `“${finding.evidence || "No quoted evidence"}”`;
    const uncertainty = document.createElement("small");
    uncertainty.textContent = `Uncertainty / missing information: ${finding.uncertainty || "Not specified"}`;
    item.append(category, evidence, uncertainty);
    list.append(item);
  }
  wrapper.append(list);
  const caution = document.createElement("p");
  caution.className = "privacy-note";
  caution.textContent = "These are model-generated review cues, not a fraud or safety verdict.";
  wrapper.append(caution);
  return wrapper;
}

function renderActivity(file, job) {
  const wrapper = document.createElement("div");
  const status = document.createElement("p");
  status.textContent = statusDetail(file, job);
  wrapper.append(status);
  if ((statusOf(file) === "FAILED" || statusOf(file) === "DEAD_LETTER") && file.errorMessage) {
    const error = document.createElement("p");
    error.className = "file-error";
    error.textContent = file.errorMessage;
    wrapper.append(error);
  }
  const events = [
    ["Uploaded", file.uploadedAt],
    ["Screened", job?.screenedAt],
    ["Reviewed", job?.reviewedAt],
    ["Indexed", job?.indexedAt]
  ].filter(([, timestamp]) => timestamp);
  if (events.length) {
    const list = document.createElement("p");
    list.textContent = events.map(([label, timestamp]) =>
      `${label}: ${new Date(timestamp).toLocaleString()}`).join(" · ");
    wrapper.append(list);
  }
  if (job?.attemptCount > 0) {
    const attempts = document.createElement("p");
    attempts.textContent = `Processing attempt ${job.attemptCount} of ${maxProcessingAttempts}`;
    wrapper.append(attempts);
  }
  return wrapper;
}

async function loadTextChunk(file, indexedDocument, chunk) {
  try {
    showNotice("Loading indexed text…");
    const query = new URLSearchParams({ chunk: String(chunk) });
    const response = await apiRequest(
      `/api/documents/${encodeURIComponent(indexedDocument.id)}/content?${query}`);
    if (selectedFileKey !== file.key) return;
    selectedChunk = chunk;
    previewText = response.text;
    renderDetail(file);
    showNotice(`Loaded indexed text from ${file.filename}.`);
  } catch (error) {
    handleActionError(error);
  }
}

function selectFile(key) {
  selectedFileKey = key;
  selectedChunk = 0;
  previewText = undefined;
  renderFiles();
  updateMobileReviewView();
  if (mobileReviewMedia.matches) document.getElementById("detail-heading").focus();
  document.getElementById("detail-panel").scrollIntoView({ behavior: "smooth", block: "nearest" });
}

const screeningInFlight = new Set();

async function submitForScreening(file) {
  if (bulkInProgress || screeningInFlight.has(file.key)) return;
  screeningInFlight.add(file.key);
  try {
    showNotice(`Submitting ${file.filename} for screening…`);
    await apiRequest("/api/indexing-jobs/s3", {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": screeningIdempotencyKey(file) },
      body: JSON.stringify({ key: file.key })
    });
    screeningWatch.add(file.key);
    // A refresh announces the file count, so the outcome is announced after it, where it stays readable.
    await refreshData();
    showNotice(`${file.filename} was submitted. Review it after screening completes.`);
  } catch (error) {
    handleActionError(error);
  } finally {
    screeningInFlight.delete(file.key);
  }
}

async function reviewJobAction(job, action) {
  if (bulkInProgress) return;
  const isReject = action === "reject";
  if (isReject && !await RagDialog.confirm({
    title: "Reject this file?", message: "Its extracted text is discarded and the file is not indexed.",
    confirmLabel: "Reject file", danger: true
  })) return;
  if (bulkInProgress) return;
  try {
    showNotice(isReject ? "Rejecting file…" : "Approving file for indexing…");
    await apiRequest(`/api/indexing-jobs/${encodeURIComponent(job.id)}/${action}`, { method: "POST" });
    if (!isReject) indexingWatch.add(job.source);
    showNotice(isReject ? "File rejected; it was not indexed." : "Approved. Indexing has started; you will be told here when it is searchable.");
    await refreshData();
  } catch (error) {
    handleActionError(error);
  }
}

// Which version is current. Ask searches a replaced one only for questions about versions; it can be made current again.
function renderVersions(file, indexedDocument) {
  const section = detailSection("Versions");
  const nameOf = document => (currentStorage?.files || []).find(candidate => candidate.key === document.source)?.filename
    || String(document.source).split("/").pop();
  const documents = currentDocuments || [];
  const lead = document.createElement("p");
  const actions = document.createElement("div");
  actions.className = "detail-actions";
  if (indexedDocument.replacedBy) {
    const newer = documents.find(candidate => candidate.id === indexedDocument.replacedBy);
    lead.textContent = `Replaced by ${newer ? nameOf(newer) : "a newer version"}. Ask uses this version only for questions about versions or changes.`;
    actions.append(makeButton("Make current again", "row-action",
      () => markReplaced(indexedDocument, null, `${file.filename} is current again and searched by Ask.`)));
    section.append(lead, actions);
    return section;
  }
  const older = documents.filter(candidate => candidate.replacedBy === indexedDocument.id);
  lead.textContent = older.length
    ? `Replaces ${older.map(nameOf).join(", ")}. Ask uses the older one only for questions about versions or changes.`
    : "If this file is a newer version of another file, mark the older one so Ask stops using it for current questions.";
  section.append(lead);
  const candidates = documents.filter(candidate => candidate.id !== indexedDocument.id && !candidate.replacedBy);
  if (candidates.length) {
    const label = document.createElement("label");
    label.className = "version-picker";
    label.textContent = "Older version";
    const select = document.createElement("select");
    select.id = "older-version";
    const placeholder = document.createElement("option");
    placeholder.value = "";
    placeholder.textContent = "Choose a file";
    select.append(placeholder);
    for (const candidate of candidates) {
      const option = document.createElement("option");
      option.value = candidate.id;
      option.textContent = nameOf(candidate);
      select.append(option);
    }
    label.append(select);
    const button = makeButton("Mark as replaced by this file", "row-action", () => {
      const chosen = candidates.find(candidate => candidate.id === select.value);
      if (chosen) markReplaced(chosen, indexedDocument.id,
        `${nameOf(chosen)} is now replaced by ${file.filename}; Ask uses it only for questions about versions.`);
    }, true);
    select.addEventListener("change", () => { button.disabled = !select.value; });
    actions.append(label, button);
    section.append(actions);
  }
  return section;
}

async function markReplaced(indexedDocument, replacementId, notice) {
  try {
    await apiRequest(`/api/documents/${encodeURIComponent(indexedDocument.id)}/replaced-by`, {
      method: "PUT",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ documentId: replacementId })
    });
    await refreshData();
    showNotice(notice);
  } catch (error) {
    handleActionError(error);
  }
}

async function deleteFile(file) {
  if (!await RagDialog.confirm({
    title: `Delete “${file.filename}”?`,
    message: "The file is removed from storage together with its indexed data. This cannot be undone.",
    confirmLabel: "Delete file", danger: true
  })) return;
  try {
    await apiRequest(`/api/uploads?${new URLSearchParams({ key: file.key })}`, { method: "DELETE" });
    selectedKeys.delete(file.key);
    if (selectedFileKey === file.key) {
      selectedFileKey = undefined;
      previewText = undefined;
    }
    await refreshData();
    showNotice(`${file.filename} was deleted.`);
  } catch (error) {
    handleActionError(error);
  }
}
