package com.graphinout.reader.plantuml.pure;

import com.graphinout.foundation.pure.annotations.license.LicenseMIT;
import org.jspecify.annotations.Nullable;

/**
 * A line in the body of a class: a field, a method, or a separator ({@code --}, {@code ==}, {@code ..}, {@code __},
 * optionally with a title). Taken apart as PlantUML does (its {@code Member} and {@code BodierLikeClassOrObject}):
 * {@code {static}}/{@code {classifier}}, {@code {abstract}}, {@code {field}}/{@code {method}} anywhere in the line, a
 * leading visibility character, and the rest.
 */
@LicenseMIT(dateRetrieved = PlantUmlMitLicense.DATE_RETRIEVED, licenseText = PlantUmlMitLicense.TEXT)
public final class PumlMember {

    public static final String FIELD = "field";
    public static final String METHOD = "method";
    public static final String SEPARATOR = "separator";
    /**
     * A note on a member ({@code note left of A::m}): {@link #name} is the member, {@link #text} the note,
     * {@link #type} the side as written ({@code left} or {@code right}).
     */
    public static final String TIP = "tip";

    /**
     * An empty line in the body; every one is kept. PlantUML gives it a row, but in a body without separators not
     * before the first or after the last member.
     */
    public static final String EMPTY = "empty";

    /** {@link #FIELD}, {@link #METHOD}, {@link #SEPARATOR}, {@link #EMPTY} or {@link #TIP}. */
    public final String kind;
    /** {@code -} private, {@code #} protected, {@code ~} package, {@code +} public, {@code *} mandatory (IE). */
    public final @Nullable String visibility;
    public final boolean isStatic;
    public final boolean isAbstract;
    /** The member without visibility and modifiers ({@code count : int}, {@code run(x : int) : void}). */
    public final String text;
    /** The name: before {@code (} for a method; before {@code :} (or the last word) for a field. */
    public final String name;
    /** The type: after {@code :}, or before the name ({@code int count}); {@code null} if none. */
    public final @Nullable String type;
    /** A method's parameters, as written between the parentheses. */
    public final @Nullable String parameters;
    /** For a separator: its line ({@code --}, {@code ==}, {@code ..}, {@code __}). */
    public final @Nullable String separatorLine;
    /** A {@code [[url]]} on the member. */
    public final @Nullable String url;
    /** The member as written, trimmed: visibility, modifiers and url included. */
    public final String written;

    private PumlMember(String kind, @Nullable String visibility, boolean isStatic, boolean isAbstract, String text,
                       String name, @Nullable String type, @Nullable String parameters, @Nullable String separatorLine,
                       @Nullable String url, String written) {
        this.kind = kind;
        this.written = written;
        this.visibility = visibility;
        this.isStatic = isStatic;
        this.isAbstract = isAbstract;
        this.text = text;
        this.name = name;
        this.type = type;
        this.parameters = parameters;
        this.separatorLine = separatorLine;
        this.url = url;
    }

    static PumlMember empty() {
        return new PumlMember(EMPTY, null, false, false, "", "", null, null, null, null, "");
    }

    /** A note on the member {@code member}. */
    static PumlMember tip(String member, String text, String side) {
        return new PumlMember(TIP, null, false, false, text, member, side, null, null, null, text);
    }

    /**
     * A separator line ({@code --}, {@code -- title --}), or {@code null} if {@code line} is none. As PlantUML's
     * {@code isBlockSeparator}: it starts and ends with the same mark; {@code ...} alone is a member (an ellipsis).
     */
    static @Nullable PumlMember separator(String line) {
        String t = Texts.trim(line);
        String[] marks = {"--", "==", "..", "__"};
        for (String mark : marks) {
            if (t.startsWith(mark) && t.endsWith(mark) && !t.equals("...")) {
                char c = mark.charAt(0);
                int start = 0;
                int end = t.length();
                while (start < end && t.charAt(start) == c) {
                    start++;
                }
                while (end > start && t.charAt(end - 1) == c) {
                    end--;
                }
                String title = Texts.trim(t.substring(start, end));
                return new PumlMember(SEPARATOR, null, false, false, title, title, null, null, mark, null, t);
            }
        }
        return null;
    }

