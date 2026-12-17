package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.CjDirection;
import com.graphinout.base.cj.document.ICjElementType;
import com.graphinout.base.cj.document.ICjHasDataMutable;
import com.graphinout.base.cj.document.ICjNodeChunkMutable;
import com.graphinout.base.cj.stream.ICjStream;
import com.graphinout.base.gio.GioFileFormat;
import com.graphinout.base.gio.GioReader;
import com.graphinout.base.input.InputSource;
import com.graphinout.base.input.SingleInputSource;
import com.graphinout.foundation.pure.input.ContentError;
import com.graphinout.foundation.pure.input.Location;
import com.graphinout.foundation.pure.json.document.IJsonArrayMutable;
import com.graphinout.foundation.pure.json.document.IJsonFactory;
import com.graphinout.foundation.pure.json.document.IJsonObjectMutable;
import com.graphinout.reader.plantuml.pure.PumlClassParser;
import com.graphinout.reader.plantuml.pure.PumlDiagram;
import com.graphinout.reader.plantuml.pure.PumlEntity;
import com.graphinout.reader.plantuml.pure.PumlLink;
import com.graphinout.reader.plantuml.pure.PumlMember;
import com.graphinout.reader.plantuml.pure.PumlSource;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads PlantUML <b>class diagrams</b> into the Connected JSON model, with graphinout's own parser
 * ({@link PumlClassParser}, preprocessor included); PlantUML itself serves only as the oracle in tests.
 * <ul>
 *     <li>Classes, interfaces, enums, objects, maps, ... become nodes, with a {@code uml:kind} property, an optional
 *     display label, {@code uml:stereotype}, {@code uml:generic} and the members as {@code uml:members}: a list of
 *     objects ({@code kind} field, method or separator; {@code visibility}, {@code static}, {@code abstract},
 *     {@code name}, {@code type}, {@code parameters}, {@code url}; a separator's {@code line} and
 *     {@code title}; and the {@code text} as written).</li>
 *     <li>Notes become nodes of type {@value #NOTE_TYPE}, their text the label.</li>
 *     <li>A package becomes a node that holds a graph of its content, so a relationship can point at it; an inner
 *     class a node in a graph inside its outer class.</li>
 *     <li>Relationships become edges typed with the UML relationship name ({@code association}, {@code dependency},
 *     {@code generalization}, ...), cardinalities as {@code card-from}/{@code card-to}.</li>
 *     <li>All presentation (colors, line options, arrow direction and length, urls, tags, title, skinparams, styles,
 *     hide/show, ...) is kept as {@code plantuml:*} data on the element it belongs to; diagram-wide data on the
 *     graph.</li>
 * </ul>
 * Relationship classification and the source-&gt;target orientation are chosen so that {@link PlantUmlWriter}
 * reproduces an arrow that re-parses to the same model (stable round-trip). Each {@code @startuml .. @enduml} block,
 * and each page of one ({@code newpage}), becomes a top-level CJ graph of its own.
 * <p>
 * The reader never opens a file or URL, nor looks at the environment, because the input says so: {@code !include},
 * {@code %getenv()} and the like are reported, not run.
 */
public class PlantUmlReader implements GioReader {

    public static final String FORMAT_ID = "plantuml";
    public static final GioFileFormat FORMAT = new GioFileFormat(FORMAT_ID, "PlantUML Class Diagram", //
            ".puml", ".plantuml", ".pu", ".iuml");

    /** The CJ node type of a PlantUML note. Notes are nodes too, but not classes: they carry a type instead of a kind. */
    public static final String NOTE_TYPE = "note";

    /** Node data: the class's stereotypes {@code <<a>> <<b>>}, as {@code a, b}. */
    public static final String PROP_STEREOTYPE = "uml:stereotype";
    /** Node data: the class's generic parameters {@code Foo<K,V>}, as {@code K,V}. */
    public static final String PROP_GENERIC = "uml:generic";
    /** Node data: the members of a class, as a list of objects (see the class documentation). */
    public static final String PROP_MEMBERS = "uml:members";
    /** The endpoint type of the association class in {@code (A, B) .. C}: one undirected edge A, B, C, with C so typed. */
    public static final String ASSOCIATION_CLASS = "association-class";
    /** Package data: its drawing style {@code <<Frame>>}, {@code <<Folder>>}, … as {@code frame}, {@code folder}, … */
    public static final String PROP_PACKAGE_STYLE = "uml:package-style";
    /** Edge data {@code style}: a provided interface drawn as a lollipop, {@code Foo -() Bar}; the edge is a
     * realization Foo → Bar. */
    public static final String STYLE_LOLLIPOP = "lollipop";
    /** Edge data {@code style}: a required interface drawn as a socket, {@code Foo -( Bar}; the edge is a dependency
     * Foo → Bar. */
    public static final String STYLE_SOCKET = "socket";
    /** Edge data: the cardinality written at the source / target end, {@code A "1" --> "*" B}. */
    public static final String PROP_CARD_FROM = "card-from";
    public static final String PROP_CARD_TO = "card-to";

    /** A generic node-data member line: {@code key = value} (the encoding {@link PlantUmlWriter} uses for CJ data). */
    private static final Pattern DATA_MEMBER = Pattern.compile("^([A-Za-z_][\\w:.-]*) = (.*)$");

    /** A relationship stereotype label {@code «type»} carrying an arbitrary CJ edge type. */
    private static final Pattern STEREOTYPE = Pattern.compile("^[«<]{1,2}(.*?)[»>]{1,2}$");

    /** The end decorations a UML relationship name stands for. */
    private static final Set<String> PLAIN_DECORS = Set.of("NONE", "ARROW", "EXTENDS", "COMPOSITION", "AGGREGATION",
            "CROWFOOT", "PLUS", "NOT_NAVIGABLE", "PARENTHESIS");

    /** The UML relationship names, as edge types. */
    private static final Set<String> UML_NAMES = Set.of("association", "dependency", "generalization", "realization",
            "composition", "aggregation", "crowfoot", "nested", "not-navigable");

    /** Entities that are no nodes of their own. */
    private static final Set<String> NOT_NODES = Set.of(PumlEntity.LOLLIPOP, PumlEntity.ASSOCIATION_POINT,
            PumlEntity.TIPS);

    private @Nullable Consumer<ContentError> errorHandler;

    @Override
    public GioFileFormat fileFormat() {
        return FORMAT;
    }

    @Override
    public void setContentErrorHandler(Consumer<ContentError> errorHandler) {
        this.errorHandler = errorHandler;
    }

    @Override
    public void read(InputSource inputSource, ICjStream cjStream) throws IOException {
        if (inputSource.isMulti()) {
            throw new IllegalArgumentException("Cannot handle multi-sources");
        }
        SingleInputSource sis = (SingleInputSource) inputSource;
        String content = sis.readContentAsUtf8String();
        if (content.isBlank()) {
            return;
        }
        // Without any `@start…` header, the text is the body of one class diagram: classes are created by the
        // relationships that name them, so a bare set of relationship lines is a class diagram.
        int offset = 0;
        if (!hasStartLine(content)) {
            content = "@startuml\n" + content + "\n@enduml\n";
            offset = 1;
        }
        List<PumlDiagram> diagrams = new ArrayList<>();
        for (List<PumlSource.Line> page : PumlSource.diagrams(content)) {
            PumlDiagram d = PumlClassParser.parse(page);
            for (PumlDiagram.Problem p : d.problems) {
                report(ContentError.ErrorLevel.Warn, p.message + ": " + p.text.strip(), p.line - offset);
            }
            if (d.entities.isEmpty() && d.links.isEmpty()) {
                if (!page.isEmpty()) {
                    report(ContentError.ErrorLevel.Warn, "Skipping a diagram without classes or relationships", -1);
                }
                continue;
            }
            diagrams.add(d);
        }
        if (diagrams.isEmpty()) {
            return;
        }
        cjStream.documentStart(cjStream.createDocumentChunk());
        for (PumlDiagram d : diagrams) {
            new DiagramEmitter(cjStream, d).emit();
        }
        cjStream.documentEnd();
    }

    /** Whether a line of {@code content} starts a diagram: {@code @startuml}, {@code @startjson}, ... */
    private static boolean hasStartLine(String content) {
        for (String line : content.split("\n", -1)) {
            if (line.strip().regionMatches(true, 0, "@start", 0, 6)) {
                return true;
            }
        }
        return false;
    }

    private void report(ContentError.ErrorLevel level, String message, int line) {
        if (errorHandler != null) {
            errorHandler.accept(line > 0 ? ContentError.of(level, message, Location.of(line, 1))
                    : ContentError.of(level, message));
        }
    }

    private void reportWarn(String message) {
        report(ContentError.ErrorLevel.Warn, message, -1);
    }

    /** One diagram (one page of one {@code @startuml} block) as one top-level CJ graph. */
    private final class DiagramEmitter {
        private final ICjStream cjStream;
        private final PumlDiagram d;
        /** The CJ id of each node: leafs and packages. */
        private final Map<PumlEntity, String> ids = new IdentityHashMap<>();
        /** The nodes of each package or class, in order; the key {@code null} is the top. */
        private final Map<@Nullable PumlEntity, List<PumlEntity>> content = new HashMap<>();
        /** The ports of each node: the parts links start or end at. */
        private final Map<PumlEntity, Set<String>> ports = new IdentityHashMap<>();
        /** Notes on members ({@code note left of A::m}), by the entity they note. */
        private final Map<PumlEntity, List<PumlMember>> memberNotes = new IdentityHashMap<>();
        /** The notes on members written at the top, while their class is in a package. */
        private final Set<PumlMember> topNotes = Collections.newSetFromMap(new IdentityHashMap<>());

        DiagramEmitter(ICjStream cjStream, PumlDiagram d) {
            this.cjStream = cjStream;
            this.d = d;
        }

        void emit() {
            // the nodes: leafs (but notes on members, lollipops and association points) and packages
            List<PumlEntity> nodes = new ArrayList<>();
            for (PumlEntity e : d.entities) {
                if (NOT_NODES.contains(e.kind)) {
                    continue;
                }
                nodes.add(e);
            }
            Set<PumlEntity> nodeSet = Collections.newSetFromMap(new IdentityHashMap<>());
            nodeSet.addAll(nodes);
            for (PumlEntity e : nodes) {
                PumlEntity container = e.parent();
                while (container != null && !nodeSet.contains(container)) {
                    container = container.parent();
                }
                content.computeIfAbsent(container, k -> new ArrayList<>()).add(e);
            }
            assignIds(nodes);

            // ports, and the notes on members
            for (PumlLink link : d.links) {
                for (PumlLink.End end : List.of(link.end1, link.end2)) {
                    if (end.port != null && !end.port.isBlank()) {
                        ports.computeIfAbsent(end.entity, k -> new LinkedHashSet<>()).add(end.port.strip());
                    }
                }
                PumlEntity tips = PumlEntity.TIPS.equals(link.end1.entity.kind) ? link.end1.entity
                        : PumlEntity.TIPS.equals(link.end2.entity.kind) ? link.end2.entity : null;
                if (tips != null) {
                    PumlEntity owner = tips == link.end1.entity ? link.end2.entity : link.end1.entity;
                    for (PumlMember tip : tips.members) {
                        memberNotes.computeIfAbsent(owner, k -> new ArrayList<>()).add(tip);
                        if (tips.parent() == null && owner.parent() != null) {
                            topNotes.add(tip);
                        }
                    }
                }
            }

            // the edges
            List<Runnable> edges = new ArrayList<>();
            // `(A, B) .. C`: a point with links to A and B (the halves of the link A-B) and one to C
            Map<PumlEntity, Map<String, PumlLink>> associations = new LinkedHashMap<>();
            for (PumlLink link : d.links) {
                PumlEntity e1 = link.end1.entity;
                PumlEntity e2 = link.end2.entity;
                if (PumlEntity.TIPS.equals(e1.kind) || PumlEntity.TIPS.equals(e2.kind)) {
                    continue; // joins the notes on members, kept as plantuml:member-notes
                }
                if (isLollipop(e1) || isLollipop(e2)) {
                    lollipop(link, edges);
                    continue;
                }
                if (isPoint(e1) || isPoint(e2)) {
                    if (isPoint(e1) && isPoint(e2)) {
                        continue; // two association classes on one association: only layout
                    }
                    PumlEntity point = isPoint(e1) ? e1 : e2;
                    String part = link.data.get(PumlLink.PART);
                    if (part != null) {
                        associations.computeIfAbsent(point, k -> new LinkedHashMap<>()).put(part, link);
                    }
                    continue;
                }
                if (!ids.containsKey(e1) || !ids.containsKey(e2)) {
                    reportWarn("Skipping a relationship to " + (ids.containsKey(e1) ? e2 : e1).kind);
                    continue;
                }
                edges.add(() -> emitEdge(link));
            }

            var graph = cjStream.createGraphChunk();
            graphData(graph);
            cjStream.graphStart(graph);
            emitNodes(null);
            for (Runnable edge : edges) {
                edge.run();
            }
            associations.forEach((point, parts) -> {
                PumlLink end1 = parts.get("end1");
                PumlLink end2 = parts.get("end2");
                PumlLink cls = parts.get("class");
                if (end1 != null && end2 != null && cls != null && ids.containsKey(end1.end1.entity)
                        && ids.containsKey(end2.end2.entity) && ids.containsKey(isPoint(cls.end1.entity) ? cls.end2.entity : cls.end1.entity)) {
                    emitAssociationClass(end1, end2, cls);
                } else {
                    reportWarn("Skipping an association class without two ends and one class");
                }
            });
            cjStream.graphEnd();
        }

        /** The data of the diagram as a whole, on its graph. */
        private void graphData(ICjHasDataMutable graph) {
            d.data.forEach(graph::addProperty);
        }

        /**
         * The CJ id of each node: its short name, as written, while no other node in the diagram has that name;
         * otherwise its qualified name ({@code p1.A}, which PlantUML also accepts as a reference). So two classes
         * {@code A} in packages {@code p1} and {@code p2} keep apart, and the common case stays readable.
         */
        private void assignIds(List<PumlEntity> nodes) {
            Map<String, Integer> count = new HashMap<>();
            for (PumlEntity e : nodes) {
                count.merge(e.name(), 1, Integer::sum);
            }
            for (PumlEntity e : nodes) {
                ids.put(e, count.get(e.name()) > 1 ? e.key() : e.name());
            }
        }

        private void emitNodes(@Nullable PumlEntity container) {
            for (PumlEntity e : content.getOrDefault(container, List.of())) {
                if (e.isPackage()) {
                    emitPackage(e);
                } else {
                    emitLeaf(e);
                }
            }
        }

        private void emitPackage(PumlEntity p) {
            ICjNodeChunkMutable node = cjStream.createNodeChunk();
            node.id(ids.get(p));
            String display = displayText(p.display);
            if (display != null && !display.equals(p.name())) {
                node.addLabelWithoutLanguage(display);
            }
            stereotype(node, p);
            if ("namespace".equals(p.packageStyle)) {
                node.addProperty("plantuml:namespace", "true");
            } else if (p.packageStyle != null) {
                node.addProperty(PROP_PACKAGE_STYLE, p.packageStyle);
            }
            presentation(node, p);
            cjStream.nodeStart(node);
            cjStream.graphStart(cjStream.createGraphChunk());
            emitNodes(p);
            cjStream.graphEnd();
            cjStream.nodeEnd();
        }

        private void emitLeaf(PumlEntity e) {
            ICjNodeChunkMutable node = cjStream.createNodeChunk();
            node.id(ids.get(e));
            List<PumlEntity> inner = content.getOrDefault(e, List.of());
            if (PumlEntity.NOTE.equals(e.kind)) {
                node.addType(ICjElementType.of(NOTE_TYPE));
                String text = displayText(e.display != null ? e.display : e.text);
                if (text != null) {
                    node.addLabelWithoutLanguage(text);
                }
                presentation(node, e);
            } else {
                // A plain `class Foo` carries no kind: CLASS is the default. Other kinds are kept, and so is CLASS on a
                // class with inner classes: it holds a graph, and so would otherwise read as a package.
                if (!PumlEntity.CLASS.equals(e.kind) || !inner.isEmpty()) {
                    node.addProperty("uml:kind", e.kind);
                }
                String display = displayText(e.display);
                if (display != null && !display.equals(e.name())) {
                    node.addLabelWithoutLanguage(display); // an `as` alias, a quoted display name
                }
                if (e.generic != null && !e.generic.isBlank()) {
                    node.addProperty(PROP_GENERIC, e.generic.strip());
                    if (!e.generic.equals(e.generic.strip())) {
                        node.addProperty("plantuml:generic", e.generic); // PlantUML shows the spaces of `A< T >`
                    }
                }
                stereotype(node, e);
                // `map M { k => v }`: a row is node data k: v. A linked row (`k *-> X`, `M::k --> X`) is port k
                e.mapRows.forEach((k, v) -> {
                    if (v != null) {
                        node.addProperty(k, v);
                    }
                });
                for (String port : ports.getOrDefault(e, Set.of())) {
                    node.addPort(p -> p.id(port));
                }
                members(node, e);
                presentation(node, e);
                if (e.json != null) {
                    node.addProperty("plantuml:json", e.json);
                }
                List<PumlMember> notes = memberNotes.get(e);
                if (notes != null) {
                    // `note left of A::m`: each as {side, member, text}
                    IJsonArrayMutable list = IJsonFactory.INSTANCE.createArrayMutable();
                    for (PumlMember tip : notes) {
                        IJsonObjectMutable o = IJsonFactory.INSTANCE.createObjectMutable();
                        o.add("side", tip.type == null ? "right" : tip.type);
                        o.add("member", tip.name);
                        o.add("text", tip.text);
                        if (topNotes.contains(tip)) {
                            o.add("top", true); // written at the top, not in the class's package
                        }
                        list.add(o);
                    }
                    node.dataMutable(data -> data.add("plantuml:member-notes", list));
                }
            }
            cjStream.nodeStart(node);
            if (!inner.isEmpty()) {
                cjStream.graphStart(cjStream.createGraphChunk());
                emitNodes(e);
                cjStream.graphEnd();
            }
            cjStream.nodeEnd();
        }

        /** The members, structured; a member {@code key = value} of no visibility is node data (CJ data as written). */
        private void members(ICjNodeChunkMutable node, PumlEntity e) {
            IJsonArrayMutable list = IJsonFactory.INSTANCE.createArrayMutable();
            boolean shown = false;
            for (PumlMember m : e.members) {
                if (PumlMember.TIP.equals(m.kind)) {
                    continue;
                }
                if (PumlMember.FIELD.equals(m.kind) && m.visibility == null && !m.isStatic && !m.isAbstract
                        && !"ENUM".equals(e.kind)) {
                    Matcher dm = DATA_MEMBER.matcher(m.text.strip());
                    if (dm.matches()) {
                        node.addProperty(dm.group(1), dm.group(2));
                        continue;
                    }
                }
                IJsonObjectMutable o = IJsonFactory.INSTANCE.createObjectMutable();
                o.add("kind", m.kind);
                o.add("text", m.written);
                shown |= !PumlMember.EMPTY.equals(m.kind);
                if (PumlMember.EMPTY.equals(m.kind)) {
                    list.add(o);
                    continue;
                }
                if (PumlMember.SEPARATOR.equals(m.kind)) {
                    o.add("line", m.separatorLine == null ? "--" : m.separatorLine);
                    if (!m.text.isEmpty()) {
                        o.add("title", m.text);
                    }
                } else {
                    if (m.visibility != null) {
                        o.add("visibility", m.visibility);
                    }
                    if (m.isStatic) {
                        o.add("static", true);
                    }
                    if (m.isAbstract) {
                        o.add("abstract", true);
                    }
                    o.add("name", m.name);
                    if (m.parameters != null) {
                        o.add("parameters", m.parameters);
                    }
                    if (m.type != null) {
                        o.add("type", m.type);
                    }
                    if (m.url != null) {
                        o.add("url", m.url);
                    }
                }
                list.add(o);
            }
            if (shown) { // empty lines alone are no members
                node.dataMutable(data -> data.add(PROP_MEMBERS, list));
            }
        }

        /** Colors, line style, url, tags, visibility, and the rest of the entity's {@code plantuml:*} data. */
        private void presentation(ICjHasDataMutable element, PumlEntity e) {
            put(element, "plantuml:color", e.color);
            put(element, "plantuml:line-color", e.lineColor);
            put(element, "plantuml:line-style", e.lineStyle);
            put(element, "plantuml:url", e.url);
            put(element, "plantuml:visibility", e.visibility);
            if (!e.tags.isEmpty()) {
                element.addProperty("plantuml:tags", String.join(" ", e.tags));
            }
            e.data.forEach(element::addProperty);
        }

        private void stereotype(ICjHasDataMutable element, PumlEntity e) {
            if (!e.stereotypes.isEmpty()) {
                element.addProperty(PROP_STEREOTYPE, String.join(", ", e.stereotypes));
            }
        }

        /**
         * {@code Foo -() Bar}: PlantUML makes a nameless circle labelled Bar; we make it a realization Foo → Bar, to a
         * declared node Bar where there is one, else to an implied node of that name.
         */
        private void lollipop(PumlLink link, List<Runnable> edges) {
            PumlEntity lollipop = isLollipop(link.end1.entity) ? link.end1.entity : link.end2.entity;
            PumlEntity type = lollipop == link.end1.entity ? link.end2.entity : link.end1.entity;
            String name = lollipop.display != null ? lollipop.display : lollipop.name();
            if (name.length() > 1 && name.startsWith("\"") && name.endsWith("\"")) {
                name = name.substring(1, name.length() - 1);
            }
            if (!ids.containsKey(type)) {
                return;
            }
            String from = ids.get(type);
            String to = interfaceId(name);
            String label = displayText(link.label);
            edges.add(() -> {
                var edge = cjStream.createEdgeChunk();
                edge.addEndpoint(ep -> ep.node(from).direction(CjDirection.IN));
                edge.addEndpoint(ep -> ep.node(to).direction(CjDirection.OUT));
                edge.edgeType(ICjElementType.of(label != null ? label : "realization"));
                if (label != null) {
                    edge.addProperty("line", "realization");
                }
                edge.addProperty("style", STYLE_LOLLIPOP);
                linkPresentation(edge, link);
                cjStream.edgeStart(edge);
                cjStream.edgeEnd();
            });
        }

        private String interfaceId(String name) {
            String byShortName = null;
            for (Map.Entry<PumlEntity, String> e : ids.entrySet()) {
                if (e.getValue().equals(name)) {
                    return name;
                }
                if (e.getKey().name().equals(name) && !e.getKey().isPackage()) {
                    byShortName = byShortName == null ? e.getValue() : name; // ambiguous: keep the name as written
                }
            }
            return byShortName != null ? byShortName : name;
        }

        /**
         * {@code (a, b) .. c}: one undirected association a, b, whose third endpoint c is typed
         * {@value #ASSOCIATION_CLASS}. What the link a-b had (cardinalities, end shapes, label, dashes) is
         * {@code plantuml:couple-*} data; the link to c, if other than {@code ..}, {@code plantuml:class-*} data.
         */
        private void emitAssociationClass(PumlLink end1, PumlLink end2, PumlLink cls) {
            String a = ids.get(end1.end1.entity);
            String b = ids.get(end2.end2.entity);
            boolean classSecond = isPoint(cls.end1.entity); // `(a, b) .. c`, else `c .. (a, b)`
            PumlLink.End classEnd = classSecond ? cls.end2 : cls.end1;
            PumlLink.End pointEnd = classSecond ? cls.end1 : cls.end2;
            String c = ids.get(classEnd.entity);
            var edge = cjStream.createEdgeChunk();
            edge.addEndpoint(ep -> ep.node(a).direction(CjDirection.UNDIR));
            edge.addEndpoint(ep -> ep.node(b).direction(CjDirection.UNDIR));
            edge.addEndpoint(ep -> ep.node(c).direction(CjDirection.UNDIR).type(ASSOCIATION_CLASS));
            edge.edgeType(ICjElementType.of("association"));
            edge.addProperty("plantuml:couple-a", a); // the order written: CJ keeps none
            edge.addProperty("plantuml:couple-b", b);
            put(edge, "plantuml:couple-card-a", blankToNull(end1.end1.label));
            put(edge, "plantuml:couple-card-b", blankToNull(end2.end2.label));
            putDecor(edge, "plantuml:couple-decor-a", end1.end1.decoration);
            putDecor(edge, "plantuml:couple-decor-b", end2.end2.decoration);
            put(edge, "plantuml:couple-label", displayText(end1.label));
            if (!"SOLID".equals(end1.line)) {
                edge.addProperty("plantuml:couple-line", end1.line);
            }
            boolean plainClassLink = "NONE".equals(pointEnd.decoration) && "NONE".equals(classEnd.decoration)
                    && classEnd.label == null && cls.label == null;
            if (!classSecond && !plainClassLink) {
                // which way round only matters with ends: PlantUML turns a plain one around at a second association
                edge.addProperty("plantuml:class-first", "true");
            }
            putDecor(edge, "plantuml:class-decor-point", pointEnd.decoration);
            putDecor(edge, "plantuml:class-decor-class", classEnd.decoration);
            put(edge, "plantuml:class-card", blankToNull(classEnd.label));
            put(edge, "plantuml:class-label", displayText(cls.label));
            if (!"DASHED".equals(cls.line)) {
                edge.addProperty("plantuml:class-line", cls.line);
            }
            cjStream.edgeStart(edge);
            cjStream.edgeEnd();
        }

        private void putDecor(ICjHasDataMutable edge, String key, String decoration) {
            if (!"NONE".equals(decoration)) {
                edge.addProperty(key, decoration);
            }
        }

        /**
         * A relationship, typed with its <b>standard UML name</b>:
         * <ul>
         *   <li><b>solid line</b> ⇒ {@code association}; <b>dashed line</b> ⇒ {@code dependency} (direction from the
         *       arrow heads, {@code A <-- B} turned into {@code B --> A}; undirected or both ways kept as the
         *       {@code nav} marker {@code undirected}|{@code both}).</li>
         *   <li><b>hollow triangle</b> ⇒ {@code generalization} (solid) / {@code realization} (dashed);
         *       <b>filled diamond</b> ⇒ {@code composition}; <b>hollow diamond</b> ⇒ {@code aggregation};
         *       plus/crowfoot/x ⇒ {@code nested}/{@code crowfoot}/{@code not-navigable}. Triangle, crowfoot and plus are
         *       at the target, the diamond at the source (the whole); an open arrow beside them rides as {@code nav}
         *       ({@code to}|{@code from}|{@code both}).</li>
         *   <li><b>dotted</b>/<b>bold</b> are presentation only ⇒ the {@code style} marker.</li>
         * </ul>
         * A relationship's <em>name</em> (a «stereotype» or a label) is its type, and the UML kind rides as the
         * {@code line} property, but for the default {@code association}.
         */
        private void emitEdge(PumlLink link) {
            String atE1 = link.end1.decoration;
            String atE2 = link.end2.decoration;
            Set<String> options = lineOptions(link.lineOptions);
            boolean dashed = "DASHED".equals(link.line) || options.contains("dashed");
            if (options.contains("dotted") || options.contains("plain")) {
                dashed = false;
            }
            String style = options.contains("dotted") ? "dotted"
                    : ("BOLD".equals(link.line) || options.contains("bold")) ? "bold" : null;
            String label = displayText(link.label);
            String stereotypeType = null;
            if (label != null) {
                Matcher m = STEREOTYPE.matcher(label);
                if (m.matches()) {
                    stereotypeType = m.group(1).strip();
                    label = null; // the label was the type, not a label
                }
            }
            String name = stereotypeType != null && !stereotypeType.isEmpty() ? stereotypeType
                    : label != null && !label.isBlank() ? label.strip() : null;

            PumlLink.End source;
            PumlLink.End target;
            String type;
            boolean undirected;
            String nav = null;
            String shapeE1 = decorationShape(atE1);
            String shapeE2 = decorationShape(atE2);
            if (shapeE1 != null || shapeE2 != null) {
                // a decorated relation: oriented by the decorated end and the convention of its shape
                boolean atEnd2 = shapeE2 != null;
                String shape = atEnd2 ? shapeE2 : shapeE1;
                type = umlTypeForShape(shape, dashed);
                if ("socket".equals(shape)) {
                    style = STYLE_SOCKET; // `Foo -( Bar`: Foo requires Bar
                }
                boolean decorAtTarget = !("diamond-filled".equals(shape) || "diamond-hollow".equals(shape));
                // by end, not by entity: in a self-link `A *--> A` both ends are the same entity
                boolean sourceIsEnd2 = decorAtTarget != atEnd2;
                source = sourceIsEnd2 ? link.end2 : link.end1;
                target = sourceIsEnd2 ? link.end1 : link.end2;
                undirected = false;
                boolean arrowAtTarget = "ARROW".equals(target.decoration);
                boolean arrowAtSource = "ARROW".equals(source.decoration);
                nav = arrowAtTarget && arrowAtSource ? "both" : arrowAtTarget ? "to" : arrowAtSource ? "from" : null;
            } else {
                // the plain family: solid ⇒ association, dashed ⇒ dependency; the open arrow gives the direction
                type = dashed ? "dependency" : "association";
                boolean a2 = "ARROW".equals(atE2);
                boolean a1 = "ARROW".equals(atE1);
                source = link.end1;
                target = link.end2;
                if (a1 && a2) {
                    undirected = true;
                    nav = "both";
                } else if (a2) {
                    undirected = false;
                } else if (a1) {
                    undirected = false;
                    source = link.end2;
                    target = link.end1;
                } else {
                    undirected = true;
                    nav = "undirected";
                }
            }
            if (undirected && endKey(target).compareTo(endKey(source)) < 0) {
                // CJ keeps no order between the ends of an undirected edge: they come back sorted. So they go out
                // sorted, and what is written at an end (cardinality, role, qualifier) stays at that end
                PumlLink.End swap = source;
                source = target;
                target = swap;
            }
            String predicate = name != null ? name : type;
            String line = name != null && (!"association".equals(type) || UML_NAMES.contains(name)) ? type : null;

            PumlLink.End from = source;
            PumlLink.End to = target;
            var edge = cjStream.createEdgeChunk();
            CjDirection dirFrom = undirected ? CjDirection.UNDIR : CjDirection.IN;
            CjDirection dirTo = undirected ? CjDirection.UNDIR : CjDirection.OUT;
            String portFrom = blankToNull(from.port);
            String portTo = blankToNull(to.port);
            edge.addEndpoint(ep -> ep.node(ids.get(from.entity)).direction(dirFrom).port(portFrom));
            edge.addEndpoint(ep -> ep.node(ids.get(to.entity)).direction(dirTo).port(portTo));
            edge.edgeType(ICjElementType.of(predicate));
            put(edge, "line", line);
            put(edge, "nav", nav);
            put(edge, "style", style);
            put(edge, PROP_CARD_FROM, blankToNull(from.label));
            put(edge, PROP_CARD_TO, blankToNull(to.label));
            put(edge, "plantuml:role-from", from.role);
            put(edge, "plantuml:role-to", to.role);
            put(edge, "plantuml:qualifier-from", from.qualifier);
            put(edge, "plantuml:qualifier-to", to.qualifier);
            if (link.stereotype != null) {
                edge.addProperty(PROP_STEREOTYPE, link.stereotype);
            }
            if (link.hidden) {
                edge.addProperty("plantuml:hidden", "true"); // only for the layout
            }
            if (!PLAIN_DECORS.contains(from.decoration)) {
                edge.addProperty("plantuml:decor-from", from.decoration); // an end PlantUML draws, UML has no name for
            }
            if (!PLAIN_DECORS.contains(to.decoration)) {
                edge.addProperty("plantuml:decor-to", to.decoration);
            }
            if (dashed && !"dependency".equals(type) && !"realization".equals(type)) {
                edge.addProperty("plantuml:dashed", "true"); // a dashed composition, aggregation, ...
            }
            if (stereotypeType != null && !stereotypeType.isEmpty()) {
                edge.addProperty("plantuml:label-stereotype", "true"); // the type was written as `: <<type>>`
            }
            if (from == link.end2 && !undirected) {
                edge.addProperty("plantuml:reversed", "true"); // written from the target to the source
            }
            linkPresentation(edge, link);
            cjStream.edgeStart(edge);
            cjStream.edgeEnd();
        }

        private String endKey(PumlLink.End end) {
            return ids.get(end.entity) + (end.port == null ? "" : "\u0000" + end.port.strip());
        }

        /** The arrow's layout and look: direction, length, line options, color, url, label direction, note. */
        private void linkPresentation(ICjHasDataMutable edge, PumlLink link) {
            put(edge, "plantuml:direction", link.direction);
            if (link.length > 0 && link.length != 2) {
                edge.addProperty("plantuml:length", String.valueOf(link.length));
            }
            put(edge, "plantuml:line-options", link.lineOptions);
            put(edge, "plantuml:color", link.color);
            put(edge, "plantuml:url", link.url);
            put(edge, "plantuml:label-direction", link.labelDirection);
            put(edge, "plantuml:note", displayText(link.note));
            put(edge, "plantuml:note-position", link.notePosition);
            put(edge, "plantuml:note-color", link.noteColor);
            link.data.forEach(edge::addProperty);
        }
    }

    private static Set<String> lineOptions(@Nullable String options) {
        Set<String> set = new LinkedHashSet<>();
        if (options != null) {
            for (String part : options.split(",")) {
                set.add(part.strip().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static void put(ICjHasDataMutable element, String key, @Nullable String value) {
        if (value != null) {
            element.addProperty(key, value);
        }
    }

    private static boolean isLollipop(PumlEntity e) {
        return PumlEntity.LOLLIPOP.equals(e.kind);
    }

    private static boolean isPoint(PumlEntity e) {
        return PumlEntity.ASSOCIATION_POINT.equals(e.kind);
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    /** The structural decoration shape at an end, or {@code null} for NONE/ARROW/exotic decors (the plain family). */
    private static @Nullable String decorationShape(@Nullable String decoration) {
        if (decoration == null) {
            return null;
        }
        return switch (decoration) {
            case "EXTENDS" -> "triangle";
            case "COMPOSITION" -> "diamond-filled";
            case "AGGREGATION" -> "diamond-hollow";
            case "CROWFOOT", "CIRCLE_CROWFOOT", "LINE_CROWFOOT" -> "crowfoot";
            case "PLUS" -> "plus";
            case "NOT_NAVIGABLE" -> "notnav";
            case "PARENTHESIS" -> "socket";
            default -> null;
        };
    }

    /** The standard UML relationship name for a decoration shape and line style. */
    private static String umlTypeForShape(String shape, boolean dashed) {
        return switch (shape) {
            case "triangle" -> dashed ? "realization" : "generalization";
            case "diamond-filled" -> "composition";
            case "diamond-hollow" -> "aggregation";
            case "crowfoot" -> "crowfoot";
            case "plus" -> "nested";
            case "notnav" -> "not-navigable";
            case "socket" -> "dependency";
            default -> "association";
        };
    }

    /**
     * A display as text: PlantUML's {@code \n} (and its aligned variants {@code \l}, {@code \r}) as line breaks;
     * {@code null} if there is nothing to show.
     */
    static @Nullable String displayText(@Nullable String display) {
        if (display == null) {
            return null;
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < display.length(); i++) {
            char c = display.charAt(i);
            if (c == '\\' && i + 1 < display.length()) {
                char n = display.charAt(i + 1);
                if (n == 'n' || n == 'l' || n == 'r') {
                    b.append('\n');
                    i++;
                    continue;
                }
                if (n == '\\') {
                    b.append('\\');
                    i++;
                    continue;
                }
            }
            b.append(c);
        }
        String s = b.toString().strip();
        return s.isEmpty() ? null : s;
    }

    /**
     * Puts PlantUML, where it is on the class path (in tests, as the oracle), into its {@code SANDBOX} security
     * profile: no local files, no URLs, no environment variables. The reader itself does not use PlantUML.
     */
    static void sandbox() {
        try {
            Class<?> utils = Class.forName("net.sourceforge.plantuml.security.SecurityUtils");
            utils.getMethod("setCommandLineProperty", String.class, String.class)
                    .invoke(null, "PLANTUML_SECURITY_PROFILE", "SANDBOX");
        } catch (ReflectiveOperationException | LinkageError e) {
            // no PlantUML: nothing to put into the sandbox
        }
    }

}
