package com.graphinout.reader.plantuml.pure;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.google.common.truth.Truth.assertThat;

class PumlClassParserTest {

    private static PumlDiagram parse(String body) {
        PumlDiagram d = PumlClassParser.parse(PumlSource.diagrams("@startuml\n" + body + "\n@enduml\n").get(0));
        assertThat(problems(d)).isEmpty();
        return d;
    }

    private static List<String> problems(PumlDiagram d) {
        List<String> r = new ArrayList<>();
        for (PumlDiagram.Problem p : d.problems) {
            r.add(p.line + ": " + p.message + ": " + p.text);
        }
        return r;
    }

    private static PumlEntity entity(PumlDiagram d, String key) {
        for (PumlEntity e : d.entities) {
            if (e.key().equals(key)) {
                return e;
            }
        }
        throw new AssertionError("no " + key + " in " + keys(d));
    }

    private static List<String> keys(PumlDiagram d) {
        List<String> r = new ArrayList<>();
        for (PumlEntity e : d.entities) {
            r.add(e.key() + ":" + e.kind);
        }
        return r;
    }

    private static List<String> links(PumlDiagram d) {
        List<String> r = new ArrayList<>();
        for (PumlLink l : d.links) {
            r.add(l.end1.entity.key() + (l.end1.port == null ? "" : "::" + l.end1.port) + " " + l.end1.decoration + "-"
                    + l.line + "-" + l.end2.decoration + " " + l.end2.entity.key()
                    + (l.end2.port == null ? "" : "::" + l.end2.port) + (l.label == null ? "" : " : " + l.label));
        }
        return r;
    }

    @Test
    void classes() {
        PumlDiagram d = parse("""
                abstract class A<T> <<entity>> #pink ##[dashed]blue {
                  - int x
                  + {static} String name()
                  {abstract} void run(int a, String b) : void
                  --
                }
                interface "Shown" as I
                static class S extends A, B implements I
                -enum E $tag1 $tag2
                """);
        PumlEntity a = entity(d, "A");
        assertThat(a.kind).isEqualTo("ABSTRACT_CLASS");
        assertThat(a.generic).isEqualTo("T");
        assertThat(a.stereotypes).containsExactly("entity");
        assertThat(a.color).isEqualTo("#pink");
        assertThat(a.lineColor).isEqualTo("blue");
        assertThat(a.lineStyle).isEqualTo("dashed");
        assertThat(a.members).hasSize(4);
        assertThat(a.members.get(0).visibility).isEqualTo("-");
        assertThat(a.members.get(1).isStatic).isTrue();
        assertThat(a.members.get(1).kind).isEqualTo(PumlMember.METHOD);
        assertThat(a.members.get(2).isAbstract).isTrue();
        assertThat(a.members.get(3).kind).isEqualTo(PumlMember.SEPARATOR);
        assertThat(entity(d, "I").display).isEqualTo("Shown");
        assertThat(entity(d, "I").kind).isEqualTo("INTERFACE");
        assertThat(entity(d, "S").data).containsEntry("plantuml:static", "true");
        assertThat(entity(d, "E").visibility).isEqualTo("-");
        assertThat(entity(d, "E").tags).containsExactly("tag1", "tag2");
        assertThat(links(d)).containsExactly("A EXTENDS-SOLID-NONE S", "B EXTENDS-SOLID-NONE S",
                "I EXTENDS-DASHED-NONE S");
    }

    @Test
    void links() {
        PumlDiagram d = parse("""
                A "1" *-- "many" B : has >
                C <|.. D
                E -left-> F
                G o--o H : "x" y "z"
                (A, B) .. C
                P::port --> Q
                """);
        List<String> l = links(d);
        // `(A, B) .. C` splits the link between A and B at the association point
        assertThat(l).contains("A COMPOSITION-SOLID-NONE apoint1 : has");
        assertThat(l).contains("apoint1 NONE-SOLID-NONE B");
        assertThat(l).contains("apoint1 NONE-DASHED-NONE C");
        assertThat(l).contains("C EXTENDS-DASHED-NONE D");
        assertThat(l).contains("F ARROW-SOLID-NONE E"); // -left-> is stored inverted
        assertThat(l).contains("G AGGREGATION-SOLID-AGGREGATION H : y");
        assertThat(l).contains("P::port NONE-SOLID-ARROW Q");
        PumlLink first = d.links.stream().filter(x -> "has".equals(x.label)).findFirst().orElseThrow();
        assertThat(first.end1.label).isEqualTo("1");
        assertThat(d.links.stream().filter(x -> "many".equals(x.end2.label)).count()).isEqualTo(1);
        assertThat(first.labelDirection).isEqualTo(">");
    }

