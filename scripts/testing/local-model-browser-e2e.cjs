const { randomUUID } = require("node:crypto");
const { mkdirSync, writeFileSync } = require("node:fs");
const path = require("node:path");
const { chromium } = require("playwright");

const baseUrl = process.env.AGENT_E2E_BASE_URL || "https://app.localhost";
const filename = `local-model-e2e-${randomUUID()}.txt`;
const syntheticCode = `LOCAL-${randomUUID().slice(0, 8).toUpperCase()}`;
const syntheticText =
  `Synthetic local-only test document. The fictional project LUMEN has reference code ${syntheticCode}.`;
const activeStatuses = new Set(["QUEUED", "PROCESSING", "RETRY_WAIT"]);

function requiredEnv(name) {
  const value = process.env[name];
  if (!value) throw new Error(`Required environment variable ${name} is missing.`);
  return value;
}

async function authenticatedPage(browser) {
  const page = await browser.newPage({ viewport: { width: 1365, height: 900 } });
  page.on("console", (message) => {
    if (message.type() === "error") console.error(`Browser console error: ${message.text()}`);
  });
  page.on("pageerror", (error) => console.error(`Browser page error: ${error.message}`));
  await page.goto(`${baseUrl}/oauth2/authorization/keycloak`, { waitUntil: "domcontentloaded" });
  await page.locator('input[name="username"]').waitFor({ state: "visible", timeout: 30_000 });
  await page.locator('input[name="username"]').fill(requiredEnv("KEYCLOAK_ADMIN_USERNAME"));
  await page.locator('input[name="password"]').fill(requiredEnv("KEYCLOAK_ADMIN_PASSWORD"));
  await page.locator('button[type="submit"], input[type="submit"]').first().click();
  await page.waitForURL((url) => url.origin === baseUrl && url.pathname === "/", { timeout: 60_000 });
  await page.locator("#workspace-select:not([disabled])").waitFor({ timeout: 30_000 });
  return page;
}

async function apiRequest(page, endpoint, workspaceId, { method = "GET", body } = {}) {
  const result = await page.evaluate(async ({ endpoint, workspaceId, method, body }) => {
    const headers = workspaceId ? { "X-Workspace-ID": workspaceId } : {};
    if (method !== "GET") {
      const csrfResponse = await fetch("/api/csrf");
      if (!csrfResponse.ok) return { status: csrfResponse.status };
      headers["X-XSRF-TOKEN"] = (await csrfResponse.json()).token;
    }
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const response = await fetch(endpoint, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const text = await response.text();
    let data;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = null;
    }
    return { status: response.status, data };
  }, { endpoint, workspaceId, method, body });
  if (result.status < 200 || result.status >= 300) {
    throw new Error(`Authenticated request to ${endpoint} returned HTTP ${result.status}.`);
  }
  return result;
}

async function chooseEmptyOwnerWorkspace(page) {
  const { data: workspaces } = await apiRequest(page, "/api/workspaces");
  for (const workspace of workspaces.filter((item) => item.role === "OWNER")) {
    const [documents, storage] = await Promise.all([
      apiRequest(page, "/api/documents", workspace.id),
      apiRequest(page, "/api/storage", workspace.id),
    ]);
    if (documents.data.length === 0 && storage.data.files.length === 0) return workspace.id;
  }
  throw new Error("No empty owner workspace is available; refusing to touch existing files or indexes.");
}

async function findTestJob(page, workspaceId) {
  const { data: jobs } = await apiRequest(page, "/api/indexing-jobs", workspaceId);
  return jobs.find((job) => job.source?.endsWith(filename));
}

async function waitForApprovalOrCompletion(page, workspaceId) {
  const deadline = Date.now() + 300_000;
  while (Date.now() < deadline) {
    const job = await findTestJob(page, workspaceId);
    if (job?.status === "AWAITING_APPROVAL") return job;
    if (job && ["FAILED", "DEAD_LETTER", "REJECTED"].includes(job.status)) return job;
    await page.waitForTimeout(2_000);
  }
  throw new Error("Local screening did not finish within five minutes.");
}

