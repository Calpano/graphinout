package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.CjDirection;
import com.graphinout.base.cj.document.ICjElementType;
import com.graphinout.base.cj.stream.ICjStream;
import com.graphinout.base.gio.GioFileFormat;
import com.graphinout.base.gio.GioReader;
import com.graphinout.base.input.InputSource;
import com.graphinout.base.input.SingleInputSource;
import com.graphinout.foundation.pure.input.ContentError;
import net.sourceforge.plantuml.BlockUml;
import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.security.SecurityProfile;
import net.sourceforge.plantuml.security.SecurityUtils;
import net.sourceforge.plantuml.abel.Entity;
import net.sourceforge.plantuml.abel.GroupType;
import net.sourceforge.plantuml.abel.LeafType;
import net.sourceforge.plantuml.abel.Link;
import net.sourceforge.plantuml.classdiagram.ClassDiagram;
import net.sourceforge.plantuml.cucadiagram.BodierMap;
import net.sourceforge.plantuml.core.Diagram;
import net.sourceforge.plantuml.decoration.LinkDecor;
import net.sourceforge.plantuml.decoration.LinkType;
import net.sourceforge.plantuml.klimt.creole.Display;
import net.sourceforge.plantuml.stereo.Stereotype;
import net.sourceforge.plantuml.text.StringLocated;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads PlantUML <b>class diagrams</b> into the Connected JSON model. Classes, interfaces, enums, objects, … become
 * nodes (with a {@code uml:kind} property, an optional display label, {@code uml:stereotype}, {@code uml:generic} and
 * {@code uml:members}); notes become nodes of type {@value #NOTE_TYPE} with their text as label; a package becomes a
 * node that holds a graph of its content (so a relationship can point at the package); relationships become typed edges (with cardinalities as {@code card-from}/{@code card-to}). Uses the PlantUML
 * library only to <em>parse</em> (no rendering, so no Graphviz needed).
 *
 * <p>Relationship classification and the source-&gt;target orientation are chosen so that {@link PlantUmlWriter}
 * reproduces an arrow that re-parses to the same model (stable round-trip). Each {@code @startuml .. @enduml} block
 * becomes a separate top-level CJ graph, so a multi-block document keeps its multiple graphs.
 */
public class PlantUmlReader implements GioReader {

    public static final String FORMAT_ID = "plantuml";
    public static final GioFileFormat FORMAT = new GioFileFormat(FORMAT_ID, "PlantUML Class Diagram", //
            ".puml", ".plantuml", ".pu", ".iuml");

    /** Leaf types we treat as class-diagram nodes (their kind rides as {@code uml:kind}). */
    static final Set<LeafType> CLASS_KINDS = EnumSet.of(LeafType.CLASS, LeafType.INTERFACE,
            LeafType.ABSTRACT_CLASS, LeafType.ENUM, LeafType.ANNOTATION, LeafType.PROTOCOL, LeafType.STRUCT,
            LeafType.EXCEPTION, LeafType.ENTITY, LeafType.OBJECT, LeafType.MAP, LeafType.DATACLASS, LeafType.RECORD,
            LeafType.METACLASS, LeafType.STEREOTYPE, LeafType.CIRCLE, LeafType.STATE_CHOICE);

    /** The CJ node type of a PlantUML note. Notes are nodes too, but not classes: they carry a type instead of a kind. */
    public static final String NOTE_TYPE = "note";

    /** Node data: the class's stereotypes {@code <<a>> <<b>>}, as {@code a, b}. */
    public static final String PROP_STEREOTYPE = "uml:stereotype";
    /** Node data: the class's generic parameters {@code Foo<K,V>}, as {@code K,V}. */
    public static final String PROP_GENERIC = "uml:generic";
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
    private static final Pattern DATA_MEMBER = Pattern.compile("^([A-Za-z_][\\w:.-]*)\\s*=\\s*(.*)$");

    /** A relationship stereotype label {@code «type»} carrying an arbitrary CJ edge type. */
    private static final Pattern STEREOTYPE = Pattern.compile("^[«<]{1,2}(.*?)[»>]{1,2}$");

    private @Nullable Consumer<ContentError> errorHandler;

    /** The ports of each entity of the diagram being read: the parts links start or end at. */
    private Map<Entity, java.util.Set<String>> ports = Map.of();

    /** The value PlantUML gives a map's linked row ({@code k *-> X}) in place of data. */
    private static final String LINKED_ROW = "\0";

    /** The nodes of each package, and the inner classes of each class, of the diagram being read. */
    private Map<Entity, List<Entity>> leafsByGroup = Map.of();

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
        // If the source carries no `@start…` header at all, wrap it as a class diagram. PlantUML auto-creates the
        // classes referenced in relationships (no explicit `class` declarations needed), so a bare set of
        // relationship lines is read as a class diagram.
        if (!content.stripLeading().startsWith("@")) {
            content = "@startuml\n" + content + "\n@enduml\n";
        }

        sandbox();
        SourceStringReader reader = new SourceStringReader(content);
        List<ClassDiagram> diagrams = new ArrayList<>();
        for (BlockUml block : reader.getBlocks()) {
            Diagram diagram = block.getDiagram();
            if (diagram instanceof ClassDiagram c) {
                diagrams.add(c);
                continue;
            }
            // PlantUML auto-detects the diagram type, and a bare relationship like `A -> B : knows` defaults to a
            // sequence diagram. Since this reader only models class diagrams, retry the block with a single
            // `class <first-entity>` declaration injected: that one decl forces class-diagram mode, and PlantUML
            // then auto-creates the remaining entities from the relationships. Real class diagrams already parse as
            // ClassDiagram above, so they are never rewritten (their package nesting stays intact).
            ClassDiagram coerced = coerceToClassDiagram(block);
            if (coerced != null) {
                diagrams.add(coerced);
            } else {
                reportWarn("Skipping non-class diagram: " + diagram.getClass().getSimpleName());
            }
        }
        if (diagrams.isEmpty()) {
            return;
        }

        cjStream.documentStart(cjStream.createDocumentChunk());
        for (ClassDiagram cd : diagrams) {
            emitDiagram(cjStream, cd);
        }
        cjStream.documentEnd();
    }

    /** A relationship line: two operands joined by a connector token that contains at least one {@code -} or
     * {@code .} (covers {@code ->}, {@code -->}, {@code ..>}, {@code --|>}, {@code *--}, {@code o--}, …). */
    private static final Pattern RELATION_LINE = Pattern.compile(
            "^\\s*(\"[^\"]+\"|[\\w.$]+)\\s*"             // 1: left operand
                    + "(?:\"[^\"]+\"\\s*)?"               // optional left cardinality
                    + "[-.<>|*o()#x{}+]*[-.]+[-.<>|*o()#x{}+]*" // arrow connector (must contain - or .)
                    + "\\s*(?:\"[^\"]+\"\\s*)?"           // optional right cardinality
                    + "(?:\"[^\"]+\"|[\\w.$]+)"           // right operand
                    + "\\s*(?::.*)?$");                   // optional `: label`

    /**
     * Retry a block that PlantUML did not detect as a class diagram (e.g. a bare {@code A -> B : knows} defaults to a
     * sequence diagram) by injecting a single {@code class <first-entity>} declaration. That one declaration forces
     * class-diagram mode, after which PlantUML auto-creates the remaining entities from the relationships.
     *
     * @return the coerced {@link ClassDiagram}, or {@code null} if the block has no relationship line to anchor on or
     * still does not parse as a class diagram.
     */
    private @Nullable ClassDiagram coerceToClassDiagram(BlockUml block) {
        List<String> lines = new ArrayList<>();
        for (StringLocated sl : block.getData()) {
            lines.add(sl.getString());
        }
        String firstEntity = null;
        for (String line : lines) {
            Matcher m = RELATION_LINE.matcher(line);
            if (m.matches()) {
                firstEntity = m.group(1);
                break;
            }
        }
        if (firstEntity == null) {
            return null; // nothing relationship-shaped to anchor a class declaration on
        }
        StringBuilder src = new StringBuilder();
        boolean injected = false;
        for (String line : lines) {
            src.append(line).append('\n');
            if (!injected && line.stripLeading().startsWith("@start")) {
                src.append("class ").append(firstEntity).append('\n');
                injected = true;
            }
        }
        if (!injected) {
            src.insert(0, "class " + firstEntity + "\n");
        }
        for (BlockUml b : new SourceStringReader(src.toString()).getBlocks()) {
            if (b.getDiagram() instanceof ClassDiagram c) {
                return c;
            }
        }
        return null;
    }

    /** Emit one PlantUML class diagram (one {@code @startuml} block) as a single top-level CJ graph. */
    private void emitDiagram(ICjStream cjStream, ClassDiagram cd) {
        Entity root = cd.getRootGroup();

        // the package tree. PlantUML's getChildrenGroups only answers for the root, so walk the parent links instead.
        Map<Entity, List<Entity>> packagesByParent = new LinkedHashMap<>();
        List<Entity> packages = new ArrayList<>();
        for (Entity group : cd.groups()) {
            if (group == root || group.getGroupType() == GroupType.ROOT) {
                continue;
            }
            packages.add(group);
            packagesByParent.computeIfAbsent(containerOf(group, root), k -> new ArrayList<>()).add(group);
        }

        // the leafs that become nodes, by the package that holds them
        Map<Entity, List<Entity>> leafsByGroup = new LinkedHashMap<>();
        List<Entity> nodeLeafs = new ArrayList<>();
        for (Entity leaf : cd.leafs()) {
            if (!isNode(leaf)) {
                if (isPoint(leaf)) {
                    continue; // an association class's point: becomes part of an edge below
                }
                reportWarn("Skipping unsupported " + leaf.getLeafType() + " '" + leaf.getName() + "'");
                continue;
            }
            nodeLeafs.add(leaf);
        }
        // A leaf sits in its package, or in a class: `Outer.Inner` is an inner class, a node in a graph inside the
        // node of its outer class. One whose outer class is no node (a skipped kind) goes to the outer class's place.
        java.util.Set<Entity> nodeSet = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        nodeSet.addAll(nodeLeafs);
        for (Entity leaf : nodeLeafs) {
            Entity container = containerOf(leaf, root);
            while (!container.isGroup() && !nodeSet.contains(container)) {
                container = containerOf(container, root);
            }
            leafsByGroup.computeIfAbsent(container, k -> new ArrayList<>()).add(leaf);
        }
        this.leafsByGroup = leafsByGroup;
        Map<Entity, String> ids = ids(nodeLeafs, packages);

        // `Map::row --> X`, `Foo::field --> X`: the part a link starts or ends at is a port of that node
        ports = new java.util.HashMap<>();
        for (Link link : cd.getLinks()) {
            String p1 = blankToNull(link.getPortName1());
            String p2 = blankToNull(link.getPortName2());
            if (p1 != null && link.getEntity1() != null) {
                ports.computeIfAbsent(link.getEntity1(), k -> new java.util.LinkedHashSet<>()).add(p1);
            }
            if (p2 != null && link.getEntity2() != null) {
                ports.computeIfAbsent(link.getEntity2(), k -> new java.util.LinkedHashSet<>()).add(p2);
            }
        }

        // relationships (all emitted at the top graph; CJ edges reference node ids globally, across packages)
        List<String[]> edges = new ArrayList<>();
        // `(A, B) .. C`: PlantUML makes a point with solid links to A and B and a dashed one to C
        Map<Entity, List<Entity>> associationEnds = new LinkedHashMap<>();
        Map<Entity, List<Entity>> associationClasses = new LinkedHashMap<>();
        for (Link link : cd.getLinks()) {
            if (link.getType().getStyle().isInvisible()) {
                continue; // layout-only link
            }
            Entity e1 = link.getEntity1();
            Entity e2 = link.getEntity2();
            if (e1 != null && e2 != null && (isLollipop(e1) || isLollipop(e2))) {
                // `Foo -() Bar`: PlantUML makes a nameless circle labelled Bar; we make it a realization Foo → Bar
                Entity lollipop = isLollipop(e1) ? e1 : e2;
                Entity type = lollipop == e1 ? e2 : e1;
                String name = displayString(lollipop.getDisplay());
                if (name != null && name.length() > 1 && name.startsWith("\"") && name.endsWith("\"")) {
                    name = name.substring(1, name.length() - 1); // `Foo -() "Bar x"` keeps its quotes in the label
                }
                if (ids.containsKey(type) && name != null) {
                    String label = displayString(link.getLabel());
                    edges.add(new String[]{ids.get(type), interfaceId(name, ids), label != null ? label : "realization", null,
                            "0", label != null ? "realization" : null, null, STYLE_LOLLIPOP, null, null, null, null});
                }
                continue;
            }
            if (e1 != null && e2 != null && (isPoint(e1) || isPoint(e2))) {
                if (isPoint(e1) && isPoint(e2)) {
                    continue; // two association classes on one association: only layout
                }
                Entity point = isPoint(e1) ? e1 : e2;
                Entity other = point == e1 ? e2 : e1;
                boolean dashed = link.getType().getStyle().toString().startsWith("DASHED");
                (dashed ? associationClasses : associationEnds).computeIfAbsent(point, k -> new ArrayList<>()).add(other);
                continue;
            }
            if (e1 == null || e2 == null || !ids.containsKey(e1) || !ids.containsKey(e2)) {
                // an end we do not emit (e.g. an association-class point): an edge to it would dangle
                continue;
            }
            edges.add(classify(link, ids));
        }

        // emit (CJ order within a graph: nodes, then edges). A package is a node too, holding a graph of its content,
        // so a link to a package is an edge to that node.
        cjStream.graphStart(cjStream.createGraphChunk());
        emitLeafNodes(cjStream, leafsByGroup.get(root), ids);
        for (Entity pkg : packagesByParent.getOrDefault(root, List.of())) {
            emitPackage(cjStream, pkg, packagesByParent, leafsByGroup, ids);
        }
        for (String[] e : edges) {
            emitEdge(cjStream, e);
        }
        associationEnds.forEach((point, ends) -> {
            List<Entity> classes = associationClasses.getOrDefault(point, List.of());
            if (ends.size() == 2 && classes.size() == 1 && ids.containsKey(ends.get(0)) && ids.containsKey(ends.get(1))
                    && ids.containsKey(classes.getFirst())) {
                emitAssociationClass(cjStream, ids.get(ends.get(0)), ids.get(ends.get(1)), ids.get(classes.getFirst()));
            } else {
                reportWarn("Skipping an association class PlantUML did not give two ends and one class");
            }
        });
        cjStream.graphEnd();
    }

    private static boolean isLollipop(Entity entity) {
        return entity.getLeafType() == LeafType.LOLLIPOP_FULL;
    }

    /**
     * The node a lollipop's name stands for. PlantUML keeps that name only as a label; we join it to a declared node of
     * that name ({@code interface Bar}) where there is one, else it names an implied node.
     */
    private static String interfaceId(String name, Map<Entity, String> ids) {
        String byShortName = null;
        for (Map.Entry<Entity, String> e : ids.entrySet()) {
            if (e.getValue().equals(name)) {
                return name;
            }
            if (e.getKey().getName().equals(name) && !e.getKey().isGroup()) {
                byShortName = byShortName == null ? e.getValue() : name; // ambiguous: keep the name as written
            }
        }
        return byShortName != null ? byShortName : name;
    }

    private static boolean isPoint(Entity entity) {
        return entity.getLeafType() == LeafType.POINT_FOR_ASSOCIATION;
    }

    /** {@code (a, b) .. c}: one undirected association a, b, whose third endpoint c is typed {@value #ASSOCIATION_CLASS}. */
    private void emitAssociationClass(ICjStream cjStream, String a, String b, String c) {
        var edge = cjStream.createEdgeChunk();
        edge.addEndpoint(ep -> ep.node(a).direction(CjDirection.UNDIR));
        edge.addEndpoint(ep -> ep.node(b).direction(CjDirection.UNDIR));
        edge.addEndpoint(ep -> ep.node(c).direction(CjDirection.UNDIR).type(ASSOCIATION_CLASS));
        edge.edgeType(ICjElementType.of("association"));
        cjStream.edgeStart(edge);
        cjStream.edgeEnd();
    }

    private static boolean isNode(Entity leaf) {
        return CLASS_KINDS.contains(leaf.getLeafType()) || leaf.getLeafType() == LeafType.NOTE;
    }

    private static Entity containerOf(Entity entity, Entity root) {
        Entity container = entity.getParentContainer();
        return container == null ? root : container;
    }

    /**
     * The CJ id of each node and package: its short name, as written, while no other node or package in the diagram
     * has that name; otherwise PlantUML's qualified name ({@code p1.A}, which PlantUML also accepts as a reference).
     * So two classes {@code A} in packages {@code p1} and {@code p2} keep apart, and the common case stays readable.
     */
    private static Map<Entity, String> ids(List<Entity> leafs, List<Entity> packages) {
        Map<String, Integer> nameCount = new java.util.HashMap<>();
        List<Entity> all = new ArrayList<>(leafs);
        all.addAll(packages);
        for (Entity e : all) {
            nameCount.merge(e.getName(), 1, Integer::sum);
        }
        Map<Entity, String> ids = new java.util.HashMap<>();
        for (Entity e : all) {
            String name = e.getName();
            ids.put(e, nameCount.get(name) > 1 ? e.getQuark().toString() : name);
        }
        return ids;
    }

    /**
     * Emit a PlantUML package/namespace as a node that holds a graph of its content, recursing into sub-packages. The
     * package is a node so that a relationship can point at it ({@code A --> pkg}).
     */
    private void emitPackage(ICjStream cjStream, Entity group, Map<Entity, List<Entity>> packagesByParent,
                             Map<Entity, List<Entity>> leafsByGroup, Map<Entity, String> ids) {
        var node = cjStream.createNodeChunk();
        node.id(ids.get(group));
        String display = displayString(group.getDisplay());
        if (display != null && !display.equals(group.getName())) {
            node.addLabelWithoutLanguage(display);
        }
        addStereotype(node, group);
        if (group.getUSymbol() != null) {
            // `package X <<Frame>>` (or `folder X`): PlantUML keeps the shape, not a stereotype
            String style = group.getUSymbol().getClass().getSimpleName().replaceFirst("^USymbol", "");
            node.addProperty(PROP_PACKAGE_STYLE, style.toLowerCase(java.util.Locale.ROOT));
        }
        cjStream.nodeStart(node);
        cjStream.graphStart(cjStream.createGraphChunk());
        emitLeafNodes(cjStream, leafsByGroup.get(group), ids);
        for (Entity child : packagesByParent.getOrDefault(group, List.of())) {
            emitPackage(cjStream, child, packagesByParent, leafsByGroup, ids);
        }
        cjStream.graphEnd();
        cjStream.nodeEnd();
    }

    /**
     * A map's data rows {@code k => v}, in order. PlantUML keeps a map's rows only in the private field {@code map} of
     * its {@link BodierMap}: no accessor, no raw body, and its display methods throw. So it is read by reflection; if a
     * later PlantUML renames that field, the rows are left out and a warning says so.
     *
     * <p>PlantUML stores a linked row {@code k *-> X} with the value {@code "\0"}. It is no data: it is a link from
     * port k, which PlantUML also makes, and which becomes an edge and the port.
     */
    private Map<String, String> mapRows(Entity map) {
        if (!(map.getBodier() instanceof BodierMap bodier)) {
            return Map.of();
        }
        try {
            java.lang.reflect.Field field = BodierMap.class.getDeclaredField("map");
            field.setAccessible(true);
            Map<String, String> rows = new LinkedHashMap<>();
            ((Map<?, ?>) field.get(bodier)).forEach((key, value) -> {
                if (!LINKED_ROW.equals(value)) {
                    rows.put(String.valueOf(key), value == null ? "" : String.valueOf(value));
                }
            });
            return rows;
        } catch (ReflectiveOperationException | RuntimeException e) {
            reportWarn("Cannot read the rows of map '" + map.getName() + "': " + e);
            return Map.of();
        }
    }

    private static void addStereotype(com.graphinout.base.cj.document.ICjNodeChunkMutable node, Entity entity) {
        Stereotype stereotype = entity.getStereotype();
        if (stereotype != null) {
            List<String> names = stereotype.getMultipleLabels();
            if (names != null && !names.isEmpty()) {
                node.addProperty(PROP_STEREOTYPE, String.join(", ", names));
            }
        }
    }

    private void emitLeafNodes(ICjStream cjStream, @Nullable List<Entity> leafs, Map<Entity, String> ids) {
        if (leafs == null) {
            return;
        }
        for (Entity entity : leafs) {
            String id = ids.get(entity);
            var node = cjStream.createNodeChunk();
            node.id(id);
            LeafType kind = entity.getLeafType();
            if (kind == LeafType.NOTE) {
                // a note: its text is its label
                node.addType(ICjElementType.of(NOTE_TYPE));
                String text = displayString(entity.getDisplay());
                if (text != null) {
                    node.addLabelWithoutLanguage(text);
                }
                cjStream.nodeStart(node);
                cjStream.nodeEnd();
                continue;
            }
            // A plain `class Foo` carries no information worth recording: dropping the default CLASS kind keeps a bare
            // node bare (no mechanical `uml:kind = CLASS` triple). Non-default kinds (INTERFACE, ENUM, …) are kept, and
            // so is CLASS on a class with inner classes: it holds a graph, and so would otherwise read as a package.
            List<Entity> inner = leafsByGroup.getOrDefault(entity, List.of());
            if (kind != LeafType.CLASS || !inner.isEmpty()) {
                node.addProperty("uml:kind", kind.name());
            }
            String display = displayString(entity.getDisplay());
            if (display != null && !display.equals(entity.getName())) {
                node.addLabelWithoutLanguage(display);  // an `as` alias / quoted display name
            }
            String generic = entity.getGeneric();
            if (generic != null && !generic.isBlank()) {
                node.addProperty(PROP_GENERIC, generic.trim());
            }
            addStereotype(node, entity);
            if (kind == LeafType.MAP) {
                // `map M { k => v }`: a row is node data k: v. A row that links (`k *-> Obj`, `M::k --> Obj`) is also
                // port k, added below
                mapRows(entity).forEach(node::addProperty);
            }
            for (String port : ports.getOrDefault(entity, java.util.Set.of())) {
                node.addPort(p -> p.id(port));
            }
            List<CharSequence> body = entity.getBodier().getRawBody();
            if (body != null && !body.isEmpty()) {
                List<String> umlMembers = new ArrayList<>();
                for (CharSequence raw : body) {
                    String line = raw.toString();
                    Matcher m = DATA_MEMBER.matcher(line.trim());
                    if (m.matches()) {
                        // a generic `key = value` CJ-data attribute
                        node.addProperty(m.group(1), m.group(2));
                    } else {
                        umlMembers.add(line);
                    }
                }
                if (!umlMembers.isEmpty()) {
                    node.addProperty("uml:members", String.join("\n", umlMembers));
                }
            }
            cjStream.nodeStart(node);
            if (!inner.isEmpty()) {
                cjStream.graphStart(cjStream.createGraphChunk());
                emitLeafNodes(cjStream, inner, ids);
                cjStream.graphEnd();
            }
            cjStream.nodeEnd();
        }
    }

    private void emitEdge(ICjStream cjStream, String[] e) {
        final String src = e[0];
        final String tgt = e[1];
        final String predicate = e[2];   // CJ edge type (the UML relationship, or a custom relation name)
        final String label = e[3];
        final boolean undirected = "1".equals(e[4]);
        final String line = e[5];        // UML kind kept as `line` when a label/stereotype takes the predicate slot
        final String nav = e[6];         // navigability/direction marker: undirected|both (plain) or to|from|both (decorated)
        final String style = e[7];       // presentation styling: dotted|bold (UML has no such relation)
        final String cardFrom = e[8];    // cardinality at the source end
        final String cardTo = e[9];      // cardinality at the target end
        final String portFrom = e[10];   // the port at the source end: a map's row, `UK *-> London`
        final String portTo = e[11];
        var edge = cjStream.createEdgeChunk();
        CjDirection from = undirected ? CjDirection.UNDIR : CjDirection.IN;
        CjDirection to = undirected ? CjDirection.UNDIR : CjDirection.OUT;
        edge.addEndpoint(ep -> ep.node(src).direction(from).port(portFrom));
        edge.addEndpoint(ep -> ep.node(tgt).direction(to).port(portTo));
        if (predicate != null && !predicate.isEmpty()) {
            edge.edgeType(ICjElementType.of(predicate));
        }
        if (line != null) {
            edge.addProperty("line", line);
        }
        if (nav != null) {
            edge.addProperty("nav", nav);
        }
        if (style != null) {
            edge.addProperty("style", style);
        }
        if (cardFrom != null) {
            edge.addProperty(PROP_CARD_FROM, cardFrom);
        }
        if (cardTo != null) {
            edge.addProperty(PROP_CARD_TO, cardTo);
        }
        if (label != null) {
            edge.addLabelWithoutLanguage(label);
        }
        cjStream.edgeStart(edge);
        cjStream.edgeEnd();
    }

    /**
     * Classify a relationship into {@code [source, target, predicate, label, undirected, line, nav, style, cardFrom,
     * cardTo]} using
     * <b>standard UML relationship names</b> as the type.
     *
     * <ul>
     *   <li><b>solid line</b> ⇒ {@code association}; <b>dashed line</b> ⇒ {@code dependency} (direction from the arrow
     *       heads, {@code A <-- B} normalised to {@code B --> A}; undirected/bidirectional carried as the {@code nav}
     *       marker {@code undirected}|{@code both}).</li>
     *   <li><b>hollow triangle</b> ⇒ {@code generalization} (solid) / {@code realization} (dashed);
     *       <b>filled diamond</b> ⇒ {@code composition}; <b>hollow diamond</b> ⇒ {@code aggregation};
     *       plus/crowfoot/x ⇒ {@code nested}/{@code crowfoot}/{@code not-navigable}. Orientation is normalised per UML
     *       convention (triangle/crowfoot/plus at the target; the composition/aggregation diamond at the source/whole);
     *       a coexisting open arrow rides as {@code nav} ({@code to}|{@code from}|{@code both}).</li>
     *   <li><b>dotted</b>/<b>bold</b> are pure presentation (no UML meaning) ⇒ carried as the {@code style} marker;
     *       {@code solid}/{@code dashed} carry no marker (they are part of the relationship name).</li>
     * </ul>
     *
     * <p>A relationship <em>name</em> (a «stereotype» or textual label) becomes the predicate and the UML kind rides as
     * the {@code line} property — dropped when it is the default {@code association}; otherwise the kind is the predicate.
     *
     * @param ids the CJ id of each entity; both ends of the link must be in it
     */
    private String[] classify(Link link, Map<Entity, String> ids) {
        Entity e1 = link.getEntity1();
        Entity e2 = link.getEntity2();
        LinkType lt = link.getType();
        // PlantUML numbers the decorations opposite to the entities: decor1 sits at the entity2 end, decor2 at entity1.
        LinkDecor atE2 = lt.getDecor1();
        LinkDecor atE1 = lt.getDecor2();
        String styleName = lt.getStyle().toString(); // "NORMAL(...)" | "DASHED(...)" | "DOTTED(...)" | "BOLD(...)"
        boolean dashed = styleName.startsWith("DASHED");
        // dotted/bold are presentation only (treated as a solid line for the UML relationship name)
        String style = styleName.startsWith("DOTTED") ? "dotted" : styleName.startsWith("BOLD") ? "bold" : null;
        String label = displayString(link.getLabel());

        // An arbitrary CJ edge type carried as a «type» stereotype label.
        String stereotypeType = null;
        if (label != null) {
            Matcher m = STEREOTYPE.matcher(label);
            if (m.matches()) {
                stereotypeType = m.group(1).trim();
                label = null; // the label channel was used for the type, not for a real label
            }
        }
        String name = (stereotypeType != null && !stereotypeType.isEmpty()) ? stereotypeType
                : (label != null && !label.isBlank()) ? label.trim() : null;

        String type;
        String src;
        String tgt;
        boolean undirected;
        boolean reversed = false; // source is entity2
        String nav = null;

        String shapeE1 = decorationShape(atE1);
        String shapeE2 = decorationShape(atE2);
        if (shapeE1 != null || shapeE2 != null) {
            // Decorated relation: orient by the decorated end and the per-shape UML convention.
            boolean atEnd2 = shapeE2 != null; // structural decoration sits at the entity2 end
            String shape = atEnd2 ? shapeE2 : shapeE1;
            Entity decorEnd = atEnd2 ? e2 : e1;
            Entity otherEnd = atEnd2 ? e1 : e2;
            type = umlTypeForShape(shape, dashed);
            if ("socket".equals(shape)) {
                style = STYLE_SOCKET; // `Foo -( Bar`: Foo requires Bar
            }
            boolean decorAtTarget = !("diamond-filled".equals(shape) || "diamond-hollow".equals(shape));
            Entity source = decorAtTarget ? otherEnd : decorEnd;
            Entity target = decorAtTarget ? decorEnd : otherEnd;
            src = ids.get(source);
            tgt = ids.get(target);
            // by end, not by entity: in a self-link `A *--> A` both ends are the same entity
            boolean sourceIsEnd2 = decorAtTarget != atEnd2;
            reversed = sourceIsEnd2;
            undirected = false;
            // Navigability open arrow(s) coexisting with the structural decoration.
            boolean arrowAtTarget = (sourceIsEnd2 ? atE1 : atE2) == LinkDecor.ARROW;
            boolean arrowAtSource = (sourceIsEnd2 ? atE2 : atE1) == LinkDecor.ARROW;
            nav = (arrowAtTarget && arrowAtSource) ? "both" : arrowAtTarget ? "to" : arrowAtSource ? "from" : null;
        } else {
            // Plain link family: solid ⇒ association, dashed ⇒ dependency; direction from the open arrow side.
            src = ids.get(e1);
            tgt = ids.get(e2);
            type = dashed ? "dependency" : "association";
            boolean a2End = (atE2 == LinkDecor.ARROW); // arrow at entity2 end ⇒ e1 -> e2
            boolean a1End = (atE1 == LinkDecor.ARROW); // arrow at entity1 end ⇒ e2 -> e1
            if (a1End && a2End) {
                undirected = true;
                nav = "both"; // `A <--> B`
            } else if (a2End) {
                undirected = false; // `A --> B`
            } else if (a1End) {
                undirected = false;
                String t = src; src = tgt; tgt = t; // `A <-- B` ⇒ `B --> A`
                reversed = true;
            } else {
                undirected = true;
                nav = "undirected"; // `A -- B`
            }
        }

        String predicate;
        String line;
        if (name != null) {
            predicate = name;
            line = "association".equals(type) ? null : type; // association is the default kind, ridden implicitly
        } else {
            predicate = type;
            line = null;
        }
        // PlantUML's first quantifier is written at entity1, the second at entity2
        String q1 = blankToNull(link.getQuantifier1());
        String q2 = blankToNull(link.getQuantifier2());
        String cardFrom = reversed ? q2 : q1;
        String cardTo = reversed ? q1 : q2;
        // PlantUML's port names belong to the entities: a map row `UK *-> London` is port UK of the map
        String p1 = blankToNull(link.getPortName1());
        String p2 = blankToNull(link.getPortName2());
        return new String[]{src, tgt, predicate, null, undirected ? "1" : "0", line, nav, style, cardFrom, cardTo,
                reversed ? p2 : p1, reversed ? p1 : p2};
    }

    private static @Nullable String blankToNull(@Nullable String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** The structural decoration shape at an end, or {@code null} for NONE/ARROW/exotic decors (the plain-link family). */
    private static @Nullable String decorationShape(@Nullable LinkDecor d) {
        if (d == null) {
            return null;
        }
        return switch (d) {
            case EXTENDS -> "triangle";
            case COMPOSITION -> "diamond-filled";
            case AGGREGATION -> "diamond-hollow";
            case CROWFOOT, CIRCLE_CROWFOOT, LINE_CROWFOOT -> "crowfoot";
            case PLUS -> "plus";
            case NOT_NAVIGABLE -> "notnav";
            case PARENTHESIS -> "socket";
            default -> null; // NONE, ARROW, or an exotic decoration ⇒ handled by the plain-link family
        };
    }

    /** The standard UML relationship name for a decoration shape + line style. */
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

    private static @Nullable String displayString(@Nullable Display display) {
        if (display == null || Display.isNull(display) || display.isWhite()) {
            return null;
        }
        // one string, lines joined by a newline (Display.toString() would give "[line1, line2]")
        List<String> lines = new ArrayList<>();
        for (CharSequence line : display.asList()) {
            lines.add(line.toString());
        }
        String s = String.join("\n", lines).strip();
        return s.isEmpty() ? null : s;
    }

    private void reportWarn(String message) {
        if (errorHandler != null) {
            errorHandler.accept(ContentError.of(ContentError.ErrorLevel.Warn, message));
        }
    }


    /**
     * Puts PlantUML into its {@code SANDBOX} security profile: no local files ({@code !include}, {@code !includesub},
     * {@code !import}, {@code %load_json}, {@code %file_exists}), no URLs, no environment variables. An input must not
     * make us read any of those.
     * <p>
     * PlantUML keeps its profile JVM-wide, and a value set here takes precedence over the
     * {@code PLANTUML_SECURITY_PROFILE} system property and environment variable. It is set again before every read,
     * in case other code in the JVM changed it.
     */
    static void sandbox() {
        SecurityUtils.setCommandLineProperty("PLANTUML_SECURITY_PROFILE", SecurityProfile.SANDBOX.name());
    }

}
