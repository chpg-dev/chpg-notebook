import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { resolve } from "node:path";
import vm from "node:vm";

const [, , fixturesPath, pgvRootArg] = process.argv;
if (!fixturesPath || !pgvRootArg) {
  console.error("Usage: node verify-notebook-html.mjs <fixtures.json> <pgv-root>");
  process.exit(2);
}

const pgvRoot = resolve(pgvRootArg);
const requireFromPgv = createRequire(resolve(pgvRoot, "package.json"));
const { JSDOM } = requireFromPgv("jsdom");

const fixtures = JSON.parse(readFileSync(resolve(fixturesPath), "utf8"));
const snapshotSchema = JSON.parse(
  readFileSync(resolve(pgvRoot, "schemas/graph-snapshot.schema.json"), "utf8"),
);
const xcsgPreset = JSON.parse(
  readFileSync(resolve(pgvRoot, "schemas/presets/xcsg.json"), "utf8"),
);

/**
 * Strict Draft 2020-12 structural validator matching pgv/schemas/graph-snapshot.schema.json.
 */
function assertMatchesSnapshotSchema(payload, label) {
  assert.equal(snapshotSchema.$schema, "https://json-schema.org/draft/2020-12/schema");
  assert.equal(typeof payload, "object", `${label}: payload must be an object`);
  assert.ok(payload !== null && !Array.isArray(payload), `${label}: payload must be a plain object`);

  const allowedTopKeys = new Set(["schemaVersion", "schema", "nodes", "edges"]);
  for (const key of Object.keys(payload)) {
    assert.ok(allowedTopKeys.has(key), `${label}: unexpected top-level property "${key}"`);
  }

  if (payload.schemaVersion !== undefined) {
    assert.equal(payload.schemaVersion, 1, `${label}: schemaVersion must be 1`);
  }

  if (payload.schema !== undefined) {
    assert.equal(typeof payload.schema, "object");
    assert.ok(payload.schema !== null && !Array.isArray(payload.schema));
    const allowedSchemaKeys = new Set(["containment", "nodeTitleAttributes"]);
    for (const key of Object.keys(payload.schema)) {
      assert.ok(allowedSchemaKeys.has(key), `${label}: unexpected schema property "${key}"`);
    }
    for (const listKey of ["containment", "nodeTitleAttributes"]) {
      if (payload.schema[listKey] !== undefined) {
        assert.ok(Array.isArray(payload.schema[listKey]), `${label}: schema.${listKey} must be array`);
        for (const entry of payload.schema[listKey]) {
          assert.equal(typeof entry, "string");
          assert.ok(entry.trim().length > 0, `${label}: schema.${listKey} entries must be non-blank`);
        }
      }
    }
  }

  assert.ok(Array.isArray(payload.nodes), `${label}: nodes must be array`);
  assert.ok(Array.isArray(payload.edges), `${label}: edges must be array`);

  const validateAttrMap = (attrs, ctx) => {
    if (attrs === undefined) return;
    assert.equal(typeof attrs, "object");
    assert.ok(attrs !== null && !Array.isArray(attrs));
    for (const [k, v] of Object.entries(attrs)) {
      assert.ok(k.trim().length > 0, `${ctx}: attribute key must be non-blank`);
      if (typeof v === "string" || typeof v === "boolean") {
        continue;
      }
      assert.notEqual(typeof v, "number", `${ctx}: bare JSON number not allowed for attribute "${k}"`);
      assert.ok(v !== null && typeof v === "object" && !Array.isArray(v), `${ctx}: invalid attribute value for "${k}"`);
      const keys = Object.keys(v);
      assert.equal(keys.length, 1, `${ctx}: wrapped attribute "${k}" must have exactly 1 key`);
      const [wrapperKey] = keys;
      if (wrapperKey === "integer") {
        assert.equal(typeof v.integer, "number");
        assert.ok(Number.isSafeInteger(v.integer), `${ctx}: integer attribute "${k}" must be a safe integer`);
      } else if (wrapperKey === "float") {
        assert.equal(typeof v.float, "number");
        assert.ok(Number.isFinite(v.float), `${ctx}: float attribute "${k}" must be finite`);
      } else if (wrapperKey === "bytes") {
        assert.equal(typeof v.bytes, "string");
      } else {
        assert.fail(`${ctx}: unknown wrapper key "${wrapperKey}" for attribute "${k}"`);
      }
    }
  };

  const nodeIds = new Set();
  for (const node of payload.nodes) {
    const allowedNodeKeys = new Set(["id", "tags", "attributes"]);
    for (const key of Object.keys(node)) {
      assert.ok(allowedNodeKeys.has(key), `${label}: unexpected node property "${key}"`);
    }
    assert.equal(typeof node.id, "string");
    assert.ok(node.id.trim().length > 0);
    assert.ok(!nodeIds.has(node.id), `${label}: duplicate node id "${node.id}"`);
    nodeIds.add(node.id);
    if (node.tags !== undefined) {
      assert.ok(Array.isArray(node.tags));
      for (const t of node.tags) {
        assert.equal(typeof t, "string");
        assert.ok(t.trim().length > 0);
      }
    }
    validateAttrMap(node.attributes, `${label} node ${node.id}`);
  }

  const edgeIds = new Set();
  for (const edge of payload.edges) {
    const allowedEdgeKeys = new Set(["id", "source", "target", "tags", "attributes"]);
    for (const key of Object.keys(edge)) {
      assert.ok(allowedEdgeKeys.has(key), `${label}: unexpected edge property "${key}"`);
    }
    assert.equal(typeof edge.id, "string");
    assert.ok(edge.id.trim().length > 0);
    assert.ok(!edgeIds.has(edge.id), `${label}: duplicate edge id "${edge.id}"`);
    edgeIds.add(edge.id);
    assert.ok(nodeIds.has(edge.source), `${label}: edge "${edge.id}" references missing source "${edge.source}"`);
    assert.ok(nodeIds.has(edge.target), `${label}: edge "${edge.id}" references missing target "${edge.target}"`);
    if (edge.tags !== undefined) {
      assert.ok(Array.isArray(edge.tags));
      for (const t of edge.tags) {
        assert.equal(typeof t, "string");
        assert.ok(t.trim().length > 0);
      }
    }
    validateAttrMap(edge.attributes, `${label} edge ${edge.id}`);
  }
}

