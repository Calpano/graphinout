package com.graphinout.reader.dot;

import org.jspecify.annotations.Nullable;
import com.graphinout.base.cj.document.ICjDocument;
import com.graphinout.base.cj.document.ICjEdge;
import com.graphinout.base.cj.document.ICjGraph;
import com.graphinout.base.cj.document.ICjHasData;
import com.graphinout.base.cj.document.ICjHasLabel;
import com.graphinout.base.cj.document.ICjLabelEntry;
import com.graphinout.base.cj.document.ICjNode;
import com.graphinout.foundation.pure.json.document.IJsonObject;
import com.graphinout.foundation.pure.json.document.IJsonValue;
import com.graphinout.base.text.TextReader;
import com.graphinout.base.text.TextWriterOnStringBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static com.google.common.truth.Truth.assertThat;

/**
 * Behaviour pinned against Graphviz itself.
 *
 * <p>Every expectation here was produced by running {@code dot} on the source in
 * the test and reading its output, not by reasoning about the grammar. Where the
 * two could differ the comment says what {@code dot} printed, so a later reader of
 * this file can check the claim without installing anything.
 *
 * <p>The cases come from 3,767 DOT files -- the Graphviz test corpus and a sweep of
 * GitHub -- read both with this reader and with a transliteration of Graphviz's own
 * cgraph, and compared.
 */
class DotGraphvizFidelityTest {

    private static ICjDocument read(String dot) {
        DotLines2CjDocument b = new DotLines2CjDocument(e -> {});
        // content(), not TextReader.read(): the latter normalises line breaks
        b.content(dot);
        return b.resultDocument();
    }

    private static List<String> edges(ICjDocument doc) {
        List<String> out = new ArrayList<>();
        doc.graphs().forEach(g -> collect(g, out));
        return out;
    }

    private static void collect(ICjGraph g, List<String> out) {
        g.edges().forEach(e -> {
            List<String> ends = new ArrayList<>();
            e.endpoints().forEach(ep -> ends.add(ep.node()));
            out.add(String.join("->", ends));
        });
        g.graphs().forEach(sub -> collect(sub, out));
    }

    private static void assertEdges(String dot, String... expected) {
        assertThat(edges(read(dot))).containsExactlyElementsIn(expected).inOrder();
    }

    /** One data value of an object, or null if it has none. */
    private static @Nullable String dataString(ICjHasData holder, String key) {
        IJsonValue v = holder.jsonValue();
        IJsonObject o = v == null ? null : v.asObjectOrNull();
        IJsonValue got = o == null ? null : o.get(key);
        return got == null ? null : got.asString();
    }

    private static List<String> nodeIds(ICjDocument doc) {
        List<String> out = new ArrayList<>();
        doc.graphs().forEach(g -> g.nodes().forEach(n -> out.add(n.id())));
        return out;
    }

    private static String nodeData(ICjDocument doc, String id, String key) {
        for (ICjNode n : doc.graphs().findFirst().orElseThrow().nodes().toList()) {
            if (n.id().equals(id)) {
                return data(n, key);
            }
        }
        return null;
    }

    private static String data(ICjHasData hasData, String key) {
        IJsonValue v = hasData.jsonValue();
        IJsonObject o = v == null ? null : v.asObjectOrNull();
        IJsonValue x = o == null ? null : o.get(key);
        return x == null ? null : x.asString();
    }

    @Nested
    @DisplayName("default attribute statements")
    class Defaults {

        /** `dot -Tplain` gives a shape=box and b shape=circle. */
        @Test
        void applyToNodesCreatedAfterThem() {
            ICjDocument doc = read("digraph{ node[shape=box]; a; node[shape=circle]; b }");
            assertThat(nodeData(doc, "a", "shape")).isEqualTo("box");
            assertThat(nodeData(doc, "b", "shape")).isEqualTo("circle");
        }

        /** A node an edge statement creates takes the defaults too. */
        @Test
        void applyToNodesAnEdgeCreates() {
            ICjDocument doc = read("digraph{ node[shape=diamond]; a -> b }");
            assertThat(nodeData(doc, "b", "shape")).isEqualTo("diamond");
        }

        /** The node's own attribute wins over the default. */
        @Test
        void yieldToAnExplicitAttribute() {
            ICjDocument doc = read("digraph{ node[shape=box]; a [shape=circle] }");
            assertThat(nodeData(doc, "a", "shape")).isEqualTo("circle");
        }

        /** attr_list repeats: `[a][b]` is one statement, not two. */
        @Test
        void mayBeWrittenAsSeveralLists() {
            ICjDocument doc = read("digraph{ node[shape=box][color=red]; a }");
            assertThat(nodeData(doc, "a", "shape")).isEqualTo("box");
            assertThat(nodeData(doc, "a", "color")).isEqualTo("red");
        }
    }

