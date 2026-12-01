const { randomUUID } = require("node:crypto");
const { chromium } = require("playwright");

const baseUrl = process.env.PREPROD_SMOKE_BASE_URL;
const syntheticCode = `PREPROD-${randomUUID().slice(0, 8).toUpperCase()}`;
const filename = `preprod-smoke-${randomUUID()}.txt`;
const syntheticText =
  `Synthetic pre-production smoke document. The fictional project ORION has reference code ${syntheticCode}.`;
const activeStatuses = new Set(["QUEUED", "PROCESSING", "AWAITING_APPROVAL", "RETRY_WAIT"]);

function requiredEnv(name) {
  const value = process.env[name];
  if (!value) throw new Error(`Required environment variable ${name} is missing.`);
  return value;
}

async function apiRequest(page, endpoint, workspaceId, { method = "GET", body, form } = {}) {
  const result = await page.evaluate(async ({ endpoint, workspaceId, method, body, form }) => {
    const headers = workspaceId ? { "X-Workspace-ID": workspaceId } : {};
    if (method !== "GET") {
      const csrfResponse = await fetch("/api/csrf");
      if (!csrfResponse.ok) return { status: csrfResponse.status };
      headers["X-XSRF-TOKEN"] = (await csrfResponse.json()).token;
    }
    let requestBody;
    if (form) {
      requestBody = new FormData();
      requestBody.append("file", new Blob([form.text], { type: "text/plain" }), form.filename);
    } else if (body !== undefined) {
      headers["Content-Type"] = "application/json";
      requestBody = JSON.stringify(body);
    }
    const response = await fetch(endpoint, { method, headers, body: requestBody });
    const text = await response.text();
    let data;
    try {
      data = text ? JSON.parse(text) : null;
    } catch {
      data = null;
    }
    return { status: response.status, data };
  }, { endpoint, workspaceId, method, body, form });
  if (result.status < 200 || result.status >= 300) {
    throw new Error(`Authenticated request to ${endpoint} returned HTTP ${result.status}.`);
  }
  return result.data;
}

async function waitForIndexingJob(page, workspaceId, jobId) {
  const deadline = Date.now() + 300_000;
  while (Date.now() < deadline) {
    const job = await apiRequest(page, `/api/indexing-jobs/${jobId}`, workspaceId);
    if (job.status === "AWAITING_APPROVAL") return job;
    if (job.status === "COMPLETED") return job;
    if (["FAILED", "DEAD_LETTER", "REJECTED"].includes(job.status)) {
      throw new Error(`Pre-production indexing failed: ${job.status} at ${job.stage || "unknown stage"}.`);
    }
    await page.waitForTimeout(2_000);
  }
  throw new Error("Pre-production indexing did not finish within five minutes.");
}

async function main() {
  requiredEnv("PREPROD_SMOKE_BASE_URL");
  requiredEnv("KEYCLOAK_ADMIN_USERNAME");
  requiredEnv("KEYCLOAK_ADMIN_PASSWORD");

  const browser = await chromium.launch({
    headless: true,
  });
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
  });
  const page = await context.newPage();
  let workspaceId;
  let uploadKey;

  try {
    await page.goto(`${baseUrl}/oauth2/authorization/keycloak`, { waitUntil: "domcontentloaded" });
    await page.locator('input[name="username"]').waitFor({ state: "visible", timeout: 30_000 });
    await page.locator('input[name="username"]').fill(requiredEnv("KEYCLOAK_ADMIN_USERNAME"));
    await page.locator('input[name="password"]').fill(requiredEnv("KEYCLOAK_ADMIN_PASSWORD"));
    await page.locator('button[type="submit"], input[type="submit"]').first().click();
    await page.waitForURL((url) => url.origin === new URL(baseUrl).origin && url.pathname === "/", {
      timeout: 60_000,
    });

    const pipeline = await apiRequest(page, "/api/pipeline-info");
    if (pipeline.provider !== "infomaniak" ||
        pipeline.chatService !== "infomaniak" ||
        pipeline.embeddingService !== "infomaniak" ||
        pipeline.rerankService !== "infomaniak") {
      throw new Error("Pre-production pipeline routing is not Infomaniak for chat, embeddings and reranking.");
    }

    const workspace = await apiRequest(page, "/api/workspaces", undefined, {
      method: "POST",
      body: { name: `preprod-smoke-${randomUUID().slice(0, 8)}` },
    });
    workspaceId = workspace.id;

    const upload = await apiRequest(page, "/api/uploads", workspaceId, {
      method: "POST",
      form: { filename, text: syntheticText },
    });
    uploadKey = upload.key;

    const job = await apiRequest(page, "/api/indexing-jobs/s3", workspaceId, {
      method: "POST",
      body: { key: uploadKey },
    });
    let indexedJob = await waitForIndexingJob(page, workspaceId, job.id);
    if (indexedJob.status === "AWAITING_APPROVAL") {
      await apiRequest(page, `/api/indexing-jobs/${job.id}/approve`, workspaceId, {
        method: "POST",
        body: {},
      });
      indexedJob = await waitForIndexingJob(page, workspaceId, job.id);
    }
    if (indexedJob.status !== "COMPLETED") {
      throw new Error(`Pre-production indexing ended in unexpected state ${indexedJob.status}.`);
    }

    const answerable = await apiRequest(page, "/api/query", workspaceId, {
      method: "POST",
      body: { question: `What is the fictional ORION reference code?` },
    });
    if (!answerable.answer?.includes(syntheticCode)) {
      throw new Error("The answerable pre-production query did not return the synthetic marker.");
    }

    const abstention = await apiRequest(page, "/api/query", workspaceId, {
      method: "POST",
      body: { question: "What is the reference code for a fictional project named SATURN?" },
    });
    if (!abstention.answer || abstention.answer.trim().length === 0) {
      throw new Error("The no-evidence pre-production query returned an empty answer.");
    }

    console.log(`Pre-production smoke passed with embedding dimensions ${pipeline.embeddingDimensions}.`);
  } finally {
    if (workspaceId && uploadKey) {
      try {
        await apiRequest(page, `/api/uploads?key=${encodeURIComponent(uploadKey)}`, workspaceId, {
          method: "DELETE",
        });
      } catch (error) {
        console.error(`Cleanup failed for ${uploadKey}: ${error.message}`);
      }
    }
    await context.close();
    await browser.close();
  }
}

main().catch((error) => {
  console.error(error.message);
  process.exit(1);
});
