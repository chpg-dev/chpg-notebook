package dev.chpg.notebook.ui;

import dev.chpg.pg.api.AttributeMap;
import dev.chpg.pg.api.AttributeValue;
import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Graph;
import dev.chpg.pg.api.Node;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bridge for rendering {@link Graph} instances inline inside Jupyter / IJava notebooks
 * using the {@code @pgv/graph-core} standalone bundle.
 */
public class PGV {

    /** Wire-format schema version expected by {@code @pgv/graph-core} (Draft 2020-12 v1). */
    public static final int SCHEMA_VERSION = 1;

    /** JavaScript {@code Number.MAX_SAFE_INTEGER} (2^53 - 1). */
    static final long JS_MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    /** JavaScript {@code Number.MIN_SAFE_INTEGER} (-(2^53 - 1)). */
    static final long JS_MIN_SAFE_INTEGER = -9_007_199_254_740_991L;

    /** System property override for locating {@code pgv-bundle.js}. */
    public static final String BUNDLE_JS_PROPERTY = "pgv.bundle.js";

    /** Environment variable override for locating {@code pgv-bundle.js}. */
    public static final String BUNDLE_JS_ENV = "PGV_BUNDLE_JS";

    private static final Pattern CLOSING_SCRIPT_TAG = Pattern.compile("</script", Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_SOURCE_MAP = Pattern.compile("\\R?//#\\s*sourceMappingURL=[^\\r\\n]*\\s*$");

    private static final List<String> DEFAULT_BUNDLE_CANDIDATES = List.of(
        "pgv/dist/standalone/pgv-bundle.js",
        "../pgv/dist/standalone/pgv-bundle.js",
        "/home/jovyan/work/pgv/dist/standalone/pgv-bundle.js",
        "/home/jovyan/pgv/dist/standalone/pgv-bundle.js",
        "/app/pgv/dist/standalone/pgv-bundle.js"
    );

    /**
     * Presentation semantics schema matching {@code @pgv/graph-core}'s {@code GraphSchema}.
     *
     * @param containment         edge tags representing parent-to-child containment relationships
     * @param nodeTitleAttributes ordered node attribute keys inspected when resolving a node's display title
     */
    public record Schema(List<String> containment, List<String> nodeTitleAttributes) {

        /**
         * Built-in Atlas / XCSG schema preset matching {@code @pgv/graph-core}'s {@code XCSG_SCHEMA}.
         */
        public static final Schema XCSG = new Schema(
            List.of("XCSG.Contains"),
            List.of("XCSG.name", "label", "name")
        );

        /**
         * Empty domain-agnostic schema using {@code @pgv/graph-core}'s default title fallback ({@code label}, {@code name}, {@code id}).
         */
        public static final Schema EMPTY = new Schema(List.of(), List.of());

        public Schema {
            containment = sanitizeNonBlankList(containment, "containment");
            nodeTitleAttributes = sanitizeNonBlankList(nodeTitleAttributes, "nodeTitleAttributes");
        }

        private static List<String> sanitizeNonBlankList(List<String> items, String fieldName) {
            if (items == null || items.isEmpty()) {
                return List.of();
            }
            List<String> copy = new ArrayList<>(items.size());
            for (String item : items) {
                if (item == null || item.isBlank()) {
                    throw new IllegalArgumentException("Schema " + fieldName + " entries must be non-blank strings.");
                }
                copy.add(item);
            }
            return List.copyOf(copy);
        }
    }

    // -------------------------------------------------------------------------
    // 1. Public Visualization Entrypoints
    // -------------------------------------------------------------------------

    /**
     * Renders the given graph inline in an IJava notebook using the default {@link Schema#XCSG} schema.
     *
     * @param graph the graph to display
     */
    public static void show(Graph graph) {
        show(graph, Schema.XCSG);
    }

    /**
     * Renders the given graph inline in an IJava notebook using the specified presentation schema.
     *
     * @param graph  the graph to display
     * @param schema the presentation schema (defaults to {@link Schema#XCSG} if {@code null})
     */
    public static void show(Graph graph, Schema schema) {
        Objects.requireNonNull(graph, "graph must not be null");
        try {
            String directHtml = toHtml(graph, schema);
            invokeIJavaDisplay(directHtml);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to render PGV graph", e);
        }
    }

    // -------------------------------------------------------------------------
    // 2. Wire-Format v1 Serialization (Draft 2020-12 graph-snapshot.schema.json)
    // -------------------------------------------------------------------------

    /**
     * Serializes a {@link Graph} into {@code @pgv/graph-core} v1 {@code GraphSnapshotJson}
     * using {@link Schema#XCSG}.
     *
     * @param graph the graph to serialize
     * @return JSON string conforming to {@code pgv/schemas/graph-snapshot.schema.json}
     */
    public static String toJson(Graph graph) {
        return toJson(graph, Schema.XCSG);
    }

    /**
     * Serializes a {@link Graph} into {@code @pgv/graph-core} v1 {@code GraphSnapshotJson}.
     *
     * @param graph  the graph to serialize
     * @param schema the presentation schema (defaults to {@link Schema#XCSG} if {@code null})
     * @return JSON string conforming to {@code pgv/schemas/graph-snapshot.schema.json}
     */
    public static String toJson(Graph graph, Schema schema) {
        Objects.requireNonNull(graph, "graph must not be null");
        Schema effectiveSchema = schema != null ? schema : Schema.XCSG;

        // Collect all nodes, defensively including any edge endpoints missing from graph.nodes()
        // so pgv's referential integrity invariant is always satisfied.
        Map<Integer, Node> nodesById = new LinkedHashMap<>();
        for (Node node : graph.nodes()) {
            if (node != null) {
                nodesById.putIfAbsent(node.id(), node);
            }
        }

        Map<Integer, Edge> edgesById = new LinkedHashMap<>();
        for (Edge edge : graph.edges()) {
            if (edge == null) {
                continue;
            }
            Node from = edge.from();
            Node to = edge.to();
            if (from != null) {
                nodesById.putIfAbsent(from.id(), from);
            }
            if (to != null) {
                nodesById.putIfAbsent(to.id(), to);
            }
            edgesById.putIfAbsent(edge.id(), edge);
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"schemaVersion\":").append(SCHEMA_VERSION);

        sb.append(",\"schema\":{");
        boolean firstSchemaField = true;
        if (!effectiveSchema.containment().isEmpty()) {
            sb.append("\"containment\":");
            appendStringArray(sb, effectiveSchema.containment());
            firstSchemaField = false;
        }
        if (!effectiveSchema.nodeTitleAttributes().isEmpty()) {
            if (!firstSchemaField) {
                sb.append(',');
            }
            sb.append("\"nodeTitleAttributes\":");
            appendStringArray(sb, effectiveSchema.nodeTitleAttributes());
        }
        sb.append('}');

        sb.append(",\"nodes\":[");
        boolean firstNode = true;
        for (Node node : nodesById.values()) {
            if (!firstNode) {
                sb.append(',');
            }
            firstNode = false;
            appendNode(sb, node);
        }
        sb.append(']');

        sb.append(",\"edges\":[");
        boolean firstEdge = true;
        for (Edge edge : edgesById.values()) {
            if (!firstEdge) {
                sb.append(',');
            }
            firstEdge = false;
            appendEdge(sb, edge);
        }
        sb.append("]}");

        return sb.toString();
    }

    /**
     * Converts a {@link AttributeValue} into its {@code @pgv/graph-core} wire representation.
     *
     * <ul>
     *   <li>{@code StringValue} -&gt; plain JSON string</li>
     *   <li>{@code BooleanValue} -&gt; plain JSON boolean</li>
     *   <li>{@code IntegerValue} -&gt; {@code {"integer": <int>}}</li>
     *   <li>{@code LongValue} -&gt; {@code {"integer": <long>}} when within JavaScript's safe integer range
     *       {@code [-(2^53 - 1), 2^53 - 1]}, otherwise decimal {@code String} to preserve 64-bit precision</li>
     *   <li>{@code DoubleValue} -&gt; {@code {"float": <double>}} when finite, otherwise {@code String}
     *       (e.g. {@code "NaN"}, {@code "Infinity"})</li>
     *   <li>{@code ByteArrayValue} -&gt; {@code {"bytes": "<base64>"}}</li>
     * </ul>
     */
    static Object encodeAttributeValue(AttributeValue attrVal) {
        if (attrVal == null) {
            return null;
        }
        if (attrVal instanceof AttributeValue.StringValue s) {
            return s.value();
        } else if (attrVal instanceof AttributeValue.BooleanValue b) {
            return b.value();
        } else if (attrVal instanceof AttributeValue.IntegerValue i) {
            return Map.of("integer", i.value());
        } else if (attrVal instanceof AttributeValue.LongValue l) {
            long val = l.value();
            if (val >= JS_MIN_SAFE_INTEGER && val <= JS_MAX_SAFE_INTEGER) {
                return Map.of("integer", val);
            }
            return Long.toString(val);
        } else if (attrVal instanceof AttributeValue.DoubleValue d) {
            double val = d.value();
            if (Double.isFinite(val)) {
                return Map.of("float", val);
            }
            return Double.toString(val);
        } else if (attrVal instanceof AttributeValue.ByteArrayValue bytes) {
            return Map.of("bytes", Base64.getEncoder().encodeToString(bytes.value()));
        } else {
            throw new IllegalArgumentException("Unsupported AttributeValue type: " + attrVal.getClass().getName());
        }
    }

    // -------------------------------------------------------------------------
    // 3. HTML Generation & Bundle Resolution
    // -------------------------------------------------------------------------

    /**
     * Generates a self-contained HTML snippet for rendering the graph with {@link Schema#XCSG}.
     *
     * @param graph the graph to render
     * @return self-contained HTML snippet suitable for Jupyter {@code text/html} display
     * @throws IOException if the standalone {@code pgv-bundle.js} cannot be located or read
     */
    public static String toHtml(Graph graph) throws IOException {
        return toHtml(graph, Schema.XCSG);
    }

    /**
     * Generates a self-contained HTML snippet for rendering the graph with the specified schema.
     *
     * @param graph  the graph to render
     * @param schema the presentation schema (defaults to {@link Schema#XCSG} if {@code null})
     * @return self-contained HTML snippet suitable for Jupyter {@code text/html} display
     * @throws IOException if the standalone {@code pgv-bundle.js} cannot be located or read
     */
    public static String toHtml(Graph graph, Schema schema) throws IOException {
        Objects.requireNonNull(graph, "graph must not be null");
        Path bundlePath = resolveBundlePath();
        String jsBundle = Files.readString(bundlePath, StandardCharsets.UTF_8);
        String containerId = "pgv-viz-" + UUID.randomUUID();
        return toHtml(graph, schema, jsBundle, containerId);
    }

    static String toHtml(Graph graph, Schema schema, String jsBundle, String containerId) {
        Objects.requireNonNull(graph, "graph must not be null");
        Objects.requireNonNull(jsBundle, "jsBundle must not be null");
        if (containerId == null || containerId.isBlank()) {
            throw new IllegalArgumentException("containerId must be a non-blank string.");
        }

        String jsonPayload = toJson(graph, schema);
        String safeJsonPayload = escapeJsonForHtmlScript(jsonPayload);
        String safeJsBundle = sanitizeBundleForInlineScript(jsBundle);
        String safeContainerId = escapeJsonStringLiteral(containerId);
        String safeHtmlContainerId = escapeHtmlAttribute(containerId);

        // Standalone @pgv/graph-core bundle (dist/standalone/pgv-bundle.js) inlines base CSS
        // and exposes window.pgv (including GraphView, createGraphSnapshot, XCSG_SCHEMA, injectStyles).
        return """
            <div id="__HTML_CONTAINER_ID__" class="pgv-notebook-container" role="region" aria-label="Interactive graph visualization" style="width: 100%; max-width: 100%; height: clamp(320px, 60vh, 600px); height: clamp(320px, 60dvh, 600px); min-height: 280px; border: 1px solid var(--jp-border-color1, #ccc); border-radius: 8px; resize: vertical; overflow: hidden; box-sizing: border-box;"></div>
            <script>
            if (typeof window.pgv === "undefined") {
            __JS_BUNDLE__
            }
            </script>
            <script>
            (() => {
                const container = document.getElementById(__JS_CONTAINER_ID__);
                if (!container) return;
                try {
                    if (typeof window.pgv === "undefined") {
                        throw new Error("PGV standalone bundle did not initialize window.pgv.");
                    }
                    const rootNode = typeof container.getRootNode === "function" ? container.getRootNode() : document;
                    const styleHost = typeof ShadowRoot !== "undefined" && rootNode instanceof ShadowRoot ? rootNode : document;
                    if (typeof pgv.injectStyles === "function") {
                        pgv.injectStyles(styleHost);
                    }
                    if (!styleHost.querySelector("style[data-pgv-jupyter-reset]")) {
                        const resetStyle = document.createElement("style");
                        resetStyle.setAttribute("data-pgv-jupyter-reset", "true");
                        resetStyle.textContent =
                            ".jp-OutputArea-output .pgv-notebook-container dl.pgv-node-attributes," +
                            ".pgv-notebook-container dl.pgv-node-attributes {" +
                                "display: grid; width: auto; overflow: visible; padding: 0; margin: 4px 0 0;" +
                            "}" +
                            ".jp-OutputArea-output .pgv-notebook-container dl.pgv-node-attributes dt," +
                            ".pgv-notebook-container dl.pgv-node-attributes dt {" +
                                "display: block; float: none; width: auto; font-weight: normal; padding: 0; margin: 0;" +
                            "}" +
                            ".jp-OutputArea-output .pgv-notebook-container dl.pgv-node-attributes dd," +
                            ".pgv-notebook-container dl.pgv-node-attributes dd {" +
                                "display: block; float: none; width: auto; padding: 0; margin: 0;" +
                            "}";
                        if (styleHost instanceof Document) {
                            (styleHost.head || styleHost.documentElement).appendChild(resetStyle);
                        } else {
                            styleHost.appendChild(resetStyle);
                        }
                    }

                    const payload = __JSON_PAYLOAD__;
                    const schema = payload.schema ?? pgv.XCSG_SCHEMA;
                    const graphSnapshot = pgv.createGraphSnapshot(payload);

                    const isCompactViewport = (container.clientWidth > 0 && container.clientWidth < 640)
                        || (typeof window.matchMedia === "function" && window.matchMedia("(max-width: 640px)").matches);

                    let currentSelection = { nodes: new Set(), edges: new Set() };
                    let view = null;

                    const applySelection = (nextSelection) => {
                        currentSelection = {
                            nodes: new Set(nextSelection && nextSelection.nodes ? nextSelection.nodes : []),
                            edges: new Set(nextSelection && nextSelection.edges ? nextSelection.edges : [])
                        };
                        if (view) {
                            view.setSelection(currentSelection);
                        }
                    };

                    view = new pgv.GraphView(container, schema, {
                        layoutOptions: { nodeWidth: 240, nodeHeight: 94, layerSpacing: 152, nodeSpacing: 290, margin: 36 },
                        selection: currentSelection,
                        usePanZoom: true,
                        useThemeToggle: true,
                        controlsCollapsed: isCompactViewport,
                        onNodeClick: (nodeId) => {
                            const nodes = new Set(currentSelection.nodes);
                            if (nodes.has(nodeId)) {
                                nodes.delete(nodeId);
                            } else {
                                nodes.add(nodeId);
                            }
                            applySelection({ nodes, edges: currentSelection.edges });
                        },
                        onEdgeClick: (edgeId) => {
                            const edges = new Set(currentSelection.edges);
                            if (edges.has(edgeId)) {
                                edges.delete(edgeId);
                            } else {
                                edges.add(edgeId);
                            }
                            applySelection({ nodes: currentSelection.nodes, edges });
                        },
                        onSelectionChange: (selection) => {
                            applySelection(selection);
                        }
                    });

                    view.setGraph(graphSnapshot);
                } catch (err) {
                    container.replaceChildren();
                    const errorBox = document.createElement("div");
                    errorBox.style.color = "red";
                    errorBox.style.padding = "20px";
                    const heading = document.createElement("h3");
                    heading.textContent = "Visualizer Crash:";
                    const message = document.createElement("p");
                    message.textContent = err && err.message ? String(err.message) : String(err);
                    errorBox.appendChild(heading);
                    errorBox.appendChild(message);
                    if (err && err.stack) {
                        const stack = document.createElement("pre");
                        stack.textContent = String(err.stack);
                        errorBox.appendChild(stack);
                    }
                    container.appendChild(errorBox);
                }
            })();
            </script>
            """
            .replace("__HTML_CONTAINER_ID__", safeHtmlContainerId)
            .replace("__JS_CONTAINER_ID__", safeContainerId)
            .replace("__JS_BUNDLE__", safeJsBundle)
            .replace("__JSON_PAYLOAD__", safeJsonPayload);
    }

    /**
     * Resolves the standalone {@code pgv-bundle.js} path using:
     * <ol>
     *   <li>System property {@value #BUNDLE_JS_PROPERTY}</li>
     *   <li>Environment variable {@value #BUNDLE_JS_ENV}</li>
     *   <li>Standard repository-relative and container paths</li>
     * </ol>
     */
    static Path resolveBundlePath() throws IOException {
        return resolveBundlePath(
            System.getProperty(BUNDLE_JS_PROPERTY),
            System.getenv(BUNDLE_JS_ENV),
            DEFAULT_BUNDLE_CANDIDATES
        );
    }

    static Path resolveBundlePath(String propertyOverride, String envOverride, List<String> candidates) throws IOException {
        List<Path> checked = new ArrayList<>();

        if (propertyOverride != null && !propertyOverride.isBlank()) {
            Path p = Paths.get(propertyOverride);
            checked.add(p);
            if (Files.isRegularFile(p)) {
                return p;
            }
            throw new IOException("PGV bundle specified by system property '" + BUNDLE_JS_PROPERTY + "' not found: " + p.toAbsolutePath());
        }

        if (envOverride != null && !envOverride.isBlank()) {
            Path p = Paths.get(envOverride);
            checked.add(p);
            if (Files.isRegularFile(p)) {
                return p;
            }
            throw new IOException("PGV bundle specified by environment variable '" + BUNDLE_JS_ENV + "' not found: " + p.toAbsolutePath());
        }

        for (String candidate : candidates) {
            Path p = Paths.get(candidate);
            checked.add(p);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }

        throw new IOException(
            "Could not locate standalone PGV bundle (pgv-bundle.js). Checked: " + checked
                + ". Run './postBuild' or 'pnpm run build:standalone' in the pgv directory, "
                + "or set -D" + BUNDLE_JS_PROPERTY + "=/path/to/pgv-bundle.js."
        );
    }

    /**
     * Escapes a JSON string so it is safe to embed directly inside an HTML {@code <script>} element.
     * Mirrors {@code @pgv/graph-core}'s {@code serializeJsonForHtml()} helper.
     */
    static String escapeJsonForHtmlScript(String json) {
        StringBuilder sb = new StringBuilder(json.length() + 16);
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            switch (c) {
                case '<' -> sb.append("\\u003c");
                case '>' -> sb.append("\\u003e");
                case '&' -> sb.append("\\u0026");
                case '\u2028' -> sb.append("\\u2028");
                case '\u2029' -> sb.append("\\u2029");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    static String sanitizeBundleForInlineScript(String jsBundle) {
        String withoutSourceMap = TRAILING_SOURCE_MAP.matcher(jsBundle).replaceFirst("");
        return CLOSING_SCRIPT_TAG.matcher(withoutSourceMap).replaceAll("<\\\\/script");
    }

    // -------------------------------------------------------------------------
    // 4. Internal JSON Serialization & Reflection Helpers
    // -------------------------------------------------------------------------

    private static void appendNode(StringBuilder sb, Node node) {
        sb.append("{\"id\":");
        appendJsonString(sb, String.valueOf(node.id()));

        List<String> tags = collectValidTags(node.tags());
        if (!tags.isEmpty()) {
            sb.append(",\"tags\":");
            appendStringArray(sb, tags);
        }

        Map<String, Object> attrs = encodeAttributes(node.attributes());
        if (!attrs.isEmpty()) {
            sb.append(",\"attributes\":");
            appendAttributesObject(sb, attrs);
        }
        sb.append('}');
    }

    private static void appendEdge(StringBuilder sb, Edge edge) {
        sb.append("{\"id\":");
        appendJsonString(sb, String.valueOf(edge.id()));
        sb.append(",\"source\":");
        appendJsonString(sb, String.valueOf(edge.from().id()));
        sb.append(",\"target\":");
        appendJsonString(sb, String.valueOf(edge.to().id()));

        List<String> tags = collectValidTags(edge.tags());
        if (!tags.isEmpty()) {
            sb.append(",\"tags\":");
            appendStringArray(sb, tags);
        }

        Map<String, Object> attrs = encodeAttributes(edge.attributes());
        if (!attrs.isEmpty()) {
            sb.append(",\"attributes\":");
            appendAttributesObject(sb, attrs);
        }
        sb.append('}');
    }

    private static List<String> collectValidTags(Iterable<String> rawTags) {
        if (rawTags == null) {
            return Collections.emptyList();
        }
        Set<String> valid = new LinkedHashSet<>();
        for (String tag : rawTags) {
            if (tag != null && !tag.isBlank()) {
                valid.add(tag);
            }
        }
        return valid.isEmpty() ? Collections.emptyList() : new ArrayList<>(valid);
    }

    private static Map<String, Object> encodeAttributes(AttributeMap attributeMap) {
        if (attributeMap == null || attributeMap.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Object> encoded = new LinkedHashMap<>();
        for (Map.Entry<String, AttributeValue> entry : attributeMap.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                continue;
            }
            Object value = encodeAttributeValue(entry.getValue());
            if (value != null) {
                encoded.put(key, value);
            }
        }
        return encoded;
    }

    private static void appendAttributesObject(StringBuilder sb, Map<String, Object> attributes) {
        sb.append('{');
        boolean first = true;
        for (Map.Entry<String, Object> entry : attributes.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            appendJsonString(sb, entry.getKey());
            sb.append(':');
            appendJsonValue(sb, entry.getValue());
        }
        sb.append('}');
    }

    private static void appendJsonValue(StringBuilder sb, Object value) {
        if (value instanceof String s) {
            appendJsonString(sb, s);
        } else if (value instanceof Boolean || value instanceof Integer || value instanceof Long || value instanceof Double) {
            sb.append(value);
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getValue() == null) {
                    continue;
                }
                if (!first) {
                    sb.append(',');
                }
                first = false;
                appendJsonString(sb, String.valueOf(entry.getKey()));
                sb.append(':');
                appendJsonValue(sb, entry.getValue());
            }
            sb.append('}');
        } else {
            appendJsonString(sb, String.valueOf(value));
        }
    }

    private static void appendStringArray(StringBuilder sb, List<String> items) {
        sb.append('[');
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, items.get(i));
        }
        sb.append(']');
    }

    private static String escapeJsonStringLiteral(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
        appendJsonString(sb, s);
        return escapeJsonForHtmlScript(sb.toString());
    }

    private static String escapeHtmlAttribute(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void appendJsonString(StringBuilder sb, String s) {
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
    }

    static void invokeIJavaDisplay(String html) throws Exception {
        invokeDisplayClass("io.github.spencerpark.ijava.runtime.Display", html);
    }

    static void invokeDisplayClass(String displayClassName, String html) throws Exception {
        Class<?> displayClass = Class.forName(displayClassName);
        try {
            Method displayVarargs = displayClass.getMethod("display", Object.class, String[].class);
            displayVarargs.invoke(null, html, new String[]{"text/html"});
        } catch (NoSuchMethodException e) {
            Method displayStrict = displayClass.getMethod("display", Object.class, String.class);
            displayStrict.invoke(null, html, "text/html");
        }
    }
}
