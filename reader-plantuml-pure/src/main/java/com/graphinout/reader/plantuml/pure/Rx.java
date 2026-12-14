package com.graphinout.reader.plantuml.pure;

import org.gwtproject.regexp.shared.RegExp;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;

/**
 * Builds an anchored pattern from parts, some of them named groups: gwt-regexp has numbered groups only, so this keeps
 * the number of each named one. A part given to {@link #group} must start with its own capturing group, which is the
 * one named; groups inside it are counted too.
 */
final class Rx {

    private final StringBuilder pattern = new StringBuilder("^");
    private final Map<String, Integer> groups = new HashMap<>();

    /** Append a part as is. */
    Rx add(String part) {
        pattern.append(part);
        return this;
    }

    /** Append a part that starts with a capturing group, named {@code name}. */
    Rx group(String name, String part) {
        if (!part.startsWith("(") || part.startsWith("(?")) {
            throw new IllegalArgumentException("A named part must start with a capturing group: " + part);
        }
        groups.put(name, countGroups(pattern.toString()) + 1);
        pattern.append(part);
        return this;
    }

    /** Anchor the end and compile. */
    Compiled end() {
        return end("");
    }

    /** Anchor the end and compile with {@code flags} (see {@link Re#compile(String, String)}). */
    Compiled end(String flags) {
        pattern.append('$');
        return new Compiled(Re.compile(pattern.toString(), flags), new HashMap<>(groups));
    }

    /** The number of capturing groups in {@code p}: each {@code (} not escaped, not in a class and not {@code (?}. */
    static int countGroups(String p) {
        int count = 0;
        boolean inClass = false;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c == '\\') {
                i++;
            } else if (inClass) {
                if (c == ']') {
                    inClass = false;
                }
            } else if (c == '[') {
                inClass = true;
            } else if (c == '(' && (i + 1 >= p.length() || p.charAt(i + 1) != '?')) {
                count++;
            }
        }
        return count;
    }

    /** A compiled pattern with its named groups. */
    static final class Compiled {
        final RegExp regExp;
        private final Map<String, Integer> groups;

        private Compiled(RegExp regExp, Map<String, Integer> groups) {
            this.regExp = regExp;
            this.groups = groups;
        }

        /** The match of the whole of {@code s}, or {@code null}. */
        @Nullable Match match(String s) {
            String[] g = Re.match(regExp, s);
            return g == null ? null : new Match(g, groups);
        }
    }

    /** A match: its groups by name. */
    static final class Match {
        private final String[] groups;
        private final Map<String, Integer> names;

        private Match(String[] groups, Map<String, Integer> names) {
            this.groups = groups;
            this.names = names;
        }

        /** The text of the named group, or {@code null} if it took no part in the match (or matched nothing). */
        @Nullable String get(String name) {
            Integer i = names.get(name);
            if (i == null) {
                throw new IllegalArgumentException("No group " + name);
            }
            String s = i < groups.length ? groups[i] : null;
            return s == null || s.isEmpty() ? null : s;
        }

        /** As {@link #get}, but {@code null} also if the pattern has no such group (for code shared by commands). */
        @Nullable String getIfAny(String name) {
            return names.containsKey(name) ? get(name) : null;
        }

        boolean has(String name) {
            return get(name) != null;
        }
    }

}