/**
 * Mounts one or more PGV.toHtml() snippets into a single JSDOM document, executing all
 * inline <script> blocks sequentially in the shared window context (just like JupyterLab).
 */
function mountNotebookCells(htmlSnippets) {
  const dom = new JSDOM("<!doctype html><html><head></head><body><div id='notebook'></div></body></html>", {
    runScripts: "outside-only",
    url: "http://localhost:8888/lab",
  });

  // Polyfill ResizeObserver & requestAnimationFrame for JSDOM
  dom.window.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  };
  dom.window.requestAnimationFrame = (cb) => setTimeout(cb, 0);
  dom.window.cancelAnimationFrame = (id) => clearTimeout(id);

  const notebook = dom.window.document.getElementById("notebook");
  const context = dom.getInternalVMContext();

  for (let i = 0; i < htmlSnippets.length; i++) {
    const cell = dom.window.document.createElement("div");
    cell.className = `jp-OutputArea-output cell-${i}`;
    cell.innerHTML = htmlSnippets[i];
    notebook.appendChild(cell);

    const scripts = Array.from(cell.querySelectorAll("script"));
    for (const script of scripts) {
      vm.runInContext(script.textContent || "", context);
    }
  }

  return dom;
}

// ---------------------------------------------------------------------------
// 1. Validate all JSON fixtures against Draft 2020-12 JSON Schema
// ---------------------------------------------------------------------------
const richJson = JSON.parse(fixtures.richJson);
assertMatchesSnapshotSchema(richJson, "richJson");
assert.deepEqual(richJson.schema, xcsgPreset, "Default PGV schema must match pgv XCSG preset");

const customSchemaJson = JSON.parse(fixtures.customSchemaJson);
assertMatchesSnapshotSchema(customSchemaJson, "customSchemaJson");
assert.deepEqual(customSchemaJson.schema, {
  containment: ["custom.owns"],
  nodeTitleAttributes: ["displayTitle"],
});

const xssJson = JSON.parse(fixtures.xssJson);
assertMatchesSnapshotSchema(xssJson, "xssJson");

// ---------------------------------------------------------------------------
// 2. Mount rich XCSG graph + second independent graph in the SAME notebook DOM
// ---------------------------------------------------------------------------
const dom = mountNotebookCells([fixtures.richHtml, fixtures.secondaryHtml]);
const { document, window } = dom.window;

// Style auto-injected once and not duplicated across multiple cells
assert.equal(
  document.head.querySelectorAll("style[data-pgv-styles]").length,
  1,
  "PGV styles must be injected exactly once into document.head across multiple cells",
);

const container1 = document.getElementById(fixtures.richContainerId);
const container2 = document.getElementById(fixtures.secondaryContainerId);
assert.ok(container1, "Primary container must exist");
assert.ok(container2, "Secondary container must exist");
assert.equal(container1.textContent.includes("Visualizer Crash"), false, `Unexpected crash in cell 1: ${container1.textContent}`);
assert.equal(container2.textContent.includes("Visualizer Crash"), false, `Unexpected crash in cell 2: ${container2.textContent}`);

