package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.CjDirection;
import com.graphinout.base.cj.document.ICjDocument;
import com.graphinout.base.cj.document.ICjEdge;
import com.graphinout.base.cj.document.ICjEndpoint;
import com.graphinout.base.cj.document.ICjGraph;
import com.graphinout.base.cj.document.ICjLabelEntry;
import com.graphinout.base.cj.document.ICjNode;
import com.graphinout.base.cj.stream.CjStream2CjWriter;
import com.graphinout.base.cj.stream.ICjStream;
import com.graphinout.base.cj.writer.CjWriter2CjDocumentWriter;
import com.graphinout.base.gio.GioFileFormat;
import com.graphinout.base.gio.GioWriter;
import com.graphinout.base.output.OutputSink;
import com.graphinout.foundation.pure.json.document.IJsonValue;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Writes an {@link ICjDocument} as a PlantUML class diagram (the inverse of {@link PlantUmlReader}). Each node becomes a
 * type declaration (kind from {@code uml:kind}), each edge a relationship whose arrow is derived from {@code uml:rel}.
 *
 * <p>Each top-level CJ graph is written as its own {@code @startuml .. @enduml} block, so a document with several
 * top-level graphs survives the round-trip as several diagram blocks. Sub-graphs become {@code package id { .. }}
 * blocks. Generic (non-UML) node data is written as {@code key = value} member lines and arbitrary edge types as a
 * {@code <<type>>} stereotype on the relationship, both of which the reader parses back into the CJ model.
 */
public class PlantUmlWriter implements GioWriter {

    /** uml:kind (LeafType name) -> PlantUML keyword. */
    private static final Map<String, String> KIND_KEYWORD = Map.ofEntries(
            Map.entry("CLASS", "class"), Map.entry("INTERFACE", "interface"),
            Map.entry("ABSTRACT_CLASS", "abstract class"), Map.entry("ENUM", "enum"),
            Map.entry("ANNOTATION", "annotation"), Map.entry("PROTOCOL", "protocol"), Map.entry("STRUCT", "struct"),
            Map.entry("EXCEPTION", "exception"), Map.entry("ENTITY", "entity"), Map.entry("OBJECT", "object"),
            Map.entry("MAP", "map"), Map.entry("DATACLASS", "dataclass"), Map.entry("RECORD", "record"),
            Map.entry("METACLASS", "metaclass"), Map.entry("STEREOTYPE", "stereotype"), Map.entry("CIRCLE", "circle"),
            Map.entry("STATE_CHOICE", "diamond"));

    /** UML relationship type -> {leftGlyph (source end), base line, rightGlyph (target end)}. The base line is solid
     * (`--`) or dashed (`..`); a {@code style} (dotted/bold) overrides it, and a {@code nav} adds open arrow heads. */
    private static final Map<String, String[]> REL_PARTS = Map.ofEntries(
            Map.entry("association", new String[]{"", "--", ""}),
            Map.entry("dependency", new String[]{"", "..", ""}),
            Map.entry("generalization", new String[]{"", "--", "|>"}),
            Map.entry("realization", new String[]{"", "..", "|>"}),
            Map.entry("composition", new String[]{"*", "--", ""}),
            Map.entry("aggregation", new String[]{"o", "--", ""}),
            Map.entry("crowfoot", new String[]{"", "--", "{"}),
            Map.entry("nested", new String[]{"", "--", "+"}),
            Map.entry("not-navigable", new String[]{"", "--", "x"}));

    /** UML relationships whose orientation is fixed (decoration end is meaningful): they are inherently directed and a
     * coexisting open arrow is extra navigability. The rest (association/dependency) take their direction from the edge. */
    private static final java.util.Set<String> DECORATED = java.util.Set.of(
            "generalization", "realization", "composition", "aggregation", "crowfoot", "nested", "not-navigable");

    /** The package shapes PlantUML has a keyword for: {@code frame X { ... }}. */
    private static final java.util.Set<String> SHAPE_KEYWORDS = java.util.Set.of("action", "actor", "agent",
            "artifact", "boundary", "card", "cloud", "collections", "component", "control", "database", "file",
            "folder", "frame", "hexagon", "node", "person", "process", "queue", "rectangle", "stack", "storage");

    /** Data keys that the writer/reader handle specially and must not be re-emitted as generic members. */
    private static final java.util.Set<String> RESERVED_KEYS = java.util.Set.of("uml:kind", "uml:members",
            PlantUmlReader.PROP_STEREOTYPE, PlantUmlReader.PROP_GENERIC);

    /** Declarations sorted, except that a map with a linked row ({@code UK *-> London}) comes last: PlantUML wants
     * the row's target declared before it. */
    private static final java.util.Comparator<String> DECLARATION_ORDER = java.util.Comparator
            .comparing((String line) -> line.startsWith("map ") && line.contains(" *-> "))
            .thenComparing(java.util.Comparator.naturalOrder());

