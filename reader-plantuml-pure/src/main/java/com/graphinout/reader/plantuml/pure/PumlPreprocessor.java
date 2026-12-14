package com.graphinout.reader.plantuml.pure;

import org.gwtproject.regexp.shared.MatchResult;
import org.gwtproject.regexp.shared.RegExp;
import com.graphinout.foundation.pure.annotations.license.LicenseMIT;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * PlantUML's preprocessor ("tim"), ported: variables ({@code !$x = 1}, {@code !define X 1}), conditions ({@code !if},
 * {@code !ifdef}, ...), loops ({@code !while}, {@code !foreach}), functions and procedures (also legacy
 * {@code !define f(x)} and {@code !definelong}), {@code !startsub}/{@code !includesub}, {@code !assert}, JSON data
 * and the built-in functions ({@code %strlen()}, ...).
 * <p>
 * The order of evaluation follows PlantUML's chain of iterators, quirks included: a function declared inside a false
 * {@code !if} branch is declared all the same.
 * <p>
 * Nothing is ever read from outside the text: {@code !include}, {@code !import}, {@code !includedef}, a sub from a file,
 * {@code %getenv()}, {@code %load_json()}, {@code %file_exists()}, {@code %date()} and the like are reported as
 * problems, never executed. {@code !theme} and {@code !option} are passed on to the parser, which keeps them as data.
 * <p>
 * An error stops the preprocessing, as in PlantUML: the lines so far are kept, followed by a line carrying the
 * problem.
 */
@LicenseMIT(dateRetrieved = PlantUmlMitLicense.DATE_RETRIEVED, licenseText = PlantUmlMitLicense.TEXT)
final class PumlPreprocessor {

    /** The PlantUML version whose behavior this follows, as {@code %version()} gives it. */
    static final String VERSION = "1.2026.10";

    // PlantUML's private-use characters, as the built-in functions produce them
    static final char NEWLINE = '';
    static final char NEWLINE_LEFT = '';
    static final char NEWLINE_RIGHT = '';
    static final char BREAKLINE = '';
    static final char REAL_BACKSLASH = '';
    static final char REAL_TAB = '';
    private static final char SUBTRACTION = '⁒';

    // --- line types (PlantUML's TLineType) ---
    static final int PLAIN = 0;
    static final int AFFECTATION_DEFINE = 1;
    static final int AFFECTATION = 2;
    static final int ASSERT = 3;
    static final int IF = 4;
    static final int IFDEF = 5;
    static final int UNDEF = 6;
    static final int IFNDEF = 7;
    static final int ELSE = 8;
    static final int ELSEIF = 9;
    static final int ENDIF = 10;
    static final int WHILE = 11;
    static final int ENDWHILE = 12;
    static final int FOREACH = 13;
    static final int ENDFOREACH = 14;
    static final int DECLARE_RETURN_FUNCTION = 15;
    static final int DECLARE_PROCEDURE = 16;
    static final int END_FUNCTION = 17;
    static final int RETURN = 18;
    static final int LEGACY_DEFINE = 19;
    static final int LEGACY_DEFINELONG = 20;
    static final int THEME = 21;
    static final int INCLUDE = 22;
    static final int INCLUDE_DEF = 23;
    static final int IMPORT = 24;
    static final int STARTSUB = 25;
    static final int ENDSUB = 26;
    static final int INCLUDESUB = 27;
    static final int LOG = 28;
    static final int DUMP_MEMORY = 29;
    static final int COMMENT_SIMPLE = 30;
    static final int COMMENT_LONG_START = 31;
    static final int OPTION = 32;

    // --- function types ---
    private static final int F_RETURN = 0;
    private static final int F_PROCEDURE = 1;
    private static final int F_LEGACY_DEFINE = 2;
    private static final int F_LEGACY_DEFINELONG = 3;

    /** An error of the preprocessor: it stops the preprocessing. */
    static final class PreError extends Exception {
        final PumlSource.Line at;

        PreError(String message, PumlSource.Line at) {
            super(message);
            this.at = at;
        }
    }

    private final List<PumlSource.Line> result = new ArrayList<>();
    private final Functions functions = new Functions();
    private final Map<String, List<PumlSource.Line>> subs = new LinkedHashMap<>();
    private final MemoryGlobal global = new MemoryGlobal();
    private @Nullable String pendingAdd;
    private @Nullable UserFunction pendingFunction;

    private PumlPreprocessor() {
    }

    /** Whether {@code lines} need the preprocessor at all: any directive, or any built-in function. */
    static boolean needed(List<PumlSource.Line> lines) {
        for (PumlSource.Line line : lines) {
            if (line.text.indexOf('!') >= 0 || line.text.indexOf('%') >= 0) {
                return true;
            }
        }
        return false;
    }

    /** The lines of one {@code @startuml} block after preprocessing; a line with a problem carries it. */
    static List<PumlSource.Line> process(List<PumlSource.Line> lines) {
        PumlPreprocessor p = new PumlPreprocessor();
        try {
            p.executeLines(p.global, lines, -1, false);
            if (p.pendingFunction != null) {
                p.result.add(problem(lines.get(lines.size() - 1), "Missing !end" + p.pendingFunction.kind()));
            }
        } catch (PreError e) {
            p.result.add(problem(e.at, e.getMessage()));
        }
        return expand(p.result);
    }

    private static PumlSource.Line problem(PumlSource.Line at, String message) {
        return new PumlSource.Line(at.number, at.text, message);
    }

