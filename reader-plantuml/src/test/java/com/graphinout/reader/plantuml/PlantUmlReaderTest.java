package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.ICjDocument;
import com.graphinout.base.cj.document.ICjEdge;
import com.graphinout.base.cj.document.ICjGraph;
import com.graphinout.base.cj.document.ICjNode;
import com.graphinout.base.cj.stream.CjStream2CjWriter;
import com.graphinout.base.cj.writer.CjWriter2CjDocumentWriter;
import com.graphinout.base.input.SingleInputSource;
import com.graphinout.foundation.pure.json.document.IJsonValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static com.google.common.truth.Truth.assertThat;

/** What the reader keeps of a class diagram: every class wherever it is declared, notes, and the UML details. */
class PlantUmlReaderTest {

    static ICjDocument read(String puml) throws IOException {
        CjWriter2CjDocumentWriter docWriter = new CjWriter2CjDocumentWriter();
        new PlantUmlReader().read(SingleInputSource.of("test.puml", puml), new CjStream2CjWriter(docWriter, true));
        return docWriter.resultDoc();
    }

    static Set<String> nodeIds(ICjDocument doc) {
        return doc.nodesAll().map(ICjNode::id).collect(Collectors.toCollection(TreeSet::new));
    }

    /** The first graph as a tree: a node that holds a graph (a package) shows as {@code id{…}}, siblings sorted. */
    static String tree(ICjDocument doc) {
        return tree(doc.graphs().findFirst().orElseThrow());
    }

    static String tree(ICjGraph graph) {
        return graph.nodes().map(n -> n.id() + n.graphs().map(PlantUmlReaderTest::tree).map(t -> "{" + t + "}")
                .collect(Collectors.joining())).sorted().collect(Collectors.joining(", "));
    }

    /** Every edge endpoint names a node that exists: no edge dangles. */
    static void assertNoDanglingEdges(ICjDocument doc) {
        Set<String> ids = nodeIds(doc);
        doc.edgesAll().flatMap(ICjEdge::endpoints).forEach(ep -> assertThat(ids).contains(ep.node()));
    }

    static @Nullable String prop(@Nullable IJsonValue json, String key) {
        if (json == null || !json.isObject()) return null;
        IJsonValue v = json.asObject().get(key);
        return (v != null && v.isString()) ? v.asString() : null;
    }

    static ICjNode node(ICjDocument doc, String id) {
        return doc.nodesAll().filter(n -> id.equals(n.id())).findFirst().orElseThrow(() -> new AssertionError("no node " + id));
    }

    static String roundtrip(String puml) throws IOException {
        String out1 = PlantUmlWriter.toPlantUml(read(puml));
        String out2 = PlantUmlWriter.toPlantUml(read(out1));
        assertThat(out2).isEqualTo(out1);
        return out1;
    }

    @Test
    @DisplayName("a class with a dotted name is a node, inside the packages its name implies")
    void dottedName() throws IOException {
        ICjDocument doc = read("@startuml\nclass a.b.C\nclass a.D\nC --> D\n@enduml\n");
        assertThat(tree(doc)).isEqualTo("a{D, b{C}}");
        assertNoDanglingEdges(doc);
    }

    @Test
    @DisplayName("a package inside a package keeps its classes")
    void nestedPackages() throws IOException {
        ICjDocument doc = read("""
                @startuml
                package P {
                  package Q {
                    class X
                    package R {
                      class Z
                    }
                  }
                }
                class Y
                X --> Y
                Z --> X
                @enduml
                """);
        assertThat(tree(doc)).isEqualTo("P{Q{R{Z}, X}}, Y");
        assertNoDanglingEdges(doc);
        roundtrip(PlantUmlWriter.toPlantUml(doc));
    }