    @Test
    void packagesAndNotes() {
        PumlDiagram d = parse("""
                package p1 {
                  class A
                  package p2 <<Folder>> {
                    class B
                  }
                }
                namespace n.m {
                  class C
                }
                note "floating" as N1
                note left of A : on A
                note right of A
                  two
                  lines
                end note
                A --> B
                note on link : on the link
                """);
        assertThat(entity(d, "p1.A").kind).isEqualTo("CLASS");
        assertThat(entity(d, "p1.p2.B").kind).isEqualTo("CLASS");
        assertThat(entity(d, "n.m.C").kind).isEqualTo("CLASS");
        assertThat(entity(d, "N1").text).isEqualTo("floating");
        assertThat(d.links.get(d.links.size() - 1).note).isEqualTo("on the link");
    }

    @Test
    void mapsObjectsJson() {
        PumlDiagram d = parse("""
                object o1 {
                  name = "x"
                }
                map M {
                  k => v
                  link *--> o1
                }
                json J {
                  "a": [1, 2]
                }
                """);
        assertThat(entity(d, "o1").members.get(0).kind).isEqualTo(PumlMember.FIELD);
        assertThat(entity(d, "M").mapRows).containsEntry("k", "v");
        assertThat(entity(d, "M").mapRows).containsKey("link");
        assertThat(entity(d, "J").json).contains("\"a\"");
        assertThat(links(d)).contains("M::link NONE-SOLID-ARROW o1");
    }

    @Test
    void diagramData() {
        PumlDiagram d = parse("""
                title The Title
                left to right direction
                skinparam classBackgroundColor #eee
                hide empty members
                legend
                  a legend
                endlegend
                class A
                """);
        assertThat(d.data).containsEntry("plantuml:title", "The Title");
        assertThat(d.data).containsEntry("plantuml:direction", "left-to-right");
        assertThat(d.data).containsEntry("plantuml:legend", "a legend");
    }


    @Test
    void displaysStereotypesAndLabels() {
        PumlDiagram d = parse("""
                class "function<bool(int,std::vector<int> &)>" as F
                class S << (S,#FF7700) singleton >> << service >>
                class S << again >>
                class C
                class C as "Shown"
                A "1" -- "*" B : - owner
                A -- B : "«create»"
                Show "1" -- "*" Item
                hide <<x>>
                """);
        PumlEntity f = entity(d, "F");
        assertThat(f.display).isEqualTo("function");
        assertThat(f.generic).isEqualTo("bool(int,std::vector<int> &)");
        // the stereotypes written last replace those before
        assertThat(entity(d, "S").stereotypes).containsExactly("again");
        // a single-line class declaration keeps the display of a class that exists
        assertThat(entity(d, "C").display).isNull();
        assertThat(links(d)).containsAtLeast("A NONE-SOLID-NONE B : owner", "A NONE-SOLID-NONE B : create",
                "Show NONE-SOLID-NONE Item");
        assertThat(d.links.get(0).data).containsEntry("plantuml:visibility", "-");
        assertThat(d.data).containsEntry("plantuml:hide", "<<x>>");
    }

    @Test
    void spots() {
        PumlDiagram d = parse("class S << (S,#FF7700) singleton >>");
        PumlEntity s = entity(d, "S");
        assertThat(s.stereotypes).containsExactly("singleton");
        assertThat(s.data).containsEntry("plantuml:spot", "S");
        assertThat(s.data).containsEntry("plantuml:spotColor", "#FF7700");
    }

    @Test
    void elements() {
        PumlDiagram d = parse("""
                mix_actor Bob
                allowmixing
                port p1
                usecase/ U1
                actor :Joe:
                artifact message [
                    type Message struct {
                        str string
                    }
                ]
                interface vec as "Vector<A,
                B>"
                """);
        assertThat(entity(d, "Bob").data).containsEntry("plantuml:symbol", "actor");
        assertThat(entity(d, "p1").kind).isEqualTo("PORTIN");
        assertThat(entity(d, "U1").kind).isEqualTo("USECASE_BUSINESS");
        assertThat(entity(d, "Joe").kind).isEqualTo("DESCRIPTION");
        assertThat(entity(d, "message").display).isEqualTo("type Message struct {\n    str string\n}");
        assertThat(entity(d, "vec").display).isEqualTo("Vector<A,\nB>");
    }

    @Test
    void diagramCommands() {
        PumlDiagram d = parse("""
                class A
                class B
                A -- B
                B -- A
                constraint on links : {xor}
                sprite $s [4x2/16] {
                  0F0F
                  F0F0
                }
                sprite $t [4x2/16z] xA0B1
                page 2x3
                rotate
                mainframe The frame
                legend Short
                <style>class { BackgroundColor red }</style>
                """);
        assertThat(d.links.get(0).data).containsEntry("plantuml:constraint", "{xor}");
        assertThat(d.links.get(1).data).containsEntry("plantuml:constraint", "{xor}");
        assertThat(d.data.get("plantuml:sprite")).isEqualTo("s [4x2/16]\n0F0F\nF0F0\nt [4x2/16z] xA0B1");
        assertThat(d.data).containsEntry("plantuml:page", "2x3");
        assertThat(d.data).containsEntry("plantuml:rotate", "true");
        assertThat(d.data).containsEntry("plantuml:mainframe", "The frame");
        assertThat(d.data).containsEntry("plantuml:legend", "Short");
        assertThat(d.data).containsEntry("plantuml:style", "class { BackgroundColor red }");
    }