    /** {@code line} as a member of a class ({@code forObject}: of an object or map, where all are fields). */
    static PumlMember parse(String line, boolean forObject) {
        String raw = line;
        String lower = Texts.lowerAscii(raw);
        boolean method;
        String withoutUrl = removeUrl(raw);
        if (forObject) {
            method = false;
        } else if (lower.contains("{method}")) {
            method = true;
        } else if (lower.contains("{field}")) {
            method = false;
        } else {
            method = withoutUrl.indexOf('(') >= 0 || withoutUrl.indexOf(')') >= 0;
        }
        String url = urlOf(raw);
        String s = withoutUrl;
        boolean isStatic = lower.contains("{static}") || lower.contains("{classifier}");
        boolean isAbstract = lower.contains("{abstract}");
        s = removeModifier(s, "{method}");
        s = removeModifier(s, "{field}");
        s = removeModifier(s, "{static}");
        s = removeModifier(s, "{classifier}");
        s = removeModifier(s, "{abstract}");
        s = Texts.trim(s);
        String visibility = null;
        if (isVisibility(s)) {
            visibility = s.substring(0, 1);
            s = Texts.trim(s.substring(1));
        }
        String name;
        String type = null;
        String parameters = null;
        if (method) {
            int open = s.indexOf('(');
            int close = s.lastIndexOf(')');
            String before = open >= 0 ? Texts.trim(s.substring(0, open)) : s;
            if (open >= 0 && close > open) {
                parameters = s.substring(open + 1, close);
            }
            String after = close >= 0 ? Texts.trim(s.substring(close + 1)) : "";
            if (after.startsWith(":")) {
                type = nullIfEmpty(Texts.trim(after.substring(1)));
            }
            // `int run()`: the type before the name
            int space = lastSpace(before);
            if (space >= 0 && type == null) {
                type = nullIfEmpty(Texts.trim(before.substring(0, space)));
                name = Texts.trim(before.substring(space + 1));
            } else {
                name = before;
            }
        } else {
            int colon = s.indexOf(':');
            if (colon >= 0) {
                name = Texts.trim(s.substring(0, colon));
                type = nullIfEmpty(Texts.trim(s.substring(colon + 1)));
            } else {
                int space = lastSpace(s);
                if (space >= 0) {
                    type = Texts.trim(s.substring(0, space));
                    name = Texts.trim(s.substring(space + 1));
                } else {
                    name = s;
                }
            }
        }
        return new PumlMember(method ? METHOD : FIELD, visibility, isStatic, isAbstract, s, name, type, parameters,
                null, url, Texts.trim(raw));
    }

    /** As PlantUML's {@code VisibilityModifier.isVisibilityCharacter}: one of {@code - # ~ + *}, not doubled. */
    private static boolean isVisibility(String s) {
        if (s.length() <= 2) {
            return false;
        }
        char c = s.charAt(0);
        if (s.charAt(1) == c) {
            return false;
        }
        return c == '-' || c == '#' || c == '+' || c == '~' || c == '*';
    }

    private static String removeModifier(String s, String modifier) {
        String lower = Texts.lowerAscii(s);
        int at = lower.indexOf(modifier);
        while (at >= 0) {
            int end = at + modifier.length();
            while (end < s.length() && Texts.isSpace(s.charAt(end))) {
                end++;
            }
            s = s.substring(0, at) + s.substring(end);
            lower = Texts.lowerAscii(s);
            at = lower.indexOf(modifier);
        }
        return s;
    }

    private static @Nullable String urlOf(String s) {
        int start = s.indexOf("[[");
        int end = s.indexOf("]]", start + 2);
        return start >= 0 && end > start ? Texts.trim(s.substring(start + 2, end)) : null;
    }

    private static String removeUrl(String s) {
        int start = s.indexOf("[[");
        int end = s.indexOf("]]", start + 2);
        return start >= 0 && end > start ? s.substring(0, start) + s.substring(end + 2) : s;
    }

    private static int lastSpace(String s) {
        for (int i = s.length() - 1; i >= 0; i--) {
            if (Texts.isSpace(s.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static @Nullable String nullIfEmpty(String s) {
        return s.isEmpty() ? null : s;
    }

    @Override
    public String toString() {
        return kind + " " + (visibility == null ? "" : visibility) + text;
    }

}
