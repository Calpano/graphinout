package com.graphinout.reader.plantuml.pure;

import java.util.ArrayList;
import java.util.List;

/**
 * String helpers that need no regular expression ({@code String.split}, {@code matches} and {@code replaceAll} take
 * one, in a dialect that differs between Java and JavaScript).
 */
final class Texts {

    private Texts() {
    }

    /** Is {@code c} a space in PlantUML's sense ({@code %s}): space, tab or non-breaking space? */
    static boolean isSpace(char c) {
        return c == ' ' || c == '\t' || c == ' ';
    }

    /** {@code s} without leading and trailing {@link #isSpace spaces}. */
    static String trim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isSpace(s.charAt(start))) {
            start++;
        }
        while (end > start && isSpace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    /** The lines of {@code text}, split at {@code \n}, {@code \r\n} or {@code \r}, without the line breaks. */
    static List<String> lines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                lines.add(text.substring(start, i));
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
            i++;
        }
        if (start < text.length()) {
            lines.add(text.substring(start));
        }
        return lines;
    }

    /** {@code s} split at each {@code separator}, kept literally (no regular expression); empty parts kept. */
    static List<String> split(String s, String separator) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        int at;
        while ((at = s.indexOf(separator, start)) >= 0) {
            parts.add(s.substring(start, at));
            start = at + separator.length();
        }
        parts.add(s.substring(start));
        return parts;
    }

    /**
     * A double quote that PlantUML strips from around a name or label ({@code StringUtils.isDoubleQuote}): {@code "},
     * curly quotes and guillemets.
     */
    static boolean isStrippedQuote(char c) {
        return c == '"' || c == '\u201C' || c == '\u201D' || c == '\u00AB' || c == '\u00BB';
    }

    /** {@code s} without one pair of enclosing double quotes, if it has them. */
    static String unquote(String s) {
        if (s.length() >= 2 && isStrippedQuote(s.charAt(0)) && isStrippedQuote(s.charAt(s.length() - 1))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /**
     * {@code s} without one enclosing pair of double quotes, parentheses, brackets or colons: how PlantUML cleans a
     * name ({@code StringUtils.eventuallyRemoveStartingAndEndingDoubleQuote}, {@code CucaDiagram.cleanId}).
     */
    static String cleanId(String s) {
        if (s.length() < 2) {
            return s;
        }
        char first = s.charAt(0);
        char last = s.charAt(s.length() - 1);
        if ((isStrippedQuote(first) && isStrippedQuote(last)) || (first == '(' && last == ')') || (first == '[' && last == ']')
                || (first == ':' && last == ':')) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    /** {@code parts} joined by {@code separator}. */
    static String join(List<String> parts, String separator) {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < parts.size(); k++) {
            if (k > 0) {
                b.append(separator);
            }
            b.append(parts.get(k));
        }
        return b.toString();
    }

    /** Upper-cased, ASCII letters only (the keywords are ASCII; {@code toUpperCase} depends on the locale). */
    static String upperAscii(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c);
        }
        return b.toString();
    }

    /** Lower-cased, ASCII letters only (the keywords are ASCII; {@code toLowerCase} depends on the locale). */
    static String lowerAscii(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        return b.toString();
    }

}
