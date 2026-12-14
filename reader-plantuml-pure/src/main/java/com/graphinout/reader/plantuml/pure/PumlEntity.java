package com.graphinout.reader.plantuml.pure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Something with a name in a class diagram: a class (of any kind: interface, enum, map, note, ...) or a package (of any
 * kind: namespace, folder, frame, ...). Each sits at a {@link Quark}, which gives its name and its place.
 */
public final class PumlEntity {

    /** The kinds of a class-like entity, as PlantUML's {@code LeafType}. */
    public static final String CLASS = "CLASS";
    public static final String NOTE = "NOTE";
    public static final String MAP = "MAP";
    public static final String JSON = "JSON";
    public static final String OBJECT = "OBJECT";
    public static final String LOLLIPOP = "LOLLIPOP_FULL";
    public static final String ASSOCIATION_POINT = "POINT_FOR_ASSOCIATION";
    /** The kind of every package-like entity; its look is in {@link #packageStyle}. */
    public static final String PACKAGE = "PACKAGE";
    /** The notes on members of one side of an entity. */
    public static final String TIPS = "TIPS";
    /** {@code <> name}: the diamond of an n-ary association. */
    public static final String ASSOCIATION = "ASSOCIATION";

    public final Quark quark;
    /** {@link #CLASS}, {@code INTERFACE}, {@code ENUM}, ... or {@link #PACKAGE}. */
    public String kind;
    /** The name shown, when it differs from the name ({@code class "Shown" as Name}). */
    public @Nullable String display;
    public @Nullable String generic;
    public final List<String> stereotypes = new ArrayList<>();
    /** {@code $tag}s, without the {@code $}. */
    public final List<String> tags = new ArrayList<>();
    /** Visibility of the class itself ({@code -class Foo}): one of {@code - # ~ +}. */
    public @Nullable String visibility;
    public @Nullable String url;
    /** Presentation: background color, line color and style, as written ({@code #pink}, {@code ##[dashed]blue}). */
    public @Nullable String color;
    public @Nullable String lineColor;
    public @Nullable String lineStyle;
    /** A package's shape as PlantUML names it ({@code package}, {@code folder}, {@code frame}, ...), {@code namespace}, or {@code null}: the default. */
    public @Nullable String packageStyle;
    public final List<PumlMember> members = new ArrayList<>();
    /** A map's rows {@code key => value}; a linked row {@code key *-> X} has value {@code null}. */
    public final Map<String, String> mapRows = new LinkedHashMap<>();
    /** A json entity's body, as written. */
    public @Nullable String json;
    /** A note's text. */
    public @Nullable String text;
    /** Declared explicitly, rather than created by a link that names it. */
    public boolean declared;
    /** Presentation data that has no field of its own: {@code plantuml:*} keys. */
    public final Map<String, String> data = new LinkedHashMap<>();

    PumlEntity(Quark quark, String kind) {
        this.quark = quark;
        this.kind = kind;
        quark.entity = this;
    }

    public String name() {
        return quark.name;
    }

    /** The name with the names of the packages around it, joined by {@code .}: as PlantUML's quark. */
    public String key() {
        return quark.key();
    }

    public boolean isPackage() {
        return PACKAGE.equals(kind);
    }

    /** The package or class this entity is in; {@code null} at the top. */
    public @Nullable PumlEntity parent() {
        Quark q = quark.parent;
        while (q != null && q.entity == null && q.parent != null) {
            q = q.parent;
        }
        return q == null ? null : q.entity;
    }

    @Override
    public String toString() {
        return kind + " " + key();
    }

    /**
     * A name in the tree of names, as PlantUML's {@code Quark}: every name written with a separator makes a quark for
     * each of its parts, whether or not an entity is declared at it.
     */
    public static final class Quark {
        public final @Nullable Quark parent;
        public final String name;
        final Map<String, Quark> children = new LinkedHashMap<>();
        public @Nullable PumlEntity entity;

        Quark(@Nullable Quark parent, String name) {
            this.parent = parent;
            this.name = name;
        }

        public boolean isRoot() {
            return parent == null;
        }

        public String key() {
            if (parent == null) {
                return "";
            }
            String up = parent.key();
            return up.isEmpty() ? name : up + "." + name;
        }

        public @Nullable Quark childIfExists(String name) {
            return children.get(name);
        }

        @Override
        public String toString() {
            return key();
        }
    }

}
