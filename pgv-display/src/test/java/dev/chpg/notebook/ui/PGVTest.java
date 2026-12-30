package dev.chpg.notebook.ui;

import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;
import dev.chpg.pg.io.DirectGraphBufferReader;
import dev.chpg.pg.io.DirectGraphBufferWriter;
import dev.chpg.pg.multiverse.ephemeral.EphemeralGraph;
import dev.chpg.pg.multiverse.universe.Universe;
import dev.chpg.pg.multiverse.universe.UniverseGraph;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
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

    @Test
    void toJsonSupportsEmptySchemaAndNullSchemaFallback() {
        GlobalGraph graph = new GlobalGraph();

        assertEquals(
            "{\"schemaVersion\":1,\"schema\":{},\"nodes\":[],\"edges\":[]}",
            PGV.toJson(graph, PGV.Schema.EMPTY)
        );
        assertEquals(PGV.toJson(graph, PGV.Schema.XCSG), PGV.toJson(graph, null));
    }

    @Test
    void toJsonAndToHtmlRejectNullGraphAndBlankContainerId() {
        GlobalGraph graph = new GlobalGraph();

        assertThrows(NullPointerException.class, () -> PGV.toJson(null));
        assertThrows(NullPointerException.class, () -> PGV.toHtml(null));
        assertThrows(NullPointerException.class, () -> PGV.toHtml(graph, PGV.Schema.XCSG, null, "pgv-1"));
        assertThrows(IllegalArgumentException.class, () -> PGV.toHtml(graph, PGV.Schema.XCSG, "var pgv={};", "   "));
    }

    @Test
    void toJsonHandlesSelfLoopEdges() {
        GlobalGraph graph = new GlobalGraph();
        Node recursive = graph.factory().createNode();
        graph.addNode(recursive);
        recursive.attributes().put("XCSG.name", "factorial");

        Edge selfCall = graph.factory().createEdge(recursive, recursive);
        selfCall.tags().add("XCSG.Call");
        graph.addEdge(selfCall);

        String json = PGV.toJson(graph);
        String id = String.valueOf(recursive.id());
        assertTrue(json.contains("\"source\":\"" + id + "\",\"target\":\"" + id + "\""));
    }

    @Test
    void toJsonIncludesMissingEdgeEndpointsDefensively() {
        GlobalGraph fullGraph = new GlobalGraph();
        Node from = fullGraph.factory().createNode();
        Node to = fullGraph.factory().createNode();
        fullGraph.addNode(from);
        fullGraph.addNode(to);
        from.attributes().put("XCSG.name", "caller");
        to.attributes().put("XCSG.name", "callee");
        Edge edge = fullGraph.factory().createEdge(from, to);
        edge.tags().add("XCSG.Call");
        fullGraph.addEdge(edge);

        GlobalGraph emptyNodesGraph = new GlobalGraph();
        Graph edgesOnlyView = (Graph) Proxy.newProxyInstance(
            Graph.class.getClassLoader(),
            new Class<?>[]{Graph.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "nodes" -> emptyNodesGraph.nodes();
                case "edges" -> fullGraph.edges();
                default -> throw new UnsupportedOperationException(method.getName());
            }
        );

        String json = PGV.toJson(edgesOnlyView);
        assertTrue(json.contains("\"XCSG.name\":\"caller\""));
        assertTrue(json.contains("\"XCSG.name\":\"callee\""));
        assertTrue(json.contains("\"source\":\"" + from.id() + "\",\"target\":\"" + to.id() + "\""));
    }

    @Test
    void directGraphBufferRoundTripFeedsIntoPgvToJson(@TempDir Path tempDir) throws IOException {
        GlobalGraph original = new GlobalGraph();
        Node file = original.factory().createNode();
        Node fn = original.factory().createNode();
        original.addNode(file);
        original.addNode(fn);
        file.tags().add("XCSG.File");
        file.attributes().put("XCSG.name", "main.c");
        fn.tags().add("XCSG.Function");
        fn.attributes().put("XCSG.name", "freebuf");
        fn.attributes().put("line", 42);
        Edge contains = original.factory().createEdge(file, fn);
        contains.tags().add("XCSG.Contains");
        original.addEdge(contains);

        Path dgbFile = tempDir.resolve("sample.dgb");
        try (FileChannel out = FileChannel.open(dgbFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            DirectGraphBufferWriter.write(original, out);
        }

        GlobalGraph reloaded = new GlobalGraph();
        try (FileChannel in = FileChannel.open(dgbFile, StandardOpenOption.READ)) {
            DirectGraphBufferReader.read(in, reloaded, reloaded.factory(), reloaded.factory());
        }

        String json = PGV.toJson(reloaded);
        assertTrue(json.contains("\"XCSG.name\":\"main.c\""));
        assertTrue(json.contains("\"XCSG.name\":\"freebuf\""));
        assertTrue(json.contains("\"line\":{\"integer\":42}"));
        assertTrue(json.contains("\"XCSG.Contains\""));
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
        assertTrue(html.contains("role=\"region\""), "Container must expose an accessible region role");
        assertTrue(html.contains("clamp(320px, 60dvh, 600px)"), "Container must use responsive dynamic viewport height");
        assertTrue(html.contains("controlsCollapsed: isCompactViewport"), "Must auto-collapse controls on compact/mobile viewports");
        assertTrue(html.contains("data-pgv-jupyter-reset"), "Must inject idempotent Jupyter OutputArea dl/dt/dd CSS reset");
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
        boolean isCi = "true".equalsIgnoreCase(System.getenv("CI"));
        if (isCi) {
            assertTrue(Files.isRegularFile(bundlePath), "Standalone pgv-bundle.js must be built in CI for E2E JSDOM test");
            assertTrue(Files.isDirectory(jsdomDir), "pgv node_modules/jsdom must be installed in CI for E2E JSDOM test");
        } else {
            assumeTrue(Files.isRegularFile(bundlePath), "Standalone pgv-bundle.js must be built for E2E JSDOM test");
            assumeTrue(Files.isDirectory(jsdomDir), "pgv node_modules/jsdom must be installed for E2E JSDOM test");
        }

        String jsBundle = Files.readString(bundlePath, StandardCharsets.UTF_8);
        String fixturesJson = PGVTestFixtures.buildFixturesJson(jsBundle);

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
}