    @Test
    @DisplayName("two classes with one name in two packages are two nodes")
    void sameNameInTwoPackages() throws IOException {
        String puml = """
                @startuml
                package p1 {
                  class A
                }
                package p2 {
                  class A
                }
                class B
                p1.A --> p2.A
                B --> p1.A
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(tree(doc)).isEqualTo("B, p1{p1.A}, p2{p2.A}");
        assertNoDanglingEdges(doc);
        ICjDocument again = read(roundtrip(puml));
        assertThat(tree(again)).isEqualTo(tree(doc));
    }

    @Test
    @DisplayName("a package and a class with the same name get different ids")
    void packageNamedLikeClass() throws IOException {
        ICjDocument doc = read("@startuml\npackage P {\n  class P\n}\n@enduml\n");
        assertThat(tree(doc)).isEqualTo("P{P.P}");
    }

    @Test
    @DisplayName("a package is a node holding a graph of its content, so a link to the package is an edge to it")
    void linkToPackage() throws IOException {
        String puml = """
                @startuml
                package "Domain Model" as dom <<Frame>> {
                  class Order
                }
                package infra <<Layer>> {
                }
                class App
                App --> dom
                dom ..> infra
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(tree(doc)).isEqualTo("App, dom{Order}, infra{}");
        assertNoDanglingEdges(doc);
        assertThat(doc.edgesAll().count()).isEqualTo(2);
        ICjNode dom = node(doc, "dom");
        assertThat(dom.labelEntries().getFirst().value()).isEqualTo("Domain Model");
        assertThat(prop(dom.jsonValue(), PlantUmlReader.PROP_PACKAGE_STYLE)).isEqualTo("frame");
        assertThat(prop(node(doc, "infra").jsonValue(), PlantUmlReader.PROP_STEREOTYPE)).isEqualTo("Layer");

        String out = roundtrip(puml);
        assertThat(out).contains("package \"Domain Model\" as dom <<Frame>> {");
        assertThat(out).contains("package infra <<Layer>> {");
        assertThat(out).contains("App --> dom");
        assertThat(tree(read(out))).isEqualTo(tree(doc));
    }

    @Test
    @DisplayName("a note is a node of type note, with its text as label, and its link is an edge")
    void notes() throws IOException {
        String puml = """
                @startuml
                class A
                note as N1
                line1
                line2
                end note
                note left of A : hi
                N1 .. A
                @enduml
                """;
        ICjDocument doc = read(puml);
        ICjNode n1 = node(doc, "N1");
        assertThat(n1.types().map(t -> t.type()).toList()).containsExactly(PlantUmlReader.NOTE_TYPE);
        assertThat(n1.labelEntries().getFirst().value()).isEqualTo("line1\nline2");
        assertThat(prop(n1.jsonValue(), "uml:kind")).isNull();
        assertThat(nodeIds(doc)).hasSize(3); // A, N1 and the note left of A
        assertThat(doc.edgesAll().count()).isEqualTo(2);
        assertNoDanglingEdges(doc);

        String out = roundtrip(puml);
        assertThat(out).contains("note as N1\nline1\nline2\nend note");
        assertThat(read(out).nodesAll().filter(n -> n.types().findAny().isPresent()).count()).isEqualTo(2);
    }

