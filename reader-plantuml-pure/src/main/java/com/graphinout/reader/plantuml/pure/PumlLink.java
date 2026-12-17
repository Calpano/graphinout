package com.graphinout.reader.plantuml.pure;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A relationship between two entities: {@code A "1" *-- "many" B : has >}. Each end has its entity and what is written
 * at it; the line between has its style. The decorations are PlantUML's {@code LinkDecor} names ({@code EXTENDS},
 * {@code COMPOSITION}, {@code ARROW}, ...), {@code NONE} for none.
 */
public final class PumlLink {

    /** One end of a link, as written at it. */
    public static final class End {
        public final PumlEntity entity;
        /** {@code Map::row} or {@code Class::member}: the part of the entity the link starts or ends at. */
        public @Nullable String port;
        /** The decoration at this end, as PlantUML's {@code LinkDecor}. */
        public String decoration = "NONE";
        /** The text in quotes next to this end: usually a cardinality ({@code "1..*"}). */
        public @Nullable String label;
        /** {@code /role}. */
        public @Nullable String role;
        /** {@code [key]}: a qualifier. */
        public @Nullable String qualifier;

        End(PumlEntity entity) {
            this.entity = entity;
        }

        @Override
        public String toString() {
            return entity.key() + (port == null ? "" : "::" + port) + (decoration.equals("NONE") ? "" : " " + decoration);
        }
    }

    /**
     * Data {@value}: the part a link plays at an association point ({@code (A, B) .. C}): {@code end1} and
     * {@code end2}, the halves of the link between A and B, and {@code class}, the link to C.
     */
    public static final String PART = "plantuml:association-part";

    public final End end1;
    public final End end2;
    /** {@code SOLID} ({@code -}), {@code DASHED} ({@code .}) or {@code BOLD} ({@code =}), from the arrow's body. */
    public String line = "SOLID";
    /** The options in the arrow's brackets, as written: {@code #red,dashed,thickness=2}. */
    public @Nullable String lineOptions;
    /** A layout hint: {@code left}, {@code right}, {@code up}, {@code down}. */
    public @Nullable String direction;
    /** The arrow's length, from the number of characters of its body (1 for {@code -}, 2 for {@code --}, ...). */
    public int length;
    /** The text after {@code :}, without a direction mark. */
    public @Nullable String label;
    /** A {@code <} or {@code >} at the start or end of the label: which way to read it. */
    public @Nullable String labelDirection;
    public @Nullable String stereotype;
    public @Nullable String color;
    public @Nullable String url;
    /** A note on the link ({@code note on link}). */
    public @Nullable String note;
    /** The note's side, if written: {@code left}, {@code right}, {@code top}, {@code bottom} (PlantUML's default). */
    public @Nullable String notePosition;
    /** The note's background color, as written ({@code #pink}). */
    public @Nullable String noteColor;
    /** Hidden: only for the layout. */
    public boolean hidden;
    /** Presentation data that has no field of its own: {@code plantuml:*} keys. */
    public final Map<String, String> data = new LinkedHashMap<>();

    PumlLink(End end1, End end2) {
        this.end1 = end1;
        this.end2 = end2;
    }

    @Override
    public String toString() {
        return "(" + end1 + ") " + line + " (" + end2 + ")" + (label == null ? "" : " : " + label);
    }

}
