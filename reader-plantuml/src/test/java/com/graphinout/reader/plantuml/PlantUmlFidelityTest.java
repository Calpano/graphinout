package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.ICjDocument;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * Every real-world class diagram in {@code test-data/} is read and written again, and PlantUML must read the written
 * diagram as the one it read from the file: the same {@link PlantUmlFingerprint}. Unlike {@link
 * PlantUmlTestDataRoundtripTest}, which checks that our output is stable, this compares our output with the original.
 * Order does not count: we sort declarations and members.
 *
 * <p>For each file, the written diagram and the difference are left in {@code target/plantuml-fidelity/}, and an
 * overview of all files in {@code target/plantuml-fidelity/summary.txt}.
 */
class PlantUmlFidelityTest {

    private static final Path TEST_DATA = Path.of("..", "test-data");
    private static final Path OUT = Path.of("target", "plantuml-fidelity");

    /** Known to differ, and why. */
    private static final Map<String, String> KNOWN = Map.of();

    /** file -> number of facts lost and added, for the summary. */
    private static final Map<String, String> SUMMARY = new TreeMap<>();

    static Stream<String> files() throws IOException {
        try (Stream<Path> paths = Files.list(TEST_DATA)) {
            return paths.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".puml")).sorted().toList().stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    void sameDiagram(String file) throws IOException {
        String source = Files.readString(TEST_DATA.resolve(file));
        List<String> expected = PlantUmlFingerprint.of(source);
        Assumptions.assumeTrue(expected != null, "PlantUML does not read it as a class diagram");

        ICjDocument doc = PlantUmlReaderTest.read(source);
        assertWithMessage("reads as a class diagram").that(doc).isNotNull();
        String written = PlantUmlWriter.toPlantUml(doc);
        String base = file.replaceFirst("\\.puml$", "");
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve(base + ".out.puml"), written);

        List<String> actual = PlantUmlFingerprint.of(written);
        assertWithMessage("PlantUML reads the written diagram as a class diagram:\n%s", written).that(actual).isNotNull();

        List<String> lost = minus(expected, actual);
        List<String> added = minus(actual, expected);
        String diff = lost.isEmpty() && added.isEmpty() ? "" : format(lost, added);
        Path diffFile = OUT.resolve(base + ".diff");
        if (diff.isEmpty()) {
            Files.deleteIfExists(diffFile);
        } else {
            Files.writeString(diffFile, diff);
        }
        synchronized (SUMMARY) {
            SUMMARY.put(file, diff.isEmpty() ? "ok" : "lost " + lost.size() + ", added " + added.size());
        }

        Assumptions.assumeFalse(KNOWN.containsKey(file), () -> KNOWN.get(file));
        assertWithMessage("PlantUML reads the written diagram as the original (- lost, + added):\n%s\nwritten:\n%s",
                diff, written).that(diff).isEmpty();
    }

    @AfterAll
    static void writeSummary() throws IOException {
        if (SUMMARY.isEmpty()) {
            return;
        }
        long ok = SUMMARY.values().stream().filter("ok"::equals).count();
        StringBuilder s = new StringBuilder();
        s.append(ok).append(" of ").append(SUMMARY.size()).append(" diagrams the same\n\n");
        SUMMARY.forEach((file, result) -> s.append(result.equals("ok") ? "  " : "! ").append(file).append(": ")
                .append(result).append('\n'));
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve("summary.txt"), s);
    }

    /** {@code a} without {@code b}, as multisets. */
    private static List<String> minus(List<String> a, List<String> b) {
        List<String> rest = new ArrayList<>(b);
        List<String> out = new ArrayList<>();
        for (String line : a) {
            if (!rest.remove(line)) {
                out.add(line);
            }
        }
        return out;
    }

    private static String format(List<String> lost, List<String> added) {
        StringBuilder s = new StringBuilder();
        lost.forEach(l -> s.append("- ").append(l).append('\n'));
        added.forEach(l -> s.append("+ ").append(l).append('\n'));
        return s.toString();
    }

}