    @Test
    @DisplayName("stereotypes and generics are node data")
    void stereotypesAndGenerics() throws IOException {
        String puml = """
                @startuml
                class "Big" as Foo<T> <<S>>
                class Bar<K,V> <<One>> <<Two>>
                class Baz <<entity>> {
                  +id
                }
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(prop(node(doc, "Foo").jsonValue(), PlantUmlReader.PROP_GENERIC)).isEqualTo("T");
        assertThat(prop(node(doc, "Foo").jsonValue(), PlantUmlReader.PROP_STEREOTYPE)).isEqualTo("S");
        assertThat(prop(node(doc, "Bar").jsonValue(), PlantUmlReader.PROP_GENERIC)).isEqualTo("K,V");
        assertThat(prop(node(doc, "Bar").jsonValue(), PlantUmlReader.PROP_STEREOTYPE)).isEqualTo("One, Two");
        assertThat(prop(node(doc, "Baz").jsonValue(), PlantUmlReader.PROP_STEREOTYPE)).isEqualTo("entity");

        String out = roundtrip(puml);
        assertThat(out).contains("class \"Big\" as Foo<T> <<S>>");
        assertThat(out).contains("class Bar<K,V> <<One>> <<Two>>");
    }

    @Test
    @DisplayName("cardinalities stay at their end, also when the arrow is turned around")
    void cardinalities() throws IOException {
        String puml = """
                @startuml
                class A
                class B
                A "1" *-- "many" B : owns
                B "0..1" <-- A
                @enduml
                """;
        ICjDocument doc = read(puml);
        List<String> edges = doc.edgesAll()
                .map(e -> e.endpoints().map(ep -> ep.node()).toList() + " " + prop(e.data().jsonValue(), PlantUmlReader.PROP_CARD_FROM)
                        + "/" + prop(e.data().jsonValue(), PlantUmlReader.PROP_CARD_TO))
                .sorted().toList();
        // `B "0..1" <-- A` reads as A --> B, with 0..1 at B, the target
        assertThat(edges).containsExactly("[A, B] 1/many", "[A, B] null/0..1");

        String out = roundtrip(puml);
        assertThat(out).contains("A \"1\" *-- \"many\" B : owns");
        assertThat(out).contains("A --> \"0..1\" B");
    }

    @Test
    @DisplayName("objects, maps and the other class-like kinds are nodes")
    void otherKinds() throws IOException {
        String puml = """
                @startuml
                object o1 {
                  name = "Bob"
                }
                map m {
                  k => v
                }
                dataclass D
                record R
                metaclass M
                stereotype St
                circle C
                diamond Di
                o1 --> m
                D --> Di
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(nodeIds(doc)).containsExactly("C", "D", "Di", "M", "R", "St", "m", "o1");
        assertThat(prop(node(doc, "o1").jsonValue(), "uml:kind")).isEqualTo("OBJECT");
        assertThat(prop(node(doc, "Di").jsonValue(), "uml:kind")).isEqualTo("STATE_CHOICE");
        assertThat(doc.edgesAll().count()).isEqualTo(2);
        String out = roundtrip(puml);
        assertThat(out).contains("object o1 {");
        assertThat(out).contains("diamond Di");
    }

    @Test
    @DisplayName("an association class is one edge: the two ends, and the class as a typed third endpoint")
    void associationClass() throws IOException {
        String puml = """
                @startuml
                class Student
                class Course
                class Enrollment
                class Grade
                (Student, Course) .. Enrollment
                (Student, Course) .. Grade
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertNoDanglingEdges(doc);
        List<String> edges = doc.edgesAll()
                .map(e -> e.edgeType().type() + e.endpoints().map(ep -> ep.node() + (ep.type() == null ? "" : ":" + ep.type())).sorted().toList())
                .sorted().toList();
        assertThat(edges).containsExactly(
                "association[Course, Enrollment:association-class, Student]",
                "association[Course, Grade:association-class, Student]");
        // CJ endpoints are unordered: the ends come back sorted
        String out = roundtrip(puml);
        assertThat(out).contains("(Course, Student) .. Enrollment");
    }

    /** Each edge as {@code type src[:port] -> tgt (style)}, sorted. */
    static List<String> edges(ICjDocument doc) {
        return doc.edgesAll().map(e -> {
            var from = e.endpoints().filter(ep -> ep.direction() == com.graphinout.base.cj.document.CjDirection.IN).findFirst().orElseThrow();
            var to = e.endpoints().filter(ep -> ep.direction() == com.graphinout.base.cj.document.CjDirection.OUT).findFirst().orElseThrow();
            return e.edgeType().type() + " " + from.node() + (from.port() == null ? "" : ":" + from.port()) + " -> " + to.node()
                    + " (" + prop(e.data().jsonValue(), "style") + ", line=" + prop(e.data().jsonValue(), "line") + ")";
        }).sorted().toList();
    }

    @Test
    @DisplayName("a lollipop is a realization to the interface it names, joined to a declared interface of that name")
    void lollipops() throws IOException {
        String puml = """
                @startuml
                class Foo
                class Baz
                interface Bar
                Foo -() Bar
                Bar ()-- Baz
                Foo --() Qux : provides
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(nodeIds(doc)).containsExactly("Bar", "Baz", "Foo"); // Qux is only named: an implied node
        assertThat(edges(doc)).containsExactly(
                "provides Foo -> Qux (lollipop, line=realization)",
                "realization Baz -> Bar (lollipop, line=null)",
                "realization Foo -> Bar (lollipop, line=null)");

        String out = roundtrip(puml);
        assertThat(out).contains("Foo -() Bar");
        assertThat(out).contains("Baz -() Bar");
        assertThat(out).contains("Foo -() Qux : provides");
        assertThat(out).doesNotContain("class Qux");
        assertThat(edges(read(out))).isEqualTo(edges(doc));
    }

