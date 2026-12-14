package com.graphinout.reader.plantuml.pure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A JSON value of the preprocessor ({@code !$data = {"a": [1, 2]}}), as PlantUML's own minimal JSON: a number keeps its
 * text, an object keeps the order of its keys, and {@link #toString()} writes compact JSON.
 */
final class PreJson {

    static final int NULL = 0;
    static final int BOOLEAN = 1;
    static final int NUMBER = 2;
    static final int STRING = 3;
    static final int ARRAY = 4;
    static final int OBJECT = 5;

    final int type;
    /** The text of a number or string, {@code true}/{@code false} for a boolean. */
    private final String text;
    final List<PreJson> array;
    final Map<String, PreJson> object;

    private PreJson(int type, String text, List<PreJson> array, Map<String, PreJson> object) {
        this.type = type;
        this.text = text;
        this.array = array;
        this.object = object;
    }

    static PreJson ofString(String s) {
        return new PreJson(STRING, s, new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    static PreJson ofNumber(String digits) {
        return new PreJson(NUMBER, digits, new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    static PreJson ofBoolean(boolean b) {
        return new PreJson(BOOLEAN, b ? "true" : "false", new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    static PreJson ofNull() {
        return new PreJson(NULL, "null", new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    static PreJson newArray() {
        return new PreJson(ARRAY, "", new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    static PreJson newObject() {
        return new PreJson(OBJECT, "", new ArrayList<PreJson>(), new LinkedHashMap<String, PreJson>());
    }

    boolean isString() {
        return type == STRING;
    }

    boolean isNumber() {
        return type == NUMBER;
    }

    boolean isArray() {
        return type == ARRAY;
    }

    boolean isObject() {
        return type == OBJECT;
    }

    /** The text of a string value; the JSON of any other. */
    String asText() {
        return type == STRING ? text : toString();
    }

    int size() {
        return type == ARRAY ? array.size() : type == OBJECT ? object.size() : 0;
    }

    PreJson copy() {
        if (type == ARRAY) {
            PreJson r = newArray();
            for (PreJson v : array) {
                r.array.add(v.copy());
            }
            return r;
        }
        if (type == OBJECT) {
            PreJson r = newObject();
            for (Map.Entry<String, PreJson> e : object.entrySet()) {
                r.object.put(e.getKey(), e.getValue().copy());
            }
            return r;
        }
        return this;
    }

    /** As minimal-json's {@code deepMerge}: the members of {@code other} into this, objects merged, others replaced. */
    void deepMerge(PreJson other) {
        for (Map.Entry<String, PreJson> e : other.object.entrySet()) {
            PreJson mine = object.get(e.getKey());
            if (mine != null && mine.isObject() && e.getValue().isObject()) {
                mine.deepMerge(e.getValue());
            } else {
                object.put(e.getKey(), e.getValue());
            }
        }
    }

    @Override
    public String toString() {
        StringBuilder b = new StringBuilder();
        write(b);
        return b.toString();
    }

    private void write(StringBuilder b) {
        switch (type) {
            case STRING:
                quote(b, text);
                return;
            case ARRAY: {
                b.append('[');
                for (int k = 0; k < array.size(); k++) {
                    if (k > 0) {
                        b.append(',');
                    }
                    array.get(k).write(b);
                }
                b.append(']');
                return;
            }
            case OBJECT: {
                b.append('{');
                boolean first = true;
                for (Map.Entry<String, PreJson> e : object.entrySet()) {
                    if (!first) {
                        b.append(',');
                    }
                    first = false;
                    quote(b, e.getKey());
                    b.append(':');
                    e.getValue().write(b);
                }
                b.append('}');
                return;
            }
            default:
                b.append(text);
        }
    }

    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"':
                    b.append("\\\"");
                    break;
                case '\\':
                    b.append("\\\\");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    b.append("\\r");
                    break;
                case '\t':
                    b.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        String hex = Integer.toHexString(c);
                        b.append("\\u");
                        for (int p = hex.length(); p < 4; p++) {
                            b.append('0');
                        }
                        b.append(hex);
                    } else {
                        b.append(c);
                    }
            }
        }
        b.append('"');
    }

    // --- parsing ---

    /** Thrown for text that is no JSON; {@link #at} is where the parser stopped. */
    static final class SyntaxError extends Exception {
        final int at;

        SyntaxError(String message, int at) {
            super(message + " at " + at);
            this.at = at;
        }
    }

    /** {@code text} as JSON, all of it but surrounding white space. */
    static PreJson parse(String text) throws SyntaxError {
        Parser p = new Parser(text);
        p.skipSpaces();
        PreJson v = p.value();
        p.skipSpaces();
        if (p.pos < text.length()) {
            throw new SyntaxError("Unexpected character", p.pos);
        }
        return v;
    }

    /** {@code text} as JSON, or {@code null} if it is none. */
    static @Nullable PreJson parseOrNull(String text) {
        try {
            return parse(text);
        } catch (SyntaxError e) {
            return null;
        }
    }

    private static final class Parser {
        private final String s;
        private int pos;

        Parser(String s) {
            this.s = s;
        }

        void skipSpaces() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        PreJson value() throws SyntaxError {
            if (pos >= s.length()) {
                throw new SyntaxError("Unexpected end of input", pos);
            }
            char c = s.charAt(pos);
            switch (c) {
                case '{':
                    return object();
                case '[':
                    return array();
                case '"':
                    return ofString(string());
                case 't':
                    word("true");
                    return ofBoolean(true);
                case 'f':
                    word("false");
                    return ofBoolean(false);
                case 'n':
                    word("null");
                    return ofNull();
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return number();
                    }
                    throw new SyntaxError("Unexpected character", pos);
            }
        }

        private void word(String w) throws SyntaxError {
            if (!s.startsWith(w, pos)) {
                throw new SyntaxError("Expected " + w, pos);
            }
            pos += w.length();
        }

        private PreJson number() throws SyntaxError {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            int digits = 0;
            while (pos < s.length() && isNumberChar(s.charAt(pos))) {
                pos++;
                digits++;
            }
            if (digits == 0) {
                throw new SyntaxError("Expected digit", pos);
            }
            return ofNumber(s.substring(start, pos));
        }

        private boolean isNumberChar(char c) {
            return (c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-';
        }

        private String string() throws SyntaxError {
            pos++;
            StringBuilder b = new StringBuilder();
            while (true) {
                if (pos >= s.length()) {
                    throw new SyntaxError("Unterminated string", pos);
                }
                char c = s.charAt(pos++);
                if (c == '"') {
                    return b.toString();
                }
                if (c != '\\') {
                    b.append(c);
                    continue;
                }
                if (pos >= s.length()) {
                    throw new SyntaxError("Unterminated string", pos);
                }
                char e = s.charAt(pos++);
                switch (e) {
                    case 'n':
                        b.append('\n');
                        break;
                    case 't':
                        b.append('\t');
                        break;
                    case 'r':
                        b.append('\r');
                        break;
                    case 'b':
                        b.append('\b');
                        break;
                    case 'f':
                        b.append('\f');
                        break;
                    case 'u': {
                        if (pos + 4 > s.length()) {
                            throw new SyntaxError("Bad escape", pos);
                        }
                        int v = 0;
                        for (int k = 0; k < 4; k++) {
                            int h = Character.digit(s.charAt(pos++), 16);
                            if (h < 0) {
                                throw new SyntaxError("Bad escape", pos);
                            }
                            v = v * 16 + h;
                        }
                        b.append((char) v);
                        break;
                    }
                    default:
                        b.append(e);
                }
            }
        }

        private PreJson array() throws SyntaxError {
            pos++;
            PreJson r = newArray();
            skipSpaces();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return r;
            }
            while (true) {
                skipSpaces();
                r.array.add(value());
                skipSpaces();
                if (pos >= s.length()) {
                    throw new SyntaxError("Unterminated array", pos);
                }
                char c = s.charAt(pos++);
                if (c == ']') {
                    return r;
                }
                if (c != ',') {
                    throw new SyntaxError("Expected , or ]", pos - 1);
                }
            }
        }

        private PreJson object() throws SyntaxError {
            pos++;
            PreJson r = newObject();
            skipSpaces();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return r;
            }
            while (true) {
                skipSpaces();
                if (pos >= s.length() || s.charAt(pos) != '"') {
                    throw new SyntaxError("Expected name", pos);
                }
                String key = string();
                skipSpaces();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new SyntaxError("Expected :", pos);
                }
                pos++;
                skipSpaces();
                r.object.put(key, value());
                skipSpaces();
                if (pos >= s.length()) {
                    throw new SyntaxError("Unterminated object", pos);
                }
                char c = s.charAt(pos++);
                if (c == '}') {
                    return r;
                }
                if (c != ',') {
                    throw new SyntaxError("Expected , or }", pos - 1);
                }
            }
        }
    }

}
