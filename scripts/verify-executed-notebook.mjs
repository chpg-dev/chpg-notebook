#!/usr/bin/env node
import assert from "node:assert/strict";
import { readFileSync, writeFileSync } from "node:fs";
import { resolve } from "node:path";

const [, , notebookPathArg, outputHtmlPathArg] = process.argv;
if (!notebookPathArg) {
  console.error("Usage: node scripts/verify-executed-notebook.mjs <executed.ipynb> [extracted-pgv.html]");
  process.exit(2);
}

const notebookPath = resolve(notebookPathArg);
const nb = JSON.parse(readFileSync(notebookPath, "utf8"));
assert.ok(Array.isArray(nb.cells) && nb.cells.length > 0, "Notebook must contain cells");

let allStdout = "";
const pgvHtmlOutputs = [];

for (let i = 0; i < nb.cells.length; i++) {
  const cell = nb.cells[i];
  if (cell.cell_type !== "code") continue;
  const outputs = cell.outputs || [];

  for (const out of outputs) {
    if (out.output_type === "error") {
      const tb = Array.isArray(out.traceback) ? out.traceback.join("\n") : "";
      assert.fail(`Cell ${i} raised an error (${out.ename}: ${out.evalue}):\n${tb}`);
    }
    if (out.output_type === "stream" && out.name === "stdout") {
      allStdout += Array.isArray(out.text) ? out.text.join("") : String(out.text || "");
    }
    if (out.output_type === "display_data" || out.output_type === "execute_result") {
      const html = out.data?.["text/html"];
      if (html) {
        const htmlStr = Array.isArray(html) ? html.join("") : String(html);
        if (htmlStr.includes("pgv-notebook-container")) {
          pgvHtmlOutputs.push(htmlStr);
        }
      }
    }
  }
}

// Verify dataset download/cache + both GlobalGraph and UniverseGraph queries ran
assert.match(allStdout, /xinu\.dgb/, "Expected xinu.dgb download/cache message in stdout");
assert.match(allStdout, /GlobalGraph load time \(ms\):/, "Expected GlobalGraph load output");
assert.match(allStdout, /Universe load time \(ms\):/, "Expected UniverseGraph load output");
assert.match(allStdout, /freebuf/, "Expected freebuf query output");

const nodeMatches = [...allStdout.matchAll(/Nodes:\s+(\d+)/g)].map((m) => Number(m[1]));
const edgeMatches = [...allStdout.matchAll(/Edges:\s+(\d+)/g)].map((m) => Number(m[1]));
assert.ok(nodeMatches.length >= 2, `Expected at least 2 'Nodes:' lines, got ${nodeMatches.length}`);
assert.ok(edgeMatches.length >= 2, `Expected at least 2 'Edges:' lines, got ${edgeMatches.length}`);
assert.ok(nodeMatches[0] > 0, `Expected positive GlobalGraph node count, got ${nodeMatches[0]}`);
assert.ok(edgeMatches[0] > 0, `Expected positive GlobalGraph edge count, got ${edgeMatches[0]}`);
assert.equal(
  nodeMatches[0],
  nodeMatches[1],
  `GlobalGraph (${nodeMatches[0]}) and UniverseGraph (${nodeMatches[1]}) node counts must match`,
);
assert.equal(
  edgeMatches[0],
  edgeMatches[1],
  `GlobalGraph (${edgeMatches[0]}) and UniverseGraph (${edgeMatches[1]}) edge counts must match`,
);

// Verify PGV.show(...) emitted real text/html MIME output through IJava Display
assert.ok(pgvHtmlOutputs.length >= 1, "Expected at least one PGV text/html display_data output");
const html = pgvHtmlOutputs[0];
assert.ok(html.includes("pgv-notebook-container"), "HTML output must contain pgv-notebook-container");
assert.ok(html.includes("window.pgv"), "HTML output must embed standalone window.pgv bundle");
assert.ok(html.includes('"schemaVersion":1'), "HTML output must contain v1 schema payload");
assert.ok(html.includes("new pgv.GraphView("), "HTML output must initialize pgv.GraphView");

if (outputHtmlPathArg) {
  const outPath = resolve(outputHtmlPathArg);
  writeFileSync(outPath, html, "utf8");
  console.log(`Extracted PGV display HTML to ${outPath} (${html.length} bytes)`);
}

console.log(
  `Verified executed notebook (${nodeMatches[0]} nodes, ${edgeMatches[0]} edges, ${pgvHtmlOutputs.length} PGV display output(s)).`,
);
