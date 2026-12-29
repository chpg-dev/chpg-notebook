#!/usr/bin/env node
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const __dirname = dirname(fileURLToPath(import.meta.url));
const repoRoot = resolve(__dirname, "..");
const pgvRoot = resolve(repoRoot, "pgv");
const requireFromPgv = createRequire(resolve(pgvRoot, "package.json"));
const { chromium } = requireFromPgv("playwright");

function parseArgs(argv) {
  const opts = {
    fixtures: resolve(repoRoot, "pgv-display/build/browser-fixtures.json"),
    html: null,
  };
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === "--fixtures" && argv[i + 1]) {
      opts.fixtures = resolve(argv[++i]);
    } else if (argv[i] === "--html" && argv[i + 1]) {
      opts.html = resolve(argv[++i]);
    } else {
      console.error(`Unknown argument: ${argv[i]}`);
      process.exit(2);
    }
  }
  return opts;
}

function buildJupyterShellHtml(cellsHtml) {
  const renderedCells = cellsHtml
    .map((html, idx) => `<div class="jp-OutputArea-output cell-${idx}">${html}</div>`)
    .join("\n");
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>PGV Jupyter Browser Verification</title>
  <style>
    :root {
      --jp-border-color1: #bdbdbd;
      --jp-layout-color0: #ffffff;
      --jp-ui-font-color1: #212121;
    }
    body {
      margin: 16px;
      background: var(--jp-layout-color0);
      color: var(--jp-ui-font-color1);
      font-family: system-ui, -apple-system, sans-serif;
    }
    .jp-OutputArea-output {
      margin-bottom: 24px;
    }
  </style>
</head>
<body>
  <div id="notebook">${renderedCells}</div>
</body>
</html>`;
}

async function assertPositiveBox(locator, label) {
  await locator.first().waitFor({ state: "visible", timeout: 10_000 });
  const box = await locator.first().boundingBox();
  assert.ok(box, `${label}: expected non-null boundingBox`);
  assert.ok(box.width > 0 && box.height > 0, `${label}: expected positive dimensions, got ${JSON.stringify(box)}`);
  return box;
}

async function assertRenderedEdge(locator, label) {
  await locator.first().waitFor({ state: "attached", timeout: 10_000 });
  const metrics = await locator.first().evaluate((g) => {
    const paths = Array.from(g.querySelectorAll("path"));
    const maxLength = paths.reduce((max, p) => Math.max(max, typeof p.getTotalLength === "function" ? p.getTotalLength() : 0), 0);
    const rect = g.getBoundingClientRect();
    return {
      pathCount: paths.length,
      maxLength,
      width: rect.width,
      height: rect.height,
    };
  });
  assert.ok(metrics.pathCount > 0, `${label}: expected SVG <path> elements`);
  assert.ok(metrics.maxLength > 0, `${label}: expected positive SVG path length, got ${JSON.stringify(metrics)}`);
  assert.ok(
    metrics.width > 0 || metrics.height > 0,
    `${label}: expected non-zero bounding dimension, got ${JSON.stringify(metrics)}`,
  );
  return metrics;
}

async function verifySingleHtmlSnippet(browser, htmlFilePath) {
  const snippetHtml = readFileSync(htmlFilePath, "utf8");
  const context = await browser.newContext({ viewport: { width: 1280, height: 900 } });
  const page = await context.newPage();

  const errors = [];
  page.on("pageerror", (err) => errors.push(`pageerror: ${err.message}`));
  page.on("console", (msg) => {
    if (msg.type() === "error") {
      errors.push(`console.error: ${msg.text()}`);
    }
  });

  await page.setContent(buildJupyterShellHtml([snippetHtml]), { waitUntil: "load" });
  await page.waitForSelector(".pgv-graph-view", { timeout: 10_000 });

  assert.deepEqual(errors, [], `Browser errors while rendering ${htmlFilePath}:\n${errors.join("\n")}`);
  assert.equal(
    await page.locator("style[data-pgv-styles]").count(),
    1,
    "PGV styles must be injected once",
  );

  const crashVisible = await page.locator("text=Visualizer Crash").count();
  assert.equal(crashVisible, 0, "Notebook HTML must not render Visualizer Crash");

  await assertPositiveBox(page.locator(".pgv-graph-view"), "graph view");
  await assertPositiveBox(page.locator(".pgv-graph-node"), "rendered leaf node");
  await assertRenderedEdge(page.locator(".pgv-graph-edge"), "rendered edge");

  const isolation = await page.locator(".pgv-viewport").first().evaluate((el) => getComputedStyle(el).isolation);
  assert.equal(isolation, "isolate", ".pgv-viewport must isolate its stacking context");

  // Verify interactive click selection works on the real executed notebook output
  const firstNode = page.locator(".pgv-graph-node").first();
  await firstNode.click();
  await page.waitForFunction(
    (el) => el.classList.contains("pgv-selected"),
    await firstNode.elementHandle(),
  );

  await context.close();
  console.log(`Playwright verified executed notebook HTML: ${htmlFilePath}`);
}

async function verifyFixtures(browser, fixturesPath) {
  if (!existsSync(fixturesPath)) {
    console.log("Generating browser fixtures via Gradle...");
    execFileSync("./gradlew", ["generateBrowserFixtures"], {
      cwd: resolve(repoRoot, "pgv-display"),
      stdio: "inherit",
    });
  }
  const fixtures = JSON.parse(readFileSync(fixturesPath, "utf8"));

  // -------------------------------------------------------------------------
  // 1. Rich XCSG graph + Secondary graph in one JupyterLab-like page
  // -------------------------------------------------------------------------
  {
    const context = await browser.newContext({ viewport: { width: 1280, height: 1400 } });
    const page = await context.newPage();

    const errors = [];
    page.on("pageerror", (err) => errors.push(`pageerror: ${err.message}`));
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        errors.push(`console.error: ${msg.text()}`);
      }
    });

    await page.setContent(buildJupyterShellHtml([fixtures.richHtml, fixtures.secondaryHtml]), {
      waitUntil: "load",
    });

    const c1 = page.locator(`#${fixtures.richContainerId}`);
    const c2 = page.locator(`#${fixtures.secondaryContainerId}`);

    await assertPositiveBox(c1.locator(".pgv-graph-view"), "cell 1 graph view");
    await assertPositiveBox(c2.locator(".pgv-graph-view"), "cell 2 graph view");

    assert.equal(
      await page.locator("style[data-pgv-styles]").count(),
      1,
      "PGV styles must be injected exactly once across multiple cells",
    );

    const parentNode = c1.locator(`.pgv-compound-node[data-node-id="${fixtures.parentNodeId}"]`);
    const childA = c1.locator(`.pgv-graph-node[data-node-id="${fixtures.childANodeId}"]`);
    const childB = c1.locator(`.pgv-graph-node[data-node-id="${fixtures.childBNodeId}"]`);
    const callEdge = c1.locator(`.pgv-graph-edge[data-edge-id="${fixtures.callEdgeId}"]`);
    const cell2Node = c2.locator(`.pgv-graph-node[data-node-id="${fixtures.secondaryNodeId}"]`);

    await assertPositiveBox(parentNode, "compound parent node");
    await assertPositiveBox(childA, "child A node");
    await assertPositiveBox(childB, "child B node");
    await assertRenderedEdge(callEdge, "call edge");
    await assertPositiveBox(cell2Node, "cell 2 node");

    const viewportIsolation = await c1
      .locator(".pgv-viewport")
      .first()
      .evaluate((el) => getComputedStyle(el).isolation);
    assert.equal(viewportIsolation, "isolate", ".pgv-viewport should have isolation: isolate");

    // Selection + multi-select + isolation
    await childA.click();
    assert.equal(await childA.evaluate((el) => el.classList.contains("pgv-selected")), true);
    assert.equal(await cell2Node.evaluate((el) => el.classList.contains("pgv-selected")), false);

    await childB.click();
    assert.equal(await childA.evaluate((el) => el.classList.contains("pgv-selected")), true);
    assert.equal(await childB.evaluate((el) => el.classList.contains("pgv-selected")), true);

    // Edge click selection (dispatch click directly to handle 0-width straight vertical SVG paths)
    await callEdge.dispatchEvent("click");
    assert.equal(await callEdge.evaluate((el) => el.classList.contains("pgv-selected")), true);

    // Collapse compound parent -> prunes hidden selections
    const collapseBtn = parentNode.locator(":scope > .pgv-compound-node-header .pgv-node-collapse-toggle");
    await collapseBtn.click();
    const clearBtnAfterCollapse = c1.locator(
      'button[aria-label="No nodes or edges selected"], button[aria-label="Clear Selection"]',
    );
    assert.equal(await clearBtnAfterCollapse.getAttribute("aria-disabled"), "true");

    // Expand back -> children remain deselected
    await c1.locator('button[aria-label="Expand node xinu.c"]').click();
    assert.equal(await childA.evaluate((el) => el.classList.contains("pgv-selected")), false);

    // Search -> select -> Clear Selection
    await c1.locator(".pgv-search-toggle-btn").click();
    const searchInput = c1.locator('.pgv-search-bar input[role="searchbox"]');
    await searchInput.fill("freebuf");
    await searchInput.press("Enter");
    assert.equal(await childA.evaluate((el) => el.classList.contains("pgv-selected")), true);
    await c1.locator('button[aria-label="Clear Selection"]').click();
    assert.equal(await childA.evaluate((el) => el.classList.contains("pgv-selected")), false);

    // Theme toggle switches .pgv-dark class
    const themeBtn = c1.locator('button[aria-label^="Theme: "]');
    const wasDark = await c1.locator(".pgv-graph-view").evaluate((el) => el.classList.contains("pgv-dark"));
    await themeBtn.click();
    const isDarkNow = await c1.locator(".pgv-graph-view").evaluate((el) => el.classList.contains("pgv-dark"));
    assert.equal(isDarkNow, !wasDark, "Theme toggle must flip .pgv-dark");

    // Simulate re-executing Cell 2 in place (like re-running a Jupyter cell)
    await page.evaluate((html) => {
      const cell = document.querySelector(".cell-1");
      cell.innerHTML = html;
      for (const oldScript of Array.from(cell.querySelectorAll("script"))) {
        const script = document.createElement("script");
        script.textContent = oldScript.textContent || "";
        oldScript.replaceWith(script);
      }
    }, fixtures.secondaryHtml);

    await assertPositiveBox(cell2Node, "cell 2 node after re-execution");
    assert.equal(
      await page.locator("style[data-pgv-styles]").count(),
      1,
      "Re-executing a cell must not duplicate PGV style tags",
    );
    await cell2Node.click();
    assert.equal(await cell2Node.evaluate((el) => el.classList.contains("pgv-selected")), true);

    assert.deepEqual(errors, [], `Unexpected browser errors on primary page:\n${errors.join("\n")}`);
    await context.close();
  }

  // -------------------------------------------------------------------------
  // 2. Custom schema + XSS fixture page
  // -------------------------------------------------------------------------
  {
    const context = await browser.newContext({ viewport: { width: 1280, height: 1200 } });
    const page = await context.newPage();

    const errors = [];
    page.on("pageerror", (err) => errors.push(`pageerror: ${err.message}`));
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        errors.push(`console.error: ${msg.text()}`);
      }
    });

    await page.setContent(buildJupyterShellHtml([fixtures.customSchemaHtml, fixtures.xssHtml]), {
      waitUntil: "load",
    });

    const customContainer = page.locator(`#${fixtures.customSchemaContainerId}`);
    const customParent = customContainer.locator(
      `.pgv-compound-node[data-node-id="${fixtures.customParentId}"]`,
    );
    await assertPositiveBox(customParent, "custom schema compound node");
    const customTitle = await customParent
      .locator(":scope > .pgv-compound-node-header .pgv-node-title")
      .textContent();
    assert.equal(customTitle, "Custom Container Title");

    const xssContainer = page.locator(`#${fixtures.xssContainerId}`);
    const xssNode = xssContainer.locator(`.pgv-graph-node[data-node-id="${fixtures.xssNodeId}"]`);
    await assertPositiveBox(xssNode, "XSS payload node");
    assert.equal(
      await page.evaluate(() => window.__pgvXssTriggered),
      undefined,
      "XSS payload must never execute in a real browser",
    );
    assert.equal(
      await xssNode.locator(".pgv-node-title").textContent(),
      '</script><img src=x onerror="window.__pgvXssTriggered=true">',
    );

    assert.deepEqual(errors, [], `Unexpected browser errors on custom/XSS page:\n${errors.join("\n")}`);
    await context.close();
  }

  // -------------------------------------------------------------------------
  // 3. Mobile viewport (390x844) responsive sizing & collapsed controls check
  // -------------------------------------------------------------------------
  {
    const context = await browser.newContext({
      viewport: { width: 390, height: 844 },
      hasTouch: true,
      isMobile: true,
    });
    const page = await context.newPage();

    const errors = [];
    page.on("pageerror", (err) => errors.push(`pageerror: ${err.message}`));
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        errors.push(`console.error: ${msg.text()}`);
      }
    });

    await page.setContent(buildJupyterShellHtml([fixtures.richHtml]), { waitUntil: "load" });

    const c1 = page.locator(`#${fixtures.richContainerId}`);
    const containerBox = await assertPositiveBox(c1, "mobile container");
    assert.ok(
      containerBox.height <= 520,
      `Expected mobile container height <= 520px (60dvh of 844px), got ${containerBox.height}px`,
    );

    const hasHorizontalOverflow = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 1,
    );
    assert.equal(hasHorizontalOverflow, false, "Mobile page must not horizontally overflow");

    const expandControlsBtn = c1.locator('button[aria-label="Expand Controls"][aria-expanded="false"]');
    await assertPositiveBox(expandControlsBtn, "mobile collapsed controls toggle");
    await expandControlsBtn.click();
    await assertPositiveBox(c1.locator(".pgv-search-toggle-btn"), "expanded mobile search button");

    assert.deepEqual(errors, [], `Unexpected browser errors on mobile viewport:\n${errors.join("\n")}`);
    await context.close();
  }

  console.log("All Playwright Chromium notebook browser integration tests passed.");
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const browser = await chromium.launch({ headless: true });
  try {
    if (opts.html) {
      await verifySingleHtmlSnippet(browser, opts.html);
    } else {
      await verifyFixtures(browser, opts.fixtures);
    }
  } finally {
    await browser.close();
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