    @Nested
    @DisplayName("strict")
    class Strict {

        /** dot draws one edge: a second `a -> b` returns the first. */
        @Test
        void mergesParallelEdges() {
            assertThat(edges(read("strict digraph{ a->b; a->b }"))).hasSize(1);
        }

        /** Undirected, the pair is unordered, so these are the same edge. */
        @Test
        void treatsAnUndirectedPairAsUnordered() {
            assertThat(edges(read("strict graph{ a--b; b--a }"))).hasSize(1);
        }

        /** Directed, they are two different edges. */
        @Test
        void keepsBothDirectionsOfADirectedPair() {
            assertThat(edges(read("strict digraph{ a->b; b->a }"))).hasSize(2);
        }

        /** A self loop is an ordinary pair; dot draws it. */
        @Test
        void keepsASelfLoop() {
            assertThat(edges(read("strict digraph{ a->a }"))).hasSize(1);
        }
    }

    @Nested
    @DisplayName("edge statements")
    class Edges {

        /** `dot -Tplain` on this prints edges a b, a c and a d. */
        @Test
        void expandACommaSeparatedEndpointList() {
            assertThat(edges(read("digraph{ a->b,c,d }")))
                    .containsExactly("a->b", "a->c", "a->d");
        }

        /** A group may hold statements, so this is three edges, not two. */
        @Test
        void expandAGroupThatHoldsItsOwnEdges() {
            assertThat(edges(read("digraph{ a -> { b -> c } }")))
                    .containsExactly("a->b", "a->c", "b->c");
        }
    }

    @Nested
    @DisplayName("text is not tidied")
    class Text {

        /**
         * Only {@code \"} is a string escape. {@code \\l} and {@code \\N} are LABEL
         * escapes the renderer reads later, so the backslash has to survive:
         * {@code label="x\\ly\\\\z"} comes back out of {@code dot -Tcanon} unchanged.
         */
        @Test
        void keepTheBackslashOfALabelEscape() {
            ICjDocument doc = read("digraph{ a [label=\"x\\ly\"] }");
            assertThat(doc.graphs().findFirst().orElseThrow().nodes()
                    .findFirst().orElseThrow().label().entries()
                    .findFirst().orElseThrow().value()).isEqualTo("x\\ly");
        }

        /** A doubled backslash stays two characters, as cgraph's addstr does. */
        @Test
        void keepADoubledBackslashAsTwo() {
            ICjDocument doc = read("digraph{ \"a\\\\b\" }");
            assertThat(nodeIds(doc)).containsExactly("a\\\\b");
        }

        /** A backslash before a newline is a line continuation: both go. */
        @Test
        void joinALineContinuation() {
            ICjDocument doc = read("digraph{ \"a\\\nb\" }");
            assertThat(nodeIds(doc)).containsExactly("ab");
        }

        /**
         * A quoted string may hold a CR LF and Graphviz keeps both bytes. It measures
         * a label per byte, so dropping the CR shortens the label and moves the
         * nodes around it.
         */
        @Test
        void keepCarriageReturnsInsideAQuotedString() {
            ICjDocument doc = read("digraph{ \"a\r\nb\" }");
            assertThat(nodeIds(doc)).containsExactly("a\r\nb");
        }
    }

    @Nested
    @DisplayName("identifiers")
    class Ids {

        /** DOT's ID is [a-zA-Z\200-\377], so every byte from 128 up is a letter. */
        @Test
        void mayHoldBytesAbove127() {
            assertThat(nodeIds(read("digraph{ S₁₂ -> q▷ }")))
                    .containsExactly("S₁₂", "q▷");
        }

        /** Keywords are case-independent. */
        @Test
        void openAGraphWhateverTheKeywordsCase() {
            assertThat(nodeIds(read("diGraph{ a }"))).containsExactly("a");
        }

        /** A byte-order mark before the keyword is skipped. */
        @Test
        void skipAByteOrderMark() {
            assertThat(nodeIds(read("﻿digraph{ a }"))).containsExactly("a");
        }
    }

    @Nested
    @DisplayName("creation order")
    class Order {

        /** Graphviz makes a, b, c: the group is read before c. */
        @Test
        void followsTheOrderNamesAreRead() {
            assertThat(nodeIds(read("digraph{{a;b}->c;}"))).containsExactly("a", "b", "c").inOrder();
        }

        /** A node in a subgraph is made before one written after the subgraph. */
        @Test
        void spansSubgraphBoundaries() {
            assertThat(nodeIds(read("digraph{ a; subgraph{b}; c }")))
                    .containsExactly("a", "b", "c").inOrder();
        }

        /** The left end of an edge is named first, so it is made first. */
        @Test
        void makesTheLeftEndOfAnEdgeFirst() {
            assertThat(nodeIds(read("digraph{ a -> {b c} }")))
                    .containsExactly("a", "b", "c").inOrder();
        }

