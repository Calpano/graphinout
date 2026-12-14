package com.graphinout.reader.plantuml.pure;

import com.graphinout.foundation.pure.annotations.license.LicenseMIT;
import org.gwtproject.regexp.shared.MatchResult;
import org.gwtproject.regexp.shared.RegExp;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Regular expressions for the parser, via gwt-regexp: in the browser they run as JavaScript regular expressions, on the
 * JVM as {@code java.util.regex} patterns, from the same pattern string. So every pattern keeps to the syntax both
 * share:
 * <ul>
 *     <li>flags go to {@link #compile(String, String)}, never inline ({@code (?i)});</li>
 *     <li>anchored with {@code ^...$}: a match is searched anywhere in the string;</li>
 *     <li>numbered groups only;</li>
 *     <li>no {@code \p{..}} (JavaScript needs the {@code u} flag, which gwt-regexp does not offer), no {@code \s} (it
 *     differs), no possessive or atomic groups, no lookbehind, no {@code \A \z \Z \h \R};</li>
 *     <li>{@code [} and {@code ]} always escaped, also inside a character class (Java reads {@code [} there as a nested
 *     class);</li>
 *     <li>non-ASCII characters as {@code \}{@code uXXXX}.</li>
 * </ul>
 * Every pattern compiled here is recorded, so a test can check all of them ({@code ReDialectTest}).
 *
 * <p>The character classes follow PlantUML's {@code %s}, {@code %g} and {@code %pLN} (in its {@code Pattern2}).
 * Without Unicode classes, a letter is any ASCII letter or digit or any non-ASCII character that is not one of the
 * spaces, quotes or guillemets PlantUML gives a meaning.
 */
@LicenseMIT(dateRetrieved = PlantUmlMitLicense.DATE_RETRIEVED, licenseText = PlantUmlMitLicense.TEXT)
public final class Re {

    /** PlantUML's {@code %s}: a space, tab or non-breaking space. */
    public static final String SPACE = "[ \\t\\u00A0]";
    /** PlantUML's {@code %g}: a double quote, typographic or not (U+E121 is PlantUML's invisible quote). */
    public static final String QUOTE = "[\"\\u201C\\u201D\\uE121]";
    /** Anything but a {@link #QUOTE}. */
    public static final String NOT_QUOTE = "[^\"\\u201C\\u201D\\uE121]";
    /**
     * PlantUML's {@code %pLN} plus {@code _}, as the body of a character class: ASCII letters, digits, underscore and
     * any non-ASCII character but the non-breaking space and the typographic quotes.
     */
    public static final String LETTER_CLASS_BODY = "A-Za-z0-9_\\u0080-\\u009F\\u00A1-\\u2017\\u201A\\u201B\\u201E-\\uE120\\uE122-\\uFFFF";
    /** One letter, see {@link #LETTER_CLASS_BODY}. */
    public static final String LETTER = "[" + LETTER_CLASS_BODY + "]";

    private static final List<String> PATTERNS = new ArrayList<>();

    private Re() {
    }

    /** Compile a pattern without flags. */
    public static RegExp compile(String pattern) {
        return compile(pattern, "");
    }

    /**
     * Compile a pattern.
     *
     * @param flags {@code i} to ignore case, {@code m} for multi-line, {@code g} for global; never inline in the pattern
     */
    public static RegExp compile(String pattern, String flags) {
        synchronized (PATTERNS) {
            PATTERNS.add(pattern);
        }
        return RegExp.compile(pattern, flags);
    }

    /** The groups of a match of {@code re} in {@code s}, group 0 first; {@code null} if it does not match. */
    public static String @Nullable [] match(RegExp re, String s) {
        MatchResult m = re.exec(s);
        if (m == null) {
            return null;
        }
        String[] groups = new String[m.getGroupCount()];
        for (int i = 0; i < groups.length; i++) {
            groups[i] = m.getGroup(i);
        }
        return groups;
    }

    /** Every pattern compiled so far, for the dialect check. */
    public static List<String> compiledPatterns() {
        synchronized (PATTERNS) {
            return Collections.unmodifiableList(new ArrayList<>(PATTERNS));
        }
    }

}