    @Test
    @DisplayName("a socket is a dependency on the interface it requires")
    void sockets() throws IOException {
        String puml = """
                @startuml
                class Baz
                class Quux
                Baz -( Bar
                Bar )- Quux
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(nodeIds(doc)).containsExactly("Bar", "Baz", "Quux");
        assertThat(edges(doc)).containsExactly(
                "dependency Baz -> Bar (socket, line=null)",
                "dependency Quux -> Bar (socket, line=null)");
        String out = roundtrip(puml);
        assertThat(out).contains("Baz -( Bar");
        assertThat(out).contains("Quux -( Bar");
    }

    @Test
    @DisplayName("a map's rows are node data, and a linked row is an edge from the map's port of that name")
    void mapRows() throws IOException {
        String puml = """
                @startuml
                object London
                map CapitalCity {
                  UK *-> London
                  USA => Washington
                  Germany => Berlin
                }
                @enduml
                """;
        ICjDocument doc = read(puml);
        ICjNode map = node(doc, "CapitalCity");
        assertThat(prop(map.jsonValue(), "USA")).isEqualTo("Washington");
        assertThat(prop(map.jsonValue(), "Germany")).isEqualTo("Berlin");
        assertThat(map.ports().map(port -> port.id()).toList()).containsExactly("UK");
        assertThat(edges(doc)).containsExactly("association CapitalCity:UK -> London (null, line=null)");

        String out = roundtrip(puml);
        assertThat(out).contains("map CapitalCity {\nGermany => Berlin\nUSA => Washington\nUK *-> London\n}");
        assertThat(edges(read(out))).isEqualTo(edges(doc));
    }

    @Test
    @DisplayName("a link to or from a map row or a class member goes to that node's port")
    void portLinks() throws IOException {
        String puml = """
                @startuml
                object next
                object add_new
                map Queue {
                  0 => first_path
                  1 => second_path
                  empty =>
                }
                class Foo {
                  bar : int
                }
                Queue::0 --> next
                add_new --> Queue::1
                Foo::bar --> next
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(prop(node(doc, "Queue").jsonValue(), "0")).isEqualTo("first_path");
        assertThat(prop(node(doc, "Queue").jsonValue(), "empty")).isEqualTo(""); // an empty row is data too
        assertThat(node(doc, "Queue").ports().map(port -> port.id()).sorted().toList()).containsExactly("0", "1");
        assertThat(node(doc, "Foo").ports().map(port -> port.id()).toList()).containsExactly("bar");
        String out = roundtrip(puml);
        assertThat(out).contains("Queue::0 --> next"); // row 0 has a value: the link stays outside the map
        assertThat(out).contains("add_new --> Queue::1");
        assertThat(out).contains("Foo::bar --> next");
        assertThat(prop(node(read(out), "Queue").jsonValue(), "0")).isEqualTo("first_path");
    }