    /** Lines broken at {@code %breakline()} and newlines; PlantUML's other private characters as the text they stand for. */
    private static List<PumlSource.Line> expand(List<PumlSource.Line> lines) {
        List<PumlSource.Line> out = new ArrayList<>();
        for (PumlSource.Line line : lines) {
            if (line.problem != null) {
                out.add(line);
                continue;
            }
            String s = line.text;
            boolean special = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\n' || (c >= NEWLINE && c <= REAL_TAB)) {
                    special = true;
                    break;
                }
            }
            if (!special) {
                out.add(line);
                continue;
            }
            StringBuilder b = new StringBuilder();
            int level = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '{' && i + 1 < s.length() && s.charAt(i + 1) == '{') {
                    level++;
                } else if (c == '}' && i + 1 < s.length() && s.charAt(i + 1) == '}') {
                    level--;
                }
                if (c == '\n' || (c == BREAKLINE && level <= 0)) {
                    out.add(new PumlSource.Line(line.number, b.toString()));
                    b.setLength(0);
                } else if (c == NEWLINE || c == BREAKLINE) {
                    b.append("\\n");
                } else if (c == NEWLINE_LEFT) {
                    b.append("\\l");
                } else if (c == NEWLINE_RIGHT) {
                    b.append("\\r");
                } else if (c == REAL_BACKSLASH) {
                    b.append("\\\\");
                } else if (c == REAL_TAB) {
                    b.append('\t');
                } else {
                    b.append(c);
                }
            }
            out.add(new PumlSource.Line(line.number, b.toString()));
        }
        return out;
    }

    // =====================================================================================================
    // characters

    static boolean isLetter(char c) {
        if (c < 0x80) {
            return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
        }
        if (c < 0xC0 || c == 0xD7 || c == 0xF7) {
            return c == 0xAA || c == 0xB5 || c == 0xBA;
        }
        return !(c >= 0x2000 && c <= 0x2BFF) && !(c >= 0x3000 && c <= 0x303F) && !(c >= 0xE000 && c <= 0xF8FF)
                && !(c >= 0xFE10 && c <= 0xFE6F) && !(c >= 0xFF00 && c <= 0xFF0F) && c != 0xFEFF;
    }

    static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** PlantUML's {@code isLetterOrEmojiOrUnderscoreOrDigit}. */
    static boolean isWordChar(char c) {
        return isLetter(c) || c == '_' || isDigit(c);
    }

    /** PlantUML's {@code isLetterOrEmojiOrUnderscoreOrDollar}. */
    static boolean isNameStart(char c) {
        return isLetter(c) || c == '_' || c == '$';
    }

    /** Java's {@code Character.isSpaceChar}. */
    static boolean isSpaceChar(char c) {
        return c == ' ' || c == 0xA0 || c == 0x1680 || (c >= 0x2000 && c <= 0x200A) || c == 0x2028 || c == 0x2029
                || c == 0x202F || c == 0x205F || c == 0x3000;
    }

    /** Java's {@code Character.isWhitespace}. */
    static boolean isWhitespace(char c) {
        return c == ' ' || (c >= 0x09 && c <= 0x0D) || (c >= 0x1C && c <= 0x1F) || c == 0x1680
                || (c >= 0x2000 && c <= 0x2006) || (c >= 0x2008 && c <= 0x200A) || c == 0x2028 || c == 0x2029
                || c == 0x205F || c == 0x3000;
    }

    static boolean isQuote(char c) {
        return c == '"' || c == '\'';
    }

    /** Java's {@code String.trim()}. */
    static String javaTrim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) <= ' ') {
            end--;
        }
        return s.substring(start, end);
    }

    // =====================================================================================================
    // line types

    /** The type of a line, as PlantUML's {@code TLineType.getFromLineInternal}. */
    static int lineType(String s) {
        int p = skipSpaces(s, 0);
        if (s.startsWith("'", p)) {
            return COMMENT_SIMPLE;
        }
        if (s.startsWith("/'", p)) {
            int end = s.length();
            while (end > p && Texts.isSpace(s.charAt(end - 1))) {
                end--;
            }
            if (end - p >= 4 && s.startsWith("'/", end - 2)) {
                return COMMENT_SIMPLE;
            }
            if (s.indexOf("'/") < 0) {
                return COMMENT_LONG_START;
            }
        }
        if (s.indexOf('!') < 0 || !s.startsWith("!", p)) {
            return PLAIN;
        }
        int q = p + 1;
        if (s.startsWith("define", q)) {
            int r = skipSpaces(s, q + 6);
            if (r > q + 6) {
                int e = identEnd(s, r);
                if (e > r && e < s.length() && s.charAt(e) == '(') {
                    return LEGACY_DEFINE;
                }
            }
        }
        if (s.startsWith("definelong", q)) {
            int r = skipSpaces(s, q + 10);
            if (r > q + 10 && identEnd(s, r) > r) {
                return LEGACY_DEFINELONG;
            }
        }
        if (s.startsWith("define", q)) {
            int r = skipSpaces(s, q + 6);
            if (r > q + 6 && identEnd(s, r) > r) {
                return AFFECTATION_DEFINE;
            }
        }
        if (isAffectation(s, q)) {
            return AFFECTATION;
        }
        if (keyword(s, q, "ifdef")) {
            return IFDEF;
        }
        if (keyword(s, q, "undef")) {
            return UNDEF;
        }
        if (keyword(s, q, "ifndef")) {
            return IFNDEF;
        }
        if (keyword(s, q, "assert")) {
            return ASSERT;
        }
        if (keyword(s, q, "if")) {
            return IF;
        }
        int d = q;
        while (true) {
            if (s.startsWith("unquoted", d) && d + 8 < s.length() && isRegexSpace(s.charAt(d + 8))) {
                d += 9;
            } else if (s.startsWith("final", d) && d + 5 < s.length() && isRegexSpace(s.charAt(d + 5))) {
                d += 6;
            } else {
                break;
            }
        }
        if (declaration(s, d, "function")) {
            return DECLARE_RETURN_FUNCTION;
        }
        if (declaration(s, d, "procedure")) {
            return DECLARE_PROCEDURE;
        }
        if (keyword(s, q, "else")) {
            return ELSE;
        }
        if (keyword(s, q, "elseif")) {
            return ELSEIF;
        }
        if (keyword(s, q, "endif")) {
            return ENDIF;
        }
        if (keyword(s, q, "while")) {
            return WHILE;
        }
        if (keyword(s, q, "endwhile")) {
            return ENDWHILE;
        }
        if (keyword(s, q, "foreach")) {
            return FOREACH;
        }
        if (keyword(s, q, "endfor")) {
            return ENDFOREACH;
        }
        if (s.startsWith("end", q)) {
            int r = skipSpaces(s, q + 3);
            if (keyword(s, r, "function") || keyword(s, r, "definelong") || keyword(s, r, "procedure")) {
                return END_FUNCTION;
            }
        }
        if (keyword(s, q, "return")) {
            return RETURN;
        }
        if (keyword(s, q, "theme")) {
            return THEME;
        }
        if (s.startsWith("include", q)) {
            int r = q + 7;
            // a word boundary right after "include" (also before spaces), or url, _many, _once
            if (boundary(s, r) || keyword(s, skipSpaces(s, r), "url") || keyword(s, skipSpaces(s, r), "_many")
                    || keyword(s, skipSpaces(s, r), "_once")) {
                return INCLUDE;
            }
        }
        if (keyword(s, q, "includedef")) {
            return INCLUDE_DEF;
        }
        if (keyword(s, q, "import")) {
            return IMPORT;
        }
        if (keyword(s, q, "startsub")) {
            return STARTSUB;
        }
        if (keyword(s, q, "endsub")) {
            return ENDSUB;
        }
        if (keyword(s, q, "includesub")) {
            return INCLUDESUB;
        }
        if (keyword(s, q, "log")) {
            return LOG;
        }
        if (keyword(s, q, "dump_memory")) {
            return DUMP_MEMORY;
        }
        if (keyword(s, q, "option")) {
            return OPTION;
        }
        return PLAIN;
    }

    private static boolean isRegexSpace(char c) {
        return c == ' ' || (c >= 0x09 && c <= 0x0D);
    }

    private static int skipSpaces(String s, int p) {
        while (p < s.length() && Texts.isSpace(s.charAt(p))) {
            p++;
        }
        return p;
    }

    /** The end of PlantUML's identifier ({@code [\p{L}_][\p{L}_0-9]*}) starting at {@code p}; {@code p} if none. */
    private static int identEnd(String s, int p) {
        if (p >= s.length() || !(isLetter(s.charAt(p)) || s.charAt(p) == '_')) {
            return p;
        }
        p++;
        while (p < s.length() && isWordChar(s.charAt(p))) {
            p++;
        }
        return p;
    }

    /** Java's {@code \b} at {@code p}, after a word character. */
    private static boolean boundary(String s, int p) {
        return p >= s.length() || !isWordChar(s.charAt(p));
    }

    private static boolean keyword(String s, int p, String word) {
        return s.startsWith(word, p) && boundary(s, p + word.length());
    }

    private static boolean declaration(String s, int p, String word) {
        if (!s.startsWith(word, p)) {
            return false;
        }
        int r = skipSpaces(s, p + word.length());
        if (r == p + word.length()) {
            return false;
        }
        if (r < s.length() && s.charAt(r) == '$') {
            r++;
        }
        return identEnd(s, r) > r;
    }

    /** {@code !(local|global)? $?name ?=}, from just after the {@code !}. */
    private static boolean isAffectation(String s, int q) {
        int p = skipSpaces(s, q);
        if (affectationAt(s, p)) {
            return true;
        }
        for (String scope : new String[]{"local", "global"}) {
            if (s.startsWith(scope, p) && affectationAt(s, skipSpaces(s, p + scope.length()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean affectationAt(String s, int p) {
        if (p < s.length() && s.charAt(p) == '$') {
            p++;
        }
        int e = identEnd(s, p);
        if (e == p) {
            return false;
        }
        e = skipSpaces(s, e);
        if (e < s.length() && s.charAt(e) == '?') {
            e++;
        }
        return e < s.length() && s.charAt(e) == '=';
    }

    // =====================================================================================================
    // values

    /** A value: an integer, a string or JSON (PlantUML's {@code TValue}). */
    static final class Val {
        private final int number;
        private final @Nullable String string;
        private final @Nullable PreJson json;

        private Val(int number, @Nullable String string, @Nullable PreJson json) {
            this.number = number;
            this.string = string;
            this.json = json;
        }

        static Val of(int n) {
            return new Val(n, null, null);
        }

        static Val of(boolean b) {
            return new Val(b ? 1 : 0, null, null);
        }

        static Val of(String s) {
            return new Val(0, s, null);
        }

        static Val of(PreJson json) {
            return new Val(0, null, json);
        }

        boolean isNumber() {
            return string == null && json == null;
        }

        boolean isString() {
            return string != null;
        }

        boolean isJson() {
            return json != null;
        }

        @Nullable PreJson json() {
            return json;
        }

        int toInt() {
            return number;
        }

        boolean toBoolean() {
            if (isNumber()) {
                return number != 0;
            }
            return toString().length() > 0;
        }

        PreJson toJsonValue() {
            if (isNumber()) {
                return PreJson.ofNumber(String.valueOf(number));
            }
            if (string != null) {
                return PreJson.ofString(string);
            }
            return json;
        }

        @Override
        public String toString() {
            if (json != null) {
                return json.asText();
            }
            if (string == null) {
                return String.valueOf(number);
            }
            return string;
        }

        Tok toToken() {
            if (isNumber()) {
                return new Tok(toString(), T_NUMBER, null);
            }
            if (json != null) {
                return new Tok(toString(), T_JSON, json);
            }
            return new Tok(toString(), T_QUOTED, null);
        }

        int compare(Val o) {
            return toString().compareTo(o.toString());
        }
    }

    // =====================================================================================================
    // memory

    /** A conditional block ({@code ExecutionContextIf}). */
    private static final class IfContext {
        boolean isTrue;
        boolean burnt;

        IfContext(boolean isTrue) {
            this.isTrue = isTrue;
            this.burnt = isTrue;
        }
    }

    private static final class WhileContext {
        final List<Tok> condition;
        final int position;
        boolean skip;

        WhileContext(List<Tok> condition, int position) {
            this.condition = condition;
            this.position = position;
        }
    }

    private static final class ForeachContext {
        final String varname;
        final @Nullable PreJson json;
        final int position;
        boolean skip;
        int index;

        ForeachContext(String varname, @Nullable PreJson json, int position) {
            this.varname = varname;
            this.json = json;
            this.position = position;
        }

        PreJson current() {
            if (json.isArray()) {
                return json.array.get(index);
            }
            return PreJson.ofString(new ArrayList<>(json.object.keySet()).get(index));
        }

        void inc() {
            index++;
            if (index >= json.size()) {
                skip = true;
            }
        }
    }

    /** Variables and the open blocks of one execution ({@code TMemory}). */
    private abstract static class Memory {
        final List<IfContext> ifs = new ArrayList<>();
        final List<WhileContext> whiles = new ArrayList<>();
        final List<ForeachContext> foreachs = new ArrayList<>();

        abstract @Nullable Val get(String varname);

        /** @param scope {@code null}, {@code local} or {@code global} */
        abstract void put(String varname, Val value, @Nullable String scope, PumlSource.Line at) throws PreError;

        abstract void remove(String varname);

        /** The longest variable name starting at {@code pos} of {@code s}; empty if none. */
        abstract String longestName(String s, int pos);

        Memory fork(Map<String, Val> input) {
            return new MemoryLocal(global(), input);
        }

        abstract MemoryGlobal global();

        boolean allIfsTrue() {
            for (IfContext c : ifs) {
                if (!c.isTrue) {
                    return false;
                }
            }
            return true;
        }

        static @Nullable <T> T last(List<T> list) {
            return list.isEmpty() ? null : list.get(list.size() - 1);
        }

        static <T> void pop(List<T> list) {
            if (!list.isEmpty()) {
                list.remove(list.size() - 1);
            }
        }
    }

    /** The name with {@code $} added or removed: {@code $x} and {@code x} name the same variable. */
    private static @Nullable String alias(String varname) {
        if (varname.startsWith("$")) {
            return varname.length() > 1 ? varname.substring(1) : null;
        }
        return varname.length() > 0 ? "$" + varname : null;
    }

    private static String resolveKey(Map<String, ?> map, String varname) {
        if (map.containsKey(varname)) {
            return varname;
        }
        String alias = alias(varname);
        if (alias != null && map.containsKey(alias)) {
            return alias;
        }
        return varname;
    }

    private static @Nullable <T> T aliased(Map<String, T> map, String varname) {
        T r = map.get(varname);
        if (r != null) {
            return r;
        }
        String alias = alias(varname);
        return alias == null ? null : map.get(alias);
    }

    private static String longest(Set<String> names, String s, int pos) {
        String best = "";
        for (String n : names) {
            if (n.length() > best.length() && s.startsWith(n, pos)) {
                best = n;
            }
        }
        return best;
    }

    private static final class MemoryGlobal extends Memory {
        final Map<String, Val> vars = new LinkedHashMap<>();

        @Override
        @Nullable Val get(String varname) {
            return aliased(vars, varname);
        }

        @Override
        void put(String varname, Val value, @Nullable String scope, PumlSource.Line at) throws PreError {
            if ("local".equals(scope)) {
                throw new PreError("Cannot use local variable here", at);
            }
            vars.put(resolveKey(vars, varname), value);
        }

        @Override
        void remove(String varname) {
            vars.remove(resolveKey(vars, varname));
        }

        @Override
        String longestName(String s, int pos) {
            return longest(vars.keySet(), s, pos);
        }

        @Override
        MemoryGlobal global() {
            return this;
        }
    }

    private static final class MemoryLocal extends Memory {
        final MemoryGlobal global;
        final Map<String, Val> overridden = new LinkedHashMap<>();
        final Map<String, Val> locals = new LinkedHashMap<>();

        MemoryLocal(MemoryGlobal global, Map<String, Val> input) {
            this.global = global;
            this.overridden.putAll(input);
        }

        @Override
        @Nullable Val get(String varname) {
            Val r = aliased(overridden, varname);
            if (r != null) {
                return r;
            }
            r = global.get(varname);
            if (r != null) {
                return r;
            }
            return aliased(locals, varname);
        }

        @Override
        void put(String varname, Val value, @Nullable String scope, PumlSource.Line at) throws PreError {
            if ("global".equals(scope)) {
                global.put(varname, value, scope, at);
                return;
            }
            String key = resolveKey(overridden, varname);
            if ("local".equals(scope) || overridden.containsKey(key)) {
                overridden.put(key, value);
            } else if (global.get(varname) != null) {
                global.put(varname, value, scope, at);
            } else {
                locals.put(resolveKey(locals, varname), value);
            }
        }

        @Override
        void remove(String varname) {
            String key = resolveKey(overridden, varname);
            if (overridden.containsKey(key)) {
                overridden.remove(key);
            } else if (global.get(varname) != null) {
                global.remove(varname);
            } else {
                locals.remove(resolveKey(locals, varname));
            }
        }

        @Override
        String longestName(String s, int pos) {
            String s1 = global.longestName(s, pos);
            String s2 = longest(overridden.keySet(), s, pos);
            String s3 = longest(locals.keySet(), s, pos);
            if (s1.length() >= s2.length() && s1.length() >= s3.length()) {
                return s1;
            }
            if (s2.length() >= s3.length()) {
                return s2;
            }
            return s3;
        }

        @Override
        MemoryGlobal global() {
            return global;
        }
    }

    // =====================================================================================================
    // functions

    private abstract static class Function {
        final String name;
        /** The number of arguments of its signature. */
        final int nbArg;
        int type;

        Function(String name, int nbArg, int type) {
            this.name = name;
            this.nbArg = nbArg;
            this.type = type;
        }

        String key() {
            return name + "/" + nbArg;
        }

        abstract boolean canCover(int nb, Set<String> named);

        boolean unquoted() {
            return false;
        }

        abstract Val call(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> args, Map<String, Val> named)
                throws PreError;

        void procedure(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> args, Map<String, Val> named)
                throws PreError {
            throw new PreError("Not a procedure: " + name, at);
        }

        boolean legacy() {
            return type == F_LEGACY_DEFINE || type == F_LEGACY_DEFINELONG;
        }
    }

    private static final class Argument {
        final String name;
        final @Nullable Val defaultValue;

        Argument(String name, @Nullable Val defaultValue) {
            this.name = name;
            this.defaultValue = defaultValue;
        }
    }

    /** A function or procedure of the diagram ({@code TFunctionImpl}). */
    private static final class UserFunction extends Function {
        final List<Argument> args;
        final Set<String> argNames = new HashSet<>();
        final List<PumlSource.Line> body = new ArrayList<>();
        final boolean unquoted;
        @Nullable String legacyDefinition;
        boolean containsReturn;

        UserFunction(String name, List<Argument> args, boolean unquoted, int type) {
            super(name, args.size(), type);
            this.args = args;
            this.unquoted = unquoted;
            for (Argument a : args) {
                argNames.add(a.name);
            }
        }

        String kind() {
            return type == F_PROCEDURE ? "procedure" : type == F_RETURN ? "function" : "definelong";
        }

        @Override
        boolean unquoted() {
            return unquoted;
        }

        @Override
        boolean canCover(int nb, Set<String> named) {
            for (String n : named) {
                if (!argNames.contains(n)) {
                    return false;
                }
            }
            if (nb > args.size()) {
                return false;
            }
            int needed = 0;
            for (Argument a : args) {
                if (!named.contains(a.name) && a.defaultValue == null) {
                    needed++;
                }
            }
            return nb >= needed;
        }

        Memory newMemory(Memory memory, List<Val> values, Map<String, Val> named, PumlSource.Line at) throws PreError {
            Map<String, Val> input = new LinkedHashMap<>();
            int i = 0;
            for (Argument a : args) {
                Val v;
                if (named.containsKey(a.name)) {
                    v = named.get(a.name);
                } else if (i < values.size()) {
                    v = values.get(i++);
                } else {
                    v = a.defaultValue;
                }
                if (v == null) {
                    throw new PreError("Missing argument " + a.name + " of " + name, at);
                }
                input.put(a.name, v);
            }
            return memory.fork(input);
        }

        void addBody(PumlSource.Line line) throws PreError {
            body.add(line);
            if (lineType(line.text) == RETURN) {
                containsReturn = true;
                if (type == F_PROCEDURE) {
                    throw new PreError("A procedure cannot have !return directive. Declare it as a function instead ?", line);
                }
            }
        }

        @Override
        void procedure(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> values, Map<String, Val> named)
                throws PreError {
            if (type != F_PROCEDURE && type != F_LEGACY_DEFINELONG) {
                throw new PreError("Not a procedure: " + name, at);
            }
            p.executeLines(newMemory(m, values, named, at), body, F_PROCEDURE, false);
        }

        @Override
        Val call(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> values, Map<String, Val> named)
                throws PreError {
            if (type == F_LEGACY_DEFINE) {
                Memory copy = newMemory(m, values, Collections.<String, Val>emptyMap(), at);
                String s = p.apply(copy, legacyDefinition == null ? "" : legacyDefinition, at);
                return Val.of(s == null ? "" : s);
            }
            if (type != F_RETURN) {
                throw new PreError("Illegal call here. Is there a return directive in your function?", at);
            }
            Val r = p.executeLines(newMemory(m, values, named, at), body, F_RETURN, true);
            if (r == null) {
                throw new PreError("No return directive found in your function", at);
            }
            return r;
        }

        void finalizeDefinelong() {
            if (type == F_LEGACY_DEFINELONG && body.size() == 1) {
                type = F_LEGACY_DEFINE;
                legacyDefinition = body.get(0).text;
            }
        }
    }

    /** The functions of the diagram, over the built-in ones ({@code FunctionsSet}). */
    private static final class Functions {
        final Map<String, Function> own = new LinkedHashMap<>();
        final Map<String, List<Function>> byName = new LinkedHashMap<>();
        final Set<String> names = new LinkedHashSet<>();
        final Set<String> finals = new HashSet<>();

        @Nullable Function exact(String key) {
            Function f = own.get(key);
            return f != null ? f : Builtins.ALL.get(key);
        }

        @Nullable Function smart(String name, int nb, Set<String> named) {
            Function f = exact(name + "/" + nb);
            if (f != null) {
                return f;
            }
            for (Function c : own.values()) {
                if (c.name.equals(name) && c.canCover(nb, named)) {
                    return c;
                }
            }
            for (Function c : Builtins.ALL.values()) {
                if (!own.containsKey(c.key()) && c.name.equals(name) && c.canCover(nb, named)) {
                    return c;
                }
            }
            return null;
        }

        void add(Function f) {
            if (f instanceof UserFunction) {
                ((UserFunction) f).finalizeDefinelong();
            }
            own.put(f.key(), f);
            names.add(f.name);
            List<Function> list = byName.get(f.name);
            if (list == null) {
                list = new ArrayList<>();
                byName.put(f.name, list);
            }
            list.add(f);
        }

        boolean exists(String name) {
            return byName.containsKey(name) || Builtins.NAMES.contains(name);
        }

        List<Function> named(String name) {
            List<Function> r = new ArrayList<>();
            List<Function> mine = byName.get(name);
            if (mine != null) {
                r.addAll(mine);
            }
            for (Function f : Builtins.ALL.values()) {
                if (f.name.equals(name) && !own.containsKey(f.key())) {
                    r.add(f);
                }
            }
            return r;
        }

        /** The name of a function called at {@code pos} ({@code name(}); empty if none. */
        String longestCall(String s, int pos) {
            String best = "";
            for (String n : names) {
                if (n.length() > best.length() && s.startsWith(n, pos) && pos + n.length() < s.length()
                        && s.charAt(pos + n.length()) == '(') {
                    best = n;
                }
            }
            if (best.length() > 0 || pos >= s.length() || s.charAt(pos) != '%') {
                return best;
            }
            for (String n : Builtins.NAMES) {
                if (n.length() > best.length() && s.startsWith(n, pos) && pos + n.length() < s.length()
                        && s.charAt(pos + n.length()) == '(') {
                    best = n;
                }
            }
            return best;
        }
    }

    // =====================================================================================================
    // the iterators (PlantUML's chain of CodeIterator)

    private interface Iter {
        PumlSource.@Nullable Line peek() throws PreError;

        void next() throws PreError;

        int position();

        void jump(int position, PumlSource.Line at) throws PreError;
    }

    private static final class ListIter implements Iter {
        final List<PumlSource.Line> list;
        int current;
        int jumps;

        ListIter(List<PumlSource.Line> list) {
            this.list = list;
        }

        @Override
        public PumlSource.@Nullable Line peek() {
            return current < list.size() ? list.get(current) : null;
        }

        @Override
        public void next() {
            current++;
        }

        @Override
        public int position() {
            return current;
        }

        @Override
        public void jump(int position, PumlSource.Line at) throws PreError {
            if (++jumps > 999) {
                throw new PreError("Infinite loop?", at);
            }
            current = position;
        }
    }

    private abstract static class Wrap implements Iter {
        final Iter source;

        Wrap(Iter source) {
            this.source = source;
        }

        @Override
        public void next() throws PreError {
            source.next();
        }

        @Override
        public int position() {
            return source.position();
        }

        @Override
        public void jump(int position, PumlSource.Line at) throws PreError {
            source.jump(position, at);
        }
    }

    private static final class LongComment extends Wrap {
        LongComment(Iter source) {
            super(source);
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null || lineType(l.text) != COMMENT_LONG_START) {
                    return l;
                }
                PumlSource.Line s;
                while ((s = source.peek()) != null && !Texts.trim(s.text).endsWith("'/")) {
                    source.next();
                }
                if (source.peek() != null) {
                    source.next();
                }
            }
        }
    }

    private static final class ShortComment extends Wrap {
        ShortComment(Iter source) {
            super(source);
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null || lineType(l.text) != COMMENT_SIMPLE) {
                    return l;
                }
                next();
            }
        }
    }

    private static final class InnerComment extends Wrap {
        InnerComment(Iter source) {
            super(source);
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            PumlSource.Line l = source.peek();
            if (l == null) {
                return null;
            }
            String s = l.text;
            String t = Texts.trim(s.replace('\t', ' '));
            if (t.startsWith("/'")) {
                int idx = s.indexOf("'/");
                if (idx >= 0) {
                    return new PumlSource.Line(l.number, s.substring(idx + 2));
                }
            }
            if (t.endsWith("'/")) {
                int idx = s.lastIndexOf("/'");
                if (idx >= 0) {
                    return new PumlSource.Line(l.number, s.substring(0, idx));
                }
            }
            return l;
        }
    }

    private final class SubIter extends Wrap {
        @Nullable Iter reading;

        SubIter(Iter source) {
            super(source);
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            if (reading != null) {
                return reading.peek();
            }
            PumlSource.Line l = source.peek();
            if (l == null) {
                return null;
            }
            if (lineType(l.text) == STARTSUB) {
                Eater e = new Eater(Texts.trim(l.text), l);
                e.skipSpaces();
                e.eat("!startsub");
                e.skipSpaces();
                String name = e.rest();
                if (!isSubName(name)) {
                    throw new PreError("Bad sub name", l);
                }
                List<PumlSource.Line> lines = new ArrayList<>();
                subs.put(name, lines);
                source.next();
                PumlSource.Line s;
                while ((s = source.peek()) != null) {
                    int type = lineType(s.text);
                    if (type == STARTSUB) {
                        throw new PreError("Cannot nest sub", l);
                    } else if (type == ENDSUB) {
                        source.next();
                        reading = new ListIter(lines);
                        break;
                    } else {
                        lines.add(s);
                        source.next();
                    }
                }
            }
            if (reading != null) {
                PumlSource.Line r = reading.peek();
                if (r == null) {
                    reading = null;
                    return source.peek();
                }
                return r;
            }
            return l;
        }

        @Override
        public void next() throws PreError {
            if (reading == null) {
                source.next();
                return;
            }
            reading.next();
            if (reading.peek() == null) {
                reading = null;
            }
        }
    }

    private static boolean isSubName(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            if (!isWordChar(s.charAt(i)) || s.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }

    private final class ReturnFunctionIter extends Wrap {
        final Memory memory;

        ReturnFunctionIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                if (pendingFunction != null && pendingFunction.type == F_RETURN) {
                    if (type == END_FUNCTION) {
                        if (!pendingFunction.containsReturn) {
                            throw new PreError("This function does not have any !return directive. Declare it as a procedure instead ?", l);
                        }
                        endFunction();
                    } else {
                        pendingFunction.addBody(l);
                    }
                    next();
                    continue;
                }
                if (type == DECLARE_RETURN_FUNCTION) {
                    declare(memory, l, "function", F_RETURN);
                    next();
                    continue;
                }
                return l;
            }
        }
    }

    private final class ProcedureIter extends Wrap {
        final Memory memory;

        ProcedureIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                if (pendingFunction != null
                        && (pendingFunction.type == F_PROCEDURE || pendingFunction.type == F_LEGACY_DEFINELONG)) {
                    if (type == END_FUNCTION) {
                        endFunction();
                    } else {
                        pendingFunction.addBody(l);
                    }
                    next();
                    continue;
                }
                if (type == DECLARE_PROCEDURE) {
                    declare(memory, l, "procedure", F_PROCEDURE);
                    next();
                    continue;
                }
                return l;
            }
        }
    }

    private final class IfIter extends Wrap {
        final Memory memory;

        IfIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                if (type == IF || type == IFDEF || type == IFNDEF || type == ELSE || type == ELSEIF || type == ENDIF) {
                    conditional(l, type);
                    next();
                    continue;
                }
                if (Memory.last(memory.ifs) != null && !memory.allIfsTrue()) {
                    next();
                    continue;
                }
                return l;
            }
        }

        private void conditional(PumlSource.Line l, int type) throws PreError {
            Eater e = new Eater(l.text, l);
            e.skipSpaces();
            switch (type) {
                case IF: {
                    boolean isTrue = false;
                    if (memory.allIfsTrue()) {
                        e.eat("!if");
                        e.skipSpaces();
                        isTrue = e.expression(memory).toBoolean();
                    }
                    memory.ifs.add(new IfContext(isTrue));
                    return;
                }
                case IFDEF: {
                    e.eat("!ifdef");
                    e.skipSpaces();
                    memory.ifs.add(new IfContext(evalDefined(e.rest(), memory, l)));
                    return;
                }
                case IFNDEF: {
                    e.eat("!ifndef");
                    e.skipSpaces();
                    String varname = e.varname();
                    memory.ifs.add(new IfContext(memory.get(varname) == null && !functions.exists(varname)));
                    return;
                }
                case ELSEIF: {
                    IfContext c = Memory.last(memory.ifs);
                    if (c == null) {
                        throw new PreError("No if related to this elseif", l);
                    }
                    c.isTrue = false;
                    if (!c.burnt) {
                        e.eat("!elseif");
                        e.skipSpaces();
                        if (e.expression(memory).toBoolean()) {
                            c.isTrue = true;
                            c.burnt = true;
                        }
                    }
                    return;
                }
                case ELSE: {
                    IfContext c = Memory.last(memory.ifs);
                    if (c == null) {
                        throw new PreError("No if related to this else", l);
                    }
                    c.isTrue = !c.burnt;
                    return;
                }
                default: {
                    if (Memory.last(memory.ifs) == null) {
                        throw new PreError("No if related to this endif", l);
                    }
                    Memory.pop(memory.ifs);
                }
            }
        }
    }

    private final class LegacyDefineIter extends Wrap {
        final Memory memory;

        LegacyDefineIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                if (type == LEGACY_DEFINE) {
                    if (pendingFunction != null) {
                        throw new PreError("already0048", l);
                    }
                    Eater e = new Eater(Texts.trim(l.text), l);
                    e.skipSpaces();
                    e.eat("!define");
                    e.skipSpaces();
                    UserFunction f = e.declareFunction(memory, true, false, F_LEGACY_DEFINE);
                    f.legacyDefinition = e.rest();
                    functions.add(f);
                    next();
                    continue;
                }
                if (type == LEGACY_DEFINELONG) {
                    if (pendingFunction != null) {
                        throw new PreError("already0068", l);
                    }
                    Eater e = new Eater(Texts.trim(l.text), l);
                    e.skipSpaces();
                    e.eat("!definelong");
                    e.skipSpaces();
                    pendingFunction = e.declareFunction(memory, true, true, F_LEGACY_DEFINELONG);
                    next();
                    continue;
                }
                return l;
            }
        }
    }

    private final class WhileIter extends Wrap {
        final Memory memory;

        WhileIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            int level = 0;
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                WhileContext current = Memory.last(memory.whiles);
                if (current != null && current.skip) {
                    if (type == WHILE) {
                        level++;
                    } else if (type == ENDWHILE) {
                        level--;
                        if (level == -1) {
                            Memory.pop(memory.whiles);
                            level = 0;
                        }
                    }
                    next();
                    continue;
                }
                if (type == WHILE) {
                    Eater e = new Eater(Texts.trim(l.text), l);
                    e.skipSpaces();
                    e.eat("!while");
                    e.skipSpaces();
                    WhileContext w = new WhileContext(e.tokens(false), source.position());
                    if (!evaluate(w.condition, l, memory).toBoolean()) {
                        w.skip = true;
                    }
                    memory.whiles.add(w);
                    next();
                    continue;
                }
                if (type == ENDWHILE) {
                    if (current == null) {
                        throw new PreError("No while related to this endwhile", l);
                    }
                    if (evaluate(current.condition, l, memory).toBoolean()) {
                        source.jump(current.position, l);
                    } else {
                        Memory.pop(memory.whiles);
                    }
                    next();
                    continue;
                }
                return l;
            }
        }
    }

    private final class ForeachIter extends Wrap {
        final Memory memory;

        ForeachIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            int level = 0;
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                int type = lineType(l.text);
                ForeachContext current = Memory.last(memory.foreachs);
                if (current != null && current.skip) {
                    if (type == FOREACH) {
                        level++;
                    } else if (type == ENDFOREACH) {
                        level--;
                        if (level == -1) {
                            Memory.pop(memory.foreachs);
                            level = 0;
                        }
                    }
                    next();
                    continue;
                }
                if (type == FOREACH) {
                    Eater e = new Eater(l.text, l);
                    e.skipSpaces();
                    e.eat("!foreach");
                    e.skipSpaces();
                    String varname = e.varname();
                    e.skipSpaces();
                    e.eat("in");
                    e.skipSpaces();
                    Val v = e.expression(memory);
                    PreJson json = v.json();
                    ForeachContext f = new ForeachContext(varname, json, source.position());
                    if (json == null || !(json.isArray() || json.isObject()) || json.size() == 0) {
                        f.skip = true;
                    } else {
                        memory.put(varname, Val.of(f.current()), "global", l);
                    }
                    memory.foreachs.add(f);
                    next();
                    continue;
                }
                if (type == ENDFOREACH) {
                    if (current == null) {
                        throw new PreError("No foreach related to this endforeach", l);
                    }
                    current.inc();
                    if (current.skip) {
                        Memory.pop(memory.foreachs);
                    } else {
                        memory.put(current.varname, Val.of(current.current()), "global", l);
                        source.jump(current.position, l);
                    }
                    next();
                    continue;
                }
                return l;
            }
        }
    }

    private final class AffectationIter extends Wrap {
        final Memory memory;

        AffectationIter(Iter source, Memory memory) {
            super(source);
            this.memory = memory;
        }

        @Override
        public PumlSource.@Nullable Line peek() throws PreError {
            while (true) {
                PumlSource.Line l = source.peek();
                if (l == null) {
                    return null;
                }
                if (lineType(l.text) != AFFECTATION) {
                    return l;
                }
                int last = -1;
                PumlSource.Line line = l;
                while (true) {
                    try {
                        affectation(line);
                        break;
                    } catch (PreJson.SyntaxError e) {
                        // JSON over several lines: read on
                        if (e.at <= last) {
                            throw new PreError("Error in JSON format", line);
                        }
                        last = e.at;
                        next();
                        PumlSource.Line forward = source.peek();
                        if (forward == null) {
                            throw new PreError("Error in JSON format", line);
                        }
                        line = new PumlSource.Line(line.number, line.text + forward.text);
                    }
                }
                next();
            }
        }

        private void affectation(PumlSource.Line l) throws PreError, PreJson.SyntaxError {
            Eater e = new Eater(Texts.trim(l.text), l);
            e.skipSpaces();
            e.eat("!");
            e.skipSpaces();
            String varname = e.varname();
            String scope = null;
            if ("local".equalsIgnoreCase(varname) || "global".equalsIgnoreCase(varname)) {
                scope = Texts.lowerAscii(varname);
                e.skipSpaces();
                if (e.peek() == '?' || e.peek() == '=') {
                    scope = null;
                } else {
                    varname = e.varname();
                }
            }
            e.skipSpaces();
            boolean conditional = false;
            if (e.peek() == '?') {
                e.eat('?');
                conditional = true;
            }
            e.eat('=');
            if (conditional && memory.get(varname) != null) {
                return;
            }
            e.skipSpaces();
            Val value = e.expressionOrJson(memory);
            memory.put(varname, value, scope, l);
        }
    }

    private Iter iterators(Memory memory, List<PumlSource.Line> body) {
        Iter it = new ListIter(body);
        it = new LongComment(it);
        it = new ShortComment(it);
        it = new InnerComment(it);
        it = new SubIter(it);
        it = new ReturnFunctionIter(it, memory);
        it = new ProcedureIter(it, memory);
        it = new IfIter(it, memory);
        it = new LegacyDefineIter(it, memory);
        it = new WhileIter(it, memory);
        it = new ForeachIter(it, memory);
        it = new AffectationIter(it, memory);
        return it;
    }

    // =====================================================================================================
    // execution

    /**
     * Execute {@code body}.
     *
     * @param ftype -1 at the top, else the type of the function whose body it is
     * @param returns whether a {@code !return} ends it with its value
     */
    @Nullable Val executeLines(Memory memory, List<PumlSource.Line> body, int ftype, boolean returns) throws PreError {
        Iter it = iterators(memory, body);
        PumlSource.Line l;
        while ((l = it.peek()) != null) {
            Val r = executeLine(memory, l, ftype, returns);
            if (r != null) {
                return r;
            }
            it.next();
        }
        return null;
    }

    private @Nullable Val executeLine(Memory memory, PumlSource.Line l, int ftype, boolean returns) throws PreError {
        int type = lineType(l.text);
        String trimmed = Texts.trim(l.text);
        switch (type) {
            case INCLUDESUB: {
                Eater e = new Eater(trimmed, l);
                e.eat("!includesub");
                e.skipSpaces();
                String what = apply(memory, e.rest(), l);
                if (what == null) {
                    what = "";
                }
                if (what.indexOf('!') >= 0) {
                    result.add(problem(l, "Sub from a file not read (readers never open files): " + what));
                    return null;
                }
                List<PumlSource.Line> sub = subs.get(what);
                if (sub == null) {
                    throw new PreError("cannot include " + what, l);
                }
                executeLines(memory, sub, -1, false);
                return null;
            }
            case THEME:
            case OPTION: {
                // kept as data by the parser
                String s = apply(memory, l.text, l);
                if (s != null) {
                    result.add(new PumlSource.Line(l.number, s));
                }
                return null;
            }
            case INCLUDE:
            case INCLUDE_DEF:
            case IMPORT: {
                result.add(problem(l, "Not read (readers never open files or URLs): " + trimmed));
                return null;
            }
            case DUMP_MEMORY:
            case LOG:
                return null;
            case ASSERT: {
                Eater e = new Eater(trimmed, l);
                e.eat("!assert");
                e.skipSpaces();
                Val v = e.evaluate(e.tokensUntilColon(), memory);
                e.skipSpaces();
                if (!v.toBoolean()) {
                    if (e.peek() == ':') {
                        e.eat(':');
                        throw new PreError("Assertion error : " + e.expression(memory), l);
                    }
                    throw new PreError("Assertion error", l);
                }
                return null;
            }
            case UNDEF: {
                Eater e = new Eater(trimmed, l);
                e.eat("!undef");
                e.skipSpaces();
                memory.remove(e.varname());
                return null;
            }
            case AFFECTATION_DEFINE: {
                Eater e = new Eater(trimmed, l);
                e.eat("!define");
                e.skipSpaces();
                String varname = e.varname();
                e.skipSpaces();
                String value = apply(memory, e.rest(), l);
                memory.put(varname, Val.of(value == null ? "" : value), "global", l);
                return null;
            }
            default:
        }
        if (type == PLAIN) {
            if (ftype == F_RETURN) {
                apply(memory, l.text, l);
            } else {
                addPlain(memory, l);
            }
            return null;
        }
        if (type == RETURN && ftype == F_RETURN) {
            if (returns) {
                Eater e = new Eater(l.text, l);
                e.skipSpaces();
                e.eat("!return");
                e.skipSpaces();
                return e.expression(memory);
            }
            return null;
        }
        if (type == END_FUNCTION && ftype == -1) {
            return null;
        }
        if (Texts.trim(l.text).isEmpty()) {
            return null;
        }
        throw new PreError("Compile Error", l);
    }

    private void addPlain(Memory memory, PumlSource.Line l) throws PreError {
        String s = apply(memory, l.text, l);
        if (s == null) {
            return;
        }
        if (pendingAdd != null) {
            s = pendingAdd + s;
            pendingAdd = null;
        }
        result.add(new PumlSource.Line(l.number, s));
    }

    private void appendToLastResult(String remaining, PumlSource.Line at) throws PreError {
        for (int k = result.size() - 1; k >= 0; k--) {
            PumlSource.Line last = result.get(k);
            if (last.problem == null) {
                result.set(k, new PumlSource.Line(last.number, last.text + remaining));
                return;
            }
        }
        throw new PreError("Nothing to append to", at);
    }

    private void endFunction() {
        UserFunction f = pendingFunction;
        pendingFunction = null;
        if (f != null) {
            functions.add(f);
        }
    }

    /** A {@code !function} or {@code !procedure} line, with its body if on one line. */
    private void declare(Memory memory, PumlSource.Line l, String keyword, int type) throws PreError {
        if (pendingFunction != null) {
            throw new PreError("already0068", l);
        }
        Eater e = new Eater(Texts.trim(l.text), l);
        e.skipSpaces();
        e.eat('!');
        boolean unquoted = false;
        boolean isFinal = false;
        while (e.peek() == 'u' || (e.peek() == 'f' && e.peek2() == 'i')) {
            if (e.peek() == 'u') {
                e.eat("unquoted");
                e.skipSpaces();
                unquoted = true;
            } else {
                e.eat("final");
                e.skipSpaces();
                isFinal = true;
            }
        }
        e.eat(keyword);
        e.skipSpaces();
        UserFunction f = e.declareFunction(memory, unquoted, false, type);
        if (type == F_RETURN) {
            if (e.peek() == 'r') {
                e.eat("return");
                e.skipSpaces();
                f.addBody(new PumlSource.Line(l.number, "!return " + e.rest()));
            } else if (e.peek() == '!') {
                e.eat("!return");
                e.skipSpaces();
                f.addBody(new PumlSource.Line(l.number, "!return " + e.rest()));
            }
        }
        Function previous = functions.exact(f.key());
        if (previous != null && (isFinal || functions.finals.contains(f.key()))) {
            throw new PreError("This function is already defined", l);
        }
        if (isFinal) {
            functions.finals.add(f.key());
        }
        if (!f.body.isEmpty()) {
            functions.add(f);
        } else {
            pendingFunction = f;
        }
    }

    /** {@code !ifdef}'s expression: names joined by {@code !}, {@code &}, {@code |} and parentheses. */
    private boolean evalDefined(String expression, Memory memory, PumlSource.Line at) throws PreError {
        DefinedEval eval = new DefinedEval(expression, memory, at);
        eval.nextChar();
        boolean x = eval.expression();
        if (eval.pos < expression.length()) {
            throw new PreError("Unexpected: " + eval.ch, at);
        }
        return x;
    }

    private final class DefinedEval {
        final String s;
        final Memory memory;
        final PumlSource.Line at;
        int pos = -1;
        char ch;

        DefinedEval(String s, Memory memory, PumlSource.Line at) {
            this.s = s;
            this.memory = memory;
            this.at = at;
        }

        void nextChar() {
            pos++;
            ch = pos < s.length() ? s.charAt(pos) : 0;
        }

        boolean eat(char c) {
            while (ch == ' ') {
                nextChar();
            }
            if (ch == c) {
                nextChar();
                return true;
            }
            return false;
        }

        boolean expression() throws PreError {
            boolean x = term();
            while (eat('|')) {
                eat('|');
                x = term() | x;
            }
            return x;
        }

        boolean term() throws PreError {
            boolean x = factor();
            while (eat('&')) {
                eat('&');
                x = factor() & x;
            }
            return x;
        }

        boolean factor() throws PreError {
            if (eat('!')) {
                return !factor();
            }
            int start = pos;
            if (eat('(')) {
                boolean x = expression();
                eat(')');
                return x;
            }
            if (isIdent(ch)) {
                while (isIdent(ch)) {
                    nextChar();
                }
                String name = s.substring(start, pos);
                return memory.get(name) != null || functions.exists(name);
            }
            throw new PreError("Unexpected: " + ch, at);
        }

        private boolean isIdent(char c) {
            return c == '_' || c == '$' || isLetter(c) || isDigit(c);
        }
    }

    // =====================================================================================================
    // functions and variables within text

    /**
     * {@code str} with its variables and function calls replaced (PlantUML's {@code applyFunctionsAndVariables}).
     * {@code null} if a procedure took the line: its own lines are in the result then.
     */
    @Nullable String apply(Memory memory, String str, PumlSource.Line at) throws PreError {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < str.length(); i++) {
            char c = str.charAt(i);
            String fname = functionNameAt(str, i);
            if (fname != null) {
                boolean legacy = false;
                boolean unquoted = false;
                for (Function f : functions.named(fname)) {
                    legacy |= f.legacy();
                    unquoted |= f.unquoted();
                }
                Eater call = new Eater(str.substring(i), at);
                List<Val> values = new ArrayList<>();
                Map<String, Val> named = new LinkedHashMap<>();
                call.functionCall(memory, legacy, unquoted, values, named);
                Function f = functions.smart(fname, values.size(), named.keySet());
                if (f == null) {
                    throw new PreError("Function not found " + fname, at);
                }
                if (f.type == F_PROCEDURE) {
                    pendingAdd = result.toString();
                    f.procedure(this, memory, at, values, named);
                    i += call.pos;
                    String remaining = str.substring(Math.min(i, str.length()));
                    if (remaining.length() > 0) {
                        appendToLastResult(remaining, at);
                    }
                    return null;
                }
                if (f.type == F_LEGACY_DEFINELONG) {
                    pendingAdd = str.substring(0, i);
                    f.procedure(this, memory, at, values, named);
                    return null;
                }
                result.append(f.call(this, memory, at, values, named).toString());
                i += call.pos - 1;
            } else if (varnameAt(memory, str, i) != null) {
                i = replaceVariable(memory, str, i, result, at);
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

    private static boolean justAfterBackslashN(String s, int pos) {
        return pos > 1 && s.charAt(pos - 2) == '\\' && s.charAt(pos - 1) == 'n';
    }

    private @Nullable String functionNameAt(String s, int pos) {
        boolean afterLetter = pos > 0 && isWordChar(s.charAt(pos - 1)) && !justAfterBackslashN(s, pos);
        if (afterLetter && s.charAt(pos) != '%' && s.charAt(pos) != '$') {
            return null;
        }
        String name = functions.longestCall(s, pos);
        return name.isEmpty() ? null : name;
    }

    private static @Nullable String varnameAt(Memory memory, String s, int pos) {
        boolean afterLetter = pos > 0 && isWordChar(s.charAt(pos - 1)) && !justAfterBackslashN(s, pos);
        if (afterLetter && s.charAt(pos) != '$') {
            return null;
        }
        String name = memory.longestName(s, pos);
        if (name.isEmpty()) {
            return null;
        }
        if (pos + name.length() == s.length() || !isWordChar(s.charAt(pos + name.length()))) {
            return name;
        }
        return null;
    }

    /** PlantUML's {@code VariableManager.replaceVariables}: the index of the last character used. */
    private int replaceVariable(Memory memory, String str, int i, StringBuilder result, PumlSource.Line at)
            throws PreError {
        String name = varnameAt(memory, str, i);
        if (result.length() >= 2 && result.charAt(result.length() - 1) == '#' && result.charAt(result.length() - 2) == '#') {
            result.setLength(result.length() - 2);
        }
        Val value = memory.get(name);
        i += name.length() - 1;
        PreJson json = value.json();
        if (json != null) {
            if (json.isString() || json.isNumber()) {
                result.append(json.asText());
            } else if (json.isArray() || json.isObject()) {
                i++;
                i = replaceJson(memory, json, str, i, result, at) - 1;
            } else {
                result.append(json.asText());
            }
        } else {
            result.append(value.toString());
        }
        if (i + 2 < str.length() && str.charAt(i + 1) == '#' && str.charAt(i + 2) == '#') {
            i += 2;
        }
        return i;
    }

    private int replaceJson(Memory memory, @Nullable PreJson json, String str, int i, StringBuilder result,
                            PumlSource.Line at) throws PreError {
        while (i < str.length()) {
            char n = str.charAt(i);
            if (n == '.') {
                i++;
                StringBuilder field = new StringBuilder();
                while (i < str.length() && (isWordChar(str.charAt(i)) || str.charAt(i) == '$')) {
                    field.append(str.charAt(i));
                    i++;
                }
                if (json == null || !json.isObject()) {
                    throw new PreError("Data parsing error", at);
                }
                json = json.object.get(field.toString());
            } else if (n == '[') {
                i++;
                StringBuilder inBracket = new StringBuilder();
                int level = 0;
                while (true) {
                    if (i >= str.length()) {
                        throw new PreError("Data parsing error", at);
                    }
                    if (str.charAt(i) == '[') {
                        level++;
                    }
                    if (str.charAt(i) == ']') {
                        if (level == 0) {
                            break;
                        }
                        level--;
                    }
                    inBracket.append(str.charAt(i));
                    i++;
                }
                String index = apply(memory, inBracket.toString(), at);
                if (index == null) {
                    index = "";
                }
                if (json != null && json.isArray()) {
                    int nb = parseInt(index, at);
                    json = nb >= 0 && nb < json.array.size() ? json.array.get(nb) : null;
                } else if (json != null && json.isObject()) {
                    json = json.object.get(index);
                } else {
                    throw new PreError("Major parsing error", at);
                }
                if (json == null) {
                    throw new PreError("Data parsing error", at);
                }
                i++;
            } else {
                break;
            }
        }
        if (json != null) {
            result.append(json.asText());
        }
        return i;
    }

    private static int parseInt(String s, PumlSource.Line at) throws PreError {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            throw new PreError("Cannot convert " + s + " to integer.", at);
        }
    }

    // =====================================================================================================
    // tokens and expressions

    private static final int T_QUOTED = 0;
    private static final int T_JSON = 1;
    private static final int T_OPERATOR = 2;
    private static final int T_OPEN_MATH = 3;
    private static final int T_COMMA = 4;
    private static final int T_CLOSE_MATH = 5;
    private static final int T_NUMBER = 6;
    private static final int T_PLAIN = 7;
    private static final int T_SPACES = 8;
    private static final int T_FUNCTION = 9;
    private static final int T_OPEN_FUNC = 10;
    private static final int T_CLOSE_FUNC = 11;
    private static final int T_AFFECTATION = 12;

    private static final class Tok {
        final String surface;
        final int type;
        final @Nullable PreJson json;

        Tok(String surface, int type, @Nullable PreJson json) {
            this.surface = surface;
            this.type = type;
            this.json = json;
        }

        int precedence() {
            if (type == T_AFFECTATION) {
                return 93;
            }
            return operatorPrecedence(surface);
        }

        @Override
        public String toString() {
            return type + "{" + surface + "}";
        }
    }

    /** The operator starting with {@code c} and {@code c2}, as its text; {@code null} if none. */
    private static @Nullable String operator(char c, char c2) {
        switch (c) {
            case '*':
            case '/':
            case '+':
            case SUBTRACTION:
                return String.valueOf(c);
            case '<':
                return c2 == '=' ? "<=" : "<";
            case '>':
                return c2 == '=' ? ">=" : ">";
            case '=':
                return c2 == '=' ? "==" : null;
            case '!':
                return c2 == '=' ? "!=" : null;
            case '&':
                return c2 == '&' ? "&&" : null;
            case '|':
                return c2 == '|' ? "||" : null;
            default:
                return null;
        }
    }

    private static int operatorPrecedence(String op) {
        switch (op) {
            case "*":
            case "/":
                return 97;
            case "+":
            case "⁒":
                return 96;
            case "<":
            case ">":
            case "<=":
            case ">=":
                return 94;
            case "==":
            case "!=":
                return 93;
            case "&&":
                return 89;
            default:
                return 88;
        }
    }

    private static Val operate(String op, Val v1, Val v2) {
        boolean numbers = v1.isNumber() && v2.isNumber();
        switch (op) {
            case "*":
                return numbers ? Val.of(v1.toInt() * v2.toInt()) : Val.of(v1 + "*" + v2);
            case "/":
                if (numbers && v2.toInt() == 0) {
                    return Val.of(0);
                }
                return numbers ? Val.of(v1.toInt() / v2.toInt()) : Val.of(v1 + "/" + v2);
            case "+":
                return numbers ? Val.of(v1.toInt() + v2.toInt()) : Val.of(v1.toString() + v2);
            case "⁒":
                return numbers ? Val.of(v1.toInt() - v2.toInt()) : Val.of(v1.toString() + v2);
            case "<":
                return Val.of(numbers ? v1.toInt() < v2.toInt() : v1.compare(v2) < 0);
            case ">":
                return Val.of(numbers ? v1.toInt() > v2.toInt() : v1.compare(v2) > 0);
            case "<=":
                return Val.of(numbers ? v1.toInt() <= v2.toInt() : v1.compare(v2) <= 0);
            case ">=":
                return Val.of(numbers ? v1.toInt() >= v2.toInt() : v1.compare(v2) >= 0);
            case "==":
                return Val.of(numbers ? v1.toInt() == v2.toInt() : v1.compare(v2) == 0);
            case "!=":
                return Val.of(numbers ? v1.toInt() != v2.toInt() : v1.compare(v2) != 0);
            case "&&":
                return Val.of(v1.toBoolean() && v2.toBoolean());
            default:
                return Val.of(v1.toBoolean() || v2.toBoolean());
        }
    }

    /** A cursor over one line or part of one ({@code Eater}). */
    private final class Eater {
        final String s;
        final PumlSource.Line at;
        int pos;

        Eater(String s, PumlSource.Line at) {
            this.s = s;
            this.at = at;
        }

        char peek() {
            return pos < s.length() ? s.charAt(pos) : 0;
        }

        char peek2() {
            return pos + 1 < s.length() ? s.charAt(pos + 1) : 0;
        }

        char eatOne() throws PreError {
            if (pos >= s.length()) {
                throw new PreError("Unexpected end of line", at);
            }
            return s.charAt(pos++);
        }

        void eat(char c) throws PreError {
            if (pos >= s.length() || s.charAt(pos) != c) {
                throw new PreError("Expected " + c, at);
            }
            pos++;
        }

        void eat(String word) throws PreError {
            for (int k = 0; k < word.length(); k++) {
                eat(word.charAt(k));
            }
        }

        boolean tryEat(char c) {
            if (pos < s.length() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        void skipSpaces() {
            while (pos < s.length() && isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        String rest() {
            String r = s.substring(Math.min(pos, s.length()));
            pos = s.length();
            return r;
        }

        String varname() throws PreError {
            StringBuilder b = new StringBuilder();
            char c = eatOne();
            if (!isNameStart(c)) {
                throw new PreError("Bad variable name", at);
            }
            b.append(c);
            while (pos < s.length() && isWordChar(s.charAt(pos))) {
                b.append(s.charAt(pos++));
            }
            return b.toString();
        }

        /** PlantUML's {@code matchAffectation}: {@code $?name\s*=} here. */
        boolean atAffectation() {
            int p = pos;
            if (p < s.length() && s.charAt(p) == '$') {
                p++;
            }
            if (p >= s.length() || !(isLetter(s.charAt(p)) || s.charAt(p) == '_')) {
                return false;
            }
            p++;
            while (p < s.length() && (isLetter(s.charAt(p)) || s.charAt(p) == '_' || isDigit(s.charAt(p)))) {
                p++;
            }
            while (p < s.length() && isRegexSpace(s.charAt(p))) {
                p++;
            }
            return p < s.length() && s.charAt(p) == '=';
        }

        String quoted() throws PreError {
            char q = peek();
            if (!isQuote(q)) {
                throw new PreError("Expected a quote", at);
            }
            pos++;
            int end = s.indexOf(q, pos);
            if (end < 0) {
                throw new PreError("Missing closing quote", at);
            }
            String r = s.substring(pos, end);
            pos = end + 1;
            return r;
        }

        String optionallyQuoted() throws PreError {
            if (isQuote(peek())) {
                return quoted();
            }
            StringBuilder b = new StringBuilder();
            int level = 0;
            while (true) {
                char c = peek();
                if (c == 0) {
                    throw new PreError("Missing closing parenthesis", at);
                }
                if (level == 0 && (c == ',' || c == ')')) {
                    return javaTrim(b.toString());
                }
                c = eatOne();
                if (c == '(') {
                    level++;
                } else if (c == ')') {
                    level--;
                }
                b.append(c);
            }
        }

        /** One token, or {@code null} at the end (PlantUML's {@code TokenType.eatOneToken}). */
        @Nullable Tok token(@Nullable Tok last, boolean stopAtColon) throws PreError {
            char c = peek();
            if (c == 0) {
                return null;
            }
            if (stopAtColon && c == ':') {
                return null;
            }
            if (c == '-' && last != null && last.type != T_OPERATOR && last.type != T_OPEN_MATH
                    && last.type != T_COMMA && last.type != T_AFFECTATION) {
                c = SUBTRACTION;
            }
            String op = operator(c, peek2());
            if (isQuote(c)) {
                return new Tok(quoted(), T_QUOTED, null);
            }
            if (op != null) {
                if (op.length() == 1) {
                    pos++;
                    return new Tok(op, T_OPERATOR, null);
                }
                pos += 2;
                return new Tok(op, T_OPERATOR, null);
            }
            if (c == '=') {
                pos++;
                return new Tok("=", T_AFFECTATION, null);
            }
            if (c == '(') {
                pos++;
                return new Tok("(", T_OPEN_MATH, null);
            }
            if (c == ')') {
                pos++;
                return new Tok(")", T_CLOSE_MATH, null);
            }
            if (c == ',') {
                pos++;
                return new Tok(",", T_COMMA, null);
            }
            if (isDigit(c) || c == '-') {
                StringBuilder b = new StringBuilder();
                while (true) {
                    char d = peek();
                    if (b.length() == 0 && d == '-') {
                        b.append(eatOne());
                        continue;
                    }
                    if (!isDigit(d)) {
                        break;
                    }
                    b.append(eatOne());
                }
                return new Tok(b.toString(), T_NUMBER, null);
            }
            if (isSpaceChar(c)) {
                int start = pos;
                while (pos < s.length() && isSpaceChar(s.charAt(pos))) {
                    pos++;
                }
                return new Tok(s.substring(start, pos), T_SPACES, null);
            }
            int start = pos;
            while (pos < s.length() && !isPlainTextBreak(s.charAt(pos), pos + 1 < s.length() ? s.charAt(pos + 1) : 0)) {
                pos++;
            }
            return new Tok(s.substring(start, pos), T_PLAIN, null);
        }

        private boolean isPlainTextBreak(char c, char c2) {
            if (isQuote(c)) {
                return false;
            }
            return c == '=' || c == '(' || c == ')' || c == ',' || (!isDigit(c) && isSpaceChar(c))
                    || (!isDigit(c) && (c == '-' || operator(c, c2) != null));
        }

        List<Tok> tokens(boolean stopAtColon) throws PreError {
            List<Tok> tokens = new ArrayList<>();
            Tok last = null;
            while (true) {
                Tok t = token(last, stopAtColon);
                if (t == null) {
                    break;
                }
                tokens.add(t);
                if (t.type != T_SPACES) {
                    last = t;
                }
            }
            if (tokens.isEmpty() && !stopAtColon) {
                throw new PreError("Missing expression", at);
            }
            return tokens;
        }

        List<Tok> tokensUntilColon() throws PreError {
            return tokens(true);
        }

        /** The tokens up to a {@code ,} or {@code )} outside parentheses. */
        List<Tok> tokensUntilCloseOrComma() throws PreError {
            List<Tok> r = new ArrayList<>();
            int level = 0;
            Tok last = null;
            while (true) {
                skipSpaces();
                char c = peek();
                if (c == 0) {
                    throw new PreError("Missing closing parenthesis", at);
                }
                if (level == 0 && (c == ',' || c == ')')) {
                    return r;
                }
                Tok t = token(last, false);
                if (t.type == T_OPEN_MATH) {
                    level++;
                } else if (t.type == T_CLOSE_MATH) {
                    level--;
                }
                if (t.type != T_SPACES) {
                    last = t;
                }
                r.add(t);
            }
        }

        Val evaluate(List<Tok> tokens, Memory memory) throws PreError {
            return PumlPreprocessor.this.evaluate(tokens, at, memory);
        }

        Val expression(Memory memory) throws PreError {
            try {
                return expressionOrJson(memory);
            } catch (PreJson.SyntaxError e) {
                throw new PreError("Error in JSON format", at);
            }
        }

        /** PlantUML's {@code eatExpression}: JSON data, or an expression. */
        Val expressionOrJson(Memory memory) throws PreError, PreJson.SyntaxError {
            char c = peek();
            if (c == '{' || c == '[') {
                return Val.of(PreJson.parse(rest()));
            }
            return evaluate(tokens(false), memory);
        }

        /** The name and arguments of a function declaration ({@code eatDeclareFunction}). */
        UserFunction declareFunction(Memory memory, boolean unquoted, boolean noParenthesisAllowed, int type)
                throws PreError {
            List<Argument> args = new ArrayList<>();
            String name = varname();
            skipSpaces();
            if (!tryEat('(')) {
                if (noParenthesisAllowed) {
                    return new UserFunction(name, args, unquoted, type);
                }
                throw new PreError("Missing opening parenthesis", at);
            }
            while (true) {
                skipSpaces();
                char c = peek();
                if (isNameStart(c)) {
                    String varname = varname();
                    skipSpaces();
                    Val def = null;
                    if (peek() == '=') {
                        pos++;
                        def = evaluate(tokensUntilCloseOrComma(), memory);
                    }
                    args.add(new Argument(varname, def));
                } else if (c == ',') {
                    pos++;
                } else if (c == ')') {
                    pos++;
                    break;
                } else {
                    throw new PreError("Error in function definition", at);
                }
            }
            skipSpaces();
            return new UserFunction(name, args, unquoted, type);
        }

        /** The arguments of a call at the start of {@link #s} ({@code EaterFunctionCall}). */
        void functionCall(Memory memory, boolean legacy, boolean unquoted, List<Val> values, Map<String, Val> named)
                throws PreError {
            while (pos < s.length() && s.charAt(pos) != '(') {
                pos++;
            }
            eat('(');
            skipSpaces();
            if (peek() == ')') {
                pos++;
                return;
            }
            while (true) {
                skipSpaces();
                if (legacy) {
                    String v = apply(memory, optionallyQuoted(), at);
                    values.add(Val.of(v == null ? "" : v));
                } else if (unquoted) {
                    if (atAffectation()) {
                        String varname = varname();
                        skipSpaces();
                        eat('=');
                        skipSpaces();
                        String v = apply(memory, optionallyQuoted(), at);
                        named.put(varname, Val.of(v == null ? "" : v));
                    } else {
                        String v = apply(memory, optionallyQuoted(), at);
                        values.add(Val.of(v == null ? "" : v));
                    }
                } else {
                    if (atAffectation()) {
                        String varname = varname();
                        skipSpaces();
                        eat('=');
                        skipSpaces();
                        named.put(varname, evaluate(tokensUntilCloseOrComma(), memory));
                    } else {
                        values.add(evaluate(tokensUntilCloseOrComma(), memory));
                    }
                }
                skipSpaces();
                char c = eatOne();
                if (c == ',') {
                    continue;
                }
                if (c == ')') {
                    break;
                }
                if (unquoted) {
                    throw new PreError("unquoted function/procedure cannot use expression.", at);
                }
                throw new PreError("Bad function call", at);
            }
        }
    }

    /** The value of an expression: tokens, then shunting yard, then reverse Polish notation. */
    Val evaluate(List<Tok> all, PumlSource.Line at, Memory memory) throws PreError {
        List<Tok> tokens = new ArrayList<>();
        for (Tok t : all) {
            if (t.type != T_SPACES) {
                tokens.add(t);
            }
        }
        guessFunctions(tokens, at);
        // shunting yard
        List<Tok> queue = new ArrayList<>();
        List<Tok> ops = new ArrayList<>(); // top at the end
        for (Tok t : tokens) {
            if (t.type == T_NUMBER || t.type == T_QUOTED) {
                queue.add(t);
            } else if (t.type == T_FUNCTION || t.type == T_OPEN_FUNC || t.type == T_OPEN_MATH) {
                ops.add(t);
            } else if (t.type == T_PLAIN) {
                Val v = variable(memory, t.surface, at);
                if (v == null) {
                    if (!isVariableName(t.surface)) {
                        throw new PreError("Parsing syntax error about " + t.surface, at);
                    }
                    queue.add(new Tok(t.surface, T_QUOTED, null));
                } else {
                    queue.add(v.toToken());
                }
            } else if (t.type == T_OPERATOR || t.type == T_AFFECTATION) {
                while (!ops.isEmpty()) {
                    Tok top = ops.get(ops.size() - 1);
                    boolean isOp = top.type == T_OPERATOR || top.type == T_AFFECTATION;
                    if (top.type == T_FUNCTION || (isOp && top.precedence() >= t.precedence())) {
                        queue.add(ops.remove(ops.size() - 1));
                    } else {
                        break;
                    }
                }
                ops.add(t);
            } else if (t.type == T_CLOSE_FUNC) {
                while (!ops.isEmpty() && ops.get(ops.size() - 1).type != T_OPEN_FUNC) {
                    queue.add(ops.remove(ops.size() - 1));
                }
                if (ops.isEmpty()) {
                    throw new PreError("Unbalanced parentheses", at);
                }
                queue.add(ops.remove(ops.size() - 1));
            } else if (t.type == T_CLOSE_MATH) {
                while (!ops.isEmpty() && ops.get(ops.size() - 1).type != T_OPEN_MATH) {
                    queue.add(ops.remove(ops.size() - 1));
                }
                if (ops.isEmpty()) {
                    throw new PreError("Unbalanced parentheses", at);
                }
                ops.remove(ops.size() - 1);
            } else if (t.type == T_COMMA) {
                while (!ops.isEmpty() && ops.get(ops.size() - 1).type != T_OPEN_FUNC) {
                    queue.add(ops.remove(ops.size() - 1));
                }
            } else {
                throw new PreError("Unexpected " + t.surface, at);
            }
        }
        while (!ops.isEmpty()) {
            queue.add(ops.remove(ops.size() - 1));
        }
        // reverse Polish notation
        Map<String, Val> named = new LinkedHashMap<>();
        List<Val> stack = new ArrayList<>(); // top at the end
        for (int k = 0; k < queue.size(); k++) {
            Tok t = queue.get(k);
            if (t.type == T_NUMBER) {
                stack.add(Val.of(parseInt(t.surface, at)));
            } else if (t.type == T_QUOTED) {
                stack.add(Val.of(t.surface));
            } else if (t.type == T_JSON) {
                stack.add(Val.of(t.json));
            } else if (t.type == T_AFFECTATION) {
                Val v2 = pop(stack, at);
                Val v1 = pop(stack, at);
                named.put(v1.toString(), v2);
            } else if (t.type == T_OPERATOR) {
                Val v2 = pop(stack, at);
                Val v1 = pop(stack, at);
                stack.add(operate(t.surface, v1, v2));
            } else if (t.type == T_OPEN_FUNC) {
                int nb = Integer.parseInt(t.surface) - named.size();
                if (k + 1 >= queue.size() || queue.get(k + 1).type != T_FUNCTION) {
                    throw new PreError("Bad expression", at);
                }
                String fname = queue.get(++k).surface;
                Function f = functions.exact(fname + "/" + nb);
                if (f == null) {
                    f = functions.smart(fname, nb, Collections.<String>emptySet());
                }
                if (f == null) {
                    throw new PreError("Unknown built-in function " + fname, at);
                }
                if (!f.canCover(nb, Collections.<String>emptySet())) {
                    throw new PreError("Bad number of arguments for " + fname, at);
                }
                List<Val> args = new ArrayList<>();
                for (int a = 0; a < nb; a++) {
                    args.add(0, pop(stack, at));
                }
                Val r = f.call(this, memory, at, args, new LinkedHashMap<>(named));
                named.clear();
                stack.add(r);
            } else {
                throw new PreError("Bad expression", at);
            }
        }
        return pop(stack, at);
    }

    private static Val pop(List<Val> stack, PumlSource.Line at) throws PreError {
        if (stack.isEmpty()) {
            throw new PreError("Bad expression", at);
        }
        return stack.remove(stack.size() - 1);
    }

    private static boolean isVariableName(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || isDigit(c) || c == '.' || c == '$' || c == '_')) {
                return false;
            }
        }
        return true;
    }

    /** A plain name in an expression: a variable, maybe with JSON access ({@code $a.b[0]}). */
    private @Nullable Val variable(Memory memory, String name, PumlSource.Line at) throws PreError {
        if (name.indexOf('.') < 0 && name.indexOf('[') < 0) {
            return memory.get(name);
        }
        String s = apply(memory, withStoredSpelling(memory, name), at);
        if (s == null) {
            s = "";
        }
        PreJson json = PreJson.parseOrNull(s);
        return json != null ? Val.of(json) : Val.of(s);
    }

    private static String withStoredSpelling(Memory memory, String name) {
        int end = 0;
        while (end < name.length() && name.charAt(end) != '.' && name.charAt(end) != '[') {
            end++;
        }
        String root = name.substring(0, end);
        if (memory.get(root) == null || memory.longestName(root, 0).equals(root)) {
            return name;
        }
        String alias = alias(root);
        if (alias != null && memory.longestName(alias, 0).equals(alias)) {
            return alias + name.substring(end);
        }
        return name;
    }

    /** Plain names followed by parentheses are function calls ({@code TokenStack.guessFunctions}). */
    private static void guessFunctions(List<Tok> tokens, PumlSource.Line at) throws PreError {
        List<Integer> open = new ArrayList<>();
        List<int[]> pairs = new ArrayList<>();
        for (int i = 0; i < tokens.size(); i++) {
            Tok t = tokens.get(i);
            if (t.type == T_OPEN_MATH) {
                open.add(i);
            } else if (t.type == T_CLOSE_MATH) {
                if (open.isEmpty()) {
                    throw new PreError("Unbalanced parentheses", at);
                }
                pairs.add(new int[]{open.remove(open.size() - 1), i});
            }
        }
        for (int[] p : pairs) {
            int iopen = p[0];
            int iclose = p[1];
            if (iopen > 0 && tokens.get(iopen - 1).type == T_PLAIN) {
                tokens.set(iopen - 1, new Tok(tokens.get(iopen - 1).surface, T_FUNCTION, null));
                int nb = countArgs(tokens, iopen + 1, at);
                tokens.set(iopen, new Tok(String.valueOf(nb), T_OPEN_FUNC, null));
                tokens.set(iclose, new Tok(")", T_CLOSE_FUNC, null));
            }
        }
    }

    private static int countArgs(List<Tok> tokens, int from, PumlSource.Line at) throws PreError {
        if (from >= tokens.size()) {
            throw new PreError("Bad expression", at);
        }
        int first = tokens.get(from).type;
        if (first == T_CLOSE_MATH || first == T_CLOSE_FUNC) {
            return 0;
        }
        int count = 1;
        int i = from;
        while (i < tokens.size()) {
            // up to the next comma or closing parenthesis at this level
            int level = 0;
            while (true) {
                if (i >= tokens.size()) {
                    throw new PreError("Bad expression", at);
                }
                int type = tokens.get(i).type;
                if ((level == 0 && (type == T_COMMA || type == T_CLOSE_MATH)) || type == T_CLOSE_FUNC) {
                    break;
                }
                i++;
                if (type == T_OPEN_MATH || type == T_OPEN_FUNC) {
                    level++;
                } else if (type == T_CLOSE_MATH) {
                    level--;
                }
            }
            int type = tokens.get(i++).type;
            if (type == T_CLOSE_MATH || type == T_CLOSE_FUNC) {
                return count;
            }
            count++;
        }
        throw new PreError("Bad expression", at);
    }

    // =====================================================================================================
    // built-in functions

    /** A built-in function: its arity, and what it does. */
    private static final class Builtin extends Function {
        final int min;
        final int max;

        Builtin(String name, int nbArg, int min, int max, int type) {
            super(name, nbArg, type);
            this.min = min;
            this.max = max;
        }

        @Override
        boolean canCover(int nb, Set<String> named) {
            return nb >= min && nb <= max;
        }

        @Override
        void procedure(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> args, Map<String, Val> named)
                throws PreError {
            // %invoke_procedure
            String fname = args.get(0).toString();
            List<Val> rest = args.subList(1, args.size());
            Function f = p.functions.smart(fname, rest.size(), Collections.<String>emptySet());
            if (f == null) {
                throw new PreError("Cannot find void function " + fname, at);
            }
            f.procedure(p, m, at, new ArrayList<>(rest), named);
        }

        @Override
        Val call(PumlPreprocessor p, Memory m, PumlSource.Line at, List<Val> v, Map<String, Val> named) throws PreError {
            return p.builtin(name, m, at, v, named);
        }
    }

    private static final class Builtins {
        static final Map<String, Function> ALL = new LinkedHashMap<>();
        static final Set<String> NAMES = new LinkedHashSet<>();
        private static final int MANY = Integer.MAX_VALUE;

        static {
            add("%false", 0, 0, 0);
            add("%true", 0, 0, 0);
            add("%backslash", 0, 0, 0);
            add("%boolval", 1, 1, 1);
            add("%breakline", 0, 0, 0);
            add("%call_user_func", 1, 1, MANY);
            add("%chr", 1, 1, 1);
            add("%darken", 2, 2, 2);
            add("%date", 3, 0, 3);
            add("%dec2hex", 1, 1, 1);
            add("%dirpath", 0, 0, 0);
            add("%dollar", 0, 0, 0);
            add("%eval", 1, 1, 1);
            add("%feature", 1, 1, 1);
            add("%filedate", 0, 0, 0);
            add("%file_exists", 1, 1, 1);
            add("%filename", 0, 0, 0);
            add("%filename_no_extension", 0, 0, 0);
            add("%function_exists", 1, 1, 1);
            add("%get_all_stdlib", 1, 0, 1);
            add("%get_all_theme", 0, 0, 0);
            add("%get_current_theme", 0, 0, 0);
            add("%getenv", 1, 1, 1);
            add("%get_json_keys", 1, 1, 1);
            add("%get_json_type", 1, 1, 1);
            add("%get_stdlib", 1, 0, 2);
            add("%get_variable_value", 1, 1, 1);
            add("%version", 0, 0, 0);
            add("%hex2dec", 1, 1, 1);
            add("%hsl_color", 3, 3, 4);
            add("%intval", 1, 1, 1);
            add("%is_dark", 1, 1, 1);
            add("%is_light", 1, 1, 1);
            add("%json_add", 3, 2, 3);
            add("%json_key_exists", 1, 2, 2);
            add("%json_merge", 2, 2, 2);
            add("%json_remove", 2, 2, 2);
            add("%json_set", 3, 2, 3);
            add("%left_align", 0, 0, 0);
            add("%lighten", 2, 2, 2);
            add("%load_json", 3, 1, 3);
            add("%and", 2, 2, MANY);
            add("%nand", 2, 2, MANY);
            add("%nor", 2, 2, MANY);
            add("%not", 1, 1, 1);
            add("%nxor", 2, 2, MANY);
            add("%or", 2, 2, MANY);
            add("%xor", 2, 2, MANY);
            add("%lower", 1, 1, 1);
            add("%mod", 2, 2, 2);
            add("%newline", 0, 0, 0);
            add("%n", 0, 0, 0);
            add("%now", 0, 0, 0);
            add("%ord", 1, 1, 1);
            add("%percent", 0, 0, 0);
            add("%random", 2, 0, 2);
            add("%retrieve_procedure", 1, 1, MANY);
            add("%reverse_color", 1, 1, 1);
            add("%reverse_hsluv_color", 1, 1, 1);
            add("%right_align", 0, 0, 0);
            add("%set_variable_value", 2, 2, 2);
            add("%size", 1, 1, 1);
            add("%splitstr", 3, 2, 2);
            add("%splitstr_regex", 2, 2, 2);
            add("%str2json", 1, 1, 1);
            add("%string", 1, 1, 1);
            add("%strlen", 1, 1, 1);
            add("%strpos", 2, 2, 2);
            add("%substr", 3, 2, 3);
            add("%tab", 0, 0, 0);
            add("%upper", 1, 1, 1);
            add("%variable_exists", 1, 1, 1);
            add("%xargs", 0, 1, 1);
            Builtin invoke = new Builtin("%invoke_procedure", 1, 1, MANY, F_PROCEDURE);
            ALL.put(invoke.key(), invoke);
            NAMES.add(invoke.name);
        }

        private static void add(String name, int nbArg, int min, int max) {
            Builtin b = new Builtin(name, nbArg, min, max, F_RETURN);
            ALL.put(b.key(), b);
            NAMES.add(name);
        }
    }

    /** A built-in function whose result depends on more than the text: reported, and {@code value} instead. */
    private Val notEvaluated(String name, PumlSource.Line at, Val value) {
        result.add(problem(at, "Not evaluated (readers never look at files, environment or clock): " + name + "()"));
        return value;
    }

    private Val builtin(String name, Memory m, PumlSource.Line at, List<Val> v, Map<String, Val> named) throws PreError {
        switch (name) {
            case "%false":
                return Val.of(false);
            case "%true":
                return Val.of(true);
            case "%not":
                return Val.of(!v.get(0).toBoolean());
            case "%and":
            case "%nand": {
                boolean all = true;
                for (Val x : v) {
                    all &= x.toBoolean();
                }
                return Val.of(name.equals("%and") == all);
            }
            case "%or":
            case "%nor": {
                boolean any = false;
                for (Val x : v) {
                    any |= x.toBoolean();
                }
                return Val.of(name.equals("%or") == any);
            }
            case "%xor":
            case "%nxor": {
                int count = 0;
                for (Val x : v) {
                    if (x.toBoolean()) {
                        count++;
                    }
                }
                return Val.of(name.equals("%xor") == (count == 1));
            }
            case "%boolval": {
                String s = Texts.lowerAscii(v.get(0).toString());
                if (s.equals("true") || s.equals("1")) {
                    return Val.of(true);
                }
                if (s.equals("false") || s.equals("0")) {
                    return Val.of(false);
                }
                throw new PreError("Cannot convert " + s + " to boolean.", at);
            }
            case "%intval":
                return Val.of(parseInt(v.get(0).toString(), at));
            case "%string":
                return Val.of(v.get(0).toString());
            case "%strlen":
                return Val.of(v.get(0).toString().length());
            case "%strpos":
                return Val.of(v.get(0).toString().indexOf(v.get(1).toString()));
            case "%substr": {
                String full = v.get(0).toString();
                int from = v.get(1).toInt();
                if (from >= full.length()) {
                    return Val.of("");
                }
                String r = full.substring(Math.max(0, from));
                if (v.size() == 3) {
                    int len = v.get(2).toInt();
                    if (len < r.length()) {
                        r = r.substring(0, Math.max(0, len));
                    }
                }
                return Val.of(r);
            }
            case "%upper":
                return Val.of(Texts.upperAscii(v.get(0).toString()));
            case "%lower":
                return Val.of(Texts.lowerAscii(v.get(0).toString()));
            case "%size": {
                Val x = v.get(0);
                if (x.isNumber()) {
                    return Val.of(0);
                }
                if (x.isString()) {
                    return Val.of(x.toString().length());
                }
                PreJson j = x.json();
                return Val.of(j != null && (j.isArray() || j.isObject()) ? j.size() : 0);
            }
            case "%splitstr": {
                PreJson r = PreJson.newArray();
                String str = v.get(0).toString();
                String separators = v.get(1).toString();
                StringBuilder b = new StringBuilder();
                for (int k = 0; k <= str.length(); k++) {
                    if (k == str.length() || separators.indexOf(str.charAt(k)) >= 0) {
                        if (b.length() > 0) {
                            r.array.add(PreJson.ofString(b.toString()));
                        }
                        b.setLength(0);
                    } else {
                        b.append(str.charAt(k));
                    }
                }
                return Val.of(r);
            }
            case "%splitstr_regex":
                return Val.of(splitRegex(v.get(0).toString(), v.get(1).toString()));
            case "%str2json": {
                PreJson j = PreJson.parseOrNull(v.get(0).toString());
                return j == null ? Val.of("") : Val.of(j);
            }
            case "%get_json_type": {
                Val x = v.get(0);
                if (x.isString()) {
                    return Val.of("string");
                }
                if (x.isNumber()) {
                    return Val.of("number");
                }
                PreJson j = x.json();
                switch (j.type) {
                    case PreJson.ARRAY:
                        return Val.of("array");
                    case PreJson.OBJECT:
                        return Val.of("object");
                    case PreJson.BOOLEAN:
                        return Val.of("boolean");
                    case PreJson.NUMBER:
                        return Val.of("number");
                    case PreJson.STRING:
                        return Val.of("string");
                    default:
                        return Val.of("json");
                }
            }
            case "%json_key_exists": {
                PreJson j = v.get(0).json();
                if (j == null || !j.isObject()) {
                    return Val.of(false);
                }
                Val key = v.get(1);
                if (key.isString() || (key.isJson() && key.json().isString())) {
                    return Val.of(j.object.containsKey(key.toString()));
                }
                return Val.of(false);
            }
            case "%get_json_keys": {
                PreJson j = json(v.get(0), at);
                PreJson r = PreJson.newArray();
                if (j.isObject()) {
                    for (String k : j.object.keySet()) {
                        r.array.add(PreJson.ofString(k));
                    }
                    return Val.of(r);
                }
                if (j.isArray()) {
                    for (PreJson e : j.array) {
                        if (e.isObject()) {
                            for (String k : e.object.keySet()) {
                                r.array.add(PreJson.ofString(k));
                            }
                        }
                    }
                    return Val.of(r);
                }
                throw new PreError("Bad JSON type", at);
            }
            case "%json_set": {
                PreJson j = json(v.get(0), at).copy();
                if (!j.isArray() && !j.isObject()) {
                    return v.get(0);
                }
                if (v.size() == 2) {
                    if (j.isObject()) {
                        PreJson add = v.get(1).toJsonValue();
                        if (add.isObject()) {
                            j.deepMerge(add);
                        }
                    }
                    return Val.of(j);
                }
                if (j.isArray()) {
                    if (v.get(1).isNumber()) {
                        int index = v.get(1).toInt();
                        if (index >= 0 && index < j.array.size()) {
                            j.array.set(index, v.get(2).toJsonValue());
                        }
                    }
                    return Val.of(j);
                }
                j.object.put(v.get(1).toString(), v.get(2).toJsonValue());
                return Val.of(j);
            }
            case "%json_add": {
                PreJson j = json(v.get(0), at).copy();
                if (j.isArray()) {
                    j.array.add(v.get(1).toJsonValue());
                    return Val.of(j);
                }
                if (j.isObject()) {
                    if (v.size() < 3) {
                        throw new PreError("Bad number of arguments for %json_add", at);
                    }
                    j.object.put(v.get(1).toString(), v.get(2).toJsonValue());
                    return Val.of(j);
                }
                return v.get(0);
            }
            case "%json_remove": {
                PreJson j = json(v.get(0), at).copy();
                if (j.isArray()) {
                    if (v.get(1).isNumber()) {
                        int index = v.get(1).toInt();
                        if (index >= 0 && index < j.array.size()) {
                            j.array.remove(index);
                        }
                    }
                    return Val.of(j);
                }
                if (j.isObject()) {
                    j.object.remove(v.get(1).toString());
                    return Val.of(j);
                }
                return v.get(0);
            }
            case "%json_merge": {
                PreJson j0 = json(v.get(0), at).copy();
                PreJson j1 = json(v.get(1), at);
                if (j0.isArray() && j1.isArray()) {
                    j0.array.addAll(j1.array);
                    return Val.of(j0);
                }
                if (j0.isObject() && j1.isObject()) {
                    j0.object.putAll(j1.object);
                    return Val.of(j0);
                }
                return v.get(0);
            }
            case "%chr": {
                int cp = v.get(0).toInt();
                if (cp < 0 || cp > 0x10FFFF) {
                    return Val.of("\0");
                }
                if (cp < 0x10000) {
                    return Val.of(String.valueOf((char) cp));
                }
                int x = cp - 0x10000;
                return Val.of(new String(new char[]{(char) (0xD800 + (x >> 10)), (char) (0xDC00 + (x & 0x3FF))}));
            }
            case "%ord": {
                String s = v.get(0).toString();
                return Val.of(s.isEmpty() ? 0 : s.codePointAt(0));
            }
            case "%dec2hex":
                return Val.of(Integer.toHexString(v.get(0).toInt()));
            case "%hex2dec": {
                try {
                    return Val.of(Integer.parseInt(v.get(0).toString(), 16));
                } catch (NumberFormatException e) {
                    return Val.of(0);
                }
            }
            case "%mod": {
                int divisor = v.get(1).toInt();
                if (divisor == 0) {
                    throw new PreError("Divide by zero", at);
                }
                return Val.of(v.get(0).toInt() % divisor);
            }
            case "%eval": {
                Eater e = new Eater(v.get(0).toString(), at);
                return Val.of(e.expression(m).toInt());
            }
            case "%newline":
            case "%n":
                return Val.of(String.valueOf(NEWLINE));
            case "%breakline":
                return Val.of(String.valueOf(BREAKLINE));
            case "%backslash":
                return Val.of(String.valueOf(REAL_BACKSLASH));
            case "%tab":
                return Val.of(String.valueOf(REAL_TAB));
            case "%left_align":
                return Val.of(String.valueOf(NEWLINE_LEFT));
            case "%right_align":
                return Val.of(String.valueOf(NEWLINE_RIGHT));
            case "%dollar":
                return Val.of("$");
            case "%percent":
                return Val.of("%");
            case "%xargs":
                return Val.of("");
            case "%version":
                return Val.of(VERSION);
            case "%feature": {
                String f = Texts.lowerAscii(v.get(0).toString());
                return Val.of(f.equals("style") || f.equals("theme") ? 1 : 0);
            }
            case "%function_exists":
                return Val.of(functions.exists(v.get(0).toString()));
            case "%variable_exists":
                return Val.of(m.get(v.get(0).toString()) != null);
            case "%get_variable_value": {
                Val x = m.get(v.get(0).toString());
                return x == null ? Val.of("") : x;
            }
            case "%set_variable_value":
                m.put(v.get(0).toString(), v.get(1), "global", at);
                return Val.of("");
            case "%call_user_func": {
                String fname = v.get(0).toString();
                List<Val> args = new ArrayList<>(v.subList(1, v.size()));
                Function f = functions.smart(fname, args.size(), Collections.<String>emptySet());
                if (f == null) {
                    throw new PreError("Cannot find void function " + fname, at);
                }
                return f.call(this, m, at, args, named);
            }
            case "%retrieve_procedure": {
                String fname = v.get(0).toString();
                List<Val> args = new ArrayList<>(v.subList(1, v.size()));
                Function f = functions.smart(fname, args.size(), Collections.<String>emptySet());
                if (f == null) {
                    throw new PreError("Cannot find void function " + fname, at);
                }
                int n1 = result.size();
                f.procedure(this, m, at, args, Collections.<String, Val>emptyMap());
                StringBuilder b = new StringBuilder();
                while (result.size() > n1) {
                    b.append(result.remove(n1).text);
                    if (result.size() > n1) {
                        b.append(NEWLINE);
                    }
                }
                return Val.of(b.toString());
            }
            case "%getenv":
            case "%dirpath":
            case "%filename":
            case "%filename_no_extension":
            case "%filedate":
            case "%date":
            case "%get_current_theme":
            case "%get_stdlib":
                return notEvaluated(name, at, Val.of(""));
            case "%now":
            case "%random":
                return notEvaluated(name, at, Val.of(0));
            case "%file_exists":
                return notEvaluated(name, at, Val.of(false));
            case "%load_json":
                return notEvaluated(name, at, v.size() >= 2 ? v.get(1) : Val.of(PreJson.newObject()));
            case "%get_all_stdlib":
            case "%get_all_theme":
                return notEvaluated(name, at, Val.of(PreJson.newArray()));
            default:
                // colors: %darken, %lighten, %is_dark, %is_light, %reverse_color, %hsl_color, ...
                result.add(problem(at, "Built-in function not supported: " + name + "()"));
                return v.isEmpty() ? Val.of("") : v.get(0);
        }
    }

    private static PreJson json(Val v, PumlSource.Line at) throws PreError {
        PreJson j = v.json();
        if (j == null) {
            throw new PreError("Not JSON data", at);
        }
        return j;
    }

    /** Java's {@code String.split(regex)}, with the regex in the dialect Java and JavaScript share. */
    private static PreJson splitRegex(String s, String regex) {
        PreJson r = PreJson.newArray();
        List<String> parts = new ArrayList<>();
        RegExp re = RegExp.compile(regex, "g");
        int start = 0;
        MatchResult m;
        while (start <= s.length() && (m = re.exec(s)) != null) {
            int at = m.getIndex();
            int len = m.getGroup(0).length();
            if (len == 0) {
                if (at >= s.length()) {
                    break;
                }
                re.setLastIndex(at + 1);
                if (at == 0) {
                    continue;
                }
            }
            if (at < start) {
                break;
            }
            parts.add(s.substring(start, at));
            start = at + len;
            if (len == 0) {
                start = at;
            }
        }
        parts.add(s.substring(Math.min(start, s.length())));
        int end = parts.size();
        while (end > 0 && parts.get(end - 1).isEmpty()) {
            end--;
        }
        for (int k = 0; k < end; k++) {
            r.array.add(PreJson.ofString(parts.get(k)));
        }
        return r;
    }

}