async function waitForTerminalJob(page, workspaceId) {
  const deadline = Date.now() + 300_000;
  while (Date.now() < deadline) {
    const job = await findTestJob(page, workspaceId);
    if (!job || !activeStatuses.has(job.status)) return job;
    await page.waitForTimeout(2_000);
  }
  throw new Error("The synthetic indexing job is still active; refusing to delete its source.");
}

async function cleanup(page, workspaceId) {
  if (!page || page.isClosed() || !workspaceId) return;
  let job = await findTestJob(page, workspaceId);
  if (job?.status === "AWAITING_APPROVAL") {
    await apiRequest(page, `/api/indexing-jobs/${job.id}/reject`, workspaceId, {
      method: "POST",
      body: {},
    });
  }
  job = await waitForTerminalJob(page, workspaceId);
  if (job && activeStatuses.has(job.status)) {
    throw new Error("Cannot safely delete the test file while its indexing job is active.");
  }

  const { data: storage } = await apiRequest(page, "/api/storage", workspaceId);
  const files = storage.files.filter((file) => file.filename === filename);
  for (const file of files) {
    await apiRequest(page, `/api/uploads?${new URLSearchParams({ key: file.key })}`, workspaceId, {
      method: "DELETE",
    });
  }

  const deadline = Date.now() + 30_000;
  do {
    const [documents, remainingStorage] = await Promise.all([
      apiRequest(page, "/api/documents", workspaceId),
      apiRequest(page, "/api/storage", workspaceId),
    ]);
    const documentRemains = documents.data.some((document) => document.source?.endsWith(filename));
    const fileRemains = remainingStorage.data.files.some((file) => file.filename === filename);
    if (!documentRemains && !fileRemains) return;
    await page.waitForTimeout(1_000);
  } while (Date.now() < deadline);
  throw new Error("The synthetic file or its index remains after cleanup.");
}