    @Test
    @DisplayName("an inner class is a node in a graph inside its outer class; written beside it")
    void innerClasses() throws IOException {
        String puml = """
                @startuml
                package p {
                  class Outer
                }
                class X
                X --> p.Outer.Inner
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(tree(doc)).isEqualTo("X, p{Outer{Inner}}");
        assertThat(prop(node(doc, "Outer").jsonValue(), "uml:kind")).isEqualTo("CLASS");
        assertNoDanglingEdges(doc);
        String out = roundtrip(puml);
        assertThat(read(out).nodesAll().count()).isEqualTo(doc.nodesAll().count());
        assertThat(read(out).edgesAll().count()).isEqualTo(doc.edgesAll().count());
    }

    @Test
    @DisplayName("names in brackets or parentheses keep them; a port on a quoted name stays")
    void awkwardNames() throws IOException {
        String puml = """
                @startuml
                class Y
                class "a b" {
                  p : int
                }
                Y --> "[X]"
                Y --> "(Z)"
                "a b::p" --> Y
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(nodeIds(doc)).containsExactly("Y", "a b", "[X]", "(Z)");
        String out = roundtrip(puml);
        assertThat(out).contains("class \"[[X]]\"");
        assertThat(out).contains("\"a b::p\" --> Y");
        assertThat(nodeIds(read(out))).containsExactly("Y", "a b", "[X]", "(Z)");
    }

    @Test
    @DisplayName("a port whose `node::port` is also a class name is linked before that class is declared")
    void portLikeClassName() throws IOException {
        String puml = """
                @startuml
                Stream *-- input::Device
                class input::Device {
                  x : int
                }
                X --> input::Device
                @enduml
                """;
        ICjDocument doc = read(puml);
        assertThat(edges(doc)).containsExactly("composition Stream -> input (null, line=null)",
                "association X -> input::Device (null, line=null)");
        String out = roundtrip(puml);
        assertThat(out).contains("class input\nStream *-- input::Device\nclass \"input::Device\" {");
        assertThat(edges(read(out))).isEqualTo(edges(doc));
    }

    @Test
    @DisplayName("a quoted id with its own label, or at an association class, is written with a plain alias")
    void aliases() throws IOException {
        // as from another format: ids PlantUML must quote, where it takes no quotes
        ICjDocument doc = com.graphinout.base.cj.document.CjDocuments.parseCjJsonString("test", """
                {"graphs": [{
                  "nodes": [{"id": "n 1", "label": {"entries": [{"value": "Node One"}]}}, {"id": "a b"}, {"id": "B"}, {"id": "C"},
                            {"id": "my note", "types": ["note"], "label": {"entries": [{"value": "hello"}]}}],
                  "edges": [{"type": "association", "endpoints": [{"node": "a b"}, {"node": "B"},
                            {"node": "C", "type": "association-class"}]}]
                }]}
                """);
        String out = PlantUmlWriter.toPlantUml(doc);
        assertThat(out).contains("class \"Node One\" as n_1");
        assertThat(out).contains("class \"a b\" as a_b");
        assertThat(out).contains("(B, a_b) .. C"); // CJ endpoints are unordered: they come sorted
        assertThat(out).contains("note as my_note\nhello\nend note");
        ICjDocument back = read(out);
        assertThat(nodeIds(back)).containsExactly("n_1", "a_b", "B", "C", "my_note");
        assertThat(back.edgesAll().filter(e -> e.endpoints().count() == 3).count()).isEqualTo(1);
        assertThat(PlantUmlWriter.toPlantUml(back)).isEqualTo(out);
    }

