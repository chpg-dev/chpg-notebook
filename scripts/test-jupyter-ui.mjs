#!/usr/bin/env node
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(__dirname, "..");
const pgvRoot = resolve(repoRoot, "pgv");
const requireFromPgv = createRequire(resolve(pgvRoot, "package.json"));
const { chromium } = requireFromPgv("playwright");

function parseBaseUrl(argv) {
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--base-url" && argv[i + 1]) {
      return argv[i + 1].replace(/\/+$/, "");
    }
  }
  console.error("Usage: node scripts/test-jupyter-ui.mjs --base-url http://127.0.0.1:18888");
  process.exit(2);
}

async function assertVisibleBox(locator, label, minWidth = 1, minHeight = 1) {
  await locator.first().waitFor({ state: "visible", timeout: 20_000 });
  const box = await locator.first().boundingBox();
  assert.ok(box, `${label}: expected non-null boundingBox`);
  assert.ok(
    box.width >= minWidth && box.height >= minHeight,
    `${label}: expected at least ${minWidth}x${minHeight}px, got ${JSON.stringify(box)}`,
  );
  return box;
}

async function verifyNotebook7Mobile(browser, baseUrl) {
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 },
    isMobile: true,
    hasTouch: true,
  });
  const page = await context.newPage();

  const httpErrors = [];
  page.on("response", (res) => {
    if (res.status() >= 400) {
      httpErrors.push(`HTTP ${res.status()} ${res.url()}`);
    }
  });

  await page.goto(`${baseUrl}/notebooks/GettingStarted.ipynb`, {
    waitUntil: "networkidle",
    timeout: 30_000,
  });

  // Verify toolbar, Run button, and full-width notebook cells actually rendered
  await assertVisibleBox(page.locator(".jp-NotebookPanel-toolbar"), "Notebook 7 mobile toolbar", 250, 24);
  const runBtn = page.locator(
    '.jp-NotebookPanel-toolbar button[data-command="notebook:run-cell-and-select-next"], ' +
      '.jp-NotebookPanel-toolbar button[title*="Run"], ' +
      '.jp-NotebookPanel-toolbar button[aria-label*="Run"]',
  );
  await assertVisibleBox(runBtn, "Notebook 7 mobile Run button", 20, 20);
  await assertVisibleBox(page.locator(".jp-Cell"), "Notebook 7 mobile cell", 300, 30);

  // Verify theme stylesheet and custom mobile CSS both loaded
  const stylesheets = await page
    .locator('link[rel="stylesheet"]')
    .evaluateAll((els) => els.map((e) => e.getAttribute("href") || ""));
  assert.ok(
    stylesheets.some((href) => href.includes("theme") || href.includes("/static/")),
    `Expected Jupyter stylesheet to load in Notebook 7, got: ${JSON.stringify(stylesheets)}`,
  );
  assert.ok(
    stylesheets.some((href) => href.includes("/custom/custom.css")),
    `Expected /custom/custom.css to load in Notebook 7, got: ${JSON.stringify(stylesheets)}`,
  );

  // Verify zero first-launch news/update announcement toasts
  await page.waitForTimeout(1500);
  const toastCount = await page.locator(".Toastify__toast").count();
  assert.equal(toastCount, 0, `Expected 0 announcement toasts in Notebook 7, found ${toastCount}`);

  assert.deepEqual(httpErrors, [], `HTTP errors in Notebook 7 mobile UI:\n${httpErrors.join("\n")}`);
  await context.close();
  console.log("Verified Notebook 7 mobile UI (390x844): toolbar, Run button, styles, and 0 toasts.");
}

async function verifyJupyterLabDesktop(browser, baseUrl) {
  const context = await browser.newContext({
    viewport: { width: 1280, height: 900 },
  });
  const page = await context.newPage();

  const pageErrors = [];
  const httpErrors = [];
  page.on("pageerror", (err) => pageErrors.push(err.message));
  page.on("response", (res) => {
    if (res.status() >= 400) {
      httpErrors.push(`HTTP ${res.status()} ${res.url()}`);
    }
  });

  await page.goto(`${baseUrl}/lab/tree/GettingStarted.ipynb`, {
    waitUntil: "networkidle",
    timeout: 30_000,
  });

  await assertVisibleBox(page.locator(".jp-NotebookPanel-toolbar"), "JupyterLab desktop toolbar", 200, 24);
  const runBtn = page.locator(
    '.jp-NotebookPanel-toolbar button[data-command="notebook:run-cell-and-select-next"], ' +
      '.jp-NotebookPanel-toolbar button[title*="Run"], ' +
      '.jp-NotebookPanel-toolbar button[aria-label*="Run"]',
  );
  await assertVisibleBox(runBtn, "JupyterLab desktop Run button", 20, 20);
  await assertVisibleBox(page.locator(".jp-Cell"), "JupyterLab desktop cell", 200, 30);

  const stylesheets = await page
    .locator('link[rel="stylesheet"]')
    .evaluateAll((els) => els.map((e) => e.getAttribute("href") || ""));
  assert.ok(
    stylesheets.some((href) => href.includes("/custom/custom.css")),
    `Expected /custom/custom.css to load in JupyterLab, got: ${JSON.stringify(stylesheets)}`,
  );

  // Verify zero first-launch news/update announcement toasts
  await page.waitForTimeout(1500);
  const toastCount = await page.locator(".Toastify__toast").count();
  assert.equal(toastCount, 0, `Expected 0 announcement toasts in JupyterLab, found ${toastCount}`);

  assert.deepEqual(pageErrors, [], `Page errors in JupyterLab UI:\n${pageErrors.join("\n")}`);
  assert.deepEqual(httpErrors, [], `HTTP errors in JupyterLab UI:\n${httpErrors.join("\n")}`);
  await context.close();
  console.log("Verified JupyterLab 4 desktop UI (1280x900): toolbar, Run button, styles, 0 errors, and 0 toasts.");
}

async function main() {
  const baseUrl = parseBaseUrl(process.argv.slice(2));
  const browser = await chromium.launch({ headless: true });
  try {
    await verifyNotebook7Mobile(browser, baseUrl);
    await verifyJupyterLabDesktop(browser, baseUrl);
  } finally {
    await browser.close();
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