async function run() {
  const browser = await chromium.launch({ headless: true });
  let page;
  let workspaceId;
  let failure;

  try {
    page = await authenticatedPage(browser);
    const { data: pipeline } = await apiRequest(page, "/api/pipeline-info");
    const configuredProviders = [
      pipeline.embeddingService,
      pipeline.rerankService,
      pipeline.chatService,
      pipeline.agentPlanner,
      pipeline.transcriptionService,
    ];
    if (pipeline.provider !== "Local Ollama"
        || pipeline.transcriptionService !== "Local Apple MLX Whisper"
        || configuredProviders.some((service) => service.toLowerCase().includes("infomaniak"))) {
      throw new Error(
        "This test requires local Ollama and MLX Whisper routing and refuses external Infomaniak model calls.");
    }

    workspaceId = await chooseEmptyOwnerWorkspace(page);
    await page.locator("#workspace-select").selectOption(workspaceId);
    await page.locator("#file-input").setInputFiles({
      name: filename,
      mimeType: "text/plain",
      buffer: Buffer.from(syntheticText, "utf8"),
    });
    await page.locator("#upload-button").click();
    const fileRow = page.locator("#indexed-file-list .file-row").filter({ hasText: filename });
    await fileRow.waitFor({ state: "visible", timeout: 30_000 });
    await fileRow.getByRole("button", { name: "Screen and request approval" }).click();

    const screeningJob = await waitForApprovalOrCompletion(page, workspaceId);
    if (screeningJob?.status !== "AWAITING_APPROVAL") {
      throw new Error(`Local screening ended in ${screeningJob?.status ?? "no job"}.`);
    }
    const approval = await apiRequest(
      page, `/api/indexing-jobs/${screeningJob.id}/approve`, workspaceId, { method: "POST", body: {} });
    if (approval.status !== 202) throw new Error("The synthetic test document was not accepted for approval.");

    const deadline = Date.now() + 300_000;
    let indexingJob;
    while (Date.now() < deadline) {
      indexingJob = await findTestJob(page, workspaceId);
      if (indexingJob && ["COMPLETED", "FAILED", "DEAD_LETTER"].includes(indexingJob.status)) break;
      await page.waitForTimeout(2_000);
    }
    if (indexingJob?.status !== "COMPLETED" || indexingJob.chunks < 1) {
      throw new Error(`Local indexing ended in ${indexingJob?.status ?? "no job"}.`);
    }

    const question = "What is the reference code for the fictional project LUMEN?";
    const reference = `The reference code for the fictional project LUMEN is ${syntheticCode}.`;
    await page.locator("#question").fill(question);
    const agenticEnabled = await page.locator("#agentic-enabled").isChecked();
    const queryPath = agenticEnabled ? "/api/agent/query" : "/api/query";
    const answerPromise = page.waitForResponse(
      (response) => response.url().endsWith(queryPath) && response.request().method() === "POST",
      { timeout: 300_000 },
    );
    await page.locator("#ask-form button[type='submit']").click();
    const answerResponse = await answerPromise;
    if (!answerResponse.ok()) {
      throw new Error(`The local RAG query returned HTTP ${answerResponse.status()}.`);
    }
    const answer = await answerResponse.json();
    if (!answer.answer?.includes(syntheticCode)
        || !answer.sources?.some((source) => source.source.endsWith(filename))) {
      throw new Error("The local RAG answer did not include the expected synthetic fact and citation.");
    }
    if (agenticEnabled) {
      const completedTools = new Set(
        (answer.steps || [])
          .filter((step) => step.status === "completed")
          .map((step) => step.tool),
      );
      if (!completedTools.has("planner") || !completedTools.has("evidence-and-answer")) {
        throw new Error("The local agent did not complete planning and evidence-backed answering.");
      }
    }

    if (process.env.RAGAS_BROWSER_EVAL === "true") {
      const retrievedContexts = answer.sources
        .filter((source) => source.source.endsWith(filename))
        .map((source) => source.excerpt)
        .filter((excerpt) => typeof excerpt === "string" && excerpt.trim().length > 0);
      if (retrievedContexts.length === 0) {
        throw new Error("The browser response did not include retrieved excerpts for RAGAS.");
      }
      const datasetPath = path.join("tests", "results", "ragas", "browser-live-dataset.json");
      mkdirSync(path.dirname(datasetPath), { recursive: true });
      writeFileSync(datasetPath, `${JSON.stringify([{
        user_input: question,
        response: answer.answer,
        retrieved_contexts: retrievedContexts,
        reference,
      }], null, 2)}\n`, "utf8");
      console.log(`Captured the synthetic browser response and retrieved passages for RAGAS: ${datasetPath}`);
    }

    console.log("Local model browser E2E passed.");
    console.log("Completed: Keycloak login, empty-workspace upload, local screening, owner approval, indexing, and cited RAG answer.");
    if (agenticEnabled) console.log("Agent planning and evidence-backed answering were verified.");
  } catch (error) {
    failure = error;
  } finally {
    try {
      await cleanup(page, workspaceId);
      if (workspaceId) console.log("Synthetic test file and index cleanup verified.");
    } catch (cleanupError) {
      failure = failure
        ? new AggregateError([failure, cleanupError], "Local browser test and cleanup failed.")
        : cleanupError;
    }
    if (page && !page.isClosed()) await page.close();
    await browser.close();
  }

  if (failure) throw failure;
}

run().catch((error) => {
  console.error(`Local model browser E2E failed: ${error.stack || error.message}`);
  if (error instanceof AggregateError) {
    for (const [index, cause] of error.errors.entries()) {
      console.error(`Failure ${index + 1}: ${cause.stack || cause.message}`);
    }
  }
  process.exitCode = 1;
});
