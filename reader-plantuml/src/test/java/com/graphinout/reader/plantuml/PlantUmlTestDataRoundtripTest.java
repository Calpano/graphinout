package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.ICjDocument;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * Every real-world class diagram in {@code test-data/} reads, is written, reads back to as many nodes and edges, and is
 * then written the same again.
 */
class PlantUmlTestDataRoundtripTest {

    private static final Path TEST_DATA = Path.of("..", "test-data");

    /** Known to change on the way through, and why. */
    private static final Map<String, String> KNOWN = Map.of(
            "m-ld-m-ld-security-spec-key.class.puml",
            "names in square brackets: PlantUML drops the brackets in a declaration (`class \"[X]\"`) but keeps them in a link");

    static Stream<String> files() throws IOException {
        try (Stream<Path> paths = Files.list(TEST_DATA)) {
            return paths.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".puml")).sorted().toList().stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    void roundtrip(String file) throws IOException {
        Assumptions.assumeFalse(KNOWN.containsKey(file), () -> KNOWN.get(file));
        ICjDocument doc1 = PlantUmlReaderTest.read(Files.readString(TEST_DATA.resolve(file)));
        assertWithMessage("reads as a class diagram").that(doc1).isNotNull();
        String out1 = PlantUmlWriter.toPlantUml(doc1);
        ICjDocument doc2 = PlantUmlReaderTest.read(out1);
        assertWithMessage("the written diagram reads back:\n%s", out1).that(doc2).isNotNull();
        assertWithMessage("nodes").that(doc2.nodesAll().count()).isEqualTo(doc1.nodesAll().count());
        assertWithMessage("edges").that(doc2.edgesAll().count()).isEqualTo(doc1.edgesAll().count());
        assertWithMessage("written the same again").that(PlantUmlWriter.toPlantUml(doc2)).isEqualTo(out1);
    }

}
