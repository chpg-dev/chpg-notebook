package dev.chpg.notebook.ui;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseGraph;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PGVTest {

    // -------------------------------------------------------------------------
    // Schema Tests
    // -------------------------------------------------------------------------

    @Test
    void xcsgSchemaMatchesPgvPreset() {
        assertEquals(List.of("XCSG.Contains"), PGV.Schema.XCSG.containment());
        assertEquals(List.of("XCSG.name", "label", "name"), PGV.Schema.XCSG.nodeTitleAttributes());
        assertEquals(List.of(), PGV.Schema.EMPTY.containment());
        assertEquals(List.of(), PGV.Schema.EMPTY.nodeTitleAttributes());
    }

    @Test
    void schemaRejectsBlankEntriesAndDefensivelyCopies() {
        assertThrows(IllegalArgumentException.class, () -> new PGV.Schema(List.of("   "), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PGV.Schema(List.of(), List.of("")));

        PGV.Schema schema = new PGV.Schema(null, null);
        assertEquals(List.of(), schema.containment());
        assertEquals(List.of(), schema.nodeTitleAttributes());
    }

    // -------------------------------------------------------------------------
    // AttributeValue Encoding Tests (PGV Draft 2020-12 v1 Wire Format)
    // -------------------------------------------------------------------------

    @Test
    void encodeAttributeValueUsesTaggedWrappersForNumbersAndBytes() {
        assertNull(PGV.encodeAttributeValue(null));
        assertEquals("hello", PGV.encodeAttributeValue(AttributeValue.value("hello")));
        assertEquals(true, PGV.encodeAttributeValue(AttributeValue.value(true)));
        assertEquals(false, PGV.encodeAttributeValue(AttributeValue.value(false)));
        assertEquals(Map.of("integer", 42), PGV.encodeAttributeValue(AttributeValue.value(42)));
        assertEquals(Map.of("integer", -7), PGV.encodeAttributeValue(AttributeValue.value(-7)));
        assertEquals(Map.of("integer", 123_456_789L), PGV.encodeAttributeValue(AttributeValue.value(123_456_789L)));
        assertEquals(Map.of("integer", PGV.JS_MAX_SAFE_INTEGER), PGV.encodeAttributeValue(AttributeValue.value(PGV.JS_MAX_SAFE_INTEGER)));
        assertEquals(Map.of("integer", PGV.JS_MIN_SAFE_INTEGER), PGV.encodeAttributeValue(AttributeValue.value(PGV.JS_MIN_SAFE_INTEGER)));
        assertEquals(Map.of("float", 3.14), PGV.encodeAttributeValue(AttributeValue.value(3.14)));

        byte[] raw = new byte[]{1, 2, 3, (byte) 255};
        assertEquals(
            Map.of("bytes", Base64.getEncoder().encodeToString(raw)),
            PGV.encodeAttributeValue(AttributeValue.value(raw))
        );
    }

    @Test
    void encodeAttributeValueFallsBackToStringForUnsafeLongsAndNonFiniteDoubles() {
        long aboveSafe = PGV.JS_MAX_SAFE_INTEGER + 1L;
        long belowSafe = PGV.JS_MIN_SAFE_INTEGER - 1L;

        assertEquals(Long.toString(aboveSafe), PGV.encodeAttributeValue(AttributeValue.value(aboveSafe)));
        assertEquals(Long.toString(belowSafe), PGV.encodeAttributeValue(AttributeValue.value(belowSafe)));
        assertEquals(Long.toString(Long.MAX_VALUE), PGV.encodeAttributeValue(AttributeValue.value(Long.MAX_VALUE)));

        assertEquals("NaN", PGV.encodeAttributeValue(AttributeValue.value(Double.NaN)));
        assertEquals("Infinity", PGV.encodeAttributeValue(AttributeValue.value(Double.POSITIVE_INFINITY)));
        assertEquals("-Infinity", PGV.encodeAttributeValue(AttributeValue.value(Double.NEGATIVE_INFINITY)));
    }

    // -------------------------------------------------------------------------
    // JSON Serialization Tests
    // -------------------------------------------------------------------------

    @Test
    void toJsonSerializesEmptyGraphWithV1SchemaAndXcsgDefaults() {
        GlobalGraph graph = new GlobalGraph();
        String json = PGV.toJson(graph);

        assertEquals(
            "{\"schemaVersion\":1,\"schema\":{\"containment\":[\"XCSG.Contains\"],\"nodeTitleAttributes\":[\"XCSG.name\",\"label\",\"name\"]},\"nodes\":[],\"edges\":[]}",
            json
        );
    }

    @Test
    void toJsonSerializesAllAttributeTypesWithoutBareNumbers() {
        GlobalGraph graph = new GlobalGraph();
        Node n1 = graph.factory().createNode();
        graph.addNode(n1);
        n1.tags().add("XCSG.Function");
        n1.attributes().put("XCSG.name", "freebuf");
        n1.attributes().put("isEntry", true);
        n1.attributes().put("line", 42);
        n1.attributes().put("offset", 9_007_199_254_740_991L);
        n1.attributes().put("bigId", Long.MAX_VALUE);
        n1.attributes().put("weight", 0.75);
        n1.attributes().put("nanScore", Double.NaN);
        n1.attributes().put("digest", new byte[]{1, 2, 3});

        Node n2 = graph.factory().createNode();
        graph.addNode(n2);
        n2.attributes().put("label", "target");

        Edge e1 = graph.factory().createEdge(n1, n2);
        graph.addEdge(e1);
        e1.tags().add("XCSG.Call");
        e1.attributes().put("callCount", 3);

        String json = PGV.toJson(graph);

        assertTrue(json.contains("\"schemaVersion\":1"));
        assertTrue(json.contains("\"XCSG.name\":\"freebuf\""));
        assertTrue(json.contains("\"isEntry\":true"));
        assertTrue(json.contains("\"line\":{\"integer\":42}"));
        assertTrue(json.contains("\"offset\":{\"integer\":9007199254740991}"));
        assertTrue(json.contains("\"bigId\":\"9223372036854775807\""));
        assertTrue(json.contains("\"weight\":{\"float\":0.75}"));
        assertTrue(json.contains("\"nanScore\":\"NaN\""));
        assertTrue(json.contains("\"digest\":{\"bytes\":\"AQID\"}"));
        assertTrue(json.contains("\"callCount\":{\"integer\":3}"));
        assertFalse(json.contains("\"line\":42,"), "Must never serialize bare JSON integer");
        assertFalse(json.contains("\"weight\":0.75"), "Must never serialize bare JSON float");
    }

    @Test
    void toJsonWorksWithUniverseAndEphemeralGraphs() {
        Universe universe = new Universe();
        EphemeralGraph sandbox = new EphemeralGraph(universe);
        Node parent = sandbox.createNode();
        Node child = sandbox.createNode();
        sandbox.addNode(parent);
        sandbox.addNode(child);
        parent.attributes().put("XCSG.name", "module");
        child.attributes().put("XCSG.name", "init");

        Edge contains = sandbox.createEdge(parent, child);
        contains.tags().add("XCSG.Contains");
        sandbox.addEdge(contains);

        UniverseGraph promoted = universe.promote(sandbox);
        String json = PGV.toJson(promoted);

        assertTrue(json.contains("\"XCSG.Contains\""));
        assertTrue(json.contains("\"XCSG.name\":\"module\""));
        assertTrue(json.contains("\"XCSG.name\":\"init\""));
    }

    @Test
    void toJsonEscapesSpecialJsonCharactersAndFiltersBlankTagsAndKeys() {
        GlobalGraph graph = new GlobalGraph();
        Node node = graph.factory().createNode();
        graph.addNode(node);
        node.tags().add("   ");
        node.tags().add("ValidTag");
        node.attributes().put("   ", "ignored");
        node.attributes().put("quoteAndNewline", "a\"b\\c\nd\te\u0007");

        String json = PGV.toJson(graph);

        assertTrue(json.contains("\"tags\":[\"ValidTag\"]"));
        assertFalse(json.contains("\"ignored\""));
        assertTrue(json.contains("\"quoteAndNewline\":\"a\\\"b\\\\c\\nd\\te\\u0007\""));
    }

    // -------------------------------------------------------------------------
    // HTML Generation, Escaping, Bundle Resolution & Reflection Tests
    // -------------------------------------------------------------------------

    @Test
    void escapeJsonForHtmlScriptPreventsScriptBreakoutAndLineSeparators() {
        String raw = "{\"text\":\"</script><!--&-->\u2028\u2029\"}";
        String escaped = PGV.escapeJsonForHtmlScript(raw);

        assertFalse(escaped.contains("<"));
        assertFalse(escaped.contains(">"));
        assertFalse(escaped.contains("&"));
        assertFalse(escaped.contains("\u2028"));
        assertFalse(escaped.contains("\u2029"));
        assertTrue(escaped.contains("\\u003c/script\\u003e"));
        assertTrue(escaped.contains("\\u0026"));
        assertTrue(escaped.contains("\\u2028\\u2029"));
    }

    @Test
    void sanitizeBundleForInlineScriptEscapesClosingScriptTagsAndStripsSourceMap() {
        String bundle = "var pgv = { tag: \"</script></SCRIPT>\" };\n//# sourceMappingURL=pgv-bundle.js.map\n";
        String sanitized = PGV.sanitizeBundleForInlineScript(bundle);

        assertFalse(sanitized.toLowerCase().contains("</script"));
        assertTrue(sanitized.contains("<\\/script><\\/script>"));
        assertFalse(sanitized.contains("sourceMappingURL"));
    }

    @Test
    void toHtmlWiresSelectionIifeSafeErrorHandlerAndNoLegacyCss() {
        GlobalGraph graph = new GlobalGraph();
        Node node = graph.factory().createNode();
        graph.addNode(node);
        node.attributes().put("XCSG.name", "main");

        String html = PGV.toHtml(graph, PGV.Schema.XCSG, "var pgv = {};", "pgv-test-1");

        assertTrue(html.contains("id=\"pgv-test-1\""));
        assertTrue(html.contains("(() => {"), "Inline script must be scoped in an IIFE to prevent global collisions");
        assertTrue(html.contains("onNodeClick:"), "Must wire onNodeClick for node selection");
        assertTrue(html.contains("onEdgeClick:"), "Must wire onEdgeClick for edge selection");
        assertTrue(html.contains("onSelectionChange:"), "Must wire onSelectionChange for search/clear/collapse selection");
        assertTrue(html.contains("view.setSelection("), "Must update GraphView selection via setSelection");
        assertFalse(html.contains("graph-core.css"), "Standalone bundle inlines CSS; must not reference legacy graph-core.css");
        assertFalse(html.contains("nodes: {}, edges: {}"), "Must not emit invalid legacy fallback schema");
        assertFalse(html.contains("innerHTML"), "Error handler must use safe DOM APIs instead of innerHTML");
    }

    @Test
    void toHtmlGeneratesUniqueContainerIdsAcrossConsecutiveCalls() throws IOException {
        GlobalGraph graph = new GlobalGraph();
        Path bundlePath = PGV.resolveBundlePath();
        assertTrue(Files.isRegularFile(bundlePath));

        String html1 = PGV.toHtml(graph);
        String html2 = PGV.toHtml(graph);

        String id1 = extractContainerId(html1);
        String id2 = extractContainerId(html2);
        assertNotEquals(id1, id2, "Consecutive toHtml() calls must produce unique container IDs");
    }

    @Test
    void resolveBundlePathHonorsOverridesAndFailsClearlyWhenMissing(@TempDir Path tempDir) throws IOException {
        Path fakeBundle = tempDir.resolve("custom-bundle.js");
        Files.writeString(fakeBundle, "var pgv = {};", StandardCharsets.UTF_8);

        assertEquals(fakeBundle, PGV.resolveBundlePath(fakeBundle.toString(), null, List.of()));
        assertEquals(fakeBundle, PGV.resolveBundlePath(null, fakeBundle.toString(), List.of()));
        assertEquals(fakeBundle, PGV.resolveBundlePath(null, null, List.of(fakeBundle.toString())));

        IOException missingProp = assertThrows(
            IOException.class,
            () -> PGV.resolveBundlePath(tempDir.resolve("missing.js").toString(), null, List.of(fakeBundle.toString()))
        );
        assertTrue(missingProp.getMessage().contains(PGV.BUNDLE_JS_PROPERTY));

        IOException missingAll = assertThrows(
            IOException.class,
            () -> PGV.resolveBundlePath(null, null, List.of(tempDir.resolve("nope.js").toString()))
        );
        assertTrue(missingAll.getMessage().contains("build:standalone"));
    }

    @Test
    void invokeDisplayClassSupportsBothVarargsAndStrictSignatures() throws Exception {
        VarargsDisplayStub.lastHtml = null;
        VarargsDisplayStub.lastMimes = null;
        PGV.invokeDisplayClass(VarargsDisplayStub.class.getName(), "<div>ok</div>");
        assertEquals("<div>ok</div>", VarargsDisplayStub.lastHtml);
        assertArrayEquals(new String[]{"text/html"}, VarargsDisplayStub.lastMimes);

        StrictDisplayStub.lastHtml = null;
        StrictDisplayStub.lastMime = null;
        PGV.invokeDisplayClass(StrictDisplayStub.class.getName(), "<div>strict</div>");
        assertEquals("<div>strict</div>", StrictDisplayStub.lastHtml);
        assertEquals("text/html", StrictDisplayStub.lastMime);
    }

    public static class VarargsDisplayStub {
        static Object lastHtml;
        static String[] lastMimes;

        public static void display(Object obj, String... mimetypes) {
            lastHtml = obj;
            lastMimes = mimetypes;
        }
    }

    public static class StrictDisplayStub {
        static Object lastHtml;
        static String lastMime;

        public static void display(Object obj, String mimetype) {
            lastHtml = obj;
            lastMime = mimetype;
        }
    }

    // -------------------------------------------------------------------------
    // End-to-End Java -> PGV Standalone Bundle -> JSDOM Verification
    // -------------------------------------------------------------------------

    @Test
    void endToEndGeneratedHtmlRendersAndHandlesSelectionInPgvStandaloneBundle(@TempDir Path tempDir) throws Exception {
        Path pgvRoot = Paths.get("../pgv").toAbsolutePath().normalize();
        Path bundlePath = pgvRoot.resolve("dist/standalone/pgv-bundle.js");
        Path jsdomDir = pgvRoot.resolve("node_modules/jsdom");
        assumeTrue(Files.isRegularFile(bundlePath), "Standalone pgv-bundle.js must be built for E2E JSDOM test");
        assumeTrue(Files.isDirectory(jsdomDir), "pgv node_modules/jsdom must be installed for E2E JSDOM test");

        String jsBundle = Files.readString(bundlePath, StandardCharsets.UTF_8);

        // 1. Rich XCSG graph with compound containment, call edge, and all AttributeValue types
        GlobalGraph richGraph = new GlobalGraph();
        Node parent = richGraph.factory().createNode();
        Node childA = richGraph.factory().createNode();
        Node childB = richGraph.factory().createNode();
        richGraph.addNode(parent);
        richGraph.addNode(childA);
        richGraph.addNode(childB);

        parent.tags().add("XCSG.File");
        parent.attributes().put("XCSG.name", "xinu.c");

        childA.tags().add("XCSG.Function");
        childA.attributes().put("XCSG.name", "freebuf");
        childA.attributes().put("line", 104);
        childA.attributes().put("weight", 1.5);
        childA.attributes().put("exported", true);
        childA.attributes().put("digest", new byte[]{10, 20, 30});

        childB.tags().add("XCSG.Function");
        childB.attributes().put("label", "getmem");

        Edge containsA = richGraph.factory().createEdge(parent, childA);
        containsA.tags().add("XCSG.Contains");
        richGraph.addEdge(containsA);

        Edge containsB = richGraph.factory().createEdge(parent, childB);
        containsB.tags().add("XCSG.Contains");
        richGraph.addEdge(containsB);

        Edge callEdge = richGraph.factory().createEdge(childA, childB);
        callEdge.tags().add("XCSG.Call");
        callEdge.attributes().put("callSite", 120);
        richGraph.addEdge(callEdge);

        // 2. Secondary independent graph for multi-instance isolation check
        GlobalGraph secondaryGraph = new GlobalGraph();
        Node secondaryNode = secondaryGraph.factory().createNode();
        secondaryGraph.addNode(secondaryNode);
        secondaryNode.attributes().put("XCSG.name", "helper");

        // 3. Custom schema graph
        GlobalGraph customGraph = new GlobalGraph();
        Node customParent = customGraph.factory().createNode();
        Node customChild = customGraph.factory().createNode();
        customGraph.addNode(customParent);
        customGraph.addNode(customChild);
        customParent.attributes().put("displayTitle", "Custom Container Title");
        customChild.attributes().put("displayTitle", "Custom Child");
        Edge customContains = customGraph.factory().createEdge(customParent, customChild);
        customContains.tags().add("custom.owns");
        customGraph.addEdge(customContains);
        PGV.Schema customSchema = new PGV.Schema(List.of("custom.owns"), List.of("displayTitle"));

        // 4. XSS / script-breakout graph
        GlobalGraph xssGraph = new GlobalGraph();
        Node xssNode = xssGraph.factory().createNode();
        xssGraph.addNode(xssNode);
        xssNode.attributes().put("XCSG.name", "</script><img src=x onerror=\"window.__pgvXssTriggered=true\">");

        String richContainerId = "pgv-rich-cell";
        String secondaryContainerId = "pgv-secondary-cell";
        String customContainerId = "pgv-custom-cell";
        String xssContainerId = "pgv-xss-cell";

        String fixturesJson = "{"
            + "\"richJson\":" + quoteJson(PGV.toJson(richGraph)) + ","
            + "\"richHtml\":" + quoteJson(PGV.toHtml(richGraph, PGV.Schema.XCSG, jsBundle, richContainerId)) + ","
            + "\"richContainerId\":" + quoteJson(richContainerId) + ","
            + "\"parentNodeId\":" + quoteJson(String.valueOf(parent.id())) + ","
            + "\"childANodeId\":" + quoteJson(String.valueOf(childA.id())) + ","
            + "\"childBNodeId\":" + quoteJson(String.valueOf(childB.id())) + ","
            + "\"callEdgeId\":" + quoteJson(String.valueOf(callEdge.id())) + ","
            + "\"secondaryHtml\":" + quoteJson(PGV.toHtml(secondaryGraph, PGV.Schema.XCSG, jsBundle, secondaryContainerId)) + ","
            + "\"secondaryContainerId\":" + quoteJson(secondaryContainerId) + ","
            + "\"secondaryNodeId\":" + quoteJson(String.valueOf(secondaryNode.id())) + ","
            + "\"customSchemaJson\":" + quoteJson(PGV.toJson(customGraph, customSchema)) + ","
            + "\"customSchemaHtml\":" + quoteJson(PGV.toHtml(customGraph, customSchema, jsBundle, customContainerId)) + ","
            + "\"customSchemaContainerId\":" + quoteJson(customContainerId) + ","
            + "\"customParentId\":" + quoteJson(String.valueOf(customParent.id())) + ","
            + "\"xssJson\":" + quoteJson(PGV.toJson(xssGraph)) + ","
            + "\"xssHtml\":" + quoteJson(PGV.toHtml(xssGraph, PGV.Schema.XCSG, jsBundle, xssContainerId)) + ","
            + "\"xssContainerId\":" + quoteJson(xssContainerId) + ","
            + "\"xssNodeId\":" + quoteJson(String.valueOf(xssNode.id()))
            + "}";

        Path fixturesFile = tempDir.resolve("fixtures.json");
        Files.writeString(fixturesFile, fixturesJson, StandardCharsets.UTF_8);

        Path verifierScript = Paths.get("src/test/resources/verify-notebook-html.mjs").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(verifierScript), "Missing verifier script: " + verifierScript);

        Process process = new ProcessBuilder("node", verifierScript.toString(), fixturesFile.toString(), pgvRoot.toString())
            .redirectErrorStream(true)
            .start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        assertEquals(0, exitCode, "JSDOM verification failed:\n" + output);
        assertTrue(output.contains("All PGV notebook schema, rendering, selection, multi-instance, and XSS checks passed."));
    }

    private static String extractContainerId(String html) {
        int start = html.indexOf("id=\"");
        assertTrue(start >= 0, "HTML must contain container id attribute");
        int end = html.indexOf('"', start + 4);
        assertTrue(end > start + 4);
        return html.substring(start + 4, end);
    }

    private static String quoteJson(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
