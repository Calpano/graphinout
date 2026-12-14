package com.graphinout.reader.plantuml.pure;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * The main sources use only what j2cl can translate: the compiler holds them to Java 8 (release 8), and this test to
 * the JRE classes j2cl emulates, without the APIs whose behavior there differs (regular expressions only via
 * {@link Re}).
 */
class J2clSubsetTest {

    private static final Path MAIN = Path.of("src", "main", "java");

    /** Text that must not appear in the main sources, and why. */
    private static final String[][] FORBIDDEN = {
            {"java.util.regex", "use Re (gwt-regexp)"},
            {"String.format(", "not emulated"},
            {".matches(", "takes a regular expression: use Re"},
            {".replaceAll(", "takes a regular expression: use Re"},
            {".replaceFirst(", "takes a regular expression: use Re"},
            {".split(", "takes a regular expression: use Texts.split"},
            {"java.lang.reflect", "no reflection"},
            {"getDeclaredField", "no reflection"},
            {"Class.forName", "no reflection"},
            {"java.io.File", "no files"},
            {"java.nio", "no files"},
            {"System.getenv", "no environment"},
            {"System.getProperty", "no environment"},
            {"java.net.", "no network"},
            {"Thread", "no threads"},
            {".toUpperCase()", "depends on the locale: use Texts.upperAscii"},
            {".toLowerCase()", "depends on the locale: use Texts.lowerAscii"},
            {"Character.isLetter", "Unicode tables are not emulated: see Re.LETTER"},
            {"Character.isWhitespace", "Unicode tables are not emulated: use Texts.isSpace"},
            {"String.join(", "use a StringBuilder"},
            {"List.of(", "Java 9"},
            {"Map.of(", "Java 9"},
            {"Set.of(", "Java 9"},
    };

    @Test
    void mainSourcesStayInTheJ2clSubset() throws IOException {
        List<String> problems = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int n = 0; n < lines.size(); n++) {
                    String line = lines.get(n);
                    String code = line.trim();
                    if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) {
                        continue; // documentation may name them
                    }
                    for (String[] f : FORBIDDEN) {
                        // our own helpers of the same name take no regular expression
                        String checked = line.replace("Texts.split(", "Texts.splitLiteral(");
                        if (checked.contains(f[0])) {
                            problems.add(MAIN.relativize(file) + ":" + (n + 1) + " " + f[0] + " (" + f[1] + ")");
                        }
                    }
                }
            }
        }
        assertWithMessage("outside the j2cl subset").that(problems).isEmpty();
    }

}
