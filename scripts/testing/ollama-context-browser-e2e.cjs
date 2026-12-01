const fs = require("node:fs");
const path = require("node:path");
const { chromium } = require("playwright");

const baseUrl = process.env.AGENT_E2E_BASE_URL || "https://app.localhost";
const expectedContextTokens = Number(process.env.EXPECTED_CONTEXT_TOKENS || 65_536);
const screenshotPath = path.join("tests", "results", "browser", "ollama-context-browser-e2e.png");

function requiredEnv(name) {
  const value = process.env[name];
  if (!value) {
    throw new Error(`Required environment variable ${name} is missing.`);
  }
  return value;
}

async function run() {
  fs.mkdirSync(path.dirname(screenshotPath), { recursive: true });
  const browser = await chromium.launch({
    headless: true,
    args: ["--ignore-certificate-errors"],
  });
  const page = await browser.newPage({ viewport: { width: 1365, height: 900 } });
  const failedApiRequests = new Set();
  let simulatingUnauthorizedResponse = false;
  page.on("console", (message) => {
    if (message.type() === "error"
        && !(simulatingUnauthorizedResponse && message.text().includes("401 (Unauthorized)"))) {
      console.error(`Browser console error: ${message.text()}`);
    }
  });
  page.on("requestfailed", (request) => {
    const url = new URL(request.url());
    if (url.pathname.startsWith("/api/")) {
      failedApiRequests.add(url.pathname);
      console.error(`Browser API request failed: ${url.pathname}`);
    }
  });
  page.on("pageerror", (error) => console.error(`Browser page error: ${error.message}`));

  try {
    await page.goto(`${baseUrl}/oauth2/authorization/keycloak`, { waitUntil: "domcontentloaded" });
    await page.locator('input[name="username"]').waitFor({ state: "visible", timeout: 30_000 });
    await page.locator('input[name="username"]').fill(requiredEnv("KEYCLOAK_ADMIN_USERNAME"));
    await page.locator('input[name="password"]').fill(requiredEnv("KEYCLOAK_ADMIN_PASSWORD"));
    await page.locator('button[type="submit"], input[type="submit"]').first().click();
    await page.waitForURL((url) => url.origin === baseUrl && url.pathname === "/", { timeout: 60_000 });
    await page.locator("#workspace-select:not([disabled])").waitFor({ timeout: 30_000 });

    const chatSummary = page.locator('[data-pipeline-model="chat-summary"]');
    const plannerSummary = page.locator('[data-pipeline-model="planner-summary"]');
    const transcriptionSummary = page.locator('[data-pipeline-model="transcription-summary"]');
    const contextLabel = `configured context: ${expectedContextTokens.toLocaleString("en-US")} tokens`;
    await chatSummary.waitFor({ state: "visible", timeout: 30_000 });
    await plannerSummary.waitFor({ state: "visible", timeout: 30_000 });
    await transcriptionSummary.waitFor({ state: "visible", timeout: 30_000 });
    await page.waitForFunction((label) => {
      const chat = document.querySelector('[data-pipeline-model="chat-summary"]');
      const planner = document.querySelector('[data-pipeline-model="planner-summary"]');
      return chat?.textContent?.includes(label) && planner?.textContent?.includes(label);
    }, contextLabel, { timeout: 30_000 });
    const uiTranscriptionService = (await transcriptionSummary.textContent())?.trim();

    const pipeline = await page.evaluate(async () => {
      const response = await fetch("/api/pipeline-info");
      if (!response.ok) throw new Error(`Pipeline info returned HTTP ${response.status}.`);
      return response.json();
    });
    if (pipeline.provider !== "Local Ollama"
        || pipeline.chatContextTokens !== expectedContextTokens
        || pipeline.agentPlannerContextTokens !== expectedContextTokens) {
      throw new Error("Pipeline info did not report the configured Ollama context for chat and planning.");
    }
    if (!pipeline.transcriptionService || pipeline.transcriptionService !== uiTranscriptionService) {
      throw new Error("The UI transcription route did not match the configured pipeline info.");
    }
    if (process.env.EXPECTED_TRANSCRIPTION_SERVICE
        && pipeline.transcriptionService !== process.env.EXPECTED_TRANSCRIPTION_SERVICE) {
      throw new Error("Pipeline info did not report the expected transcription service.");
    }

    const pendingQuestion = "Check that my question survives signing in again.";
    simulatingUnauthorizedResponse = true;
    await page.route("**/api/agent/query", (route) => route.fulfill({
      status: 401,
      contentType: "application/json",
      body: JSON.stringify({ detail: "Unauthorized" }),
    }));
    await page.locator("#question").fill(pendingQuestion);
    await page.locator("#ask-form").evaluate((form) => form.requestSubmit());
    const signInLink = page.getByRole("link", { name: "Sign in again" });
    await signInLink.waitFor({ state: "visible", timeout: 10_000 });
    simulatingUnauthorizedResponse = false;
    if (await page.locator("#question").inputValue() !== pendingQuestion) {
      throw new Error("The chat did not preserve the question after an expired session.");
    }
    if (!(await page.locator("#chat-status").textContent()).includes("Your question is still in the box")) {
      throw new Error("The chat did not explain how to recover from an expired session.");
    }
    await page.route("**/oauth2/authorization/keycloak", (route) => route.fulfill({
      status: 200,
      contentType: "text/plain",
      body: "Simulated Keycloak sign-in redirect.",
    }));
    await signInLink.click();
    await page.waitForURL((url) => url.pathname === "/oauth2/authorization/keycloak", { timeout: 10_000 });
    await page.goto(`${baseUrl}/`, { waitUntil: "domcontentloaded" });
    await page.waitForFunction((question) => document.querySelector("#question")?.value === question,
      pendingQuestion, { timeout: 10_000 });
    if (await page.evaluate(() => sessionStorage.getItem("rag-pending-question")) !== null) {
      throw new Error("The restored question was not cleared from session storage.");
    }

    if (failedApiRequests.size) {
      throw new Error(`Browser API requests failed: ${[...failedApiRequests].join(", ")}.`);
    }

    console.log("Ollama context browser E2E passed.");
    console.log(`Authenticated Models in use UI shows a configured ${expectedContextTokens.toLocaleString("en-US")}-token context.`);
    console.log(`Models in use UI shows transcription route: ${pipeline.transcriptionService}.`);
    console.log("Chat recovery after a simulated expired session preserved the question through sign-in.");
    console.log("No inference requests were made.");
  } finally {
    if (!page.isClosed()) {
      await page.screenshot({ path: screenshotPath, fullPage: true }).catch(() => {});
      await page.close();
    }
    await browser.close();
  }
}

run().catch((error) => {
  console.error(`Ollama context browser E2E failed: ${error.stack || error.message}`);
  process.exitCode = 1;
});