// Verify compound node + leaf nodes + XCSG.name title resolution
const parentNodeEl = container1.querySelector(`.pgv-compound-node[data-node-id="${fixtures.parentNodeId}"]`);
const childAEl = container1.querySelector(`.pgv-graph-node[data-node-id="${fixtures.childANodeId}"]`);
const childBEl = container1.querySelector(`.pgv-graph-node[data-node-id="${fixtures.childBNodeId}"]`);
const callEdgeEl = container1.querySelector(`.pgv-graph-edge[data-edge-id="${fixtures.callEdgeId}"]`);

assert.ok(parentNodeEl, "Parent node should render as a compound node via XCSG.Contains");
assert.ok(childAEl, "Child A leaf node should render");
assert.ok(childBEl, "Child B leaf node should render");
assert.ok(callEdgeEl, "Call edge should render");

assert.equal(
  parentNodeEl.querySelector(":scope > .pgv-compound-node-header .pgv-node-title")?.textContent,
  "xinu.c",
  "Compound node title should resolve from XCSG.name",
);
assert.equal(
  childAEl.querySelector(".pgv-node-title")?.textContent,
  "freebuf",
  "Leaf node title should resolve from XCSG.name",
);
assert.equal(
  childBEl.querySelector(".pgv-node-title")?.textContent,
  "getmem",
  "Fallback label attribute should resolve when XCSG.name is absent",
);

// ---------------------------------------------------------------------------
// 3. Selection Regression Tests (Node click, Edge click, Multi-select, Clear, Search, Collapse, Keyboard)
// ---------------------------------------------------------------------------
const clearBtn1 = container1.querySelector('button[aria-label="No nodes or edges selected"], button[aria-label="Clear Selection"]');
assert.ok(clearBtn1, "Clear Selection button should exist");
assert.equal(clearBtn1.getAttribute("aria-disabled"), "true", "Clear Selection should start disabled");

// 3a. Click leaf node -> selects node & enables Clear Selection
childAEl.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.ok(childAEl.classList.contains("pgv-selected"), "Clicking a node must add pgv-selected");
assert.equal(childAEl.getAttribute("aria-pressed"), "true", "Clicking a node must set aria-pressed=true");
assert.equal(clearBtn1.getAttribute("aria-disabled"), "false", "Clear Selection must become enabled when selection is non-empty");

// 3b. Verify multi-instance isolation: cell 2 must remain unaffected!
const cell2NodeEl = container2.querySelector(`.pgv-graph-node[data-node-id="${fixtures.secondaryNodeId}"]`);
assert.ok(cell2NodeEl, "Cell 2 node should render");
assert.equal(cell2NodeEl.classList.contains("pgv-selected"), false, "Cell 1 selection must not leak to Cell 2");

// 3c. Click second node -> multi-select both nodes
childBEl.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.ok(childAEl.classList.contains("pgv-selected"), "First node should stay selected on multi-select");
assert.ok(childBEl.classList.contains("pgv-selected"), "Second node should become selected");

// 3d. Click edge -> selects edge alongside nodes
callEdgeEl.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.ok(callEdgeEl.classList.contains("pgv-selected"), "Clicking an edge must add pgv-selected");
assert.equal(callEdgeEl.getAttribute("aria-pressed"), "true", "Clicking an edge must set aria-pressed=true");

// 3e. Click selected node again -> toggles it off without clearing other selections
childAEl.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.equal(childAEl.classList.contains("pgv-selected"), false, "Clicking selected node again must deselect it");
assert.equal(childAEl.getAttribute("aria-pressed"), "false");
assert.ok(childBEl.classList.contains("pgv-selected"), "Other selected node must remain selected");
assert.ok(callEdgeEl.classList.contains("pgv-selected"), "Selected edge must remain selected");

// 3f. Keyboard Enter on node toggles selection
childAEl.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
assert.ok(childAEl.classList.contains("pgv-selected"), "Pressing Enter on a node must toggle selection");

// 3g. Collapsing compound parent removes hidden selected children from selection
const collapseToggle = parentNodeEl.querySelector(":scope > .pgv-compound-node-header .pgv-node-collapse-toggle");
assert.ok(collapseToggle, "Compound node collapse toggle must exist");
collapseToggle.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
// Re-query Clear Selection button (DOM re-rendered on collapse)
const clearBtnAfterCollapse = container1.querySelector(".pgv-clear-selection-btn") ||
  container1.querySelector('button[aria-label="No nodes or edges selected"], button[aria-label="Clear Selection"]');
assert.ok(clearBtnAfterCollapse, "Clear Selection button should exist after collapse");
assert.equal(
  clearBtnAfterCollapse.getAttribute("aria-disabled"),
  "true",
  "Collapsing parent should prune hidden selected children & edges from selection",
);

