package com.graphinout.reader.plantuml;

import net.sourceforge.plantuml.BlockUml;
import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.abel.Entity;
import net.sourceforge.plantuml.abel.GroupType;
import net.sourceforge.plantuml.abel.LeafType;
import net.sourceforge.plantuml.abel.Link;
import net.sourceforge.plantuml.classdiagram.ClassDiagram;
import net.sourceforge.plantuml.decoration.LinkDecor;
import net.sourceforge.plantuml.decoration.LinkType;
import net.sourceforge.plantuml.klimt.creole.Display;
import net.sourceforge.plantuml.stereo.Stereotype;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * An order-independent description of a PlantUML class diagram, taken from PlantUML's own parsed model rather than
 * from our reader. Two sources that PlantUML reads as the same diagram give the same lines, whatever order they declare
 * classes, members and relationships in, and whichever way round they write an arrow ({@code A <-- B} is {@code B -->
 * A}).
 *
 * <p>Each line is one fact: an entity with its kind, display, generic and stereotypes; one member of an entity; a
 * package; a link with, at each end, the entity, the decoration, the cardinality and the port. Left out on purpose:
 * layout (arrow length and direction hints, hidden links), colors and skin parameters, and the generated names of notes,
 * lollipops and association points, which differ from one parse to the next (they are named by content instead).
 */
final class PlantUmlFingerprint {

    private PlantUmlFingerprint() {
    }

    /** The facts of every class diagram in {@code source}, sorted; {@code null} if PlantUML finds no class diagram. */
    static @Nullable List<String> of(String source) {
        PlantUmlReader.sandbox();
        List<String> facts = new ArrayList<>();
        int index = 0;
        boolean any = false;
        for (BlockUml block : new SourceStringReader(source).getBlocks()) {
            if (!(block.getDiagram() instanceof ClassDiagram cd)) {
                continue;
            }
            any = true;
            String prefix = index++ == 0 ? "" : "[" + index + "] ";
            for (String fact : facts(cd)) {
                facts.add(prefix + fact);
            }
        }
        if (!any) {
            return null;
        }
        facts.sort(String::compareTo);
        return facts;
    }

