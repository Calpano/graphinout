package com.graphinout.reader.plantuml.pure;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a PlantUML text into its diagrams and their lines, before any command is read:
 * <ul>
 *     <li>a diagram is what stands between {@code @startuml} and {@code @enduml}; text outside is ignored, as by
 *     PlantUML;</li>
 *     <li>{@code newpage} ends one diagram and starts the next;</li>
 *     <li>a line starting with {@code '} is a comment, and so is all between {@code /'} and {@code '/}, also within a
 *     line;</li>
 *     <li>a line ending with {@code \} continues on the next line;</li>
 *     <li>then the {@link PumlPreprocessor preprocessor} runs over each diagram, before it is split into pages.</li>
 * </ul>
 * Lines keep their 1-based line number in the text.
 */
public final class PumlSource {

    /**
     * A line of a diagram: the text, without the line break, and where it starts in the source. A line the
     * preprocessor could not take carries its problem, and is no command.
     */
    public static final class Line {
        public final int number;
        public final String text;
        public final @Nullable String problem;

        public Line(int number, String text) {
            this(number, text, null);
        }

        public Line(int number, String text, @Nullable String problem) {
            this.number = number;
            this.text = text;
            this.problem = problem;
        }

        /** The text without leading and trailing spaces or tabs. */
        public String trimmed() {
            return Texts.trim(text);
        }

        @Override
        public String toString() {
            return number + ": " + text;
        }
    }

    private PumlSource() {
    }

    /** The diagrams of {@code text}, each as its lines; each page ({@code newpage}) is a diagram of its own. */
    public static List<List<Line>> diagrams(String text) {
        List<List<Line>> pages = new ArrayList<>();
        for (List<Line> block : blocks(text)) {
            List<Line> lines = PumlPreprocessor.needed(block) ? PumlPreprocessor.process(block) : block;
            List<Line> page = new ArrayList<>();
            for (Line line : lines) {
                String trimmed = line.trimmed();
                if (line.problem == null && (trimmed.equals("newpage") || trimmed.startsWith("newpage "))) {
                    pages.add(page);
                    page = new ArrayList<>();
                } else {
                    page.add(line);
                }
            }
            pages.add(page);
        }
        return pages;
    }

    /** The {@code @startuml} blocks of {@code text}, each as its lines, before preprocessing. */
    static List<List<Line>> blocks(String text) {
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') {
            text = text.substring(1); // a byte order mark
        }
        // as PlantUML's ReadLineReader: an en dash is a dash (`A –> B`)
        text = text.replace('\u2013', '-');
        List<List<Line>> diagrams = new ArrayList<>();
        List<Line> current = null;
        boolean inBlockComment = false;
        StringBuilder continued = null;
        int continuedFrom = 0;
        int number = 0;
        for (String raw : Texts.lines(text)) {
            number++;
            String line = raw;
            // block comments /' ... '/, possibly several within one line
            StringBuilder kept = new StringBuilder();
            int i = 0;
            while (i < line.length()) {
                if (inBlockComment) {
                    int end = line.indexOf("'/", i);
                    if (end < 0) {
                        i = line.length();
                    } else {
                        inBlockComment = false;
                        i = end + 2;
                    }
                } else {
                    int start = line.indexOf("/'", i);
                    if (start < 0 || current == null) {
                        kept.append(line, i, line.length());
                        i = line.length();
                    } else {
                        kept.append(line, i, start);
                        inBlockComment = true;
                        i = start + 2;
                    }
                }
            }
            boolean hadBlockComment = kept.length() != line.length();
            line = kept.toString();
            if (hadBlockComment && Texts.trim(line).isEmpty()) {
                continue;
            }
            String trimmed = Texts.trim(line);

            if (current == null) {
                if (trimmed.startsWith("@startuml")) {
                    current = new ArrayList<>();
                }
                continue;
            }
            if (trimmed.startsWith("@enduml")) {
                if (continued != null) {
                    current.add(new Line(continuedFrom, continued.toString()));
                    continued = null;
                }
                diagrams.add(current);
                current = null;
                continue;
            }
            if (continued == null && trimmed.startsWith("'")) {
                continue; // a comment line
            }
            if (line.endsWith("\\") && !line.endsWith("\\\\")) {
                if (continued == null) {
                    continued = new StringBuilder();
                    continuedFrom = number;
                }
                continued.append(line, 0, line.length() - 1);
                continue;
            }
            if (continued != null) {
                continued.append(line);
                line = continued.toString();
                trimmed = Texts.trim(line);
                continued = null;
            } else {
                continuedFrom = number;
            }
            current.add(new Line(continuedFrom, line));
        }
        return diagrams;
    }

}