// Expand compound parent back and verify previously hidden children are NOT stale-selected
const expandToggle = container1.querySelector(`.pgv-compound-node[data-node-id="${fixtures.parentNodeId}"] .pgv-node-collapse-toggle`);
assert.ok(expandToggle, "Expand toggle should exist when collapsed");
expandToggle.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
const childAAfterExpand = container1.querySelector(`.pgv-graph-node[data-node-id="${fixtures.childANodeId}"]`);
assert.equal(childAAfterExpand.classList.contains("pgv-selected"), false, "Pruned child should remain deselected after expand");

// 3h. Search selects matching node via onSelectionChange, and Clear Selection clears it
const searchToggle = container1.querySelector(".pgv-search-toggle-btn");
assert.ok(searchToggle, "Search toggle button should exist");
searchToggle.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
const searchInput = container1.querySelector('.pgv-search-bar input[role="searchbox"]');
assert.ok(searchInput, "Search input should open");
searchInput.value = "freebuf";
searchInput.dispatchEvent(new window.Event("input", { bubbles: true }));
searchInput.dispatchEvent(new window.KeyboardEvent("keydown", { key: "Enter", bubbles: true }));

const childAAfterSearch = container1.querySelector(`.pgv-graph-node[data-node-id="${fixtures.childANodeId}"]`);
assert.ok(childAAfterSearch.classList.contains("pgv-selected"), "Search must select matching node via onSelectionChange");

const clearBtnAfterSearch = container1.querySelector('button[aria-label="Clear Selection"]');
assert.ok(clearBtnAfterSearch, "Clear Selection button must be active after search selects a node");
clearBtnAfterSearch.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.equal(childAAfterSearch.classList.contains("pgv-selected"), false, "Clear Selection button must clear selection");
assert.equal(clearBtnAfterSearch.getAttribute("aria-disabled"), "true");

// 3i. Clicking compound node toggles its selection
const parentAfterSearch = container1.querySelector(`.pgv-compound-node[data-node-id="${fixtures.parentNodeId}"]`);
assert.ok(parentAfterSearch, "Compound node must exist");
parentAfterSearch.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.ok(parentAfterSearch.classList.contains("pgv-selected"), "Clicking compound node must select it");
parentAfterSearch.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.equal(parentAfterSearch.classList.contains("pgv-selected"), false, "Clicking selected compound node again must deselect it");

// 3j. Clicking theme toggle switches between light and dark themes
const themeBtn = container1.querySelector('button[aria-label^="Theme: "]');
assert.ok(themeBtn, "Theme toggle button should exist");
const viewRootBefore = container1.querySelector(".pgv-graph-view");
const wasDark = viewRootBefore.classList.contains("pgv-dark");
themeBtn.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
const viewRootAfter = container1.querySelector(".pgv-graph-view");
assert.equal(viewRootAfter.classList.contains("pgv-dark"), !wasDark, "Theme toggle must switch light/dark class");

// 3k. Clicking node in Cell 2 works independently
cell2NodeEl.dispatchEvent(new window.MouseEvent("click", { bubbles: true }));
assert.ok(cell2NodeEl.classList.contains("pgv-selected"), "Cell 2 selection must work independently");
assert.equal(childAAfterSearch.classList.contains("pgv-selected"), false, "Cell 2 selection must not affect Cell 1");

// ---------------------------------------------------------------------------
// 4. Custom Schema & XSS Safe-Sink Verification
// ---------------------------------------------------------------------------
const dom2 = mountNotebookCells([fixtures.customSchemaHtml, fixtures.xssHtml]);
const customContainer = dom2.window.document.getElementById(fixtures.customSchemaContainerId);
const customParent = customContainer.querySelector(`.pgv-compound-node[data-node-id="${fixtures.customParentId}"]`);
assert.ok(customParent, "Custom schema containment tag must produce compound node");
assert.equal(
  customParent.querySelector(":scope > .pgv-compound-node-header .pgv-node-title")?.textContent,
  "Custom Container Title",
  "Custom schema nodeTitleAttributes must resolve custom title key",
);

const xssContainer = dom2.window.document.getElementById(fixtures.xssContainerId);
assert.equal(dom2.window.__pgvXssTriggered, undefined, "XSS payload in attributes must never execute");
assert.equal(xssContainer.textContent.includes("Visualizer Crash"), false, `XSS fixture should render cleanly: ${xssContainer.textContent}`);
const xssNode = xssContainer.querySelector(`.pgv-graph-node[data-node-id="${fixtures.xssNodeId}"]`);
assert.ok(xssNode, "Node with HTML/script characters in attributes must still render");
assert.equal(
  xssNode.querySelector(".pgv-node-title")?.textContent,
  "</script><img src=x onerror=\"window.__pgvXssTriggered=true\">",
  "Literal HTML/script characters must be preserved losslessly in textContent",
);

console.log("All PGV notebook schema, rendering, selection, multi-instance, and XSS checks passed.");