    private static List<String> facts(ClassDiagram cd) {
        List<String> facts = new ArrayList<>();
        Entity root = cd.getRootGroup();
        for (Entity group : cd.groups()) {
            if (group == root || group.getGroupType() == GroupType.ROOT) {
                continue;
            }
            StringBuilder s = new StringBuilder("package ").append(key(group));
            String display = display(group.getDisplay());
            if (display != null && !display.equals(group.getName())) {
                s.append(" \"").append(display).append('"');
            }
            appendStereotype(s, group);
            if (group.getUSymbol() != null) {
                s.append(" style=").append(group.getUSymbol().getClass().getSimpleName().replaceFirst("^USymbol", ""));
            }
            s.append(" in ").append(container(group, root));
            facts.add(s.toString());
        }
        for (Entity leaf : cd.leafs()) {
            LeafType kind = leaf.getLeafType();
            if (kind == LeafType.POINT_FOR_ASSOCIATION || kind == LeafType.LOLLIPOP_FULL) {
                continue; // stands in only inside a link
            }
            String key = key(leaf);
            StringBuilder s = new StringBuilder("entity ").append(key).append(' ').append(kind);
            if (kind != LeafType.NOTE) {
                String display = display(leaf.getDisplay());
                if (display != null && !display.equals(leaf.getName())) {
                    s.append(" \"").append(display).append('"');
                }
                String generic = leaf.getGeneric();
                if (generic != null && !generic.isBlank()) {
                    s.append(" <").append(generic.trim()).append('>');
                }
                appendStereotype(s, leaf);
            }
            s.append(" in ").append(container(leaf, root));
            facts.add(s.toString());
            List<CharSequence> body;
            try {
                body = leaf.getBodier() == null ? null : leaf.getBodier().getRawBody();
            } catch (UnsupportedOperationException e) {
                body = null; // a `json` entity: PlantUML keeps no raw body for it
                facts.add("member " + key + " :: (json body, not compared)");
            }
            if (body != null) {
                for (CharSequence line : body) {
                    String member = line.toString().strip();
                    if (!member.isEmpty()) {
                        facts.add("member " + key + " :: " + member);
                    }
                }
            }
        }
        // an association point has a generated name: name it by what it joins, `(A, B) .. C` gives point{A,B,C}
        java.util.Map<Entity, java.util.TreeSet<String>> joins = new java.util.HashMap<>();
        for (Link link : cd.getLinks()) {
            if (link.getEntity1().getLeafType() == LeafType.POINT_FOR_ASSOCIATION) {
                joins.computeIfAbsent(link.getEntity1(), k -> new java.util.TreeSet<>()).add(key(link.getEntity2()));
            }
            if (link.getEntity2().getLeafType() == LeafType.POINT_FOR_ASSOCIATION) {
                joins.computeIfAbsent(link.getEntity2(), k -> new java.util.TreeSet<>()).add(key(link.getEntity1()));
            }
        }
        java.util.function.Function<Entity, String> keyOf = e -> joins.containsKey(e)
                ? "point{" + String.join(",", joins.get(e)) + "}" : key(e);
        for (Link link : cd.getLinks()) {
            LinkType type = link.getType();
            if (type.getStyle().isInvisible()) {
                continue; // layout only
            }
            // PlantUML numbers the decorations opposite to the entities: decor1 sits at the entity2 end
            String end1 = end(keyOf.apply(link.getEntity1()), type.getDecor2(), link.getQuantifier1(), link.getPortName1());
            String end2 = end(keyOf.apply(link.getEntity2()), type.getDecor1(), link.getQuantifier2(), link.getPortName2());
            if (end1.compareTo(end2) > 0) {
                String t = end1;
                end1 = end2;
                end2 = t;
            }
            String style = type.getStyle().toString().replaceFirst("\\(.*", "");
            StringBuilder s = new StringBuilder("link ").append(end1).append(' ').append(style).append(' ').append(end2);
            String label = display(link.getLabel());
            if (label != null) {
                s.append(" : ").append(label);
            }
            facts.add(s.toString());
        }
        return facts;
    }

    private static String end(String key, @Nullable LinkDecor decor, @Nullable String quantifier, @Nullable String port) {
        StringBuilder s = new StringBuilder("(").append(key);
        if (port != null && !port.isBlank()) {
            s.append("::").append(port.strip());
        }
        if (decor != null && decor != LinkDecor.NONE) {
            s.append(' ').append(decor);
        }
        if (quantifier != null && !quantifier.isBlank()) {
            s.append(" \"").append(quantifier.strip()).append('"');
        }
        return s.append(')').toString();
    }

    /** What identifies an entity across two parses: its qualified name, or its content where PlantUML generates the name. */
    private static String key(Entity entity) {
        return switch (entity.getLeafType() == null ? LeafType.CLASS : entity.getLeafType()) {
            case NOTE -> "note{" + display(entity.getDisplay()) + "}";
            case LOLLIPOP_FULL -> "lollipop{" + display(entity.getDisplay()) + "}";
            case POINT_FOR_ASSOCIATION -> "point";
            default -> entity.getQuark().toStringPoint(); // independent of `set separator`
        };
    }

    private static String container(Entity entity, Entity root) {
        Entity container = entity.getParentContainer();
        return container == null || container == root ? "/" : key(container);
    }

    private static void appendStereotype(StringBuilder s, Entity entity) {
        Stereotype stereotype = entity.getStereotype();
        if (stereotype != null) {
            List<String> labels = stereotype.getMultipleLabels();
            if (labels != null && !labels.isEmpty()) {
                s.append(" <<").append(String.join(", ", labels)).append(">>");
            }
        }
    }

    private static @Nullable String display(@Nullable Display display) {
        if (display == null || Display.isNull(display) || display.isWhite()) {
            return null;
        }
        List<String> lines = new ArrayList<>();
        for (CharSequence line : display.asList()) {
            lines.add(line.toString());
        }
        String s = String.join("\\n", lines).strip();
        return s.isEmpty() ? null : s;
    }

}