        /** One object per node, however many scopes name it. */
        @Test
        void givesANodeNamedTwiceOneLabel() {
            ICjDocument doc = read("digraph{ A [label=\"x\"]; subgraph s { A [label=\"y\"] } }");
            assertThat(doc.graphs().findFirst().orElseThrow().nodes()
                    .findFirst().orElseThrow().label().entries().count()).isEqualTo(1);
        }
    }

    @Nested
    @DisplayName("a file of several graphs")
    class ManyGraphs {

        /** Graphviz draws every graph in the file; CJ holds every one. */
        @Test
        void areAllRead() {
            ICjDocument doc = read("digraph A{a} digraph B{b}");
            assertThat(doc.graphs().count()).isEqualTo(2);
        }

        /** Each is its own world: the same name in two graphs is two nodes. */
        @Test
        void doNotShareNodes() {
            ICjDocument doc = read("digraph A{x} digraph B{x}");
            assertThat(doc.graphs().mapToLong(g -> g.nodes().count()).sum()).isEqualTo(2);
        }
    }

    // ---- the comma endpoint list, and what it is not ----

    /**
     * A comma at statement level builds an endpoint LIST, where a semicolon
     * separates statements. {@code dot -Tcanon} on {@code digraph{A, B -> C}}:
     * <pre>
     * digraph { node [label="\\N"]; A -> C; B -> C; }
     * </pre>
     * and on {@code digraph{A; B -> C}} only {@code A; B -> C;}.
     */
    @Test
    void aCommaListMakesOneEdgePerTail() {
        assertEdges("digraph{A, B -> C}", "A->C", "B->C");
        assertEdges("digraph{A, B, C -> D}", "A->D", "B->D", "C->D");
        assertEdges("digraph{A; B -> C}", "B->C");
    }

    /**
     * The list is read before the attr_list, which then applies to every member.
     * {@code dot -Tcanon} on {@code digraph{A, B [color=red]}} gives
     * {@code A[color=red]; B[color=red];}.
     */
    @Test
    void aCommaListSharesItsAttributes() {
        ICjDocument doc = read("digraph{A, B [color=red]}");
        ICjGraph g = doc.graphs().findFirst().orElseThrow();
        g.nodes().forEach(n -> assertThat(dataString(n, "color")).isEqualTo("red"));
    }

    /**
     * A keyword cannot stand in for a node name, so a comma before one is not a
     * list. {@code dot} on {@code digraph G { A -> { B, subgraph { C; D } }; }}:
     * <pre>
     * Error: syntax error in line 2 near 'subgraph'
     * </pre>
     */
    @Test
    void aKeywordAfterACommaIsNotANodeName() {
        assertThrows(Exception.class,
                () -> read("digraph G { A -> { B, subgraph { C; D } }; }"));
    }

    /**
     * Node defaults apply where a node is CREATED and nowhere else. Naming it
     * again cannot put a default back over a value it already has. From
     * {@code dot -Tplain} on
     * {@code digraph{node [shape=box]; a [shape=plaintext]; {rank=same; a;}}}
     * the node is drawn {@code plaintext}, not {@code box}.
     */
    @Test
    void namingANodeAgainTakesNoDefaults() {
        ICjDocument doc = read(
                "digraph{node [shape=box]; a [shape=plaintext]; {rank=same; a;}}");
        ICjGraph g = doc.graphs().findFirst().orElseThrow();
        assertThat(dataString(g.nodes().findFirst().orElseThrow(), "shape"))
                .isEqualTo("plaintext");
    }

    // ---- a subgraph as an edge endpoint ----

    /**
     * A subgraph endpoint stands for every node UNDER it, nested subgraphs
     * included. {@code dot -Tplain} edge lines:
     * <pre>
     * digraph{ { { a b } } -> z }                      a->z b->z
     * digraph{ subgraph s { a; subgraph t { b }; c } -> z }   a->z b->z c->z
     * </pre>
     * Taking only the subgraph's own nodes made the first one no edge at all.
     */
    @Test
    void aSubgraphEndpointReachesIntoNestedSubgraphs() {
        assertEdges("digraph{ { { a b } } -> z }", "a->z", "b->z");
        assertEdges("digraph{ subgraph s { a; subgraph t { b }; c } -> z }",
                "a->z", "b->z", "c->z");
    }

    /**
     * The expansion follows each node's CREATION order, not the order it is
     * named inside the subgraph -- cgraph holds a graph's nodes in a set ordered
     * by creation sequence. For {@code digraph{ b; subgraph s { a; b } -> z }}
     * {@code dot -Tplain} prints
     * <pre>
     * edge b z ...
     * edge a z ...
     * </pre>
     * though {@code a} is named first in the subgraph: {@code b} was made
     * earlier. Edge creation order decides tie-breaks, so this is not cosmetic.
     */
    @Test
    void aSubgraphEndpointExpandsInCreationOrder() {
        assertEdges("digraph{ b; subgraph s { a; b } -> z }", "b->z", "a->z");
    }