    @Test
    @DisplayName("a multi-line label keeps its line break")
    void multiLineLabel() throws IOException {
        String puml = "@startuml\nclass A\nclass B\nA --> B : line1\\nline2\nclass \"two\\nlines\" as C\n@enduml\n";
        ICjDocument doc = read(puml);
        assertThat(doc.edgesAll().findFirst().orElseThrow().edgeType().type()).isEqualTo("line1\nline2");
        assertThat(node(doc, "C").labelEntries().getFirst().value()).isEqualTo("two\nlines");
        String out = roundtrip(puml);
        assertThat(out).contains("A --> B : line1\\nline2");
        assertThat(out).contains("class \"two\\nlines\" as C");
    }


    @Test
    @DisplayName("members are structured: kind, visibility, modifiers, name, parameters, type, and the text as written")
    void structuredMembers() throws IOException {
        String puml = """
                @startuml
                class A {
                  - count : int
                  + {static} run(x : int) : void
                  -- events --
                  {abstract} String name
                }
                @enduml
                """;
        ICjDocument doc = read(puml);
        IJsonValue members = node(doc, "A").jsonValue().asObject().get(PlantUmlReader.PROP_MEMBERS);
        assertThat(members.isArray()).isTrue();
        List<String> shown = new java.util.ArrayList<>();
        members.asArray().forEach(m -> shown.add(prop(m, "kind") + " " + prop(m, "visibility") + " " + prop(m, "name")
                + " " + prop(m, "parameters") + " " + prop(m, "type") + " " + prop(m, "text")));
        assertThat(shown).containsExactly(
                "field - count null int - count : int",
                "method + run x : int void + {static} run(x : int) : void",
                "separator null null null null -- events --",
                "field null name null String {abstract} String name").inOrder();
        IJsonValue run = members.asArray().get(1);
        assertThat(run.asObject().get("static").asBoolean()).isTrue();
        assertThat(roundtrip(puml)).contains("class A {\n- count : int\n+ {static} run(x : int) : void\n-- events --\n"
                + "{abstract} String name\n}");
    }

    @Test
    @DisplayName("presentation is plantuml:* data: colors, urls, the title, hidden links")
    void presentationData() throws IOException {
        ICjDocument doc = read("""
                @startuml
                title Shapes
                left to right direction
                class A [[http://example.com/a]] #pink
                class B
                A -[hidden]-> B
                A -[#red,dashed]up-> B
                @enduml
                """);
        assertThat(prop(doc.graphs().findFirst().orElseThrow().jsonValue(), "plantuml:title")).isEqualTo("Shapes");
        assertThat(prop(doc.graphs().findFirst().orElseThrow().jsonValue(), "plantuml:direction")).isEqualTo("left-to-right");
        assertThat(prop(node(doc, "A").jsonValue(), "plantuml:color")).isEqualTo("#pink");
        assertThat(prop(node(doc, "A").jsonValue(), "plantuml:url")).isEqualTo("http://example.com/a");
        List<String> edges = doc.edgesAll().map(e -> e.edgeType().type() + " hidden=" + prop(e.data().jsonValue(), "plantuml:hidden")
                + " dir=" + prop(e.data().jsonValue(), "plantuml:direction")).sorted().toList();
        assertThat(edges).containsExactly("association hidden=true dir=null", "dependency hidden=null dir=up");
    }

    @Test
    @DisplayName("the reader never opens what an !include names: it is reported, and the rest is read")
    void includeIsReported() throws IOException {
        List<String> problems = new java.util.ArrayList<>();
        CjWriter2CjDocumentWriter docWriter = new CjWriter2CjDocumentWriter();
        PlantUmlReader reader = new PlantUmlReader();
        reader.setContentErrorHandler(e -> problems.add(e.getMessage()));
        reader.read(SingleInputSource.of("test.puml", """
                @startuml
                !include /etc/passwd
                !$x = %getenv("HOME")
                class A
                @enduml
                """), new CjStream2CjWriter(docWriter, true));
        assertThat(nodeIds(docWriter.resultDoc())).containsExactly("A");
        assertThat(problems).hasSize(2);
        assertThat(problems.get(0)).contains("Not read");
        assertThat(problems.get(1)).contains("Not evaluated");
    }

}
