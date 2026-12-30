package dev.chpg.notebook.ui;

import dev.chpg.pg.api.Edge;
import dev.chpg.pg.api.Node;
import dev.chpg.pg.global.GlobalGraph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Shared fixture builder used by both JSDOM ({@link PGVTest}) and Playwright
 * browser integration tests ({@code scripts/test-browser.mjs}).
 */
public final class PGVTestFixtures {

    private PGVTestFixtures() {}

    public static String buildFixturesJson(String jsBundle) {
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
        childA.attributes().put("XCSG.sourceCorrespondence", "[f:/Xinu/sys/freebuf.c,l:12,o:339+7]");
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

        return "{"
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
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("Usage: PGVTestFixtures <output-fixtures.json>");
            System.exit(2);
        }
        Path bundlePath = PGV.resolveBundlePath();
        String jsBundle = Files.readString(bundlePath, StandardCharsets.UTF_8);
        Path outputPath = Path.of(args[0]).toAbsolutePath().normalize();
        if (outputPath.getParent() != null) {
            Files.createDirectories(outputPath.getParent());
        }
        Files.writeString(outputPath, buildFixturesJson(jsBundle), StandardCharsets.UTF_8);
        System.out.println("Wrote PGV browser test fixtures to " + outputPath);
    }

    static String quoteJson(String s) {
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