    /**
     * What rendering one diagram needs beyond a node itself: the linked rows of each map, and the plain alias of each
     * node whose id PlantUML cannot write where it is needed, and the classes declared late (see renderTopGraph).
     */
    private record Names(Map<String, List<String>> mapRowLinks, Map<String, String> aliases, java.util.Set<String> late,
                         Map<String, String> local) {

        /** How the node is referred to: by its alias, else by its id (quoted when not plain). */
        String ref(String id) {
            String alias = aliases.get(id);
            return alias != null ? alias : PlantUmlWriter.ref(id);
        }

        /** How the node is declared: {@code "Label" as Alias}, {@code "Label" as Id}, or its id alone. */
        String decl(String id, @Nullable String label) {
            String alias = aliases.get(id);
            if (alias != null) {
                return quoted(escapeNewlines(label != null ? label : id)) + " as " + alias;
            }
            // where the dots of names are package paths, a node is declared by its name in its block
            String name = local.getOrDefault(id, id);
            if (label != null && !label.equals(lastSegment(id)) && isPlain(name)) {
                return quoted(escapeNewlines(label)) + " as " + name;
            }
            // PlantUML drops one pair of enclosing brackets of a declared name (`class "[X]"` is X): write one more
            return name.matches("^[\\[(].*[\\])]$") ? quoted("[" + name + "]") : PlantUmlWriter.ref(name);
        }
    }