    /**
     * DOT keywords are case-independent, so {@code NODE [...]} is the node
     * default statement. {@code dot -Tcanon} on
     * {@code digraph{ NODE [color=red]; a -> b }}:
     * <pre>
     * digraph { node [color=red,label="\\N"]; a -> b; }
     * </pre>
     * The lookahead matched the keyword either way, but the comparison that
     * chose WHICH defaults to fill was case-sensitive, so an uppercase node
     * default went to the edges instead and left the nodes uncoloured.
     */
    @Test
    void anUppercaseKeywordIsStillTheNodeDefault() {
        for (String kw : List.of("node", "NODE", "Node")) {
            ICjDocument doc = read("digraph{ " + kw + " [color=red]; a -> b }");
            ICjGraph g = doc.graphs().findFirst().orElseThrow();
            g.nodes().forEach(n -> assertThat(dataString(n, "color")).isEqualTo("red"));
        }
    }

    private static String write(ICjDocument doc) {
        TextWriterOnStringBuilder out = new TextWriterOnStringBuilder();
        CjDocument2Dot.toDotSyntax(doc, out);
        return out.toString();
    }

    private static ICjNode node(ICjDocument doc, String id) {
        return doc.graphs().findFirst().orElseThrow().nodes().filter(n -> id.equals(n.id())).findFirst().orElseThrow();
    }

    private static List<String> labels(ICjHasLabel hasLabel) {
        return hasLabel.labelEntries().stream().map(ICjLabelEntry::value).toList();
    }

    /**
     * Attribute names are case-sensitive, unlike keywords: {@code dot -Tplain} labels the nodes of
     * {@code digraph{ a [Label=x]; b [label=mine, Label=other] }} {@code a} and {@code mine}.
     */
    @Test
    void anUppercaseLabelIsNotTheLabel() {
        ICjDocument doc = read("digraph{ a [Label=x]; b [label=mine, Label=other]; a -> b [label=e, LABEL=f] }");
        assertThat(labels(node(doc, "a"))).isEmpty();
        assertThat(dataString(node(doc, "a"), "Label")).isEqualTo("x");
        assertThat(labels(node(doc, "b"))).containsExactly("mine");
        assertThat(dataString(node(doc, "b"), "Label")).isEqualTo("other");
        ICjEdge edge = doc.graphs().findFirst().orElseThrow().edges().findFirst().orElseThrow();
        assertThat(labels(edge)).containsExactly("e");
        assertThat(write(doc)).contains("Label=\"other\"");
    }

    /** {@code dot -Tplain} shows {@code xyz} for {@code digraph{ a [label="x" + "y" + "z"] }}. */
    @Test
    void quotedStringsJoinedByPlusAreOne() {
        ICjDocument doc = read("digraph{ a [label=\"x\" + \"y\"\n + \"z\", shape=box]; \"b\" + \"c\" }");
        assertThat(labels(node(doc, "a"))).containsExactly("xyz");
        assertThat(dataString(node(doc, "a"), "shape")).isEqualTo("box");
        assertThat(nodeIds(doc)).containsExactly("a", "bc").inOrder();
    }

    /** Written as {@code label="<<b>x</b>>"}, {@code dot} draws the markup as text. */
    @Test
    void anHtmlEdgeLabelIsWrittenAsHtml() {
        assertThat(write(read("digraph{ a -> b [label=<<b>x</b>>] }"))).contains("label=<<b>x</b>>");
        assertThat(write(read("digraph{ a -> b [label=\"<b>x</b>\"] }"))).contains("label=\"<b>x</b>\"");
    }

    /**
     * A name that is a keyword must be quoted: {@code "node" [color=red]} is a red node, {@code node [color=red]} the
     * default for all others, and {@code subgraph;} a syntax error.
     */
    @Test
    void aNameThatIsAKeywordIsWrittenQuoted() {
        for (String kw : List.of("node", "edge", "graph", "digraph", "subgraph", "strict", "Node", "GRAPH")) {
            String q = '"' + kw + '"';
            String written = write(read("digraph " + q + " { " + q + " [color=red]; " + q + " -> x; subgraph " + q + " { x } }"));
            assertThat(written).contains("digraph " + q + " {");
            assertThat(written).contains(q + " [color=\"red\"];");
            assertThat(written).contains(q + " -> x;");
            assertThat(written).contains("subgraph " + q + " {");
            assertThat(nodeIds(read(written))).containsExactly(kw, "x").inOrder();
        }
    }
}
