package com.graphinout.reader.plantuml.pure;

import com.graphinout.foundation.pure.annotations.license.LicenseMIT;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One class diagram: its entities (in the order they were created), links, and the data of the diagram as a whole
 * (title, legend, skinparams, ... as {@code plantuml:*} keys). Names are resolved as by PlantUML (its
 * {@code CucaDiagram.quarkInContext}): in a tree of names split at the namespace separator.
 */
@LicenseMIT(dateRetrieved = PlantUmlMitLicense.DATE_RETRIEVED, licenseText = PlantUmlMitLicense.TEXT)
public final class PumlDiagram {

    /** A line PlantUML would not accept or that the parser does not know. */
    public static final class Problem {
        public final int line;
        public final String text;
        public final String message;

        Problem(int line, String text, String message) {
            this.line = line;
            this.text = text;
            this.message = message;
        }

        @Override
        public String toString() {
            return line + ": " + message + ": " + text;
        }
    }

    public final PumlEntity.Quark root = new PumlEntity.Quark(null, "");
    public final List<PumlEntity> entities = new ArrayList<>();
    public final List<PumlLink> links = new ArrayList<>();
    /** The diagram's own data: {@code plantuml:title}, {@code plantuml:legend}, {@code plantuml:skinparam}, ... */
    public final Map<String, String> data = new LinkedHashMap<>();
    public final List<Problem> problems = new ArrayList<>();

    /** The namespace separator; {@code null} after {@code set separator none}. */
    @Nullable String separator = ".";
    /** Every quark by its name: the first one and how many, as PlantUML's {@code Plasma} keeps them. */
    private final Map<String, PumlEntity.Quark> firstByName = new HashMap<>();
    private final Map<String, Integer> countByName = new HashMap<>();

    /** The group new entities go to: the innermost open package. */
    PumlEntity.Quark current = root;

    /** The {@code together} block entities are made in, if one is the innermost open block. */
    @Nullable String together;

    /** Append {@code value} to the diagram data {@code key}, on a new line if there is some already. */
    void addData(String key, String value) {
        String old = data.get(key);
        data.put(key, old == null ? value : old + "\n" + value);
    }

    void problem(PumlSource.Line line, String message) {
        problems.add(new Problem(line.number, line.text, message));
    }

    // --- names ---

    /** The direct child quark {@code name} of {@code parent}, made if needed. */
    PumlEntity.Quark directChild(PumlEntity.Quark parent, String name) {
        PumlEntity.Quark q = parent.children.get(name);
        if (q == null) {
            q = new PumlEntity.Quark(parent, name);
            parent.children.put(name, q);
            if (!firstByName.containsKey(name)) {
                firstByName.put(name, q);
            }
            Integer n = countByName.get(name);
            countByName.put(name, n == null ? 1 : n + 1);
        }
        return q;
    }

    /** The quark of {@code full} below {@code parent}, split at the separator (as PlantUML's {@code Quark.child}). */
    PumlEntity.Quark child(PumlEntity.Quark parent, String full) {
        if (separator == null) {
            return directChild(parent, full);
        }
        full = cleanSeparators(full);
        PumlEntity.Quark at = parent;
        while (true) {
            int i = full.indexOf(separator);
            if (i < 0) {
                return directChild(at, full);
            }
            at = directChild(at, full.substring(0, i));
            full = cleanSeparators(full.substring(i + separator.length()));
        }
    }

    private String cleanSeparators(String full) {
        String sep = separator;
        if (sep == null || sep.isEmpty()) {
            return full;
        }
        while (full.startsWith(sep)) {
            full = full.substring(sep.length());
        }
        while (full.endsWith(sep)) {
            full = full.substring(0, full.length() - sep.length());
        }
        return full;
    }

    /**
     * The quark a name means where it is written, as PlantUML's {@code quarkInContext}; {@code null} for a name PlantUML
     * rejects (it ends with the separator, has it twice, or goes through a class).
     *
     * @param reuseExistingChild a short name that names exactly one quark elsewhere means that one
     */
    PumlEntity.@Nullable Quark quarkInContext(boolean reuseExistingChild, String full) {
        String sep = separator;
        if (sep == null) {
            PumlEntity.Quark byName = firstByName.get(full);
            return byName != null ? byName : child(current, full);
        }
        if (full.endsWith(sep) || full.contains(sep + sep)) {
            return null;
        }
        if (full.startsWith(sep)) {
            return child(root, full.substring(sep.length()));
        }
        int x = full.indexOf(sep);
        if (x < 0) {
            Integer count = countByName.get(full);
            if (reuseExistingChild && count != null && count == 1) {
                PumlEntity.Quark byName = firstByName.get(full);
                if (byName != current) {
                    return byName;
                }
            }
            return child(current, full);
        }
        PumlEntity.Quark first = root.children.get(full.substring(0, x));
        if (first != null && first.entity != null && !first.entity.isPackage()) {
            return null; // "Not a package"
        }
        return first != null ? child(root, full) : child(current, full);
    }

    /** The leaf made or declared last: a {@code note left : ...} without {@code of} goes to it. */
    @Nullable PumlEntity lastEntity;

    /** The entity at {@code quark}, made with {@code kind} if there is none. */
    PumlEntity entityAt(PumlEntity.Quark quark, String kind) {
        if (quark.entity != null) {
            return quark.entity;
        }
        PumlEntity e = new PumlEntity(quark, kind);
        if (together != null) {
            e.data.put("plantuml:together", together); // an entity made before stays where it was
        }
        entities.add(e);
        if (!PumlEntity.PACKAGE.equals(kind)) {
            lastEntity = e;
        }
        if (isLikeClass(kind)) {
            phantomPackages(root);
        }
        return e;
    }

    /** The kinds after whose creation PlantUML turns name prefixes into packages ({@code LeafType.isLikeClass}). */
    static boolean isLikeClass(String kind) {
        return LIKE_CLASS.indexOf("," + kind + ",") >= 0;
    }

    private static final String LIKE_CLASS = ",ANNOTATION,ABSTRACT_CLASS,CLASS,INTERFACE,ENUM,ENTITY,PROTOCOL,STRUCT,EXCEPTION,METACLASS,STEREOTYPE,DATACLASS,RECORD,";

    /**
     * Every quark that holds no entity but has children becomes a package, as PlantUML's
     * {@code eventuallyBuildPhantomGroups}: {@code class a.b.C} makes packages {@code a} and {@code a.b}.
     */
    private void phantomPackages(PumlEntity.Quark at) {
        for (PumlEntity.Quark q : at.children.values()) {
            if (q.entity == null && !q.children.isEmpty()) {
                PumlEntity p = new PumlEntity(q, PumlEntity.PACKAGE);
                entities.add(p);
            }
            phantomPackages(q);
        }
    }

    /** All entities that are no package. */
    public List<PumlEntity> leafs() {
        List<PumlEntity> leafs = new ArrayList<>();
        for (PumlEntity e : entities) {
            if (!e.isPackage()) {
                leafs.add(e);
            }
        }
        return leafs;
    }

    /** All packages. */
    public List<PumlEntity> packages() {
        List<PumlEntity> packages = new ArrayList<>();
        for (PumlEntity e : entities) {
            if (e.isPackage()) {
                packages.add(e);
            }
        }
        return packages;
    }

}
