const { randomUUID } = require("node:crypto");
const { spawnSync } = require("node:child_process");
const { chromium } = require("playwright");

const baseUrl = process.env.RAG_SMOKE_BASE_URL;
const expectedProvider = process.env.RAG_SMOKE_EXPECTED_PROVIDER || "infomaniak";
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

function shellQuote(value) {
  return `'${value.replaceAll("'", "'\\''")}'`;
}

function removeWorkspaceRecords(workspaceId) {
  if (!workspaceId) return;
  const sql = [
    "BEGIN;",
    `DELETE FROM indexing_jobs WHERE workspace_id = '${workspaceId}'::uuid;`,
    `DELETE FROM documents WHERE workspace_id = '${workspaceId}'::uuid;`,
    `DELETE FROM workspaces WHERE id = '${workspaceId}'::uuid;`,
    "COMMIT;",
  ].join("\n");
  if (process.env.RAG_SMOKE_CLEANUP !== "ssh") {
    throw new Error("Provider smoke requires SSH-backed workspace cleanup.");
  }

  const target = requiredEnv("RAG_PREPROD_SSH_TARGET");
  const remoteDir = requiredEnv("RAG_PREPROD_REMOTE_DIR");
  const port = process.env.RAG_PREPROD_SSH_PORT || "22";
  if (!/^[A-Za-z0-9_.@-]+$/.test(target) || !/^\d{1,5}$/.test(port)) {
    throw new Error("Preprod SSH target or port is invalid.");
  }
  const remoteCompose = [
    "docker compose --env-file .env --env-file .env.preprod_test",
    "-f compose.yaml -f compose.preprod_test.yaml",
    "exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 -U \"$POSTGRES_USER\" -d \"$POSTGRES_DB\"'",
  ].join(" ");
  const result = spawnSync("ssh", [
    "-o", "BatchMode=yes",
    "-p", port,
    target,
    `cd ${shellQuote(remoteDir)} && ${remoteCompose}`,
  ], { input: sql, encoding: "utf8" });
  if (result.error) throw result.error;
  if (result.status !== 0) {
    throw new Error("Could not remove the temporary provider-smoke workspace records.");
  }
}

function assertProviderPipeline(pipeline) {
  if (expectedProvider.toLowerCase() === "infomaniak") {
    const expectedRoutes = {
      provider: "Infomaniak AI",
      chatService: "OpenAI-compatible Chat Completions API",
      embeddingService: "OpenAI-compatible Embeddings API",
      rerankService: "Cohere-compatible Rerank API",
    };
    const mismatches = Object.entries(expectedRoutes)
      .filter(([name, value]) => pipeline[name] !== value)
      .map(([name]) => name);
    if (mismatches.length) {
      throw new Error(`Pipeline routing does not match Infomaniak for ${mismatches.join(", ")}.`);
    }
    return;
  }
  if (pipeline.provider?.toLowerCase() !== expectedProvider.toLowerCase()) {
    throw new Error(`Pipeline routing does not match the expected ${expectedProvider} provider.`);
  }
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
  requiredEnv("RAG_SMOKE_BASE_URL");
  requiredEnv("KEYCLOAK_ADMIN_USERNAME");
  requiredEnv("KEYCLOAK_ADMIN_PASSWORD");

  const browser = await chromium.launch({
    headless: true,
  });
  const context = await browser.newContext({
    ignoreHTTPSErrors: true,
  });
  const tunnelPort = new URL(baseUrl).port;
  if (tunnelPort) {
    await context.route("**/oauth2/authorization/keycloak", async (route) => {
      const response = await route.fetch({ maxRedirects: 0 });
      const headers = response.headers();
      if (headers.location) {
        const redirect = new URL(headers.location);
        if (redirect.hostname === "auth.localhost") {
          redirect.port = tunnelPort;
          headers.location = redirect.toString();
        }
      }
      await route.fulfill({ response, headers });
    });
  }
  const page = await context.newPage();
  let workspaceId;
  let uploadKey;
  let cleanupError;

  try {
    await page.goto(`${baseUrl}/oauth2/authorization/keycloak`, { waitUntil: "domcontentloaded" });
    await page.locator('input[name="username"]').waitFor({ state: "visible", timeout: 30_000 });
    if (tunnelPort) {
      await page.locator("form").first().evaluate((form, port) => {
        const action = new URL(form.action);
        if (action.hostname !== "auth.localhost") {
          throw new Error("Preprod login form did not target the expected Keycloak host.");
        }
        action.port = port;
        form.action = action.toString();
      }, tunnelPort);
    }
    await page.locator('input[name="username"]').fill(requiredEnv("KEYCLOAK_ADMIN_USERNAME"));
    await page.locator('input[name="password"]').fill(requiredEnv("KEYCLOAK_ADMIN_PASSWORD"));
    await page.locator('button[type="submit"], input[type="submit"]').first().click();
    await page.waitForURL((url) => url.origin === new URL(baseUrl).origin && url.pathname === "/", {
      timeout: 60_000,
    });

    const pipeline = await apiRequest(page, "/api/pipeline-info");
    assertProviderPipeline(pipeline);

    const workspace = await apiRequest(page, "/api/workspaces", undefined, {
      method: "POST",
      body: { name: `preprod-smoke-${randomUUID().slice(0, 8)}` },
    });
    workspaceId = workspace.id;
    if (!/^[0-9a-f-]{36}$/i.test(workspaceId || "")) {
      throw new Error("Provider smoke received an invalid workspace ID.");
    }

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
      throw new Error("The answerable provider smoke query did not return the synthetic marker.");
    }

    const abstention = await apiRequest(page, "/api/query", workspaceId, {
      method: "POST",
      body: { question: "What is the reference code for a fictional project named SATURN?" },
    });
    if (!abstention.answer || abstention.answer.trim().length === 0) {
      throw new Error("The no-evidence provider smoke query returned an empty answer.");
    }

    if (abstention.answer.includes(syntheticCode)) {
      throw new Error("The no-evidence provider smoke query repeated the unrelated synthetic marker.");
    }
    console.log(`Provider smoke passed with embedding dimensions ${pipeline.embeddingDimensions}.`);
  } finally {
    if (workspaceId && uploadKey) {
      try {
        await apiRequest(page, `/api/uploads?key=${encodeURIComponent(uploadKey)}`, workspaceId, {
          method: "DELETE",
        });
      } catch (error) {
        cleanupError = error;
        console.error("Cleanup failed for the temporary provider-smoke upload.");
      }
    }
    if (!cleanupError && workspaceId) {
      try {
        removeWorkspaceRecords(workspaceId);
        console.log("Removed temporary provider-smoke workspace records.");
      } catch (error) {
        cleanupError = error;
      }
    }
    await context.close();
    await browser.close();
  }
  if (cleanupError) throw cleanupError;
}

main().catch((error) => {
  console.error(error.message);
  process.exit(1);
});
