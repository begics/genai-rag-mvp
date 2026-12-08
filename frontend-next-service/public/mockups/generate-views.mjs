import { readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";

const scriptDirectory = path.dirname(fileURLToPath(import.meta.url));
const sourceDirectory = process.argv[2]
  ? path.resolve(process.cwd(), process.argv[2])
  : path.resolve(scriptDirectory, "..");
const outputFile = process.argv[3]
  ? path.resolve(process.cwd(), process.argv[3])
  : path.join(scriptDirectory, "views.generated.js");
const sourcePages = { ask: "index.html", files: "files.html", ops: "ops.html" };
const excludedScripts = new Set(["/pwa.js", "/auth-status.js", "/api-client.js", "/app-shell.js"]);

function collectPaths(markup, expression, attribute, excluded = new Set()) {
  return [...markup.matchAll(expression)]
    .map((match) => match[0].match(new RegExp(`\\b${attribute}=["']([^"']+)["']`, "i"))?.[1])
    .filter((value) => value?.startsWith("/") && !excluded.has(value));
}

const views = {};
for (const [name, filename] of Object.entries(sourcePages)) {
  const source = await readFile(path.join(sourceDirectory, filename), "utf8");
  const main = source.match(/<main\b[^>]*>[\s\S]*?<\/main>/i)?.[0];
  if (!main) throw new Error(`${filename} must contain a main element.`);

  views[name] = {
    markup: main,
    styles: [...new Set(collectPaths(source, /<link\b(?=[^>]*\brel=["']stylesheet["'])[^>]*>/gi, "href"))],
    scripts: [...new Set(collectPaths(source, /<script\b[^>]*>/gi, "src", excludedScripts))]
  };
}

const serializedViews = JSON.stringify(views).replaceAll("<", "\\u003c");
await writeFile(outputFile, `window.MockupViews = Object.freeze(${serializedViews});\n`);
console.log(`Generated static mockup views at ${outputFile}`);