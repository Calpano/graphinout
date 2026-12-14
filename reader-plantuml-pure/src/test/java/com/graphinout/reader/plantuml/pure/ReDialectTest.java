package com.graphinout.reader.plantuml.pure;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * Every pattern the parser compiles keeps to the regular-expression syntax JavaScript and Java share (see {@link Re}):
 * gwt-regexp hands the same string to either engine.
 */
class ReDialectTest {

    @Test
    void allPatternsAreInTheSharedDialect() {
        // compile all of the parser's patterns
        PumlClassParser.parse(PumlSource.diagrams("@startuml\nclass A\n@enduml\n").get(0));
        List<String> patterns = Re.compiledPatterns();
        assertWithMessage("patterns compiled").that(patterns.size()).isGreaterThan(30);
        List<String> problems = new ArrayList<>();
        for (String p : patterns) {
            String problem = problem(p);
            if (problem != null) {
                problems.add(problem + ": " + p);
            }
        }
        assertWithMessage("patterns outside the shared dialect").that(problems).isEmpty();
    }

    @Test
    void theLintFindsWhatItShould() {
        assertWithMessage("inline flag").that(problem("(?i)abc")).isNotNull();
        assertWithMessage("unicode class").that(problem("\\p{L}")).isNotNull();
        assertWithMessage("\\s").that(problem("a\\sb")).isNotNull();
        assertWithMessage("possessive").that(problem("a*+")).isNotNull();
        assertWithMessage("lookbehind").that(problem("(?<=a)b")).isNotNull();
        assertWithMessage("[ in class").that(problem("[a[b]")).isNotNull();
        assertWithMessage("fine").that(problem("^[a\\[\\]]+(?:x|y)?(?=z)$")).isNull();
    }

    /** What is wrong with {@code p}, or {@code null}. */
    static String problem(String p) {
        boolean inClass = false;
        for (int i = 0; i < p.length(); i++) {
            char c = p.charAt(i);
            if (c > 0x7F) {
                return "non-ASCII character (write \\uXXXX)";
            }
            if (c == '\\') {
                if (i + 1 >= p.length()) {
                    return "trailing backslash";
                }
                char e = p.charAt(i + 1);
                if ("pPAzZhRsSGXkK".indexOf(e) >= 0) {
                    return "\\" + e + " is not shared";
                }
                i++;
                continue;
            }
            if (inClass) {
                if (c == '[') {
                    return "unescaped [ in a character class";
                }
                if (c == ']') {
                    inClass = false;
                }
                continue;
            }
            switch (c) {
                case '[':
                    inClass = true;
                    if (p.startsWith("[]", i) || p.startsWith("[^]", i)) {
                        return "empty class";
                    }
                    // `]` first in a class is a literal in Java, the end of an empty class in JavaScript
                    if (i + 1 < p.length() && p.charAt(i + 1) == ']') {
                        return "] first in a class";
                    }
                    break;
                case '(':
                    if (p.startsWith("(?", i)) {
                        if (!(p.startsWith("(?:", i) || p.startsWith("(?=", i) || p.startsWith("(?!", i))) {
                            return "group construct not shared: " + p.substring(i, Math.min(p.length(), i + 4));
                        }
                    }
                    break;
                case '*':
                case '+':
                case '?':
                case '}':
                    if (i + 1 < p.length() && p.charAt(i + 1) == '+') {
                        return "possessive quantifier";
                    }
                    break;
                default:
            }
        }
        return inClass ? "unclosed character class" : null;
    }

}
