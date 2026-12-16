package com.graphinout.reader.dot;

import com.graphinout.base.cj.document.ICjGraph;
import java.util.HashSet;
import java.util.IdentityHashMap;
import com.graphinout.base.cj.document.ICjLabelEntry;
import com.graphinout.base.cj.document.ICjEdgeMutable;
import com.graphinout.base.cj.document.CjDirection;
import com.graphinout.base.cj.document.ICjEndpointMutable;
import com.graphinout.base.cj.document.ICjGraphMutable;
import com.graphinout.base.cj.document.ICjHasDataMutable;
import com.graphinout.base.cj.document.ICjHasLabelMutable;
import com.graphinout.base.cj.document.ICjNodeMutable;
import com.graphinout.base.cj.document.ICjPortMutable;
import com.graphinout.base.cj.document.impl.CjDocumentElement;
import com.graphinout.base.text.ITextWriter;
import com.graphinout.foundation.pure.input.BaseOutput;
import com.graphinout.foundation.pure.input.ContentError;
import com.graphinout.foundation.pure.input.Location;
import com.graphinout.foundation.pure.json.document.IJsonObjectMutable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * DOT → CJ parser. Implements a practical subset of the DOT grammar sufficient for the bundled tests:
 * <li>[strict]? (di)graph [id]? '{' stmt_list '}'</li>
 * <li>stmt: node stmt, edge chain, subgraph (named/anonymous), assignment (id '=' id), attr lists [k=v,...]</li>
 * <li>default attribute statements (node[..], edge[..], graph[..]) and rank groups are parsed leniently. TODO
 * node/edge defaults are not copied into data; they are only used to resolve ports ({@code shape}, {@code label},
 * {@code headport}, {@code tailport})</li>
 * <li>TODO comments (//, /* * /, #) are stripped</li>
 * <p>
 * Mapping used:
 * <ul>
 * <li>graph/subgraph → ICjGraph (nested)</li>
 * <li>node → ICjNode</li>
 * <li>edge chain → ICjEdge with ordered endpoints (TODO direction left unspecified)</li>
 * <li>attr_list → CjData on the corresponding element; label → ICjLabel (not duplicated in data)</li>
 * <li>ports: see below</li>
 * </ul>
 * <p>
 * Ports follow Graphviz semantics (see {@link DotPorts}), resolved after the whole document is parsed, since a node
 * may be declared after an edge uses its port:
 * <ul>
 * <li>Ports a node declares (fields {@code <p>} of a {@code record}/{@code Mrecord} label, {@code PORT="p"} in an
 * HTML label) → {@link com.graphinout.base.cj.document.ICjPort} on the node, id = port name.</li>
 * <li>A compass point is a built-in port: {@code A:n} → port {@code n} on {@code A}, {@code A:p:e} → port
 * {@code p:e} nested in port {@code p}. Both carry data {@code dot.compass}. Only compass points that are used are
 * added. A declared port wins over a compass point of the same name.</li>
 * <li>{@code A:p}, the {@code tailport}/{@code headport} edge attributes and {@code edge [tailport=…]} defaults →
 * {@code endpoint.port}. As in Graphviz, the attribute overrides the port written on the node id.</li>
 * <li>A port that is neither declared nor a compass point is ignored, as Graphviz does: it is reported as a warning
 * and kept only in endpoint data ({@code dot.port}, {@code dot.compass}), so the DOT writer can write it back.</li>
 * <li>If subgraphs repeat a node (so it becomes several CJ nodes), only the one whose statement set the label gets
 * the ports. If its record shape came from {@code node [shape=…]} defaults, that shape is copied into its data, since
 * the ports depend on it.</li>
 * </ul>
 */
public class DotLines2CjDocument extends BaseOutput implements ITextWriter {

    private record TopLevel(boolean directed, boolean strict, @Nullable String id) {}

    /**
     * @param port    the port name after the first ':', or null
     * @param compass the compass point after the second ':', or null
     * @param pos     input position of the node id, for warnings; -1 if unknown
     */
    private record NodeRef(String nodeId, @Nullable String port, @Nullable String compass, int pos) {

        static NodeRef of(String nodeId) {
            return new NodeRef(nodeId, null, null, -1);
        }
    }

    /**
     * @param value the value as written, without surrounding quotes and with only {@code \"} unescaped, so that
     *              label escapes such as {@code \<} survive
     * @param html  true if the value was written as an HTML-like string {@code <...>}
     */
    private record Attr(String key, String value, boolean html) {}

    /** Port reference as written: {@code port[:compass]}. */
    private record PortRef(String port, @Nullable String compass) {

        /** Parse a {@code headport}/{@code tailport} value such as {@code f0:e}; null if empty. */
        static @Nullable PortRef parse(String value) {
            if (value.isEmpty()) return null;
            int i = value.indexOf(':');
            return i < 0 ? new PortRef(value, null) : new PortRef(value.substring(0, i), value.substring(i + 1));
        }

        @Override
        public String toString() {
            return compass == null ? port : port + DotPorts.COMPASS_SEP + compass;
        }
    }

    /** An endpoint whose port is resolved once the whole document is known. */
    private record PendingPort(ICjEndpointMutable endpoint, String nodeId, PortRef ref, int pos) {}

    /** What port resolution needs to know about a DOT node; DOT node ids are document-wide. */
    private static final class NodeInfo {

        /** CJ nodes for this DOT node (more than one if it appears in several subgraphs). */
        final List<ICjNodeMutable> cjNodes = new ArrayList<>();
        @Nullable String shape;
        @Nullable Attr label;
        /** The CJ node whose node statement set the label, which declares the ports; null if none did. */
        @Nullable ICjNodeMutable labelNode;
        /** True if a node statement set the shape; false if it is a default or unset. */
        boolean explicitShape;

        void applyDefaults(Collection<Attr> attrs) {
            for (Attr a : attrs) {
                if ("shape".equals(a.key)) shape = a.value;
                else if ("label".equals(a.key)) label = a;
            }
        }

        void applyNodeStatement(Collection<Attr> attrs, ICjNodeMutable node) {
            applyDefaults(attrs);
            for (Attr a : attrs) {
                if ("shape".equals(a.key)) explicitShape = true;
                else if ("label".equals(a.key)) labelNode = node;
            }
        }

        /** The one CJ node that gets the ports: the one with the label, else the first. */
        ICjNodeMutable portOwner() {
            return labelNode != null ? labelNode : cjNodes.get(0);
        }
    }

    /** {@code node [...]} / {@code edge [...]} defaults in scope; a subgraph starts with a copy of its parent's. */
    private static final class Defaults {

        final Map<String, Attr> node;
        final Map<String, Attr> edge;
        /**
         * Graph attributes in force in this scope. Not applied to anything --
         * inheritance does that -- but a name's PRESENCE here says it has
         * already been declared, which is what decides whether a statement is
         * a first declaration. See {@link #declareGraphAttr}.
         */
        final Map<String, Attr> graph;

        Defaults() {
            this(new LinkedHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>());
        }

        private Defaults(Map<String, Attr> node, Map<String, Attr> edge,
                Map<String, Attr> graph) {
            this.node = node;
            this.edge = edge;
            this.graph = graph;
        }

        Defaults child() {
            return new Defaults(new LinkedHashMap<>(node), new LinkedHashMap<>(edge),
                    new LinkedHashMap<>(graph));
        }
    }

    private static final String TAILPORT = "tailport";
    private static final String HEADPORT = "headport";

    @SuppressWarnings("SameParameterValue")
    private static final class Parser {

        public static final String DIGRAPH = "digraph";
        public static final String GRAPH = "graph";
        private final String s;
        private int pos = 0;

        Parser(String s) {this.s = s;}

        boolean consumeIf(char ch) {
            skipWs();
            if (!eof() && s.charAt(pos) == ch) {
                pos++;
                return true;
            }
            return false;
        }

        void consumeKeyword(String kw) {
            String got = readKeyword();
            // case-independent, like every DOT keyword
            if (!kw.equalsIgnoreCase(got)) {
                throw new IllegalStateException(
                        "Expected keyword '" + kw + "' but got '" + got + "'");
            }
        }

        /**
         * Consume the optional separator that may follow a statement. A {@code ';'} genuinely separates
         * statements. A {@code ','} does not: in DOT a comma only chains node ids into a nodelist
         * ({@code a, b -> c}), so whatever follows it has to be another node id.
         */
        void consumeOptionalSemicolon() {
            skipWs();
            if (eof()) return;
            char c = s.charAt(pos);
            if (c == ';') {
                pos++;
            } else if (c == ',') {
                pos++;
                requireNodeIdAfterComma();
            }
        }

        /**
         * Consume separators between the elements of an endpoint group / nodelist, applying the same
         * comma rule as {@link #consumeOptionalSemicolon()}.
         */
        void consumeGroupSeparators() {
            while (true) {
                skipWs();
                if (eof()) break;
                char c = s.charAt(pos);
                if (c == ',') {
                    pos++;
                    requireNodeIdAfterComma();
                    continue;
                }
                if (c == ';') {
                    pos++;
                    continue;
                }
                break;
            }
        }

        /**
         * A comma chains node ids ({@code a, b}); it is not a general separator. Reject the constructs
         * Graphviz rejects after one — {@code A -> } &#123;{@code B, subgraph } &#123;{@code C; D} &#125;&#125;
         * is "syntax error near 'subgraph'".
         */
        void requireNodeIdAfterComma() {
            int commaPos = pos - 1;
            skipWs();
            if (eof()) throw new IllegalStateException(
                    "Unexpected end of input after ',' at pos " + commaPos + ": a comma chains node ids, so it must be followed by a node id");
            char c = s.charAt(pos);
            if (c == CURLY_BRACE_OPEN || c == CURLY_BRACE_CLOSE || c == ';' || c == ',' || c == '[' || c == ']' || c == '=') {
                throw new IllegalStateException("Unexpected '" + c + "' at pos " + pos + " after the ',' at pos "
                        + commaPos + ": a comma chains node ids (as in 'a, b -> c'), so it must be followed by a node id");
            }
            if (lookaheadKeyword(SUBGRAPH)) {
                throw new IllegalStateException("Unexpected keyword '" + SUBGRAPH + "' at pos " + pos
                        + " after the ',' at pos " + commaPos
                        + ": a comma chains node ids (as in 'a, b -> c'), so it must be followed by a node id");
            }
        }

        /**
         * An {@code attr_list} terminates the statement it belongs to. DOT's grammar is
         * {@code node_stmt : node_id [attr_list]} and {@code edge_stmt : (node_id|subgraph) edgeRHS [attr_list]},
         * so a {@code ']'} can be followed by the next statement but never by another edge operator. This
         * rejects {@code A -> B [color=red] -> C} and {@code A [label="x"] -> B}, both of which Graphviz
         * reports as "syntax error near '->'".
         */
        void expectNoEdgeOpAfterAttrList(String stmtKind) {
            skipWs();
            if (!eof() && (match("->") || match("--"))) {
                String op = s.substring(pos, Math.min(pos + 2, s.length()));
                throw new IllegalStateException("Unexpected edge operator '" + op + "' at pos " + pos
                        + ": an attribute list terminates the enclosing " + stmtKind + " statement, so '" + op
                        + "' cannot continue it");
            }
        }

        boolean eof() {return pos >= s.length();}

        void expect(char ch) {
            skipWs();
            if (eof() || s.charAt(pos) != ch) throw new IllegalStateException("Expected '" + ch + "' at pos " + pos);
            pos++;
        }

        boolean lookaheadEdgeOp() {
            skipWs();
            return match("->") || match("--");
        }

        /** DOT: "node, edge, graph, digraph, subgraph and strict are case-independent". */
        boolean lookaheadKeyword(String kw) {
            skipWs();
            int save = pos;
            String id = tryReadId();
            boolean ok = id != null && kw.equalsIgnoreCase(id);
            pos = save;
            return ok;
        }

        /**
         * DOT: an ID is "any string of alphabetic ([a-zA-Z\\200-\\377]) characters,
         * underscores or digits, not beginning with a digit".
         *
         * <p>{@code \\200-\\377} is every byte from 128 up, which is why this asks for
         * {@code >= 0x80} rather than {@link Character#isLetter}: a node may be called
         * {@code S\u2081\u2082} or {@code q\u25b7}, and those code points are not letters
         * in Unicode's sense but are made of bytes Graphviz accepts.
         */
        /** Whether a node id can begin here; see the comma endpoint list in the statement loop. */
    private static boolean isNodeRefStart(char c) {
        return isIdStart(c) || c == '"' || c == '<';
    }

    private static boolean isIdStart(char c) {
            return Character.isLetter(c) || c == '_' || c >= 0x80;
        }

        private static boolean isIdPart(char c) {
            return Character.isLetterOrDigit(c) || c == '_' || c >= 0x80;
        }

        /** The character at {@code at}, for deciding what a token was written as. */
        char textAt(int at) {
            return at < s.length() ? s.charAt(at) : '\0';
        }

        boolean match(String t) {
            return s.startsWith(t, pos);
        }

        /**
         * Whether a DOT keyword begins here. Keywords are case-independent and
         * reserved, so one cannot stand in for a node name.
         */
        boolean atKeyword() {
            int end = pos;
            while (end < s.length() && isIdPart(s.charAt(end))) {
                end++;
            }
            final String word = s.substring(pos, end).toLowerCase(java.util.Locale.ROOT);
            return word.equals("subgraph") || word.equals("node") || word.equals("edge")
                    || word.equals("graph") || word.equals("digraph") || word.equals("strict");
        }

        TopLevel parseTopLevelHeader() {
            if (!eof() && s.charAt(pos) == '\uFEFF') {
                pos++; // a byte-order mark, which Graphviz's scanner also skips
            }
            skipWs();
            // optional 'strict' ignored
            boolean strict = lookaheadKeyword("strict");
            if (strict) readKeyword();
            skipWs();
            String kind = readKeyword();
            String lower = kind == null ? "" : kind.toLowerCase(java.util.Locale.ROOT);
            boolean directed = switch (lower) {
                case DIGRAPH -> true;
                case GRAPH -> false;
                default -> throw new IllegalStateException("Expected " + GRAPH + " or " + DIGRAPH + ", got " + kind);
            };
            String id = tryReadIdOrString();
            return new TopLevel(directed, strict, id);
        }

        char peek() {return s.charAt(pos);}

        int position() {return pos;}

        /**
         * Read an HTML-like string {@code <...>} exactly the way Graphviz's lexer does: count raw
         * {@code '<'} and {@code '>'} characters and stop at the {@code '>'} that brings the depth back
         * to zero. The scanner is deliberately blind to both tag structure and quoting — a {@code '>'} in
         * running text ({@code <<B>2 > 1</B>>}) or inside an attribute value ({@code <<B title=">">t</B>>})
         * closes the string early, and a lone {@code '<'} ({@code <<B title="<">u</B>>}) leaves it
         * unterminated. Graphviz reports all three as syntax errors, so we must too; being cleverer here
         * would mean accepting input no Graphviz tool can read and, worse, round-tripping it back out.
         * <p>
         * Whether the resulting markup is well-formed HTML is a separate question that Graphviz answers
         * later ("mismatched tag ... in label of node a"), not a DOT syntax error, and not checked here.
         */
        String readAngleString() {
            skipWs();
            if (s.charAt(pos) != '<') throw new IllegalStateException("Expected '<' at pos " + pos);
            int start = pos;
            StringBuilder out = new StringBuilder();
            int depth = 0;
            while (!eof()) {
                char c = s.charAt(pos++);
                out.append(c);
                if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                    if (depth == 0) return out.toString();
                }
            }
            throw new IllegalStateException("Unterminated HTML-like string starting at pos " + start
                    + ": " + depth + " unmatched '<' remain. Graphviz counts raw angle brackets here, so a '<'"
                    + " in text or in an attribute value must be written as '&lt;'");
        }

        List<Attr> readAttrList(@Nullable List<Attr> reuse) {
            skipWs();
            if (peek() != '[') return Collections.emptyList();
            expect('[');
            List<Attr> list = reuse != null ? reuse : new ArrayList<>();
            while (true) {
                skipWs();
                if (!eof() && s.charAt(pos) == ']') {
                    pos++;
                    break;
                }
                String key = readIdOrString();
                skipWs();
                if (consumeIf('=')) {
                    skipWs();
                    int valStart = pos;
                    String val = readIdOrString();
                    String token = s.substring(valStart, pos);
                    // only an unquoted <...> is HTML; a quoted "<f0> a|<f1> b" is a plain (record) string
                    boolean isHtml = token.startsWith("<");
                    list.add(new Attr(key, val, isHtml));
                } else {
                    // attributes without value -> store as key=true
                    list.add(new Attr(key, "true", false));
                }
                // separators: comma or semicolon, optionally mixed and with whitespace/newlines
                while (true) {
                    skipWs();
                    if (consumeIf(',')) continue;
                    if (consumeIf(';')) continue;
                    break;
                }
            }
            return list;
        }

        /**
         * Read the edge operator, which must match the kind of the enclosing graph: {@code ->} in a
         * {@code digraph}, {@code --} in a {@code graph}. DOT's grammar ties the two together
         * ({@code edgeop : '->' | '--'} with the choice fixed by the graph kind), and Graphviz reports the
         * mismatch as "syntax error near '--'". Subgraphs inherit the kind from the top-level graph, which
         * is what {@code directed} carries down.
         */
        String readEdgeOp(boolean directed) {
            skipWs();
            String expected = directed ? "->" : "--";
            String wrong = directed ? "--" : "->";
            if (match(expected)) {
                pos += 2;
                return expected;
            }
            if (match(wrong)) {
                throw new IllegalStateException("Edge operator '" + wrong + "' at pos " + pos + " does not match the"
                        + " graph kind: a '" + (directed ? DIGRAPH : GRAPH) + "' uses '" + expected + "' edges");
            }
            throw new IllegalStateException("Expected edge operator at pos " + pos);
        }

        String readId() {
            skipWs();
            if (eof()) throw new IllegalStateException("Unexpected EOF reading id");
            int start = pos;
            char c = s.charAt(pos);
            // alphanumeric id starting with letter or underscore
            if (isIdStart(c)) {
                pos++;
                while (!eof()) {
                    char d = s.charAt(pos);
                    if (isIdPart(d)) pos++;
                    else break;
                }
                return s.substring(start, pos);
            }
            // optional sign for numeric ids
            boolean hadSign = false;
            if ((c == '+' || c == '-')) {
                hadSign = true;
                pos++;
                if (eof()) throw new IllegalStateException("Unexpected EOF after sign reading number");
                c = s.charAt(pos);
            }
            // number (integer or float like 1.5, .5, 1.)
            if (Character.isDigit(c) || c == '.') {
                boolean sawDigit = false;
                if (Character.isDigit(c)) {
                    sawDigit = true;
                    pos++;
                    while (!eof() && Character.isDigit(s.charAt(pos))) pos++;
                }
                // optional decimal point
                if (!eof() && s.charAt(pos) == '.') {
                    pos++;
                    while (!eof() && Character.isDigit(s.charAt(pos))) {
                        pos++;
                        sawDigit = true;
                    }
                }
                if (!sawDigit) {
                    // we had "." but no digits around -> not a valid number
                    throw new IllegalStateException("Invalid number starting at pos " + start);
                }
                return s.substring(start, pos);
            }
            throw new IllegalStateException("Invalid id start at pos " + pos);
        }

        String readIdOrString() {
            skipWs();
            if (!eof()) {
                char c = s.charAt(pos);
                if (c == '"') {
                    return readQuotedString();
                } else if (c == '<') {
                    return readAngleString();
                }
            }
            return readId();
        }

        String readKeyword() {
            return readId();
        }

        /** A quoted string, or several joined by {@code +}: {@code "a" + "b"} is {@code ab}. */
        String readQuotedString() {
            StringBuilder out = new StringBuilder(readQuotedPart());
            while (true) {
                int end = pos;
                skipWs();
                if (!eof() && s.charAt(pos) == '+') {
                    pos++;
                    skipWs();
                    if (!eof() && s.charAt(pos) == '"') {
                        out.append(readQuotedPart());
                        continue;
                    }
                }
                pos = end;
                return out.toString();
            }
        }

        private String readQuotedPart() {
            skipWs();
            if (s.charAt(pos) != '"') throw new IllegalStateException("Expected '\\\"' at pos " + pos);
            pos++;
            StringBuilder out = new StringBuilder();
            while (!eof()) {
                char c = s.charAt(pos++);
                if (c == '"') break;
                if (c == '\\' && !eof()) {
                    // Inside a quoted string Graphviz gives a backslash meaning in
                    // three cases only. Everything else keeps it, because escapes
                    // like \\N, \\l and \\r are LABEL escapes that the renderer reads
                    // much later: dropping the backslash here turns the label "\\N"
                    // -- the node's own name -- into the letter N.
                    char n = s.charAt(pos);
                    if (n == '"') {
                        out.append('"');
                        pos++;
                    } else if (n == '\\') {
                        // kept as two characters, as cgraph's addstr("\\\\") does
                        out.append('\\').append('\\');
                        pos++;
                    } else if (n == '\n') {
                        // a line continuation: the pair disappears
                        pos++;
                    } else {
                        out.append('\\');
                    }
                } else {
                    out.append(c);
                }
            }
            return out.toString();
        }

        void skipWs() {
            while (!eof()) {
                char c = s.charAt(pos);
                // whitespace
                if (Character.isWhitespace(c)) {
                    pos++;
                    continue;
                }
                // line comment //...
                if (c == '/' && pos + 1 < s.length() && s.charAt(pos + 1) == '/') {
                    pos += 2;
                    while (!eof() && s.charAt(pos) != '\n') pos++;
                    continue;
                }
                // block comment /* ... */
                if (c == '/' && pos + 1 < s.length() && s.charAt(pos + 1) == '*') {
                    pos += 2;
                    while (pos + 1 < s.length() && !(s.charAt(pos) == '*' && s.charAt(pos + 1) == '/')) pos++;
                    if (pos + 1 < s.length()) pos += 2; // consume */
                    continue;
                }
                // hash comment to EOL
                if (c == '#') {
                    while (!eof() && s.charAt(pos) != '\n') pos++;
                    continue;
                }
                break;
            }
        }

        @Nullable String tryReadId() {
            int save = pos;
            try {
                return readId();
            } catch (Exception e) {
                pos = save;
                return null;
            }
        }

        @Nullable String tryReadIdOrString() {
            skipWs();
            if (eof()) return null;
            char c0 = s.charAt(pos);
            if (c0 == '"') return readQuotedString();
            if (c0 == '<') return readAngleString();
            int save = pos;
            try {
                return readId();
            } catch (Exception e) {
                pos = save;
                return null;
            }
        }

    }

    public static final String SUBGRAPH = "subgraph";
    public static final char CURLY_BRACE_CLOSE = '}';
    public static final char CURLY_BRACE_OPEN = '{';
    public static final String NODE = "node";
    public static final String EDGE = "edge";
    /** "graph" or "digraph" */
    private static final String DOT_TYPE_KEY = "dot.type";
    private final StringBuilder buf = new StringBuilder();
    private final List<Integer> lineStarts = new ArrayList<>(); // 0-based start index of each input line in buf
    private final CjDocumentElement cjDocument;
    private boolean firstLine = true;
    private Parser currentParser = null;

    private final int syntheticIdCounter = 1;

    private final Map<String, NodeInfo> nodeInfos = new LinkedHashMap<>();
    /**
     * The one CJ node per DOT node, in the order Graphviz created them.
     *
     * <p>A DOT node is one object however many scopes name it, and the order the
     * objects were made in decides the drawing: Graphviz settles ties by it. A CJ
     * document keeps nodes, edges and graphs in three arrays, so a node made inside
     * a subgraph and one made after it at the top level land in different arrays and
     * which came first stops being visible. Keeping every node in the ROOT graph's
     * array, in creation order, says it -- and a subgraph says who belongs to it by
     * naming them again, which is how DOT says it too.
     */
    private final Map<String, ICjNodeMutable> realNodes = new LinkedHashMap<>();

    /**
     * Every graph object, in creation order, with its parent. Needed because a
     * graph attribute's first declaration reaches back onto the graphs already
     * created under the declaring scope; see {@link #declareGraphAttr}.
     */
    private final List<ICjGraphMutable> graphsInOrder = new ArrayList<>();

    private final Map<ICjGraphMutable, ICjGraphMutable> graphParent = new IdentityHashMap<>();
    private ICjGraphMutable rootGraph;
    /** {@code strict}: at most one edge between any two nodes. */
    private boolean strict;
    /** The edges already drawn, by endpoint key, while {@link #strict} is on. */
    private final Map<String, ICjEdgeMutable> strictEdges = new LinkedHashMap<>();
    private final List<PendingPort> pendingPorts = new ArrayList<>();
    /**
     * Edges made so far in this top-level graph, to number the next one. The DOT
     * statement order of an edge is information CJ has nowhere else to keep: a
     * graph's edges and its subgraphs live in two separate arrays, so how they
     * interleaved is lost. The id carries it, because a reader that draws the
     * document must create the edges in the order the source made them --
     * Graphviz numbers an edge by its creation sequence and settles ties by it.
     */
    private int edgeSeq;

    public DotLines2CjDocument(@Nullable Consumer<ContentError> contentErrorHandler) {
        super.setContentErrorHandler(contentErrorHandler);
        this.cjDocument = new CjDocumentElement();
    }

    /**
     * Read however many attribute lists follow, as one list.
     *
     * <p>DOT's grammar is {@code attr_list : '[' [a_list] ']' [attr_list]}: the lists
     * repeat, so {@code edge [color=red][style=dashed]} is a single statement with two
     * of them. Reading only the first leaves the second to be parsed as a statement of
     * its own, which fails at the bracket.
     */
    private static List<Attr> readAttrLists(Parser p) {
        List<Attr> attrs = new ArrayList<>();
        while (true) {
            p.skipWs();
            if (p.eof() || p.peek() != '[') {
                return attrs;
            }
            attrs.addAll(p.readAttrList(null));
        }
    }

    private static void applyAttrsToHasDataAndLabel(List<Attr> attrs, ICjHasDataMutable hasData) {
        // if element supports label, set from 'label' attribute
        ICjHasLabelMutable labelTarget = (hasData instanceof ICjHasLabelMutable) ? (ICjHasLabelMutable) hasData : null;
        boolean isGraph = hasData instanceof ICjGraphMutable;
        // Use LinkedHashMap to preserve order while ensuring last value wins for duplicate keys
        Map<String, Attr> uniqueAttrs = new LinkedHashMap<>();
        for (Attr a : attrs) {
            uniqueAttrs.put(a.key, a);
        }
        for (Attr a : uniqueAttrs.values()) {
            // exactly "label": attribute names are case-sensitive, unlike keywords, and
            // Graphviz ignores a `Label`
            if ("label".equals(a.key)) {
                if (isGraph) {
                    // For graphs, keep label as data attribute so emitter prints
                    // graph [label=...]. putAttr stores an HTML one as a typed
                    // value, which is how the shape itself says it was markup --
                    // a graph has no label entry to carry a flag on.
                    putAttr(hasData, a);
                } else if (labelTarget != null) {
                    String val = a.value;
                    labelTarget.setLabel(l -> {
                        // An attribute assignment overrides: `A [label="x"]` written
                        // twice leaves one label, not two. A DOT node is one object
                        // however many scopes name it, so without this a node named
                        // in three subgraphs collects three labels.
                        for (ICjLabelEntry old : l.entries().toList()) {
                            l.removeEntry(old);
                        }
                        l.addEntry(le -> {
                            le.value(val);
                            // so the writer can write it back as <...>, not as a quoted string
                            if (a.html) le.dataMutable(d -> d.add(DotPorts.DATA_HTML, true));
                        });
                    });
                } else {
                    putAttr(hasData, a);
                }
            } else {
                putAttr(hasData, a);
            }
        }
    }

    /**
     * Set a single attribute as data, overwriting any existing value for the same key. Re-declaring an element
     * (e.g. {@code insert [color="..."]} twice) overrides per DOT semantics rather than accumulating into an
     * array, which the emitter could not serialize (issue #133).
     */
    private static void putAttr(ICjHasDataMutable hasData, Attr a) {
        if (a.html) {
            hasData.dataMutable(m -> {
                if (m.jsonValue() != null) m.remove(a.key);
                IJsonObjectMutable o = m.factory().createObjectMutable();
                o.addProperty("type", m.factory().createString("html"));
                // The stored value is the HTML CONTENT: exactly one outer <...>
                // comes off, because that pair is the DOT delimiter and whatever
                // is inside is the markup. Taking off `<<` and `>>` together
                // instead broke every label that both starts and ends with a tag:
                // `label=<<U>Gpt Discover</U>>` became `U>Gpt Discover</U`.
                String v = a.value;
                if (v.length() >= 2 && v.startsWith("<") && v.endsWith(">")) {
                    v = v.substring(1, v.length() - 1);
                }
                o.addProperty("value", m.factory().createString(v));
                m.add(a.key, o);
            });
        } else {
            hasData.dataMutable(d -> {
                if (d.jsonValue() != null) d.remove(a.key);
                d.add(a.key, a.value);
            });
        }
    }

    /**
     * Emit one CJ edge for a DOT edge from {@code a} to {@code b}. In a digraph (directed), the left endpoint is the
     * source (direction {@code in}) and the right endpoint is the target (direction {@code out}), matching the CJ
     * convention. In an undirected graph both endpoints are {@code undir}.
     */
    private void addEdge(ICjGraphMutable g, NodeRef a, NodeRef b, boolean directed, List<Attr> attrsAccum, Defaults defaults) {
        // The tail is the left node, the head the right one. tailport/headport override a port on the node id.
        PortRef tail = portOf(a, TAILPORT, attrsAccum, defaults);
        PortRef head = portOf(b, HEADPORT, attrsAccum, defaults);
        // The edge defaults in force, then the statement's own attributes, which win:
        // applyAttrsToHasDataAndLabel keeps the last value for a repeated key.
        List<Attr> withDefaults = new ArrayList<>(defaults.edge.values());
        withDefaults.addAll(attrsAccum);
        List<Attr> dataAttrs = withDefaults.stream()
                .filter(x -> !TAILPORT.equals(x.key) && !HEADPORT.equals(x.key)).toList();
        if (strict) {
            // Graphviz keeps one edge per pair: a second `a -> b` returns the first
            // and applies its attributes to it. Undirected, the pair is unordered,
            // so `a -- b` and `b -- a` are the same edge; directed they are two.
            // A self loop is an ordinary pair and is kept.
            String key = directed ? a.nodeId + '\u0000' + b.nodeId
                    : (a.nodeId.compareTo(b.nodeId) <= 0 ? a.nodeId + '\u0000' + b.nodeId
                            : b.nodeId + '\u0000' + a.nodeId);
            ICjEdgeMutable already = strictEdges.get(key);
            if (already != null) {
                applyAttrsToHasDataAndLabel(dataAttrs, already);
                return;
            }
            final List<Attr> attrsForEdge = dataAttrs;
            strictEdges.put(key, g.addEdge(e -> {
                e.id(nextEdgeId());
                e.addEndpoint(ep -> {
                    ep.node(a.nodeId);
                    if (tail != null) pendingPorts.add(new PendingPort(ep, a.nodeId, tail, a.pos));
                    ep.direction(directed ? CjDirection.IN : CjDirection.UNDIR);
                });
                e.addEndpoint(ep -> {
                    ep.node(b.nodeId);
                    if (head != null) pendingPorts.add(new PendingPort(ep, b.nodeId, head, b.pos));
                    ep.direction(directed ? CjDirection.OUT : CjDirection.UNDIR);
                });
                applyAttrsToHasDataAndLabel(attrsForEdge, e);
            }));
            return;
        }
        g.addEdge(e -> {
            e.id(nextEdgeId());
            e.addEndpoint(ep -> {
                ep.node(a.nodeId);
                if (tail != null) pendingPorts.add(new PendingPort(ep, a.nodeId, tail, a.pos));
                ep.direction(directed ? CjDirection.IN : CjDirection.UNDIR);
            });
            e.addEndpoint(ep -> {
                ep.node(b.nodeId);
                if (head != null) pendingPorts.add(new PendingPort(ep, b.nodeId, head, b.pos));
                ep.direction(directed ? CjDirection.OUT : CjDirection.UNDIR);
            });
            applyAttrsToHasDataAndLabel(dataAttrs, e);
        });
    }

    /** The id of the next edge: {@code e} and its DOT statement order, counting from 1. */
    private String nextEdgeId() {
        return "e" + (++edgeSeq);
    }

    /** The edge's {@code tailport}/{@code headport} (statement, then defaults), else the port on the node id. */
    private static @Nullable PortRef portOf(NodeRef ref, String attrKey, List<Attr> attrs, Defaults defaults) {
        Attr attr = null;
        for (Attr x : attrs) if (attrKey.equals(x.key)) attr = x;
        if (attr == null) attr = defaults.edge.get(attrKey);
        if (attr != null) return PortRef.parse(attr.value);
        return ref.port == null ? null : new PortRef(ref.port, ref.compass);
    }

    /** Get or create the CJ node {@code id} in graph {@code g}; a new DOT node takes the node defaults in scope. */
    private ICjNodeMutable ensureNode(ICjGraphMutable g, Map<String, ICjNodeMutable> nodesById, String id, Defaults defaults) {
        return ensureNode(g, nodesById, id, defaults, false);
    }

    /**
     * @param skipDefaults true when the caller applies the defaults itself, together
     *     with the statement's own attributes. They have to go on in one application:
     *     a label is appended as an entry, so applying a default label and then an
     *     explicit one leaves two entries rather than the explicit one winning.
     */
    /**
     * Record a graph attribute statement, writing down the one thing inheritance
     * cannot recover.
     *
     * <p>In cgraph a graph attribute is scoped: it is the default for graphs
     * created LATER in the declaring scope's subtree, and the position of the
     * statement decides who sees it. Checked against {@code dot -Tcanon}:
     *
     * <pre>
     * graph [label=T]; subgraph cluster_a { p }     cluster_a inherits T
     * subgraph cluster_a { p } graph [label=T]      cluster_a {graph [label=""]}
     * subgraph cluster_a { p } subgraph cluster_b { graph [label=T]; q }
     *                                               cluster_a untouched
     * subgraph cluster_a { subgraph cluster_x { p } graph [label=T] }
     *                                               cluster_x {graph [label=""]}
     * </pre>
     *
     * <p>So a first declaration installs an explicit empty string on every graph
     * already created UNDER the declaring scope -- cgraph's {@code bindattrs}
     * declares with {@code ""} before the value is set, and existing objects are
     * never revisited. A sibling is not under that scope and keeps nothing.
     *
     * <p>Only that empty string is recorded. The inherited positive values are
     * left out, because a reader of the document can derive them by the same
     * inheritance cgraph uses, and because materialising them onto every
     * subgraph would change what the DOT writer emits for every file. This is
     * exactly the choice {@code dot -Tcanon} makes, which prints
     * {@code graph [label=""]} and omits values a graph merely inherits.
     *
     * <p>The empty string has to be EXPLICIT rather than an absent key: a graph
     * with {@code label=""} draws no label, while one with no label at all
     * inherits its parent's, and for a numeric attribute Graphviz's
     * {@code sscanf} misreads {@code ""} instead of falling back to the
     * built-in default.
     */
    private void declareGraphAttr(ICjGraphMutable g, Defaults defaults, Attr a) {
        if (!defaults.graph.containsKey(a.key)) {
            for (ICjGraphMutable made : graphsInOrder) {
                if (made != g && isUnder(made, g)) {
                    final ICjGraphMutable target = made;
                    target.dataMutable(d -> {
                        if (d.jsonValue() == null || d.jsonValue().asObjectOrNull() == null
                                || d.jsonValue().asObjectOrNull().get(a.key) == null) {
                            d.add(a.key, "");
                        }
                    });
                }
            }
        }
        defaults.graph.put(a.key, a);
    }

    /** Whether {@code x} is {@code scope} or lies under it. */
    private boolean isUnder(ICjGraphMutable x, ICjGraphMutable scope) {
        for (ICjGraphMutable c = x; c != null; c = graphParent.get(c)) {
            if (c == scope) {
                return true;
            }
        }
        return false;
    }

    private ICjNodeMutable ensureNode(ICjGraphMutable g, Map<String, ICjNodeMutable> nodesById, String id,
            Defaults defaults, boolean skipDefaults) {
        ICjNodeMutable real = realNodes.get(id);
        if (real == null) {
            // The object itself goes in the root graph, where the array keeps the
            // creation order of every node in the document.
            real = createNode(rootGraph == null ? g : rootGraph, id);
            realNodes.put(id, real);
            NodeInfo info = new NodeInfo();
            info.applyDefaults(defaults.node.values());
            nodeInfos.put(id, info);
            info.cjNodes.add(real);
            // A DOT node takes the node defaults in force where it is FIRST created,
            // and keeps them: naming it again in a scope with other defaults does not
            // change the object.
            if (!skipDefaults) {
                applyAttrsToHasDataAndLabel(new ArrayList<>(defaults.node.values()), real);
            }
        }
        if (g != rootGraph && !nodesById.containsKey(id)) {
            // The subgraph names it, which is how DOT says it belongs there. The
            // entry carries nothing but the id: there is only one node object.
            nodesById.put(id, createNode(g, id));
        } else {
            nodesById.putIfAbsent(id, real);
        }
        return real;
    }

    /**
     * Resolve all port references the way Graphviz does: a port the node declares, else a compass point, else
     * warn and ignore. Adds the declared ports and the used compass points to the CJ nodes.
     */
    private void resolvePorts() {
        Map<String, Map<String, ICjPortMutable>> portsByNode = new LinkedHashMap<>();
        Map<String, Set<String>> declaredByNode = new LinkedHashMap<>();
        nodeInfos.forEach((id, info) -> {
            Attr label = info.label;
            boolean html = label != null && label.html;
            Set<String> declared = DotPorts.declaredPorts(label == null ? null : label.value, html, info.shape);
            declaredByNode.put(id, declared);
            ICjNodeMutable owner = info.portOwner();
            Map<String, ICjPortMutable> ports = new LinkedHashMap<>();
            for (String portId : declared) owner.addPort(port -> {
                port.id(portId);
                ports.put(portId, port);
            });
            portsByNode.put(id, ports);
            // the ports exist only because of a default shape=record: keep that shape with them
            if (!declared.isEmpty() && !html && !info.explicitShape) {
                String shape = info.shape;
                owner.dataMutable(d -> {
                    if (d.jsonValue() != null) d.remove("shape");
                    d.add("shape", shape);
                });
            }
        });
        for (PendingPort pp : pendingPorts) {
            NodeInfo info = nodeInfos.get(pp.nodeId);
            Set<String> declared = declaredByNode.getOrDefault(pp.nodeId, Set.of());
            String port = pp.ref.port;
            String compass = pp.ref.compass;
            String portId = null;
            String problem;
            if (declared.contains(port)) {
                if (compass == null) {
                    portId = port;
                    problem = null;
                } else if (DotPorts.isCompassPoint(compass)) {
                    portId = ensureCompassPort(portsByNode.get(pp.nodeId), info.portOwner(), port, compass);
                    problem = null;
                } else {
                    problem = "'" + compass + "' is no compass point (" + String.join(", ", DotPorts.COMPASS_POINTS) + ")";
                }
            } else if (compass == null && DotPorts.isCompassPoint(port)) {
                portId = ensureCompassPort(portsByNode.get(pp.nodeId), info.portOwner(), null, port);
                problem = null;
            } else {
                problem = "the node declares " + (declared.isEmpty() ? "no ports" : "only ports " + String.join(", ", declared))
                        + (DotPorts.isCompassPoint(port) ? "" : ", and '" + port + "' is no compass point");
            }
            if (portId != null) {
                pp.endpoint.port(portId);
            } else {
                onContentError(new ContentError(ContentError.ErrorLevel.Warn,
                        "Port '" + pp.ref + "' of node '" + pp.nodeId + "' unrecognized and ignored: " + problem,
                        pp.pos < 0 ? Location.UNAVAILABLE : mapPosToLocation(pp.pos)));
                pp.endpoint.dataMutable(d -> {
                    d.add(DotPorts.DATA_PORT, port);
                    if (compass != null) d.add(DotPorts.DATA_COMPASS, compass);
                });
            }
        }
    }

    /** Add compass port {@code compass} (nested in port {@code parent}, if given) to {@code owner}, once. */
    private static String ensureCompassPort(Map<String, ICjPortMutable> ports, ICjNodeMutable owner, @Nullable String parent,
            String compass) {
        String portId = DotPorts.compassPortId(parent, compass);
        if (ports.containsKey(portId)) return portId;
        Consumer<ICjPortMutable> init = port -> {
            port.id(portId);
            port.dataMutable(d -> d.add(DotPorts.DATA_COMPASS, compass));
            ports.put(portId, port);
        };
        if (parent == null) owner.addPort(init);
        else ports.get(parent).addPort(init);
        return portId;
    }

    private static ICjNodeMutable createNode(ICjGraphMutable g, String id) {
        final ICjNodeMutable[] ref = new ICjNodeMutable[1];
        g.addNode(n -> {
            n.id(id);
            ref[0] = n;
        });
        return ref[0];
    }

    /** Could a node reference start here? Used to stop at a trailing comma. */
    private static boolean isRefStart(char c) {
        return c != ';' && c != ']' && c != '}' && c != '[' && c != ',';
    }

    private record NodeCluster(String nodeId, String innerId) {}

    /**
     * Recognise a DOT subgraph that encodes a node's nested graph (written by {@code CjDocument2Dot}). The cluster name
     * has the shape {@code cluster_nodegraph__<nodeId>__graph__<innerId>}.
     *
     * @return the owning node id and inner graph id, or {@code null} if this is an ordinary subgraph
     */
    private static @Nullable NodeCluster parseNodeCluster(@Nullable String subId) {
        if (subId == null || !subId.startsWith(CjDocument2Dot.NODE_CLUSTER_PREFIX)) return null;
        String rest = subId.substring(CjDocument2Dot.NODE_CLUSTER_PREFIX.length());
        int sep = rest.indexOf(CjDocument2Dot.NODE_CLUSTER_SEP);
        if (sep < 0) return null;
        String nodeId = rest.substring(0, sep);
        String innerId = rest.substring(sep + CjDocument2Dot.NODE_CLUSTER_SEP.length());
        if (nodeId.isEmpty()) return null;
        return new NodeCluster(nodeId, innerId);
    }

    private static ICjGraphMutable createNodeSubgraph(ICjNodeMutable owner, @Nullable String id) {
        final ICjGraphMutable[] ref = new ICjGraphMutable[1];
        owner.addGraph(gg -> {
            if (id != null) gg.id(id);
            ref[0] = gg;
        });
        return ref[0];
    }

    private ICjGraphMutable createSubgraph(ICjGraphMutable parent, @Nullable String id) {
        final ICjGraphMutable[] ref = new ICjGraphMutable[1];
        parent.addGraph(gg -> {
            if (id != null) gg.id(id);
            ref[0] = gg;
        });
        registerGraph(ref[0], parent);
        return ref[0];
    }

    private void registerGraph(ICjGraphMutable g, @Nullable ICjGraphMutable parent) {
        graphsInOrder.add(g);
        if (parent != null) {
            graphParent.put(g, parent);
        }
    }

    private static String stripComments(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                // // comment
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                // /* */ comment
                i += 2;
                while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i = Math.min(n, i + 2);
            } else if (c == '#') {
                // # comment to end of line
                while (i < n && s.charAt(i) != '\n') i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * Take the whole source, line endings and all.
     *
     * <p>DOT is not a line-based format, and its text is not free to be tidied: a
     * quoted string may hold a CR LF, and Graphviz keeps both bytes. It measures a
     * label per byte, so turning CR LF into LF inside a name shortens the label and
     * moves every node around it. {@link com.graphinout.base.text.TextReader} exists
     * to normalise line breaks, which is right for the formats that want it and wrong
     * for this one, so the DOT reader feeds the source here instead.
     */
    public void content(String dot) {
        buf.setLength(0);
        lineStarts.clear();
        buf.append(dot);
        firstLine = false;
        lineStarts.add(0);
        for (int i = 0; i < dot.length(); i++) {
            if (dot.charAt(i) == '\n') {
                lineStarts.add(i + 1);
            }
        }
    }

    @Override
    public void line(String line) {
        if (!firstLine) {
            buf.append('\n');
        }
        // record start offset for this incoming line
        lineStarts.add(buf.length());
        firstLine = false;
        buf.append(line);
    }

    /**
     * This one triggers the actual parse.
     *
     * @return
     */
    public CjDocumentElement resultDocument() {
        String dot = buf.toString();
        Parser p = new Parser(dot);
        this.currentParser = p;
        // install dynamic locator tied to current parser position
        super.setLocator(() -> mapPosToLocation(currentParser != null ? currentParser.position() : dot.length()));
        try {
            // A file may hold several graphs, and Graphviz draws every one of them.
            // CJ holds several too: `graphs` is a list. Each is its own world --
            // its own nodes, its own node names, its own strictness.
            while (true) {
                TopLevel tl = p.parseTopLevelHeader();
                this.strict = tl.strict;
                realNodes.clear();
                nodeInfos.clear();
                strictEdges.clear();
                edgeSeq = 0;
                graphsInOrder.clear();
                graphParent.clear();
                cjDocument.addGraph((ICjGraphMutable g) -> {
                    rootGraph = g;
                    registerGraph(g, null);
                    if (tl.id != null) g.id(tl.id);
                    g.dataMutable(d -> d.add(DOT_TYPE_KEY, tl.directed ? "digraph" : "graph"));
                    // parse graph body
                    p.expect(CURLY_BRACE_OPEN);
                    parseStatements(p, g, tl.directed, new Defaults());
                    p.skipWs();
                    p.expect(CURLY_BRACE_CLOSE);
                });
                resolvePorts();
                pendingPorts.clear();
                p.skipWs();
                if (p.eof()) {
                    break;
                }
            }
            return cjDocument;
        } catch (RuntimeException ex) {
            // Emit a content error with precise location
            int pos = currentParser != null ? currentParser.position() : dot.length();
            throw sendContentError_Error("DOT parse error", ex, () -> mapPosToLocation(pos));
        }
    }

    private Location mapPosToLocation(int pos) {
        if (lineStarts.isEmpty()) return Location.UNAVAILABLE;
        int lineIdx = 0;
        for (int i = 0; i < lineStarts.size(); i++) {
            int start = lineStarts.get(i);
            if (start <= pos) lineIdx = i;
            else break;
        }
        int start = lineStarts.get(lineIdx);
        int col = (pos - start) + 1; // 1-based
        int lineNo = lineIdx + 1; // 1-based
        return new Location(lineNo, col);
    }

    private void parseStatements(Parser p, ICjGraphMutable g, boolean directed, Defaults defaults) {
        Map<String, ICjNodeMutable> nodesById = new LinkedHashMap<>();
        while (true) {
            p.skipWs();
            if (p.eof() || p.peek() == CURLY_BRACE_CLOSE) break;
            // Handle possible edge starting with an anonymous subgraph/group: "{ ... } -> ..."
            if (p.peek() == CURLY_BRACE_OPEN) {
                int savePos = p.position();
                // Look ahead to see if this is a pure node-id group followed by an edge operator
                int i = savePos + 1; // after '{'
                int depth = 1;
                boolean hasEqualsInside = false;
                while (i < p.s.length() && depth > 0) {
                    char c = p.s.charAt(i++);
                    if (c == '{') depth++;
                    else if (c == '}') depth--;
                    else if (c == '=') hasEqualsInside = true;
                }
                // i now points just after the matching '}' (or EOF)
                int afterGroup = i;
                // Skip whitespace/comments using parser helper: temporarily set pos
                int oldPos = p.pos;
                p.pos = afterGroup;
                p.skipWs();
                boolean edgeFollows = p.lookaheadEdgeOp();
                p.pos = oldPos;
                if (edgeFollows && !hasEqualsInside) {
                    // Treat as endpoint group of ids and parse edge chain
                    List<NodeRef> firstSeg = readNodeRefOrGroup(p, g, directed, nodesById, defaults);
                    parseEdgeChainTail(p, g, directed, nodesById, firstSeg, new ArrayList<>(), defaults);
                    continue;
                } else {
                    // Anonymous subgraph block
                    ICjGraphMutable sub = createSubgraph(g, null);
                    p.expect(CURLY_BRACE_OPEN);
                    parseStatements(p, sub, directed, defaults.child());
                    p.skipWs();
                    p.expect(CURLY_BRACE_CLOSE);
                    p.consumeOptionalSemicolon();
                    continue;
                }
            }
            // Handle edge starting with 'subgraph ... { ... } ->'
            if (p.lookaheadKeyword(SUBGRAPH)) {
                int savePos = p.position();
                p.consumeKeyword(SUBGRAPH);
                p.tryReadIdOrString();
                p.skipWs();
                boolean edgeAfterBody = false;
                if (!p.eof() && p.peek() == CURLY_BRACE_OPEN) {
                    // scan to matching '}'
                    int i2 = p.position();
                    int depth2 = 0;
                    while (i2 < p.s.length()) {
                        char c2 = p.s.charAt(i2++);
                        if (c2 == '{') depth2++;
                        else if (c2 == '}') {
                            depth2--;
                            if (depth2 == 0) break;
                        }
                    }
                    int old = p.pos;
                    p.pos = i2;
                    p.skipWs();
                    edgeAfterBody = p.lookaheadEdgeOp();
                }
                // reset
                p.pos = savePos;
                if (edgeAfterBody) {
                    // Parse as edge chain starting with a subgraph endpoint
                    List<NodeRef> firstSeg = readNodeRefOrGroup(p, g, directed, nodesById, defaults);
                    parseEdgeChainTail(p, g, directed, nodesById, firstSeg, new ArrayList<>(), defaults);
                    continue;
                }
            }
            // Handle subgraph or anonymous block starting with keyword
            if (p.lookaheadKeyword(SUBGRAPH)) {
                // Only treat as subgraph statement if followed by optional id and a '{' body.
                int savePos = p.position();
                p.consumeKeyword(SUBGRAPH);
                String subId = p.tryReadIdOrString();
                p.skipWs();
                if (!p.eof() && p.peek() == CURLY_BRACE_OPEN) {
                    NodeCluster nc = parseNodeCluster(subId);
                    ICjGraphMutable sub;
                    if (nc != null) {
                        // nested-graphs-in-nodes: attach this subgraph to the owning node, not to the parent graph
                        ICjNodeMutable owner = ensureNode(g, nodesById, nc.nodeId, defaults);
                        sub = createNodeSubgraph(owner, nc.innerId.isEmpty() ? null : nc.innerId);
                    } else {
                        sub = createSubgraph(g, subId);
                    }
                    p.expect(CURLY_BRACE_OPEN);
                    parseStatements(p, sub, directed, defaults.child());
                    p.skipWs();
                    p.expect(CURLY_BRACE_CLOSE);
                    p.consumeOptionalSemicolon();
                    continue;
                } else {
                    // Not a real subgraph statement (likely a node named 'subgraph'); rewind and let normal parsing handle it
                    // restore position to before keyword
                    // Note: Parser.position() returns pos; we need to set pos back using reflection, but Parser has field pos; accessible here.
                    // We emulate rewind by directly assigning p.pos
                    //noinspection AccessingNonPublicFieldOfAnotherObject
                    p.pos = savePos;
                }
            }
            // Defaults like node [...] / edge [...] / graph [...] -> for graph, apply to current graph; others ignored
            if (p.lookaheadKeyword(Parser.GRAPH)) {
                p.readKeyword();
                // DOT: attr_list : '[' [a_list] ']' [attr_list] -- a statement may carry
                // several lists in a row, so `graph [a=1][b=2]` is one statement.
                List<Attr> graphAttrs = readAttrLists(p);
                for (Attr a : graphAttrs) {
                    declareGraphAttr(g, defaults, a);
                }
                applyAttrsToHasDataAndLabel(graphAttrs, g);
                p.consumeOptionalSemicolon();
                continue;
            } else if (p.lookaheadKeyword(NODE) || p.lookaheadKeyword(EDGE)) {
                // equalsIgnoreCase, because DOT keywords are case-independent and
                // the lookahead above already matched one that way: `NODE [...]`
                // compared with equals() picked the EDGE defaults, so an uppercase
                // node default silently coloured the edges instead.
                Map<String, Attr> target = NODE.equalsIgnoreCase(p.readKeyword())
                        ? defaults.node : defaults.edge;
                // These are the defaults in scope. Every object created from here on in
                // this subgraph takes them, which is what ensureNode and addEdge do with
                // them; a later statement for the same key replaces it, as in DOT.
                for (Attr a : readAttrLists(p)) target.put(a.key, a);
                p.consumeOptionalSemicolon();
                continue;
            }
            // Assignment at graph level: id = value;
            int save = p.pos;
            String maybeKey = p.tryReadIdOrString();
            if (maybeKey != null) {
                p.skipWs();
                if (p.consumeIf('=')) {
                    p.skipWs();
                    final int valueStart = p.position();
                    String value = p.readIdOrString();
                    // An unquoted <...> is an HTML string; a quoted one that happens
                    // to start with '<' is not; putAttr stores it as a typed value.
                    final boolean htmlValue = p.textAt(valueStart) == '<';
                    // store as graph-level data (remove first to overwrite if key already exists)
                    g.dataMutable(d -> {
                        if (d.jsonValue() != null) {
                            d.remove(maybeKey);
                        }
                        d.add(maybeKey, value);
                    });
                    declareGraphAttr(g, defaults, new Attr(maybeKey, value, htmlValue));
                    if (htmlValue) {
                        // `label = <...>` is the same thing as `[label=<...>]`, so
                        // it is stored the same way: a typed html value, whose
                        // shape carries what it was written as.
                        putAttr(g, new Attr(maybeKey, value, true));
                    }
                    p.consumeOptionalSemicolon();
                    continue;
                } else {
                    // Could be node/edge starting with a nodeRef; rewind and parse stmt
                    p.pos = save;
                }
            }
            // Node or Edge statement
            NodeRef first = readNodeRef(p);
            // A comma makes an endpoint LIST, not a statement separator, and it is
            // read before the attr_list. Checked against dot:
            //   `A, B`                 two node statements
            //   `A, B [color=red]`     the list shares the attributes
            //   `A, B -> C`            A -> C and B -> C
            // Only a comma that a node id follows is part of the list; one before
            // `}` or a keyword still just separates.
            List<NodeRef> firstGroup = new ArrayList<>();
            firstGroup.add(first);
            while (true) {
                int mark = p.pos;
                p.skipWs();
                if (p.eof() || p.peek() != ',') {
                    p.pos = mark;
                    break;
                }
                p.pos++;
                p.skipWs();
                if (p.eof() || !Parser.isNodeRefStart(p.peek()) || p.atKeyword()) {
                    // A keyword is reserved here, so this comma was not an endpoint
                    // list after all: dot rejects `A -> { B, subgraph { C; D } }`
                    // outright, and reading `subgraph` as a node name would accept
                    // input it refuses.
                    p.pos = mark;
                    break;
                }
                firstGroup.add(readNodeRef(p));
            }
            // Collect the attr_list(s) that may directly follow the first node id. `a [x=1][y=2]` is one
            // node_stmt; an attr_list here CLOSES the statement, so `A [label="x"] -> B` is malformed.
            List<Attr> attrs = new ArrayList<>();
            boolean sawAttrList = false;
            while (true) {
                p.skipWs();
                if (!p.eof() && p.peek() == '[') {
                    attrs.addAll(p.readAttrList(null));
                    sawAttrList = true;
                    continue;
                }
                break;
            }
            if (sawAttrList) p.expectNoEdgeOpAfterAttrList("node");
            p.skipWs();
            if (p.lookaheadEdgeOp()) {
                // Edge statement: a sequence of segments, each a single nodeRef or a {group}.
                // `attrs` is provably empty here — an attr_list before the edgeop was rejected above.
                parseEdgeChainTail(p, g, directed, nodesById, List.copyOf(firstGroup), attrs, defaults);
            } else {
                // Node statement. Its attr_list was consumed above, so apply it here (issue #133).
                // The defaults go on only when this statement is what CREATES the
                // node, not merely when this scope has not named it yet. A node
                // named a second time takes no defaults: in
                //   node [shape=box]; a [shape=plaintext]; { rank=same; a; }
                // the bare `a` in the subgraph is in force of the same default, and
                // treating it as new put shape=box back over the plaintext the node
                // statement had set.
                for (NodeRef ref : firstGroup) {
                    boolean created = !realNodes.containsKey(ref.nodeId);
                    ICjNodeMutable node = ensureNode(g, nodesById, ref.nodeId, defaults, created);
                    List<Attr> withDefaults = new ArrayList<>();
                    if (created) {
                        withDefaults.addAll(defaults.node.values());
                    }
                    withDefaults.addAll(attrs);
                    applyAttrsToHasDataAndLabel(withDefaults, node);
                    nodeInfos.get(ref.nodeId).applyNodeStatement(attrs, node);
                }
                p.consumeOptionalSemicolon();
            }
        }
    }

    /**
     * Parse the rest of an edge statement whose first endpoint has already been read, then emit one CJ edge per
     * adjacent endpoint pair and consume the statement separator.
     * <p>
     * DOT: {@code edge_stmt : (node_id | subgraph) edgeRHS [attr_list]} — the {@code attr_list} comes LAST and
     * terminates the statement, so an edge operator may never follow it. That is enforced here, which is what
     * makes {@code A -> B [color=red] -> C} the syntax error Graphviz says it is.
     *
     * @param firstSeg the endpoint already parsed (a single node id, a group, or a subgraph)
     * @param attrs    attributes collected before the chain; empty for a well-formed statement
     */
    private void parseEdgeChainTail(Parser p, ICjGraphMutable g, boolean directed,
            Map<String, ICjNodeMutable> nodesById, List<NodeRef> firstSeg, List<Attr> attrs, Defaults defaults) {
        List<List<NodeRef>> segments = new ArrayList<>();
        segments.add(firstSeg);
        // The left end was read before the statement was known to be an edge, so it
        // has not been created yet; it was named first and must be made first.
        for (NodeRef r : firstSeg) {
            ensureNode(g, nodesById, r.nodeId, defaults);
        }
        while (true) {
            p.skipWs();
            if (!p.lookaheadEdgeOp()) break;
            p.readEdgeOp(directed);
            segments.add(readNodeRefOrGroup(p, g, directed, nodesById, defaults));
        }
        boolean sawAttrList = false;
        while (true) {
            p.skipWs();
            if (!p.eof() && p.peek() == '[') {
                attrs.addAll(p.readAttrList(null));
                sawAttrList = true;
                continue;
            }
            break;
        }
        if (sawAttrList) p.expectNoEdgeOpAfterAttrList("edge");
        for (int i = 0; i + 1 < segments.size(); i++) {
            List<NodeRef> left = segments.get(i);
            List<NodeRef> right = segments.get(i + 1);
            for (NodeRef a : left) {
                for (NodeRef b : right) {
                    // ensure nodes exist
                    ensureNode(g, nodesById, a.nodeId, defaults);
                    ensureNode(g, nodesById, b.nodeId, defaults);
                    addEdge(g, a, b, directed, attrs, defaults);
                }
            }
        }
        p.consumeOptionalSemicolon();
    }

    private NodeRef readNodeRef(Parser p) {
        p.skipWs();
        int pos = p.position();
        String id = p.readIdOrString();
        String port = null;
        String compass = null;
        p.skipWs();
        if (p.consumeIf(':')) {
            port = p.readIdOrString();
            p.skipWs();
            if (p.consumeIf(':')) {
                compass = p.readIdOrString();
            }
        }
        return new NodeRef(id, port, compass, pos);
    }

    /**
     * Read either a single nodeRef, a 'subgraph' endpoint with optional body, or a group { a, b, c }. If a 'subgraph'
     * keyword is used as an endpoint followed by an optional id and/or body, we create that subgraph on the current
     * graph and return a single NodeRef to a node literally named 'subgraph' to preserve DOT round-trip.
     */
    /**
     * Every node a subgraph endpoint stands for, in the order the edges are made.
     *
     * <p>A subgraph as an edge endpoint means every node UNDER it, nested ones
     * included: {@code dot} on {@code digraph{ { { a b } } -> z }} makes
     * {@code a -> z} and {@code b -> z}, and taking only the subgraph's own
     * nodes made no edge at all.
     *
     * <p>The order is each node's CREATION order, not the order it is named
     * inside the subgraph, because cgraph holds a graph's nodes in a set ordered
     * by creation sequence. For {@code digraph{ b; subgraph s { a; b } -> z }}
     * {@code dot -Tplain} prints {@code b -> z} before {@code a -> z}, though
     * {@code a} is named first in the subgraph: {@code b} was made earlier. The
     * expansion order decides edge creation order, which decides tie-breaks, so
     * it has to be this and not the other.
     */
    private List<NodeRef> endpointNodes(ICjGraph sub) {
        final Set<String> inside = new HashSet<>();
        collectNodeIds(sub, inside);
        final List<NodeRef> out = new ArrayList<>();
        for (String id : realNodes.keySet()) { // a LinkedHashMap in creation order
            if (inside.contains(id)) {
                out.add(NodeRef.of(id));
            }
        }
        return out;
    }

    private static void collectNodeIds(ICjGraph g, Set<String> into) {
        g.nodes().forEach(n -> into.add(n.id()));
        g.graphs().forEach(sub -> collectNodeIds(sub, into));
    }

    private List<NodeRef> readNodeRefOrGroup(Parser p, ICjGraphMutable g, boolean directed, Map<String, ICjNodeMutable> nodesById,
            Defaults defaults) {
        p.skipWs();
        // Special: 'subgraph' as endpoint in an edge chain
        if (p.lookaheadKeyword(SUBGRAPH)) {
            p.consumeKeyword(SUBGRAPH);
            String subId = p.tryReadIdOrString();
            // Create a nested subgraph and return all node refs inside it to expand edges per DOT spec
            final ICjGraphMutable[] nestedRef = new ICjGraphMutable[1];
            // Attach the subgraph to the current graph
            g.addGraph(gg -> {
                if (subId != null) gg.id(subId);
                nestedRef[0] = gg;
            });
            registerGraph(nestedRef[0], g);
            p.skipWs();
            if (!p.eof() && p.peek() == CURLY_BRACE_OPEN) {
                p.expect(CURLY_BRACE_OPEN);
                parseStatements(p, nestedRef[0], directed, defaults.child());
                p.skipWs();
                p.expect(CURLY_BRACE_CLOSE);
            }
            return endpointNodes(nestedRef[0]);
        }
        if (!p.eof() && p.peek() == CURLY_BRACE_OPEN) {
            // An anonymous group as an endpoint: `a -> { b; c }`.
            //
            // DOT makes no distinction between this and `subgraph { b; c }` -- the
            // keyword is optional -- so this takes the same path, which is what lets
            // the group hold statements of its own rather than only node names.
            // `a -> { b -> c }` is legal and means three edges: a->b, a->c and b->c.
            final ICjGraphMutable[] nested = new ICjGraphMutable[1];
            g.addGraph(gg -> nested[0] = gg);
            registerGraph(nested[0], g);
            p.expect(CURLY_BRACE_OPEN);
            parseStatements(p, nested[0], directed, defaults.child());
            p.skipWs();
            p.expect(CURLY_BRACE_CLOSE);
            return endpointNodes(nested[0]);
        }
        // `a -> b,c,d`: a comma-separated endpoint list, which Graphviz accepts and
        // expands to one edge per name. A segment is a list of refs already -- that
        // is how a group works -- so this simply extends it.
        List<NodeRef> refs = new ArrayList<>();
        refs.add(readNodeRef(p));
        // Graphviz creates a node the moment it is named, and the order it creates
        // them in decides the drawing. A group endpoint creates its nodes while it
        // is parsed, so a plain one has to as well, or `a -> {b c}` makes b and c
        // before a.
        ensureNode(g, nodesById, refs.get(refs.size() - 1).nodeId, defaults);
        while (true) {
            int save = p.pos;
            p.skipWs();
            if (!p.eof() && p.peek() == ',') {
                p.pos++;
                p.skipWs();
                if (!p.eof() && (isRefStart(p.peek()))) {
                    refs.add(readNodeRef(p));
                    ensureNode(g, nodesById, refs.get(refs.size() - 1).nodeId, defaults);
                    continue;
                }
            }
            p.pos = save;
            break;
        }
        return refs;
    }

}