    @Override
    public ICjStream createCjStream(OutputSink outputSink) {
        CjWriter2CjDocumentWriter cjWriter2CjDocumentWriter = new CjWriter2CjDocumentWriter(cjDoc -> {
            try {
                outputSink.write(toPlantUml(cjDoc));
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        return new CjStream2CjWriter(cjWriter2CjDocumentWriter, true);
    }

    @Override
    public GioFileFormat fileFormat() {
        return PlantUmlReader.FORMAT;
    }

    public static String toPlantUml(ICjDocument cjDoc) {
        // Render each top-level graph as its own @startuml..@enduml block, so multiple graphs per document survive.
        StringBuilder sb = new StringBuilder();
        List<ICjGraph> graphs = cjDoc.graphs().toList();
        if (graphs.isEmpty()) {
            return "@startuml\n@enduml\n";
        }
        for (ICjGraph graph : graphs) {
            sb.append(renderTopGraph(graph));
        }
        return sb.toString();
    }

    /** Render one top-level CJ graph as a single {@code @startuml .. @enduml} block. */
    private static String renderTopGraph(ICjGraph graph) {
        // Collect and sort so output is deterministic (PlantUML's parse order is not stable across regenerations).
        // A map's linked row `UK *-> London` is an edge from the map's port UK: it is written inside the map
        Map<String, List<String>> mapRowLinks = new java.util.HashMap<>();
        Map<String, String> aliases = aliases(graph);
        // A dot in a name is a package path to PlantUML. Where every dot in an id is one of the packages it is in
        // (as read from PlantUML), each node is declared by its name in its block, as in the source; else
        // `set separator none` makes a dot part of the name, and each node is declared by its whole id.
        Map<String, String> local = new java.util.HashMap<>();
        boolean paths = localNames(graph, "", "", local) && aliases.values().stream().noneMatch(a -> a.indexOf('.') >= 0);
        Names names = new Names(mapRowLinks, aliases, new java.util.HashSet<>(), paths ? local : Map.of());
        java.util.Set<ICjEdge> asRows = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        Map<String, ICjNode> nodes = new java.util.HashMap<>();
        graph.nodesAll().forEach(n -> nodes.putIfAbsent(n.id(), n));
        edgesRecursive(graph).forEach(e -> {
            String[] st = sourceTarget(e.endpoints().toList());
            ICjEndpoint from = e.endpoints().filter(ep -> st != null && ep.node().equals(st[0])).findFirst().orElse(null);
            ICjNode map = from == null ? null : nodes.get(from.node());
            boolean plainLink = e.edgeType() != null && "association".equals(e.edgeType().type()) && styleProp(e) == null
                    && navProp(e) == null && e.endpoints().count() == 2;
            if (plainLink && from != null && from.port() != null && map != null
                    && "MAP".equals(stringProperty(map.jsonValue(), "uml:kind"))
                    && stringProperty(map.jsonValue(), from.port()) == null) {
                mapRowLinks.computeIfAbsent(map.id(), k -> new ArrayList<>()).add(from.port() + " *-> " + names.ref(st[1]));
                asRows.add(e);
            }
        });

        // A link to port Device of node `input` is `input::Device`; while a class `input::Device` is declared, PlantUML
        // reads that as the class, and as the port only before. As in such a source, the class is then declared later:
        // after the other declarations, and after each link to the port. Only for a class at the top: one in a package
        // is declared in its block.
        java.util.Set<String> topLevel = graph.nodes().map(ICjNode::id).collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> late = names.late();
        edgesRecursive(graph).forEach(e -> e.endpoints().forEach(ep -> {
            String portRef = ep.port() == null ? null : names.ref(ep.node()) + "::" + ep.port();
            if (portRef != null && isPlain(names.ref(ep.node())) && topLevel.contains(portRef)) {
                late.add(portRef);
            }
        }));
        List<String> nodeLines = new ArrayList<>(renderGraph(graph, names));
        nodeLines.sort(DECLARATION_ORDER);
        nodeLines.addAll(topMemberNotes(graph, names));

        // each link with what must be declared before it (classes it names) and after it (classes its ports look like)
        List<LateLink> links = new ArrayList<>();
        edgesRecursive(graph).filter(e -> !asRows.contains(e)).forEach(e -> {
            String line = renderEdge(e, names);
            if (line == null) {
                return;
            }
            java.util.Set<String> before = new java.util.TreeSet<>();
            java.util.Set<String> after = new java.util.TreeSet<>();
            e.endpoints().forEach(ep -> {
                if (ep.port() == null && late.contains(ep.node())) {
                    before.add(ep.node());
                } else if (ep.port() != null && late.contains(names.ref(ep.node()) + "::" + ep.port())) {
                    after.add(names.ref(ep.node()) + "::" + ep.port());
                }
            });
            links.add(new LateLink(line, before, after));
        });
        links.sort(java.util.Comparator.comparing(LateLink::line));

        StringBuilder sb = new StringBuilder();
        sb.append("@startuml\n");
        if (!paths) {
            // Nesting is written out as blocks, so a dot in a name is part of the name, never a package path
            sb.append("set separator none\n");
        }
        // what the diagram as a whole says
        IJsonValue data = graph.jsonValue();
        if ("true".equals(stringProperty(data, "plantuml:allowmixing"))) {
            sb.append("allowmixing\n");
        }
        if ("left-to-right".equals(stringProperty(data, "plantuml:direction"))) {
            sb.append("left to right direction\n");
        }
        String title = stringProperty(data, "plantuml:title");
        if (title != null && title.indexOf('\n') < 0) {
            sb.append("title ").append(title).append('\n');
        }
        nodeLines.forEach(l -> sb.append(l).append('\n'));
        Map<String, ICjNode> topNodes = new java.util.HashMap<>();
        graph.nodes().forEach(n -> topNodes.putIfAbsent(n.id(), n));
        java.util.Set<String> declared = new java.util.HashSet<>();
        java.util.Set<LateLink> written = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (String id : lateOrder(late, links)) {
            writeReadyLinks(sb, links, declared, written);
            sb.append(nodeDecl(topNodes.get(id), names)).append('\n');
            declared.add(id);
        }
        writeReadyLinks(sb, links, declared, written);
        links.stream().filter(l -> !written.contains(l)).forEach(l -> sb.append(l.line()).append('\n')); // a cycle
        sb.append("@enduml\n");
        return sb.toString();
    }

    /**
     * The name each node of {@code graph} is declared by in its block: its id without the path of the packages it is
     * in ({@code path}); an inner class with its outer class ({@code prefix}). {@code false} if a name keeps a dot.
     */
    private static boolean localNames(ICjGraph graph, String path, String prefix, Map<String, String> local) {
        if (graph.graphs().findAny().isPresent()) {
            return false;
        }
        boolean ok = true;
        for (ICjNode n : graph.nodes().toList()) {
            String id = n.id();
            String name = !path.isEmpty() && id.startsWith(path + ".") ? id.substring(path.length() + 1) : id;
            if (name.isEmpty() || name.indexOf('.') >= 0) {
                ok = false;
            }
            local.put(id, prefix + name);
            String inner = path.isEmpty() ? name : path + "." + name;
            boolean isClass = stringProperty(n.jsonValue(), "uml:kind") != null;
            for (ICjGraph content : n.graphs().toList()) {
                ok &= localNames(content, inner, isClass ? prefix + name + "." : "", local);
            }
        }
        return ok;
    }

    /** A link line, with the late classes to declare before it and after it. */
    private record LateLink(String line, java.util.Set<String> before, java.util.Set<String> after) {}

    /** Write the links not yet written whose classes are all declared, and whose look-alike classes are not yet. */
    private static void writeReadyLinks(StringBuilder sb, List<LateLink> links, java.util.Set<String> declared,
                                        java.util.Set<LateLink> written) {
        for (LateLink link : links) {
            if (!written.contains(link) && declared.containsAll(link.before())
                    && link.after().stream().noneMatch(declared::contains)) {
                sb.append(link.line()).append('\n');
                written.add(link);
            }
        }
    }

    /**
     * The late classes in an order that lets each link come after the classes it names and before those its ports
     * look like (sorted where free). On a cycle, the rest follow sorted, and a link of it reads otherwise.
     */
    private static List<String> lateOrder(java.util.Set<String> late, List<LateLink> links) {
        Map<String, java.util.Set<String>> mustFollow = new java.util.HashMap<>();
        for (LateLink link : links) {
            for (String after : link.after()) {
                mustFollow.computeIfAbsent(after, k -> new java.util.HashSet<>()).addAll(link.before());
            }
        }
        List<String> order = new ArrayList<>();
        java.util.Set<String> left = new java.util.TreeSet<>(late);
        while (!left.isEmpty()) {
            String next = left.stream().filter(id -> order.containsAll(mustFollow.getOrDefault(id, java.util.Set.of())))
                    .findFirst().orElse(left.iterator().next());
            order.add(next);
            left.remove(next);
        }
        return order;
    }

    /**
     * A plain alias for each node whose id needs quotes where PlantUML takes none: one with a display name of its own
     * ({@code class "Label" as Id} takes no quoted id), a note ({@code note as Id}), and an end or the class of an
     * association class ({@code (A, B) .. C}). The node then reads back with the alias as its id.
     */
    private static Map<String, String> aliases(ICjGraph graph) {
        java.util.Set<String> needQuotes = new java.util.TreeSet<>();
        Map<String, ICjNode> nodes = new java.util.LinkedHashMap<>();
        graph.nodesAll().forEach(n -> nodes.putIfAbsent(n.id(), n));
        nodes.values().forEach(n -> {
            String label = firstLabel(n.labelEntries());
            boolean ownLabel = label != null && !label.equals(lastSegment(n.id())) && !escapeNewlines(label).equals(n.id());
            boolean note = n.types().anyMatch(t -> PlantUmlReader.NOTE_TYPE.equals(t.type()));
            if (!isPlain(n.id()) && (ownLabel || note)) {
                needQuotes.add(n.id());
            }
        });
        edgesRecursive(graph).filter(e -> e.endpoints().count() == 3).forEach(e -> e.endpoints()
                .filter(ep -> !isPlain(ep.node())).forEach(ep -> needQuotes.add(ep.node())));
        Map<String, String> aliases = new java.util.HashMap<>();
        java.util.Set<String> taken = new java.util.HashSet<>(nodes.keySet());
        for (String id : needQuotes) {
            String base = id.replaceAll("[^\\p{L}\\p{N}_.$]", "_");
            String alias = base;
            for (int i = 2; taken.contains(alias); i++) {
                alias = base + "_" + i;
            }
            taken.add(alias);
            aliases.put(id, alias);
        }
        return aliases;
    }

    /** All edges of a graph including those inside its sub-graphs and packages (edges reference node ids globally). */
    private static java.util.stream.Stream<ICjEdge> edgesRecursive(ICjGraph graph) {
        return java.util.stream.Stream.concat(graph.edges(),
                graph.graphsNestedNonRecursive().flatMap(PlantUmlWriter::edgesRecursive));
    }

    private static @Nullable String renderEdge(ICjEdge e, Names names) {
        List<ICjEndpoint> endpoints = e.endpoints().toList();
        if (endpoints.size() == 3) {
            // `(A, B) .. C`: an association A, B with C as its association class
            List<ICjEndpoint> ends = endpoints.stream()
                    .filter(ep -> !PlantUmlReader.ASSOCIATION_CLASS.equals(ep.type())).toList();
            if (ends.size() == 2) {
                String associationClass = endpoints.stream()
                        .filter(ep -> PlantUmlReader.ASSOCIATION_CLASS.equals(ep.type())).findFirst().orElseThrow().node();
                return associationClass(e, ends.get(0).node(), ends.get(1).node(), associationClass, names);
            }
        }
        String[] st = sourceTarget(endpoints);
        if (st == null) {
            return null;
        }
        String type = e.edgeType() != null ? e.edgeType().type() : null;
        String label = firstLabel(e.labelEntries());

        // The UML kind is the edge type itself for an unlabeled edge; otherwise it rides as the `line` property and
        // the type is the relation name (the colon label). Unknown ⇒ default association.
        String kind;
        String colon;
        if (type != null && REL_PARTS.containsKey(type) && lineProp(e) == null) {
            kind = type;
            colon = null;
        } else {
            String lineMeta = lineProp(e);
            kind = (lineMeta != null && REL_PARTS.containsKey(lineMeta)) ? lineMeta : "association";
            colon = (type != null && !type.isBlank()) ? type : label;
        }

        boolean directed = endpoints.stream().anyMatch(ICjEndpoint::isDirected);
        String style = styleProp(e);
        String arrow = PlantUmlReader.STYLE_LOLLIPOP.equals(style) ? "-()"  // provided interface
                : PlantUmlReader.STYLE_SOCKET.equals(style) ? "-("           // required interface
                : arrowFor(kind, navProp(e), style, directed);
        arrow = decorated(arrow, edgeProperty(e, "plantuml:decor-from"), edgeProperty(e, "plantuml:decor-to"),
                "true".equals(edgeProperty(e, "plantuml:dashed")));
        if ("true".equals(edgeProperty(e, "plantuml:hidden"))) {
            arrow = hidden(arrow); // only for the layout
        }
        String cardFrom = edgeProperty(e, PlantUmlReader.PROP_CARD_FROM);
        String cardTo = edgeProperty(e, PlantUmlReader.PROP_CARD_TO);
        StringBuilder out = new StringBuilder(endpointRef(endpoints, st[0], true, names)).append(' ');
        if (cardFrom != null) {
            out.append('"').append(cardFrom).append("\" ");
        }
        out.append(arrow).append(' ');
        if (cardTo != null) {
            out.append('"').append(cardTo).append("\" ");
        }
        out.append(endpointRef(endpoints, st[1], false, names));
        if (colon != null && !colon.isEmpty()) {
            boolean asStereotype = "true".equals(edgeProperty(e, "plantuml:label-stereotype"));
            out.append(" : ").append(asStereotype ? "<<" + escapeNewlines(colon) + ">>" : escapeNewlines(colon));
        }
        return out.toString();
    }

    /** The glyphs of the end decorations, at the first end and at the second (PlantUML's {@code LinkDecor}). */
    private static final Map<String, String[]> DECOR_GLYPHS = Map.ofEntries(
            Map.entry("CIRCLE_CROWFOOT", new String[]{"}o", "o{"}), Map.entry("CIRCLE_LINE", new String[]{"|o", "o|"}),
            Map.entry("DOUBLE_LINE", new String[]{"||", "||"}), Map.entry("LINE_CROWFOOT", new String[]{"}|", "|{"}),
            Map.entry("ARROW_TRIANGLE", new String[]{"<<", ">>"}), Map.entry("CIRCLE_CONNECT", new String[]{"0)", "(0"}),
            Map.entry("CIRCLE", new String[]{"0", "0"}), Map.entry("CIRCLE_FILL", new String[]{"@", "@"}),
            Map.entry("SQUARE", new String[]{"#", "#"}), Map.entry("REDEFINES", new String[]{"<||", "||>"}),
            Map.entry("DEFINEDBY", new String[]{"<|:", ":|>"}), Map.entry("HALF_ARROW_UP", new String[]{"\\\\", "\\\\"}),
            Map.entry("HALF_ARROW_DOWN", new String[]{"//", "//"}), Map.entry("EXTENDS", new String[]{"<|", "|>"}),
            Map.entry("COMPOSITION", new String[]{"*", "*"}), Map.entry("AGGREGATION", new String[]{"o", "o"}),
            Map.entry("ARROW", new String[]{"<", ">"}), Map.entry("CROWFOOT", new String[]{"}", "{"}),
            Map.entry("PLUS", new String[]{"+", "+"}), Map.entry("NOT_NAVIGABLE", new String[]{"x", "x"}),
            Map.entry("PARENTHESIS", new String[]{")", "("}));

    /**
     * The arrow with the end decorations UML has no name for ({@code ||--o{}), and dashed where its kind is solid.
     */
    private static String decorated(String arrow, @Nullable String from, @Nullable String to, boolean dashed) {
        int first = -1;
        int last = -1;
        for (int i = 0; i < arrow.length(); i++) {
            char c = arrow.charAt(i);
            if (c == '-' || c == '.') {
                if (first < 0) {
                    first = i;
                }
                last = i;
            }
        }
        if (first < 0) {
            return arrow;
        }
        String left = arrow.substring(0, first);
        String line = arrow.substring(first, last + 1);
        String right = arrow.substring(last + 1);
        String[] fromGlyphs = from == null ? null : DECOR_GLYPHS.get(from);
        String[] toGlyphs = to == null ? null : DECOR_GLYPHS.get(to);
        if (fromGlyphs != null) {
            left = fromGlyphs[0];
        }
        if (toGlyphs != null) {
            right = toGlyphs[1];
        }
        if (dashed && line.charAt(0) == '-') {
            line = "." + line.substring(1, line.length() - 1) + (line.length() > 1 ? "." : "");
        }
        return left + line + right;
    }

    /**
     * {@code (a, b) .. c}, after the link {@code a -- b} where it had cardinalities, end shapes, a label or another
     * line: PlantUML moves an existing link between a and b into the association.
     */
    private static String associationClass(ICjEdge e, String end1, String end2, String c, Names names) {
        String a = edgeProperty(e, "plantuml:couple-a");
        String b = edgeProperty(e, "plantuml:couple-b");
        if (a == null || b == null || !(a.equals(end1) && b.equals(end2) || a.equals(end2) && b.equals(end1))) {
            a = end1; // CJ endpoints are unordered: they come sorted
            b = end2;
        }
        // PlantUML has no quoted form inside `( , )`: such an end has a plain alias (see aliases())
        String couple = "(" + names.ref(a) + ", " + names.ref(b) + ")";
        StringBuilder out = new StringBuilder();
        String cardA = edgeProperty(e, "plantuml:couple-card-a");
        String cardB = edgeProperty(e, "plantuml:couple-card-b");
        String decorA = edgeProperty(e, "plantuml:couple-decor-a");
        String decorB = edgeProperty(e, "plantuml:couple-decor-b");
        String coupleLabel = edgeProperty(e, "plantuml:couple-label");
        String coupleLine = edgeProperty(e, "plantuml:couple-line");
        if (cardA != null || cardB != null || decorA != null || decorB != null || coupleLabel != null || coupleLine != null) {
            out.append(names.ref(a)).append(' ');
            if (cardA != null) {
                out.append('"').append(cardA).append("\" ");
            }
            out.append(glyph(decorA, 0)).append(lineGlyph(coupleLine, "--")).append(glyph(decorB, 1)).append(' ');
            if (cardB != null) {
                out.append('"').append(cardB).append("\" ");
            }
            out.append(names.ref(b));
            if (coupleLabel != null) {
                out.append(" : ").append(escapeNewlines(coupleLabel));
            }
            out.append('\n');
        }
        String line = lineGlyph(edgeProperty(e, "plantuml:class-line"), "..");
        String atPoint = edgeProperty(e, "plantuml:class-decor-point");
        String atClass = edgeProperty(e, "plantuml:class-decor-class");
        String card = edgeProperty(e, "plantuml:class-card");
        String cardText = card == null ? "" : "\"" + card + "\" ";
        if ("true".equals(edgeProperty(e, "plantuml:class-first"))) {
            out.append(names.ref(c)).append(' ').append(cardText).append(glyph(atClass, 0)).append(line)
                    .append(glyph(atPoint, 1)).append(' ').append(couple);
        } else {
            out.append(couple).append(' ').append(glyph(atPoint, 0)).append(line).append(glyph(atClass, 1)).append(' ')
                    .append(cardText).append(names.ref(c));
        }
        String label = edgeProperty(e, "plantuml:class-label");
        if (label != null) {
            out.append(" : ").append(escapeNewlines(label));
        }
        return out.toString();
    }

    /** The glyph of an end decoration at the first end ({@code 0}) or the second ({@code 1}); empty for none. */
    private static String glyph(@Nullable String decoration, int end) {
        String[] glyphs = decoration == null ? null : DECOR_GLYPHS.get(decoration);
        return glyphs == null ? "" : glyphs[end];
    }

    private static String lineGlyph(@Nullable String line, String otherwise) {
        if (line == null) {
            return otherwise;
        }
        return switch (line) {
            case "DASHED" -> "..";
            case "DOTTED" -> "-[dotted]-";
            case "BOLD" -> "==";
            default -> "--";
        };
    }

    /** The arrow with the line option {@code hidden}: {@code --> } is {@code -[hidden]->}. */
    private static String hidden(String arrow) {
        int open = arrow.indexOf('[');
        if (open >= 0) {
            return arrow.substring(0, open + 1) + "hidden," + arrow.substring(open + 1);
        }
        for (int i = 0; i + 1 < arrow.length(); i++) {
            char c = arrow.charAt(i);
            if ((c == '-' || c == '.') && arrow.charAt(i + 1) == c) {
                return arrow.substring(0, i + 1) + "[hidden]" + arrow.substring(i + 1);
            }
        }
        return arrow;
    }

    /**
     * The PlantUML arrow for a UML relationship. {@code association}/{@code dependency} take their direction from the
     * edge (or the {@code nav} marker {@code undirected}/{@code both}); the decorated kinds are inherently directed and
     * a {@code nav} of {@code to}/{@code from}/{@code both} adds extra open arrow heads. A {@code style} of {@code
     * dotted}/{@code bold} overrides the line rendering.
     */
    private static String arrowFor(String kind, @Nullable String nav, @Nullable String style, boolean directed) {
        String[] parts = REL_PARTS.getOrDefault(kind, REL_PARTS.get("association"));
        String left = parts[0];
        String line = (style != null) ? "-[" + style + "]-" : parts[1];
        String right = parts[2];
        if (DECORATED.contains(kind)) {
            // inherently directed; nav adds an extra navigability arrow head
            if ("to".equals(nav) || "both".equals(nav)) right = right + ">";
            if ("from".equals(nav) || "both".equals(nav)) left = "<" + left;
            return left + line + right;
        }
        // plain association/dependency: the direction IS the edge's; default directed unless marked otherwise
        String dir = nav != null ? nav : (directed ? "to" : "undirected");
        if ("both".equals(dir)) return "<" + line + ">";
        if ("undirected".equals(dir)) return line;
        return line + ">"; // directed
    }

    /**
     * Render a graph's direct nodes as declarations, and as {@code package <id> { ... }} blocks both a node that holds
     * a graph (how the reader models a package) and a sub-graph (sorted).
     */
    private static List<String> renderGraph(ICjGraph graph, Names names) {
        List<String> lines = new ArrayList<>();
        graph.nodes().filter(n -> !names.late().contains(n.id())).forEach(n -> {
            List<ICjGraph> content = n.graphs().toList();
            if (content.isEmpty()) {
                lines.add(nodeDecl(n, names));
            } else if (stringProperty(n.jsonValue(), "uml:kind") != null) {
                // a class with inner classes: PlantUML declares no class inside a class, so they go beside it
                lines.add(nodeDecl(n, names));
                content.forEach(g -> lines.addAll(renderGraph(g, names)));
            } else {
                lines.add(packageBlock(packageHead(n, names), content, names));
            }
        });
        graph.graphs().forEach(sub -> lines.add(packageBlock("package " + names.decl(sub.id(), null), List.of(sub), names)));
        lines.sort(DECLARATION_ORDER);
        return lines;
    }

    private static String packageHead(ICjNode n, Names names) {
        String id = n.id();
        String label = firstLabel(n.labelEntries());
        String style = stringProperty(n.jsonValue(), PlantUmlReader.PROP_PACKAGE_STYLE);
        if ("package".equals(style)) {
            // the package shape (a folder): `package X <<s>> as X` is how PlantUML reads it with a stereotype too
            String alias = names.aliases().get(id);
            String name = alias != null ? alias : names.local().getOrDefault(id, id);
            if (isPlain(name)) {
                String display = label == null ? name : isPlain(label) ? label : quoted(escapeNewlines(label));
                return "package " + display + stereotypesOf(n) + " as " + name;
            }
        }
        // a shape goes by its keyword (`frame X {`): as a stereotype beside another it would be one more stereotype
        boolean keyword = style != null && SHAPE_KEYWORDS.contains(style);
        StringBuilder head = new StringBuilder(keyword ? style + " " : "package ");
        head.append(names.decl(id, label));
        if (style != null && !style.isEmpty() && !keyword) {
            head.append(" <<").append(Character.toUpperCase(style.charAt(0))).append(style.substring(1)).append(">>");
        }
        String stereotypes = stringProperty(n.jsonValue(), PlantUmlReader.PROP_STEREOTYPE);
        if (stereotypes != null) {
            for (String stereotype : stereotypes.split(", ")) {
                head.append(" ").append(stereotype(stereotype));
            }
        }
        return head.toString();
    }

    private static String packageBlock(String head, List<ICjGraph> content, Names names) {
        StringBuilder pkg = new StringBuilder(head).append(" {\n");
        List<String> inner = new ArrayList<>();
        content.forEach(g -> inner.addAll(renderGraph(g, names)));
        inner.sort(DECLARATION_ORDER);
        for (String line : inner) {
            for (String part : line.split("\n")) {
                pkg.append(part.isEmpty() ? "" : "  ").append(part).append('\n'); // an empty line stays empty
            }
        }
        return pkg.append('}').toString();
    }

    private static String nodeDecl(ICjNode n, Names names) {
        String id = n.id();
        String label = firstLabel(n.labelEntries());
        List<String> mapRowLinks = names.mapRowLinks().getOrDefault(id, List.of());
        if (n.types().anyMatch(t -> PlantUmlReader.NOTE_TYPE.equals(t.type()))) {
            return "note as " + names.ref(id) + "\n" + (label == null ? "" : label + "\n") + "end note";
        }
        String kind = stringProperty(n.jsonValue(), "uml:kind");
        if ("ASSOCIATION".equals(kind)) {
            return "<> " + names.decl(id, label); // the diamond of an n-ary association
        }
        if ("JSON".equals(kind)) {
            String json = stringProperty(n.jsonValue(), "plantuml:json");
            return "json " + names.decl(id, label) + " " + (json == null ? "{}" : json);
        }
        if ("DESCRIPTION".equals(kind)) {
            // `() X` and the other elements of description diagrams: `component X`, `actor X`, ...
            String symbol = stringProperty(n.jsonValue(), "plantuml:symbol");
            String head = symbol == null || "interface".equals(symbol) ? "()" : symbol;
            return head + " " + names.decl(id, label) + stereotypesOf(n);
        }
        String keyword = kind != null ? KIND_KEYWORD.getOrDefault(kind, "class") : "class";
        StringBuilder head = new StringBuilder(keyword).append(' ').append(names.decl(id, label));
        String generic = stringProperty(n.jsonValue(), PlantUmlReader.PROP_GENERIC);
        String spaced = stringProperty(n.jsonValue(), "plantuml:generic");
        if (generic != null && spaced != null && spaced.strip().equals(generic)) {
            generic = spaced; // the same, with the spaces around it as written
        }
        if (generic != null) {
            head.append('<').append(generic).append('>');
        }
        String stereotypes = stringProperty(n.jsonValue(), PlantUmlReader.PROP_STEREOTYPE);
        if (stereotypes != null) {
            for (String stereotype : stereotypes.split(", ")) {
                head.append(" ").append(stereotype(stereotype));
            }
        }

        List<String> bodyLines = new ArrayList<>();
        // Generic (non-UML) node data becomes `key = value` member lines (parsed back into data on read); in a map
        // it is a row `key => value`.
        IJsonValue json = n.jsonValue();
        String assign = "MAP".equals(kind) ? " => " : " = ";
        if (json != null && json.isObject()) {
            json.asObject().forEach((key, value) -> {
                if (RESERVED_KEYS.contains(key) || key.startsWith("plantuml:")) {
                    return; // presentation is no member
                }
                bodyLines.add(key + assign + scalarString(value));
            });
        }
        bodyLines.addAll(mapRowLinks.stream().sorted().toList());
        // The UML members, structured on read.
        IJsonValue members = json != null && json.isObject() ? json.asObject().get(PlantUmlReader.PROP_MEMBERS) : null;
        if (members != null && members.isArray()) {
            members.asArray().forEach(member -> {
                String memberLine = memberLine(member);
                if (memberLine != null) {
                    bodyLines.add(memberLine);
                }
            });
        }
        StringBuilder block = new StringBuilder(head);
        if (!bodyLines.isEmpty()) {
            block.append(" {\n");
            for (String line : bodyLines) {
                block.append(line).append('\n');
            }
            block.append('}');
        }
        // `note left of A::m`, beside its class: where PlantUML puts a note is where it is written
        IJsonValue notes = json != null && json.isObject() ? json.asObject().get("plantuml:member-notes") : null;
        if (notes != null && notes.isArray()) {
            String owner = names.aliases().getOrDefault(id, names.local().getOrDefault(id, id));
            notes.asArray().forEach(note -> {
                if (!isTrue(note, "top")) {
                    String memberNote = memberNote(note, owner);
                    if (memberNote != null) {
                        block.append('\n').append(memberNote);
                    }
                }
            });
        }
        return block.toString();
    }

    private static String stereotypesOf(ICjNode n) {
        String stereotypes = stringProperty(n.jsonValue(), PlantUmlReader.PROP_STEREOTYPE);
        StringBuilder b = new StringBuilder();
        if (stereotypes != null) {
            for (String stereotype : stereotypes.split(", ")) {
                b.append(" ").append(stereotype(stereotype));
            }
        }
        return b.toString();
    }

    /** One member of {@link PlantUmlReader#PROP_MEMBERS} as a line in the body of a class. */
    private static @Nullable String memberLine(IJsonValue member) {
        if (!member.isObject()) {
            return member.isString() ? member.asString() : null;
        }
        String text = stringProperty(member, "text");
        if (text != null) {
            return text; // as written
        }
        // composed from its parts: as from another format
        String kind = stringProperty(member, "kind");
        if ("separator".equals(kind)) {
            String line = stringProperty(member, "line");
            line = line == null ? "--" : line;
            String title = stringProperty(member, "title");
            return title == null || title.isEmpty() ? line : line + " " + title + " " + line;
        }
        StringBuilder b = new StringBuilder();
        String name = stringProperty(member, "name");
        String parameters = stringProperty(member, "parameters");
        String type = stringProperty(member, "type");
        String body = (name == null ? "" : name)
                + ("method".equals(kind) ? "(" + (parameters == null ? "" : parameters) + ")" : "")
                + (type == null ? "" : " : " + type);
        boolean looksLikeMethod = body.indexOf('(') >= 0;
        if ("field".equals(kind) && looksLikeMethod) {
            b.append("{field} ");
        }
        if (isTrue(member, "static")) {
            b.append("{static} ");
        }
        if (isTrue(member, "abstract")) {
            b.append("{abstract} ");
        }
        String visibility = stringProperty(member, "visibility");
        if (visibility != null) {
            b.append(visibility);
        }
        b.append(body);
        String url = stringProperty(member, "url");
        if (url != null) {
            b.append(" [[").append(url).append("]]");
        }
        return b.toString();
    }

    /** {@code note left of A::m}, with the text, or {@code null}. */
    private static @Nullable String memberNote(IJsonValue note, String owner) {
        String side = stringProperty(note, "side");
        String member = stringProperty(note, "member");
        String text = stringProperty(note, "text");
        if (member == null || text == null) {
            return null;
        }
        return "note " + ("left".equals(side) ? "left" : "right") + " of " + (owner.indexOf(' ') >= 0 ? quoted(owner) : owner)
                + "::" + (member.indexOf(' ') >= 0 ? quoted(member) : member) + "\n" + text + "\nend note";
    }

    /** The notes on members written at the top, while their class is in a package. */
    private static List<String> topMemberNotes(ICjGraph graph, Names names) {
        List<String> lines = new ArrayList<>();
        graph.nodesAll().forEach(n -> {
            IJsonValue json = n.jsonValue();
            IJsonValue notes = json != null && json.isObject() ? json.asObject().get("plantuml:member-notes") : null;
            if (notes != null && notes.isArray()) {
                notes.asArray().forEach(note -> {
                    if (isTrue(note, "top")) {
                        String line = memberNote(note, names.aliases().getOrDefault(n.id(), n.id()));
                        if (line != null) {
                            lines.add(line);
                        }
                    }
                });
            }
        });
        return lines;
    }

    private static boolean isTrue(IJsonValue object, String key) {
        IJsonValue v = object.asObject().get(key);
        return v != null && v.isBoolean() && v.asBoolean();
    }

    /** {@code <<name>>}; with spaces when the name itself starts or ends with an angle bracket ({@code << <&wrench> >>}). */
    private static String stereotype(String name) {
        return (name.startsWith("<") || name.endsWith(">")) ? "<< " + name + " >>" : "<<" + name + ">>";
    }

    /** The node an endpoint names, with its port as PlantUML writes it: {@code Map::row}. */
    private static String endpointRef(List<ICjEndpoint> endpoints, String node, boolean source, Names names) {
        ICjEndpoint ep = endpoints.stream()
                .filter(x -> x.node().equals(node) && (source ? x.direction() != CjDirection.OUT : x.direction() != CjDirection.IN))
                .findFirst().orElse(null);
        String ref = names.ref(node);
        if (ep == null || ep.port() == null) {
            return ref;
        }
        // on a quoted name, the port goes inside the quotes: `"a b::p"`
        return ref.startsWith("\"") ? quoted(node + "::" + ep.port()) : ref + "::" + ep.port();
    }

    /** An id PlantUML takes as written; anything else (a space, a bracket, a dash, …) must be quoted. */
    private static boolean isPlain(String id) {
        return id.matches("[\\p{L}\\p{N}_.$]+");
    }

    /** An id as PlantUML reads it back: as written when plain, else in double quotes ({@code "Browse Page"}). */
    static String ref(String id) {
        return isPlain(id) ? id : quoted(id);
    }

    /** In double quotes, which PlantUML has no escape for: a double quote inside becomes a single one. */
    private static String quoted(String s) {
        return "\"" + s.replace('"', '\'') + "\"";
    }

    /** PlantUML writes a line break inside a label as the two characters {@code \\n}. */
    private static String escapeNewlines(String s) {
        return s.replace("\n", "\\n");
    }

    /** {@code C} for {@code a.b.C}: the reader keeps a qualified id only where the short name is ambiguous, and
     * compares the display name with the short name. */
    private static String lastSegment(String id) {
        int dot = id.lastIndexOf('.');
        return dot < 0 ? id : id.substring(dot + 1);
    }

    private static String scalarString(@Nullable IJsonValue value) {
        if (value == null) {
            return "";
        }
        if (value.isString()) {
            return value.asString();
        }
        return value.toJsonString();
    }

    /** The plain-link line token preserved as the edge's {@code line} property. A PlantUML→ddot→PlantUML round-trip
     * keeps it there: ddot writes edge data as {@code ,, ..line.. …} and reads it back to the same key. */
    private static @Nullable String lineProp(ICjEdge e) {
        return edgeProperty(e, "line");
    }

    /** The navigability ({@code to}|{@code from}|{@code both}) of a decorated relation, from its {@code nav} property. */
    private static @Nullable String navProp(ICjEdge e) {
        return edgeProperty(e, "nav");
    }

    /** The presentation styling ({@code dotted}|{@code bold}) of a relationship, from its {@code style} property. */
    private static @Nullable String styleProp(ICjEdge e) {
        return edgeProperty(e, "style");
    }

    private static @Nullable String edgeProperty(ICjEdge e, String key) {
        return stringProperty(e.data() != null ? e.data().jsonValue() : null, key);
    }

    private static @Nullable String stringProperty(@Nullable IJsonValue json, String key) {
        if (json == null || !json.isObject()) {
            return null;
        }
        // the key as written: resolve() would read `0` (a map row) as an array index
        IJsonValue v = json.asObject().get(key);
        return (v != null && v.isString()) ? v.asString() : null;
    }

    private static @Nullable String firstLabel(List<ICjLabelEntry> labels) {
        if (labels.isEmpty()) {
            return null;
        }
        String value = labels.getFirst().value();
        return (value == null || value.isEmpty()) ? null : value;
    }

    private static String @Nullable [] sourceTarget(List<ICjEndpoint> endpoints) {
        ICjEndpoint in = null, out = null;
        for (ICjEndpoint ep : endpoints) {
            if (ep.direction() == CjDirection.IN && in == null) in = ep;
            else if (ep.direction() == CjDirection.OUT && out == null) out = ep;
        }
        if (in != null && out != null) {
            return new String[]{in.node(), out.node()};
        }
        if (endpoints.size() == 2) {
            return new String[]{endpoints.get(0).node(), endpoints.get(1).node()};
        }
        return null;
    }

}
