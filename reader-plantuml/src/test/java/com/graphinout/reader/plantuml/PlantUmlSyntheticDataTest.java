package com.graphinout.reader.plantuml;

import com.graphinout.base.cj.document.ICjDocument;
import com.graphinout.base.cj.document.ICjHasData;
import net.sourceforge.plantuml.BlockUml;
import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.classdiagram.ClassDiagram;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * The synthetic diagrams in {@code src/test/resources/synthetic/}: each uses syntax no real-world file in
 * {@code test-data/} does, so that every data key of {@code plantuml-class-diagram-data-schema.adoc} is read at least
 * once. PlantUML must read each file as a class diagram, and the reader must give the data each {@code ' expect} line
 * names:
 * <pre>' expect graph|node:ID|edge:ID,ID[,ID] KEY = VALUE</pre>
 * An edge is named by the ids of its endpoints, sorted; {@code \n} in a value is a line break.
 */
class PlantUmlSyntheticDataTest {

    private static final Path DIR = Path.of("src", "test", "resources", "synthetic");
    private static final Pattern EXPECT = Pattern.compile("^' expect (graph|node:\\S+|edge:\\S+) (\\S+) = (.*)$");

    @BeforeAll
    static void sandbox() {
        PlantUmlReader.sandbox();
    }

    static Stream<String> files() throws IOException {
        try (Stream<Path> paths = Files.list(DIR)) {
            return paths.map(p -> p.getFileName().toString()).filter(n -> n.endsWith(".puml")).sorted().toList().stream();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("files")
    void synthetic(String file) throws IOException {
        String puml = Files.readString(DIR.resolve(file));

        List<BlockUml> blocks = new SourceStringReader(puml).getBlocks();
        assertWithMessage("PlantUML reads one diagram").that(blocks).hasSize(1);
        assertWithMessage("PlantUML reads a class diagram, not: %s", blocks.get(0).getDiagram().getDescription())
                .that(blocks.get(0).getDiagram()).isInstanceOf(ClassDiagram.class);

        ICjDocument doc = PlantUmlReaderTest.read(puml);
        List<String[]> expects = new ArrayList<>();
        for (String line : puml.split("\n")) {
            Matcher m = EXPECT.matcher(line.strip());
            if (m.matches()) {
                expects.add(new String[]{m.group(1), m.group(2), m.group(3).replace("\\n", "\n")});
            }
        }
        assertWithMessage("expect lines").that(expects).isNotEmpty();
        for (String[] e : expects) {
            ICjHasData element = element(doc, e[0]);
            assertWithMessage("%s %s", e[0], e[1]).that(PlantUmlReaderTest.prop(element.jsonValue(), e[1]))
                    .isEqualTo(e[2]);
        }
    }

    private static ICjHasData element(ICjDocument doc, String name) {
        if (name.equals("graph")) {
            return doc.graphs().findFirst().orElseThrow();
        }
        if (name.startsWith("node:")) {
            return PlantUmlReaderTest.node(doc, name.substring(5));
        }
        String ends = Arrays.stream(name.substring(5).split(",")).sorted().collect(Collectors.joining(","));
        return doc.edgesAll()
                .filter(edge -> edge.endpoints().map(ep -> ep.node()).sorted().collect(Collectors.joining(",")).equals(ends))
                .findFirst().orElseThrow(() -> new AssertionError("no edge " + ends + " in\n"
                        + doc.edgesAll().map(edge -> edge.endpoints().map(ep -> ep.node()).toList().toString())
                        .collect(Collectors.joining("\n"))));
    }

}