    @Test
    void neverReadsFiles() {
        PumlDiagram d = PumlClassParser.parse(PumlSource.diagrams("""
                @startuml
                sprite $s /etc/passwd
                <style file=/etc/style.css>
                class A
                @enduml
                """).get(0));
        assertThat(problems(d)).containsExactly("2: Sprite file not read: /etc/passwd: sprite $s /etc/passwd",
                "3: Style file not read: /etc/style.css: <style file=/etc/style.css>");
    }

    @Test
    void noteText() {
        PumlDiagram d = parse("""
                note as N
                    first\s
                      second
                end note
                A –> B
                """);
        // the common indent goes, the rest stays; an en dash is a dash
        assertThat(entity(d, "N").text).isEqualTo("first \n  second");
        assertThat(links(d)).containsExactly("A NONE-SOLID-ARROW B");
    }

    @Test
    void emptyLinesAmongMembers() {
        PumlDiagram d = parse("class A {\n a\n\n b()\n ..\n\n}\nclass B {\n}");
        assertThat(entity(d, "A").members.stream().map(m -> m.kind).toList())
                .containsExactly("field", "empty", "method", "separator", "empty").inOrder();
        assertThat(entity(d, "B").members).isEmpty();
    }

    @Test
    void hideAndShowInTheOrderWritten() {
        PumlDiagram d = parse("class A\nshow A members\nhide members\nhide circle\nremove $x\nrestore $y");
        assertThat(d.data).containsEntry("plantuml:hide-show", "show A members\nhide members\nhide circle");
        assertThat(d.data).containsEntry("plantuml:remove-restore", "remove $x\nrestore $y");
        assertThat(d.data).containsEntry("plantuml:hide", "members\ncircle");
        assertThat(d.data).containsEntry("plantuml:show", "A members");
    }

    @Test
    void sideAndColorOfANoteOnALink() {
        PumlDiagram d = parse("A --> B\nnote left on link #pink : hi\nB --> C\nnote on link\nho\nend note");
        assertThat(d.links.get(0).note).isEqualTo("hi");
        assertThat(d.links.get(0).notePosition).isEqualTo("left");
        assertThat(d.links.get(0).noteColor).isEqualTo("#pink");
        assertThat(d.links.get(1).note).isEqualTo("ho");
        assertThat(d.links.get(1).notePosition).isNull();
        assertThat(d.links.get(1).noteColor).isNull();
    }

    @Test
    void onlySomePackageStereotypesAreShapes() {
        PumlDiagram d = parse("package P <<Component>> {\n}\npackage Q <<Frame>> {\n}\ncomponent R {\n}");
        assertThat(entity(d, "P").packageStyle).isNull();
        assertThat(entity(d, "P").stereotypes).containsExactly("Component");
        assertThat(entity(d, "Q").packageStyle).isEqualTo("frame");
        assertThat(entity(d, "Q").stereotypes).isEmpty();
        assertThat(entity(d, "R").packageStyle).isEqualTo("component");
    }

    @Test
    void togetherIsForWhatIsMadeDirectlyInIt() {
        PumlDiagram d = parse("class A\ntogether {\nclass A\nclass B\nB --> C\npackage P {\nclass D\n}\nclass E\n}\nclass F");
        assertThat(d.entities.stream().filter(e -> e.data.containsKey("plantuml:together")).map(PumlEntity::key).toList())
                .containsExactly("B", "C", "P", "E");
    }

    @Test
    void sidesOfHeaderFooterAndLegend() {
        PumlDiagram d = parse("""
                class A
                left header : H
                center footer
                F
                end footer
                legend top right
                L
                end legend
                """);
        assertThat(d.data).containsEntry("plantuml:header", "H");
        assertThat(d.data).containsEntry("plantuml:header-align", "left");
        assertThat(d.data).containsEntry("plantuml:footer", "F");
        assertThat(d.data).containsEntry("plantuml:footer-align", "center");
        assertThat(d.data).containsEntry("plantuml:legend", "L");
        assertThat(d.data).containsEntry("plantuml:legend-align", "right");
        assertThat(d.data).containsEntry("plantuml:legend-valign", "top");
        assertThat(parse("class A\nleft header x\nheader \"y z\"").data).containsExactly("plantuml:header", "y z");
    }

    @Test
    void aLegendBelongsToItsPackage() {
        PumlDiagram d = parse("legend Whole\npackage P {\nclass A\nlegend left\nPart\nend legend\n}");
        assertThat(d.data).containsEntry("plantuml:legend", "Whole");
        assertThat(entity(d, "P").data).containsEntry("plantuml:legend", "Part");
        assertThat(entity(d, "P").data).containsEntry("plantuml:legend-align", "left");
    }

    @Test
    void spacesInAGenericAreKept() {
        assertThat(entity(parse("class A < T, U >"), "A").generic).isEqualTo(" T, U ");
    }
}
