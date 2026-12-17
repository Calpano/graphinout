package com.graphinout.reader.plantuml.pure;

import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.abel.Entity;
import net.sourceforge.plantuml.abel.GroupType;
import net.sourceforge.plantuml.abel.LeafType;
import net.sourceforge.plantuml.abel.Link;
import net.sourceforge.plantuml.classdiagram.ClassDiagram;
import net.sourceforge.plantuml.core.Diagram;
import net.sourceforge.plantuml.klimt.creole.Display;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import static com.google.common.truth.Truth.assertWithMessage;

/**
 * PlantUML is the oracle: for every class diagram in {@code test-data/}, preprocessor directives included, our parser
 * finds the same entities (kind, qualified name, display, stereotypes, generic), packages, member counts and links
 * (ends, ports, decorations, cardinalities, label) as PlantUML's own model.
 */
class PlantUmlOracleTest {

    private static final Path TEST_DATA = Path.of("..", "test-data");

    static {
        // PlantUML must not open files or URLs while it parses
        System.setProperty("PLANTUML_SECURITY_PROFILE", "SANDBOX");
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void sameModelAsPlantUml() throws IOException {
        List<String> differing = new ArrayList<>();
        int compared = 0;
        try (Stream<Path> files = Files.list(TEST_DATA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".puml")).sorted().toList()) {
                String text = Files.readString(file);
                Diagram diagram = new SourceStringReader(text).getBlocks().get(0).getDiagram();
                if (!(diagram instanceof ClassDiagram cd)) {
                    continue;
                }
                compared++;
                PumlDiagram ours = PumlClassParser.parse(PumlSource.diagrams(text).get(0));
                List<String> theirs = facts(cd);
                List<String> mine = facts(ours);
                if (!theirs.equals(mine)) {
                    List<String> missing = new ArrayList<>(theirs);
                    mine.forEach(missing::remove);
                    List<String> extra = new ArrayList<>(mine);
                    theirs.forEach(extra::remove);
                    differing.add(file.getFileName() + " missing " + missing + " extra " + extra);
                }
            }
        }
        assertWithMessage("diagrams compared").that(compared).isAtLeast(150);
        assertWithMessage("diagrams that differ from PlantUML's model").that(differing).isEmpty();
    }

    // --- facts ---

    /** A field PlantUML shows as an empty line ({@code {abstract}} alone), and leaves out of its count. */
    private static boolean showsNothing(PumlMember m) {
        return m.name.isEmpty() && m.type == null && m.visibility == null && m.url == null;
    }

    /** Names PlantUML makes up: notes, association points, lollipops. */
    private static boolean generated(String name) {
        return name.startsWith("GMN") || name.startsWith("apoint") || name.matches(".*lol\\d+");
    }

    private static String name(Entity e) {
        return generated(e.getName()) ? e.getLeafType().toString() : e.getQuark().toStringPoint();
    }

    private static String name(PumlEntity e) {
        return generated(e.name()) ? e.kind : e.key();
    }

    private static List<String> facts(ClassDiagram cd) {
        List<String> facts = new ArrayList<>();
        for (Entity e : cd.leafs()) {
            facts.add("E " + e.getLeafType() + " " + name(e));
            if (!generated(e.getName())) {
                if (hasDisplay(e.getLeafType().toString())) {
                    facts.add("D " + name(e) + " = " + text(e.getDisplay()));
                }
                if (e.getTogether() != null) {
                    facts.add("T " + name(e));
                }
                facts.add("S " + name(e) + " = " + (e.getStereotype() == null ? "[]" : e.getStereotype().getMultipleLabels()));
                if (e.getGeneric() != null) {
                    facts.add("G " + name(e) + " = " + e.getGeneric());
                }
            }
            if (!generated(e.getName()) && e.getBodier() != null) {
                int fields;
                int methods;
                try {
                    fields = count(e.getBodier().getFieldsToDisplay());
                    methods = e.getLeafType() == LeafType.OBJECT ? 0 : count(e.getBodier().getMethodsToDisplay());
                } catch (UnsupportedOperationException noMembers) {
                    continue; // maps, json, notes: their bodies are no members
                }
                if (fields + methods > 0) {
                    facts.add("M " + name(e) + " f=" + fields + " m=" + methods);
                }
            }
        }
        for (Entity g : cd.groups()) {
            if (g.getGroupType() == GroupType.PACKAGE) {
                facts.add("P " + g.getQuark().toStringPoint() + " "
                        + (g.getStereotype() == null ? "[]" : g.getStereotype().getMultipleLabels())
                        + (g.getUSymbol() == null ? "" : " shape") + (g.getLegend() == null ? "" : " legend")
                        + (g.getTogether() == null ? "" : " together"));
            }
        }
        for (Link l : cd.getLinks()) {
            if (layoutOnly(l)) {
                continue;
            }
            // PlantUML's decor1 is at entity 2, decor2 at entity 1
            facts.add("L " + name(l.getEntity1()) + port(l.getPortName1()) + " " + l.getType().getDecor2() + "-"
                    + l.getType().getDecor1() + " " + name(l.getEntity2()) + port(l.getPortName2()));
            facts.add("Q " + name(l.getEntity1()) + " " + name(l.getEntity2()) + " [" + l.getQuantifier1() + "] ["
                    + l.getQuantifier2() + "] : " + text(l.getLabel()));
        }
        Collections.sort(facts);
        return facts;
    }

    private static List<String> facts(PumlDiagram d) {
        List<String> facts = new ArrayList<>();
        for (PumlEntity e : d.entities) {
            if (e.isPackage()) {
                facts.add("P " + e.key() + " " + e.stereotypes
                        + (e.packageStyle == null || e.packageStyle.equals("namespace") ? "" : " shape")
                        + (e.data.containsKey("plantuml:legend") ? " legend" : "")
                        + (e.data.containsKey("plantuml:together") ? " together" : ""));
                continue;
            }
            facts.add("E " + e.kind + " " + name(e));
            if (!generated(e.name())) {
                if (hasDisplay(e.kind)) {
                    String display = e.display != null ? e.display : PumlEntity.NOTE.equals(e.kind) ? e.text : e.name();
                    facts.add("D " + name(e) + " = " + (display == null || display.isEmpty() ? "null" : display.replace("\n", "\\n")));
                }
                if (e.data.containsKey("plantuml:together")) {
                    facts.add("T " + name(e));
                }
                facts.add("S " + name(e) + " = " + e.stereotypes);
                if (e.generic != null) {
                    facts.add("G " + name(e) + " = " + e.generic);
                }
            }
            int fields = 0;
            int methods = 0;
            for (PumlMember m : e.members) {
                if (PumlMember.FIELD.equals(m.kind) && !showsNothing(m)) {
                    fields++;
                } else if (PumlMember.METHOD.equals(m.kind)) {
                    methods++;
                }
            }
            if (fields + methods > 0 && !generated(e.name())) {
                facts.add("M " + name(e) + " f=" + fields + " m=" + methods);
            }
        }
        for (PumlLink l : d.links) {
            facts.add("L " + name(l.end1.entity) + port(l.end1.port) + " " + l.end1.decoration + "-" + l.end2.decoration
                    + " " + name(l.end2.entity) + port(l.end2.port));
            facts.add("Q " + name(l.end1.entity) + " " + name(l.end2.entity) + " [" + l.end1.label + "] ["
                    + l.end2.label + "] : " + (l.label == null ? "null" : l.label));
        }
        Collections.sort(facts);
        return facts;
    }

    /** Tips and association diamonds show no name. */
    private static boolean hasDisplay(String kind) {
        return !kind.equals(PumlEntity.TIPS) && !kind.equals(PumlEntity.ASSOCIATION);
    }

    /** A display's lines joined by a written {@code \n}; PlantUML shows {@code <<x>>} as guillemets, we keep it. */
    private static String text(Display display) {
        if (display == null || Display.isNull(display)) {
            return "null";
        }
        StringBuilder b = new StringBuilder();
        for (CharSequence line : display) {
            if (b.length() > 0) {
                b.append("\\n");
            }
            b.append(line);
        }
        String text = b.toString().replace("\u00ab", "<<").replace("\u00bb", ">>");
        return text.isEmpty() ? "null" : text;
    }

    private static String port(String port) {
        return port == null ? "" : "::" + port;
    }

    /** Members as PlantUML lists them for display, without blank lines and separators. */
    private static int count(Display display) {
        int n = 0;
        for (CharSequence cs : display) {
            String t = cs.toString().trim();
            if (!t.isEmpty() && PumlMember.separator(t) == null) {
                n++;
            }
        }
        return n;
    }

    private static final Field LOCATION;

    static {
        try {
            LOCATION = Link.class.getDeclaredField("location");
            LOCATION.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The hidden links PlantUML adds to lay out unlinked entities ({@code putInSquare}): they have no source line. */
    private static boolean layoutOnly(Link l) {
        try {
            return LOCATION.get(l) == null && l.getType().getStyle().isInvisible();
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

}
