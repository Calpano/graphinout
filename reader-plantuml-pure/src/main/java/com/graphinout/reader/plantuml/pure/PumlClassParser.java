package com.graphinout.reader.plantuml.pure;

import com.graphinout.foundation.pure.annotations.license.LicenseMIT;
import org.gwtproject.regexp.shared.RegExp;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads the lines of one PlantUML class diagram into a {@link PumlDiagram}. Line by line, each line is offered to the
 * commands in the order PlantUML tries them (its {@code ClassDiagramFactory}); a command may take further lines, up to
 * the end of its block. The patterns are PlantUML's, rewritten in the syntax Java and JavaScript share (see
 * {@link Re}).
 */
@LicenseMIT(dateRetrieved = PlantUmlMitLicense.DATE_RETRIEVED, licenseText = PlantUmlMitLicense.TEXT)
public final class PumlClassParser {

    // --- pattern parts, after PlantUML's (see Re for %s, %g, %pLN) ---

    private static final String S0 = Re.SPACE + "*";
    private static final String S1 = Re.SPACE + "+";
    private static final String G = Re.QUOTE;
    private static final String NG = Re.NOT_QUOTE;
    private static final String L = Re.LETTER_CLASS_BODY;
    /** {@code [^%s{}%g<>]+}: a class's name as written. */
    private static final String CODE = "[^ \\t\\u00A0{}\"\\u201C\\u201D\\uE121<>]+";
    /** {@code [%pLN_.]+} */
    private static final String CODE_DOTTED = "[" + L + ".]+";
    /** A generic's text, with up to 4 levels of nested {@code <..>} (PlantUML's {@code GenericRegexProducer}). */
    private static final String GENERIC = genericPattern();
    /** {@code <<a>> <<b>>}: lazily, so that what follows can still match. */
    private static final String STEREO = "(\\<\\<.+?\\>\\>)";
    /** {@code $tag $tag}. */
    private static final String TAGS = "((?:\\$[^ \\t\\u00A0{}\"\\u201C\\u201D\\uE121<>$]+)(?:" + S1
            + "\\$[^ \\t\\u00A0{}\"\\u201C\\u201D\\uE121<>$]+)*)";
    /** {@code [[url]]}, {@code [[url{tooltip} label]]}. */
    private static final String URL = "(\\[\\[(?:[^\\]]|\\][^\\]])*\\]\\])";
    /** A color: {@code #pink}, {@code #pink;line:red;text:blue}, {@code #red\blue} (PlantUML's {@code ColorParser}). */
    private static final String COLOR = "(#(?:\\w+[-\\\\|/]?\\w+;)?(?:(?:text|back|header|line|line\\.dashed|line\\.dotted|line\\.bold|shadowing)(?::\\w+[-\\\\|/]?\\w+)?(?:;|(?![\\w;:.])))+|#\\w+[-\\\\|/]?\\w+|#\\w+)";
    private static final String LINE_STYLE_KEYS = "dotted|dashed|plain|bold|hidden|norank|single|node|nonode|thickness=\\d+";
    private static final String LINE_STYLE = "(?:#\\w+|" + LINE_STYLE_KEYS + ")(?:,#\\w+|," + LINE_STYLE_KEYS.replace("|", "|,") + ")*";
    private static final String KINDS = "(interface|enum|annotation|abstract" + S1 + "class|static" + S1
            + "class|abstract|class|entity|circle|diamond|protocol|struct|exception|metaclass|stereotype|dataclass|record|map)";

    /** Separators inside a link's end name ({@code a.b}, {@code a::b}, {@code a\\b}). */
    private static final String SEP = "(?:[^" + L + " \\t\\u00A0$#:{}<>\"\\u201C\\u201D\\uE121]|\\\\\\\\|::)";
    private static final String CLASS_ID = "(" + SEP + "?[" + L + "$]+(?:" + SEP + "[" + L + "$]+)*|" + G + NG + "+" + G + ")";
    private static final String SINGLE2 = "(?:" + SEP + "?[" + L + "]+(?:" + SEP + "[" + L + "]+)*|" + G + SEP + "?[" + L
            + "]+(?:" + SEP + "[" + L + "]+)*" + G + ")";
    private static final String COUPLE = "(\\(" + S0 + "(" + SINGLE2 + ")" + S0 + "," + S0 + "(" + SINGLE2 + ")" + S0 + "\\))";

    /** Link decorations at the first end, as written, longest first (PlantUML's {@code LinkDecor.DECORS1}). */
    private static final String[][] DECORS1 = {
            {"<||", "REDEFINES"}, {"<|:", "DEFINEDBY"}, {"<|", "EXTENDS"}, {"}o", "CIRCLE_CROWFOOT"},
            {"|o", "CIRCLE_LINE"}, {"||", "DOUBLE_LINE"}, {"}|", "LINE_CROWFOOT"}, {"<<", "ARROW_TRIANGLE"},
            {"<_", "ARROW"}, {"0)", "CIRCLE_CONNECT"}, {"^", "EXTENDS"}, {"*", "COMPOSITION"}, {"o", "AGGREGATION"},
            {"x", "NOT_NAVIGABLE"}, {"}", "CROWFOOT"}, {"<", "ARROW"}, {"0", "CIRCLE"}, {"@", "CIRCLE_FILL"},
            {")", "PARENTHESIS"}, {"#", "SQUARE"}, {"+", "PLUS"}};
    /** ... and at the second end ({@code DECORS2}). */
    private static final String[][] DECORS2 = {
            {"||>", "REDEFINES"}, {":|>", "DEFINEDBY"}, {"|>", "EXTENDS"}, {"o{", "CIRCLE_CROWFOOT"},
            {"o|", "CIRCLE_LINE"}, {"||", "DOUBLE_LINE"}, {"|{", "LINE_CROWFOOT"}, {">>", "ARROW_TRIANGLE"},
            {"_>", "ARROW"}, {"(0", "CIRCLE_CONNECT"}, {"\\\\", "HALF_ARROW_UP"}, {"//", "HALF_ARROW_DOWN"},
            {"^", "EXTENDS"}, {"*", "COMPOSITION"}, {"o", "AGGREGATION"}, {"x", "NOT_NAVIGABLE"},
            {"{", "CROWFOOT"}, {">", "ARROW"}, {"0", "CIRCLE"}, {"@", "CIRCLE_FILL"}, {"(", "PARENTHESIS"},
            {"#", "SQUARE"}, {"+", "PLUS"}};

    // --- commands ---

    private static final Rx.Compiled FOOTBOX = new Rx().add("(?:hide|show)?" + S0 + "footbox").end("i");
    private static final Rx.Compiled RANKDIR = new Rx().group("DIR", "(left" + S1 + "to" + S1 + "right|top" + S1 + "to" + S1
            + "bottom)").add(S1 + "direction").end("i");
    private static final Rx.Compiled SCALE = new Rx().add("scale" + S1).group("VALUE", "(.+)").end("i");
    private static final Rx.Compiled HIDE_SHOW = new Rx().group("WHAT", "(hide|show|remove|restore)(?:-class)?").add(S1).group("ARG", "(.+)").end("i");
    /** PlantUML's {@code CommandHideShow2} and {@code CommandRemoveRestore}: before the classes, so one word only. */
    private static final Rx.Compiled HIDE_SHOW_EARLY = new Rx().group("WHAT", "(hide|show)(?:-class)?").add(S1)
            .group("ARG", "([^ \\t\\u00A0]+|\\<\\<.*\\>\\>)").end("i");
    private static final Rx.Compiled REMOVE_RESTORE = new Rx().group("WHAT", "(remove|restore)").add(S1).group("ARG", "(.+)").end("i");
    private static final Rx.Compiled ALLOW_MIXING = new Rx().add("allow_?mixing").end("i");
    private static final Rx.Compiled SET_SEPARATOR = new Rx().add("set" + S1 + "(?:namespace)?separator" + S1)
            .group("SEP", "([^ \\t\\u00A0]+)").end("i");
    private static final Rx.Compiled LAYOUT_NEWLINE = new Rx().add("\\|\\|\\|").end();
    private static final Rx.Compiled TITLE = new Rx().add("title" + S0 + "(?::" + S0 + ")?").group("TEXT", "(.*[^ \\t\\u00A0].*)").end("i");
    private static final Rx.Compiled TITLE_START = new Rx().add("title").end("i");
    private static final Rx.Compiled TITLE_END = new Rx().add(S0 + "end" + S0 + "title" + S0).end("i");
    private static final Rx.Compiled CAPTION = new Rx().add("caption" + S0 + "(?::" + S0 + ")?").group("TEXT", "(.*[^ \\t\\u00A0].*)").end("i");
    /** PlantUML's single-line {@code CommandHeader} and {@code CommandFooter}. */
    private static final Rx.Compiled HEADER_FOOTER = new Rx().group("ALIGN", "(left|right|center)?").add(S0)
            .group("WHAT", "(header|footer)").add("(?:" + S0 + ":" + S0 + "|" + S1 + ")(?:" + G).group("TEXT1", "(.*)")
            .add(G + "|").group("TEXT2", "(.*[" + L + ".].*)").add(")").end("i");
    private static final Rx.Compiled HEADER_FOOTER_START = new Rx().group("ALIGN", "(left|right|center)?").add(S0)
            .group("WHAT", "(header|footer)").end("i");
    private static final Rx.Compiled LEGEND_START = new Rx().add("legend(?:" + S1).group("VALIGN", "(top|bottom)")
            .add(")?(?:" + S1).group("ALIGN", "(left|right|center)").add(")?").end("i");
    private static final Rx.Compiled LEGEND_END = new Rx().add(S0 + "end" + S0 + "legend" + S0).end("i");
    private static final Rx.Compiled SKINPARAM = new Rx().add("skinparam" + S1).group("KEY", "([^ \\t\\u00A0{]+)").add(S1)
            .group("VALUE", "(.+)").end("i");
    /** PlantUML's {@code CommandSkinParamMultilines}: the key may carry a stereotype ({@code class<< (T,#FFAAAA) >>}). */
    private static final Rx.Compiled SKINPARAM_START = new Rx().add("skinparam" + S0)
            .group("KEY", "(" + S1 + "[A-Za-z0-9_.]*(?:\\<\\<.*\\>\\>)?[A-Za-z0-9_.]*)?").add(S0 + "\\{").end("i");
    private static final Rx.Compiled SKIN = new Rx().add("skin" + S1).group("NAME", "([^ \\t\\u00A0]+)").end("i");
    private static final Rx.Compiled STYLE_START = new Rx().add("\\<style\\>").end("i");
    private static final Rx.Compiled STYLE_END = new Rx().add(S0 + "\\</style\\>" + S0).end("i");
    /** PlantUML's single-line {@code <style>...</style>} ({@code CommandStyleSingleLineCSS}). */
    private static final Rx.Compiled STYLE_LINE = new Rx().add("\\<style\\>").group("STYLE", "([-#.\\w \\t\\u00A0;:{}]+)")
            .add("\\</style\\>").end("i");
    /** {@code <style file=...>}: PlantUML reads the file; we never do ({@code CommandStyleImport}). */
    private static final Rx.Compiled STYLE_IMPORT = new Rx().add("\\<style" + S1 + "\\w+" + S0 + "=" + S0 + "['\"\\u201C\\u201D\\uE121]?")
            .group("PATH", "([^'\"\\u201C\\u201D\\uE121]*)").add("['\"\\u201C\\u201D\\uE121]?" + S0 + "\\>").end("i");
    private static final Rx.Compiled MINWIDTH = new Rx().add("minwidth" + S1).group("VALUE", "(\\d+)").end("i");
    private static final Rx.Compiled ROTATE = new Rx().add("rotate").end("i");
    private static final Rx.Compiled PAGE = new Rx().add("page" + S0).group("NB1", "(\\d+)").add(S0 + "x*" + S0).group("NB2", "(\\d+)").end("i");
    private static final Rx.Compiled MAINFRAME = new Rx().add("mainframe(?:" + S0 + ":" + S0 + "|" + S1 + ")")
            .group("LABEL", "(.*[" + L + ".].*)").end("i");
    /** PlantUML's single-line {@code CommandLegend}. */
    private static final Rx.Compiled LEGEND = new Rx().add("legend(?:" + S0 + ":" + S0 + "|" + S1 + ")(?:" + G).group("LEGEND1", "(.*)")
            .add(G + "|").group("LEGEND2", "(.*[" + L + ".].*)").add(")").end("i");
    private static final Rx.Compiled CAPTION_START = new Rx().add("caption").end("i");
    private static final Rx.Compiled CAPTION_END = new Rx().add(S0 + "end" + S0 + "caption" + S0).end("i");
    /** {@code sprite $name [16x16/16] {}: a picture, written in the lines up to {@code end sprite} or {@code }}. */
    private static final Rx.Compiled SPRITE_BLOCK = new Rx().add("sprite" + S1 + "\\$?").group("NAME", "([-." + L + "]+)").add(S0)
            .group("DIM", "(\\[\\d+x\\d+/(?:\\d+z?|color)\\])?").add(S0 + "\\{").end("i");
    private static final Rx.Compiled SPRITE_END = new Rx().add(S0 + "(?:end" + S0 + "sprite|\\})" + S0).end("i");
    private static final Rx.Compiled SPRITE_SVG_START = new Rx().add("sprite" + S1 + "\\$?").group("NAME", "([-" + L + "]+)").add(S1)
            .group("SVG", "(\\<svg(?![A-Za-z0-9_]).*)").end("i");
    private static final Rx.Compiled SPRITE_SVG_END = new Rx().add(".*\\</svg\\>").end("i");
    /** The single-line sprites: encoded, png, svg, from the standard library, or a file (never read). */
    private static final Rx.Compiled SPRITE_LINE = new Rx().add("sprite" + S1 + "\\$?").group("NAME", "([-." + L + "]+)").add(S0)
            .group("VALUE", "(.+)").end("i");
    private static final Rx.Compiled SPRITE_INLINE = new Rx().add("(?:\\[\\d+x\\d+/(?:\\d+z|color)\\]" + S1 + ")?[-_A-Za-z0-9]+|data:image/png;(?:base64|md5),.+|\\<svg.*\\</svg\\>|#[^#]+#.+|:[^:]+:.+").end("i");

    /** PlantUML's {@code CommandConstraintOnLinks}: a constraint between the last two links. */
    private static final Rx.Compiled CONSTRAINT = new Rx().add("constraint" + S0 + "on" + S1 + "links" + S0 + "(?:")
            .group("COLOR", COLOR).add(")?" + S0 + ":" + S0).group("NOTE", "(.*)").end("i");
    private static final Rx.Compiled BLOCK_END = new Rx().add(S0 + "\\}" + S0).end();

    private static final Rx.Compiled CLASS = classPattern(false);
    private static final Rx.Compiled CLASS_BLOCK = classPattern(true);
    /** PlantUML's {@code CommandCreateEntityObject} and its multi-line form. */
    private static final Rx.Compiled OBJECT = nameAndCode(new Rx().add("object" + S1)).add(S0 + "(?:").group("STEREO", STEREO)
            .add(")?" + S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0)
            .group("BLOCK", "(\\{)?").end("i");
    private static final Rx.Compiled MAP = new Rx().add("map" + S1 + "(?:" + G).group("DISPLAY", "(" + NG + "+)")
            .add(G + S1 + "as" + S1 + ")?").group("NAME", "(" + CODE_DOTTED + ")").add(S0 + "(?:").group("STEREO", STEREO)
            .add(")?" + S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0 + "\\{").end("i");
    private static final Rx.Compiled JSON = nameAndCode(new Rx().add("json" + S1)).add(S0 + "(?:" + STEREO + ")?" + S0
            + "(?:" + URL + ")?" + S0).group("REST", "(\\{.*|\\[.*|true|false|null|-?\\d+|\".*\")").end("i");
    /** PlantUML's {@code CommandPackage}. */
    private static final Rx.Compiled PACKAGE = new Rx().group("VISIBILITY", "([-#+~])?").add(S0 + "package" + S1 + "(?:")
            .group("CODE1", "([" + L + ".$]*|" + G + NG + "+" + G + ")")
            .add("(?:" + S1 + "as" + S1).group("DISPLAY1", "(" + G + NG + "+" + G + ")").add(")?|")
            .group("DISPLAY2", "(" + G + NG + "+" + G + ")").add(S1 + "as" + S1).group("CODE2", "([" + L + ".]+)").add(")" + S0)
            .group("TAGS1", "(" + TAGS + ")?").add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0).group("TAGS2", "(" + TAGS + ")?")
            .add(S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0)
            .group("BLOCK", "(\\{" + S0 + "(?:\\})?)").end("i");
    private static final Rx.Compiled NAMESPACE = new Rx().add("namespace" + S1 + "(?:" + G).group("DISPLAY", "(" + NG + "+)")
            .add(G + S1 + "as" + S1 + ")?").group("NAME", "([^ \\t\\u00A0{}]+)").add(S0 + "(?:").group("STEREO", STEREO)
            .add(")?" + S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0)
            .group("BLOCK", "(\\{" + S0 + "(?:\\})?)?").end("i");
    /** The shapes PlantUML knows by name ({@code USymbols}), lower case. */
    private static final java.util.Set<String> USYMBOLS = new java.util.HashSet<>(java.util.Arrays.asList("action",
            "actor_awesome", "actor_hollow", "actor_stickman", "actor_stickman_business", "agent", "archimate",
            "artifact", "boundary", "card", "cloud", "collections", "component_rectangle", "component1", "component2",
            "control", "database", "entity_domain", "file", "folder", "frame", "group", "hexagon", "interface", "label",
            "node", "package", "partition", "person", "process", "queue", "rectangle", "stack", "storage", "usecase",
            "usecase_business"));

    /** PlantUML's {@code CommandPackageWithUSymbol}. */
    private static final Rx.Compiled PACKAGE_SYMBOL = new Rx()
            .group("SYMBOL", "(package|rectangle|hexagon|node|artifact|folder|file|frame|cloud|action|process|database|storage|component|card|queue|stack)")
            .add(S1 + "(?:")
            .group("DISPLAY1", "(" + G + ".+?" + G + ")").add("(?:" + S1).group("STEREOTYPE1", "(\\<\\<.+\\>\\>)").add(")?" + S0 + "as" + S1)
            .group("CODE1", "([^# \\t\\u00A0{}]+)").add("|")
            .group("CODE2", "([^# \\t\\u00A0{}\"\\u201C\\u201D\\uE121]+)").add("(?:" + S1).group("STEREOTYPE2", "(\\<\\<.+\\>\\>)")
            .add(")?" + S0 + "as" + S1).group("DISPLAY2", "(" + G + ".+?" + G + ")").add("|")
            .group("DISPLAY3", "([^# \\t\\u00A0{}\"\\u201C\\u201D\\uE121]+)").add("(?:" + S1).group("STEREOTYPE3", "(\\<\\<.+\\>\\>)")
            .add(")?" + S0 + "as" + S1).group("CODE3", "([^# \\t\\u00A0{}\"\\u201C\\u201D\\uE121]+)").add("|")
            .group("CODE8", "(" + G + NG + "+" + G + ")").add("|").group("CODE9", "([^# \\t\\u00A0{}\"\\u201C\\u201D\\uE121]*)")
            .add(")" + S0).group("TAGS1", "(" + TAGS + ")?").add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0)
            .group("TAGS2", "(" + TAGS + ")?").add(S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR)
            .add(")?" + S0).group("BLOCK", "(\\{" + S0 + "(?:\\})?)").end("i");
    private static final Rx.Compiled TOGETHER = new Rx().add("together" + S0 + "\\{").end("i");
    private static final Rx.Compiled NOTE_AS = new Rx().add("note" + S1 + "as" + S1).group("CODE", "(" + CODE_DOTTED + ")")
            .add(S0 + "(?:" + STEREO + ")?" + S0 + "(?:").group("COLOR", COLOR).add(")?").end("i");
    private static final Rx.Compiled NOTE_QUOTED_AS = new Rx().add("note" + S1 + G).group("TEXT", "(" + NG + "+)").add(G + S1
            + "as" + S1).group("CODE", "(" + CODE_DOTTED + ")").add(S0 + "(?:" + STEREO + ")?" + S0 + "(?:").group("COLOR", COLOR).add(")?").end("i");
    private static final Rx.Compiled NOTE_END = new Rx().add(S0 + "end" + Re.SPACE + "?note").end("i");
    private static final Rx.Compiled BRACE_END = new Rx().add("\\}").end();
    /** {@code note left of A::member}: always multi-line (PlantUML's {@code CommandFactoryTipOnEntity}). */
    private static final Rx.Compiled TIP_ON = new Rx().add("note" + S1).group("POS", "(right|left)").add(S1 + "of" + S1)
            .group("ENTITY", "([^ \\t\\u00A0{}\"\\u201C\\u201D\\uE121<>:]+|" + G + NG + "+" + G + ")").add("::")
            .group("MEMBER", "(" + G + NG + "+" + G + "|[^ \\t\\u00A0]+)").add(S0).group("TAGS1", "(" + TAGS + ")?")
            .add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0).group("TAGS2", "(" + TAGS + ")?").add(S0 + "(?:").group("COLOR", COLOR)
            .add(")?" + S0 + "(?:" + URL + ")?" + S0).group("BRACE", "(\\{)?").end("i");
    private static final Rx.Compiled NOTE_ON = new Rx().add("note" + S1).group("POS", "(right|left|top|bottom)")
            .add("(?:" + S1 + "of" + S1).group("ENTITY", "(" + CODE + "|" + G + NG + "+" + G + ")")
            .add(")?" + S0).group("TAGS1", "(" + TAGS + ")?").add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0).group("TAGS2", "(" + TAGS + ")?")
            .add(S0 + "(?:").group("COLOR", COLOR).add(")?" + S0 + "(?:").group("URL", URL)
            .add(")?" + S0 + "(?:").group("SINGLE", "(:" + S0 + ".*)").add("|").group("BRACE", "(\\{)").add(")?").end("i");
    private static final Rx.Compiled NOTE_ON_LINK = new Rx().add("note" + S1 + "(?:").group("POS", "(right|left|top|bottom)")
            .add(S1 + ")?(?:on|of)" + S1 + "link" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0 + "(?:").group("SINGLE", "(:" + S0 + ".*)").add(")?").end("i");
    private static final Rx.Compiled ADD_MEMBER = new Rx().group("NAME", "([" + L + ".]+|" + G + NG + "+" + G + ")")
            .add(S1 + ":" + S1).group("DATA", "(.*)").end();
    private static final Rx.Compiled STEREOTYPE = new Rx().group("NAME", "([" + L + ".]+|" + G + NG + "+" + G + ")")
            .add(S0).group("STEREO", STEREO).end();
    private static final Rx.Compiled URL_OF = new Rx().add("url" + S0 + "(?:of|for)?" + S1).group("CODE", "([" + L + ".]+|" + G + NG + "+" + G + ")")
            .add(S1 + "(?:is)?" + S0).group("URL", URL).end("i");
    private static final Rx.Compiled DIAMOND = new Rx().add("\\<\\>" + S0).group("CODE", "(" + CODE_DOTTED + ")").end();
    private static final Rx.Compiled PARENTHESIS = new Rx().add("\\(\\)" + S1).group("NAME", "(" + G + NG + "+" + G + "|[^ \\t\\u00A0#]+)")
            .add("(?:" + S1 + "as" + S1).group("CODE", "(" + G + NG + "+" + G + "|[^ \\t\\u00A0#]+)").add(")?" + S0 + "(?:")
            .group("STEREO", STEREO).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?").end();
    /** The kinds of element PlantUML's description diagrams have ({@code CommandCreateElementFull.ALL_TYPES}). */
    private static final String ALL_ELEMENT_TYPES = "person|artifact|actor/|actor|folder|card|file|package|rectangle|hexagon|label|node|frame|cloud|action|process|database|queue|stack|storage|agent|usecase/|usecase|component|boundary|control|entity|interface|circle|collections|port|portin|portout";
    /** {@code CommandCreateElementFull.CODE_CORE}: a name, or a name written as the shape of its element. */
    private static final String ELEMENT_CODE = "[" + L + ".]+|\\(\\)" + S0 + "[" + L + ".]+|\\(\\)" + S0 + G + NG + "+" + G
            + "|:[^:]+:/?|\\([^()]+\\)/?|\\[[^\\[\\]]+\\]";
    private static final String ELEMENT_DISPLAY = G + ".+?" + G + "|:[^:]+:/?|\\([^()]+\\)/?|\\[[^\\[\\]]+\\]";
    /**
     * PlantUML's {@code CommandCreateElementFull2}: an element of a description diagram ({@code actor Bob}), after
     * {@code allowmixing}, or anywhere with the prefix {@code mix_}.
     */
    private static final Rx.Compiled ELEMENT = new Rx().group("MIX", "(mix_)?").group("SYMBOL", "(state|" + ALL_ELEMENT_TYPES + ")").add(S1 + "(?:")
            .group("CODE1", "(" + ELEMENT_CODE + "|" + G + ".+?" + G + ")").add("|").group("DISPLAY2", "(" + ELEMENT_DISPLAY + ")")
            .add(S0 + "(?:").group("STEREO2", STEREO).add(")?" + S0 + "as" + S1).group("CODE2", "(" + ELEMENT_CODE + ")").add(")" + S0)
            .group("TAGS1", "(" + TAGS + ")?").add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0).group("TAGS2", "(" + TAGS + ")?")
            .add(S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR).add(")?").end("i");

    /**
     * PlantUML's {@code CommandCreateElementMultilines}: an element whose description spans lines, up to a line that
     * ends with a quote ({@code type 0}: {@code interface x as "...}) or a bracket ({@code type 1}: {@code artifact x [}).
     */
    private static Rx.Compiled elementMultilines(boolean bracket) {
        Rx rx = new Rx().group("TYPE", "(" + ALL_ELEMENT_TYPES + ")").add(S1).group("CODE", "([" + L + ".]+)").add(S0 + "(?:")
                .group("STEREO", STEREO).add(")?" + S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:")
                .group("COLOR", COLOR).add(")?" + S0);
        if (bracket) {
            rx.add("\\[").group("DESC", "(.*)");
        } else {
            rx.add("as" + S0 + G).group("DESC", "(" + NG + "*)");
        }
        return rx.end("i");
    }

    private static final Rx.Compiled ELEMENT_MULTILINES0 = elementMultilines(false);
    private static final Rx.Compiled ELEMENT_MULTILINES1 = elementMultilines(true);
    private static final Rx.Compiled ELEMENT_END0 = new Rx().group("LAST", "(.*)").add(G).end();
    private static final Rx.Compiled ELEMENT_END1 = new Rx().group("LAST", "([^\\[\\]]*)").add("\\]").end();

    private static final Rx.Compiled LOLLIPOP = new Rx().add("(?:@[\\d.]+" + S1 + ")?").group("ENT1", CLASS_ID).add(S0 + "(?:" + G)
            .group("LABEL1", "(" + NG + "+)").add(G + ")?" + S0 + "(?:").group("LOL_THEN_ENT", "([()]\\)[-=.]+)").add("|")
            .group("ENT_THEN_LOL", "([-=.]+\\([()])").add(")" + S0 + "(?:" + G).group("LABEL2", "(" + NG + "+)").add(G + ")?" + S0)
            .group("ENT2", CLASS_ID).add(S0 + "(?::" + S0).group("LABEL", "(.+)").add(")?").end();
    private static final Rx.Compiled LINK = linkPattern();
    /** The start of a command whose following lines are text: no `{` is moved up to it. */
    private static final RegExp TEXT_BLOCK_START = Re.compile("^(?:note|legend|title|header|footer|caption)\\b", "i");
    private static final Rx.Compiled PRAGMA = new Rx().add("!pragma" + S1).group("NAME", "([A-Za-z_][A-Za-z_0-9]*)")
            .add("(?:" + S1).group("VALUE", "(.*?)").add(")?" + S0).end();
    private static final Rx.Compiled THEME = new Rx().add("!theme" + S1).group("NAME", "([^ \\t\\u00A0]+?)")
            .add("(?:" + S1 + "from" + S1).group("FROM", "(.+?)").add(")?" + S0).end();
    private static final Rx.Compiled OPTION = new Rx().add("!option" + S1).group("NAME", "([A-Za-z_$][A-Za-z_0-9]*)")
            .add("(?:" + S1).group("VALUE", "(.*?)").add(")?" + S0).end();
    private static final Rx.Compiled ASSUME = new Rx().add("!assume" + S1 + "transparent" + S1)
            .group("TYPE", "(dark|light)").end();

    private PumlClassParser() {
    }

    /** Read one diagram's lines. */
    public static PumlDiagram parse(List<PumlSource.Line> lines) {
        PumlDiagram d = new PumlDiagram();
        new Run(d, lines).run();
        return d;
    }

    // --- pattern builders ---

    private static String genericPattern() {
        String part = "\\>)*";
        String level = "(?:[^\\<\\>/]|\\<" + part;
        for (int i = 0; i < 4; i++) {
            level = "(?:[^\\<\\>/]|\\<" + level + part;
        }
        return "[^\\<\\>/]" + level;
    }

    /** The name and display of a class (PlantUML's {@code nameAndCodeForClassWithGeneric}): groups DISPLAY, CODE. */
    private static String nameAndCodeWithGeneric(Rx rx) {
        rx.add("(?:" + G).group("DISPLAY1", "(.+?)").add("(?:\\<").group("DISPLAY1_GENERIC", "(" + GENERIC + ")").add("\\>)?").add(G + S1 + "as" + S1)
                .group("CODE1", "(" + CODE + ")")
                .add("|").group("CODE2", "(" + CODE + ")").add(S1 + "as" + S1 + G).group("DISPLAY2", "(.+?)")
                .add("(?:\\<").group("DISPLAY2_GENERIC", "(" + GENERIC + ")").add("\\>)?").add(G)
                .add("|").group("CODE3", "(" + CODE + ")").add("|" + G).group("CODE4", "(" + NG + "+)").add(G + ")");
        return "";
    }

    /** PlantUML's {@code nameAndCode}: groups DISPLAY1/CODE1, CODE2/DISPLAY2, CODE3, CODE4 (quoted). */
    private static Rx nameAndCode(Rx rx) {
        return rx.add("(?:" + G).group("DISPLAY1", "(" + NG + "*)").add(G + S1 + "as" + S1).group("CODE1", "(" + CODE + ")")
                .add("|").group("CODE2", "(" + CODE + ")").add(S1 + "as" + S1 + G).group("DISPLAY2", "(" + NG + "*)")
                .add(G + "|").group("CODE3", "(" + CODE + ")").add("|" + G).group("CODE4", "(" + NG + "+)").add(G + ")");
    }

    /** The names after {@code extends}/{@code implements} (PlantUML's {@code CommandCreateClassMultilines.CODES}). */
    private static final String EXTENDS_CODE = SEP + "?[" + L + "$]+(?:" + SEP + "[" + L + "$]+)*";
    private static final String EXTENDS_CODES = EXTENDS_CODE + "(?:[ \\t]*,[ \\t]*" + EXTENDS_CODE + ")*";
    /** The kinds a class block may have: no {@code circle}, {@code diamond}, {@code map}. */
    private static final String BLOCK_KINDS = "(interface|enum|annotation|abstract" + S1 + "class|static" + S1
            + "class|abstract|class|entity|protocol|struct|exception|metaclass|stereotype|dataclass|record)";

    private static Rx.Compiled classPattern(boolean block) {
        Rx rx = new Rx();
        rx.group("VISIBILITY", "([-#~+])?").add(S0).group("TYPE", block ? BLOCK_KINDS : KINDS).add(S1);
        nameAndCodeWithGeneric(rx);
        rx.add("(?:" + S0 + "\\<").group("GENERIC", "(" + GENERIC + ")").add("\\>)?").add(S0)
                .group("TAGS1", "(" + TAGS + ")?").add(S0 + "(?:").group("STEREO", STEREO).add(")?" + S0)
                .group("TAGS2", "(" + TAGS + ")?").add(S0 + "(?:").group("URL", URL).add(")?" + S0 + "(?:").group("COLOR", COLOR)
                .add(")?" + S0 + "(?:##(?:\\[").group("LINESTYLE", "(dotted|dashed|bold)").add("\\])?").group("LINECOLOR", "(\\w+)?")
                .add(")?(?:" + S1).group("EXTENDS_KW", "(extends)").add(S1).group("EXTENDS", "(" + EXTENDS_CODES + "|" + G + NG + "+" + G + ")")
                .add((block ? "(?:" + S0 + "\\<" + GENERIC + "\\>)?" : "") + ")?(?:" + S1).group("IMPLEMENTS_KW", "(implements)").add(S1)
                .group("IMPLEMENTS", "(" + EXTENDS_CODES + "|" + G + NG + "+" + G + ")").add((block ? "(?:" + S0 + "\\<" + GENERIC + "\\>)?" : "") + ")?");
        if (block) {
            rx.add(S0 + "\\{");
        } else {
            rx.add("(?:" + S0 + "\\{" + S0 + "\\})?");
        }
        return rx.end("i");
    }

    private static String decorPattern(String[][] decors) {
        StringBuilder b = new StringBuilder("(");
        for (int i = 0; i < decors.length; i++) {
            if (i > 0) {
                b.append('|');
            }
            String key = decors[i][0];
            boolean startsWithO = key.startsWith("o");
            boolean endsWithO = key.endsWith("o");
            if (startsWithO) {
                b.append("\\b");
            }
            for (int k = 0; k < key.length(); k++) {
                char c = key.charAt(k);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                    b.append(c);
                } else {
                    b.append('\\').append(c);
                }
            }
            if (endsWithO) {
                b.append("\\b");
            }
        }
        return b.append(")?").toString();
    }

    private static Rx.Compiled linkPattern() {
        Rx rx = new Rx();
        rx.add("(?:@").group("HEADER", "([\\d.]+)").add(S1 + ")?(?:").group("ENT1", CLASS_ID).add("|").group("COUPLE1", COUPLE)
                .add(")" + S0 + "(?:" + S1 + "\\[").group("QUALIFIER1", "([^\\[\\]]+)").add("\\]" + S1 + ")?(?:" + G)
                .group("FIRST_LABEL", "(" + NG + "+)").add(G + ")?(?:/").group("FIRST_ROLE", "([^ \\t\\u00A0]+|" + G + NG + "+" + G + ")")
                .add(")?" + S0)
                .group("HEAD1", decorPattern(DECORS1)).group("BODY1", "([-=.]+)")
                .add("(?:\\[").group("STYLE1", "(" + LINE_STYLE + ")").add("\\])?")
                .group("DIRECTION", "(left|right|up|down|le?|ri?|up?|do?)?")
                .add("(?:").group("INSIDE", "(0|\\(0\\)|\\(0|0\\))").add("(?=[-=.~]))?")
                .add("(?:\\[").group("STYLE2", "(" + LINE_STYLE + ")").add("\\])?")
                .group("BODY2", "([-=.]*)").group("HEAD2", decorPattern(DECORS2))
                .add(S0 + "(?:" + G).group("SECOND_LABEL", "(" + NG + "+)").add(G + ")?(?:/")
                .group("SECOND_ROLE", "([^ \\t\\u00A0]+|" + G + NG + "+" + G + ")").add(")?(?:" + S1 + "\\[")
                .group("QUALIFIER2", "([^\\[\\]]+)").add("\\]" + S1 + ")?" + S0 + "(?:").group("ENT2", CLASS_ID).add("|")
                .group("COUPLE2", COUPLE).add(")" + S0 + "(?:").group("COLOR", COLOR).add(")?" + S0 + "(?:").group("URL", URL)
                .add(")?" + S0 + "(?:").group("STEREO", STEREO).add(")?(?::" + S0).group("LABEL", "(.+)").add(")?");
        return rx.end();
    }

    private static @Nullable String firstNonNull(Rx.Match m, String... names) {
        for (String name : names) {
            String v = m.get(name);
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    private static String decoration(String[][] decors, @Nullable String written) {
        if (written == null) {
            return "NONE";
        }
        for (String[] d : decors) {
            if (d[0].equals(written)) {
                return d[1];
            }
        }
        return "NONE";
    }

    /** {@code <<(C,#color) label>>}: a spot, as PlantUML's {@code StereotypeDecoration.circleChar}. */
    private static final Rx.Compiled SPOT = new Rx().add(S0 + "\\(").group("CHAR", "([^ \\t\\r\\n])")
            .add("(?:" + S0 + "," + S0).group("COLOR", "(#[0-9a-fA-F]{6}|[A-Za-z0-9_]+)").add(S0 + ")?\\)(?:,?")
            .group("LABEL", "(.*?)").add(")?").end();
    /** {@code <<$sprite{scale=2},color) label>>}, as PlantUML's {@code StereotypeDecoration.circleSprite}. */
    private static final Rx.Compiled SPRITE = new Rx().add(S0 + "\\(?\\$").group("NAME", "([-" + Re.LETTER_CLASS_BODY + "/]+)")
            .group("SCALE", "((?:\\{scale=|\\*)[0-9.]+\\}?)?").add(S0 + "(?:," + S0)
            .group("COLOR", "(#[0-9a-fA-F]{6}|[A-Za-z0-9_]+)").add(")?" + S0 + "(?:[),]").group("LABEL", "(.*?)").add(")?").end();

    /** The stereotypes written in {@code <<a>> <<b>>}: their labels, and the spot or sprite of the first that has one. */
    static final class Stereo {
        final List<String> labels = new ArrayList<>();
        @Nullable String spot;
        @Nullable String spotColor;
        @Nullable String sprite;
    }

    /**
     * As PlantUML's {@code StereotypeDecoration.buildComplex} and {@code Stereotype.getMultipleLabels}: each
     * {@code <<...>>} (not {@code <<<...>>>}) is a label, or a spot {@code (C,color)} or sprite {@code $name} with an
     * optional label after it.
     */
    static Stereo stereo(@Nullable String written) {
        Stereo st = new Stereo();
        if (written == null) {
            return st;
        }
        int at = 0;
        while (true) {
            int start = written.indexOf("<<", at);
            if (start < 0) {
                break;
            }
            int end = written.indexOf(">>", start + 2);
            if (end < 0) {
                break;
            }
            // `<< <&wrench> >>`: the label may contain one angle bracket pair
            while (end + 2 < written.length() && written.charAt(end + 2) == '>') {
                end++;
            }
            at = end + 2;
            if (written.startsWith("<<<", start)) {
                continue;
            }
            String inner = written.substring(start + 2, end);
            Rx.Match sprite = SPRITE.match(inner);
            Rx.Match spot = sprite == null && inner.indexOf('$') < 0 ? SPOT.match(inner) : null;
            if (sprite != null) {
                st.sprite = sprite.get("NAME");
                st.spot = null;
                st.spotColor = sprite.get("COLOR");
                inner = sprite.has("LABEL") ? sprite.get("LABEL") : "";
            } else if (spot != null) {
                st.spot = spot.get("CHAR");
                st.spotColor = spot.get("COLOR");
                st.sprite = null;
                inner = spot.has("LABEL") ? spot.get("LABEL") : "";
            }
            String label = Texts.trim(inner);
            if (!label.isEmpty()) {
                st.labels.add(label);
            }
        }
        return st;
    }

    static List<String> stereotypes(@Nullable String written) {
        return stereo(written).labels;
    }

    /** Add the stereotypes written to {@code e}: labels, and the spot or sprite as {@code plantuml:*} data. */
    static void stereotype(PumlEntity e, @Nullable String written) {
        if (written == null) {
            return;
        }
        // as PlantUML's setStereotype: the stereotypes written last replace those before
        Stereo st = stereo(written);
        e.stereotypes.clear();
        e.stereotypes.addAll(st.labels);
        e.data.remove("plantuml:spot");
        e.data.remove("plantuml:spotSprite");
        e.data.remove("plantuml:spotColor");
        if (st.spot != null) {
            e.data.put("plantuml:spot", st.spot);
        }
        if (st.sprite != null) {
            e.data.put("plantuml:spotSprite", st.sprite);
        }
        if (st.spotColor != null) {
            e.data.put("plantuml:spotColor", st.spotColor);
        }
    }

    private static List<String> tags(@Nullable String written) {
        List<String> tags = new ArrayList<>();
        if (written == null) {
            return tags;
        }
        for (String part : Texts.split(Texts.trim(written), " ")) {
            String t = Texts.trim(part);
            if (t.startsWith("$") && t.length() > 1) {
                tags.add(t.substring(1));
            }
        }
        return tags;
    }

    private static @Nullable String url(@Nullable String written) {
        if (written == null) {
            return null;
        }
        String s = written;
        if (s.startsWith("[[") && s.endsWith("]]")) {
            s = s.substring(2, s.length() - 2);
        }
        return Texts.trim(s);
    }

    /** One run over the lines of a diagram. */
    private static final class Run {
        private final PumlDiagram d;
        private final List<PumlSource.Line> lines;
        private int i;
        /** The last link made: {@code note on link} goes to it. */
        private @Nullable PumlLink lastLink;
        private int noteCount;
        /** The contexts to go back to at each {@code }}, as PlantUML's group stack. */
        private final List<PumlEntity.Quark> open = new ArrayList<>();
        /** For each entry of {@link #open}: the id of a {@code together} block, or {@code null} for a package. */
        private final List<@Nullable String> openTogether = new ArrayList<>();
        private int togetherCount;

        Run(PumlDiagram d, List<PumlSource.Line> lines) {
            this.d = d;
            this.lines = lines;
        }

        void run() {
            for (i = 0; i < lines.size(); i++) {
                PumlSource.Line line = lines.get(i);
                if (line.problem != null) {
                    d.problem(line, line.problem);
                    continue;
                }
                String t = line.trimmed();
                if (t.isEmpty()) {
                    continue;
                }
                // as PlantUML's eventuallyMoveBracket: a `{` alone on the next line ends this one, for the commands
                // with a final bracket (not notes and the like, whose text may start with `{`)
                if (!t.endsWith("{") && i + 1 < lines.size() && lines.get(i + 1).trimmed().equals("{")
                        && !TEXT_BLOCK_START.test(t)) {
                    int at = i;
                    i++;
                    if (command(line, t + " {")) {
                        continue;
                    }
                    i = at;
                }
                if (!command(line, t)) {
                    d.problem(line, "Not understood");
                }
            }
        }

        /** The lines after the current one up to the one {@code end} matches; the current line then is that one. */
        private @Nullable List<String> block(Rx.Compiled end) {
            List<String> body = new ArrayList<>();
            for (int k = i + 1; k < lines.size(); k++) {
                String text = lines.get(k).text;
                if (end.match(text) != null || end.match(Texts.trim(text)) != null) {
                    i = k;
                    return body;
                }
                body.add(text);
            }
            return null;
        }

        /** What is left of the preprocessor's lines: {@code !pragma}, {@code !theme}, {@code !option}, {@code !assume}. */
        private boolean directive(PumlSource.Line line, String t) {
            Rx.Match m;
            if ((m = PRAGMA.match(t)) != null) {
                d.addData("plantuml:pragma", m.get("NAME") + (m.has("VALUE") ? " " + m.get("VALUE") : ""));
                return true;
            }
            if ((m = THEME.match(t)) != null) {
                d.data.put("plantuml:theme", m.get("NAME"));
                if (m.has("FROM")) {
                    d.problem(line, "Theme not read (readers never open files or URLs): " + m.get("FROM"));
                }
                return true;
            }
            if ((m = OPTION.match(t)) != null) {
                d.addData("plantuml:option", m.get("NAME") + (m.has("VALUE") ? " " + m.get("VALUE") : ""));
                return true;
            }
            if ((m = ASSUME.match(t)) != null) {
                d.data.put("plantuml:assume", m.get("TYPE"));
                return true;
            }
            return false;
        }

        /** {@code hide}, {@code show}, {@code remove}, {@code restore}: each by itself, and each pair as written. */
        private void hideShow(Rx.Match m) {
            String what = Texts.lowerAscii(m.get("WHAT"));
            d.addData("plantuml:" + what, m.get("ARG"));
            // the last of `hide` and `show` wins, so their order matters
            d.addData(what.equals("hide") || what.equals("show") ? "plantuml:hide-show" : "plantuml:remove-restore",
                    what + " " + m.get("ARG"));
        }

        private boolean command(PumlSource.Line line, String t) {
            Rx.Match m;
            if (t.startsWith("!")) {
                return directive(line, t);
            }
            if (FOOTBOX.match(t) != null || LAYOUT_NEWLINE.match(t) != null) {
                return true;
            }
            if ((m = RANKDIR.match(t)) != null) {
                d.data.put("plantuml:direction", Texts.lowerAscii(m.get("DIR")).startsWith("left") ? "left-to-right" : "top-to-bottom");
                return true;
            }
            // before the classes, as PlantUML's CommandHideShow2 and CommandRemoveRestore: `hide <<x>>` names no class
            if ((m = HIDE_SHOW_EARLY.match(t)) != null || (m = REMOVE_RESTORE.match(t)) != null) {
                hideShow(m);
                return true;
            }
            if ((m = SCALE.match(t)) != null) {
                d.data.put("plantuml:scale", m.get("VALUE"));
                return true;
            }
            if ((m = SET_SEPARATOR.match(t)) != null) {
                String sep = m.get("SEP");
                d.separator = "none".equalsIgnoreCase(sep) ? null : sep;
                d.addData("plantuml:separator", sep);
                return true;
            }
            if (ALLOW_MIXING.match(t) != null) {
                d.data.put("plantuml:allowmixing", "true");
                return true;
            }
            if ((m = MAP.match(t)) != null) {
                return declareMap(line, m);
            }
            if ((m = CLASS_BLOCK.match(t)) != null) {
                PumlEntity e = declareClass(line, m, true);
                List<String> body = block(BLOCK_END);
                if (body == null) {
                    d.problem(line, "No closing }");
                    return true;
                }
                if (e != null) {
                    addBody(e, body);
                }
                return true;
            }
            if ((m = OBJECT.match(t)) != null) {
                PumlEntity e = declareNamed(line, m, PumlEntity.OBJECT, m.has("BLOCK"));
                if (m.has("BLOCK")) {
                    List<String> body = block(BLOCK_END);
                    if (body == null) {
                        d.problem(line, "No closing }");
                        return true;
                    }
                    if (e != null) {
                        addBody(e, body);
                    }
                }
                return true;
            }
            if ((m = JSON.match(t)) != null) {
                return declareJson(line, m);
            }
            if ((m = CLASS.match(t)) != null) {
                declareClass(line, m, false);
                return true;
            }
            if ((m = PARENTHESIS.match(t)) != null) {
                PumlEntity e = declareElement(line, m.get("NAME"), m.get("CODE"), "DESCRIPTION");
                if (e != null) {
                    e.data.put("plantuml:symbol", "interface");
                    stereotype(e, m.get("STEREO"));
                    e.color = m.get("COLOR");
                }
                return true;
            }
            if ((m = PACKAGE.match(t)) != null) {
                String code = firstNonNull(m, "CODE1", "CODE2");
                String display = firstNonNull(m, "DISPLAY1", "DISPLAY2");
                if (code == null) {
                    d.problem(line, "Error in name");
                    return true;
                }
                // `package X <<Frame>>`: a stereotype naming a shape is the shape, not a stereotype
                String stereo = m.get("STEREO");
                String symbol = usymbol(stereo);
                PumlEntity p = openPackage(line, code, display, symbol, m);
                if (p != null) {
                    p.visibility = m.get("VISIBILITY");
                    if (symbol == null) {
                        stereotype(p, stereo);
                    }
                }
                return true;
            }
            if ((m = NAMESPACE.match(t)) != null) {
                PumlEntity p = openPackage(line, m.get("NAME"), m.get("DISPLAY"), "namespace", m);
                if (p != null) {
                    stereotype(p, m.get("STEREO"));
                }
                return true;
            }
            if ((m = PACKAGE_SYMBOL.match(t)) != null) {
                String code = firstNonNull(m, "CODE1", "CODE2", "CODE3", "CODE8", "CODE9");
                String display = firstNonNull(m, "DISPLAY1", "DISPLAY2", "DISPLAY3");
                if (code == null || code.isEmpty()) {
                    code = "##" + (++noteCount);
                }
                PumlEntity p = openPackage(line, code, display, Texts.lowerAscii(m.get("SYMBOL")), m);
                if (p != null) {
                    stereotype(p, firstNonNull(m, "STEREOTYPE1", "STEREOTYPE2", "STEREOTYPE3", "STEREO"));
                }
                return true;
            }
            if (TOGETHER.match(t) != null) {
                // no name scope: the entities are only kept together in the layout
                open.add(d.current);
                openTogether.add("together" + (++togetherCount));
                d.together = openTogether.get(openTogether.size() - 1);
                return true;
            }
            if (BLOCK_END.match(t) != null) {
                if (open.isEmpty()) {
                    d.problem(line, "No package to close");
                } else {
                    d.current = open.remove(open.size() - 1);
                    openTogether.remove(openTogether.size() - 1);
                    d.together = openTogether.isEmpty() ? null : openTogether.get(openTogether.size() - 1);
                }
                return true;
            }
            if ((m = ELEMENT.match(t)) != null) {
                return element(line, m);
            }
            if ((m = NOTE_QUOTED_AS.match(t)) != null) {
                PumlEntity note = note(m.get("CODE"), m.get("TEXT"));
                note.color = m.get("COLOR");
                return true;
            }
            if ((m = NOTE_AS.match(t)) != null) {
                List<String> body = block(NOTE_END);
                if (body == null) {
                    d.problem(line, "No end note");
                    return true;
                }
                PumlEntity note = note(m.get("CODE"), noteBody(body));
                note.color = m.get("COLOR");
                return true;
            }
            if ((m = STEREOTYPE.match(t)) != null) {
                PumlEntity.Quark q = d.quarkInContext(true, Texts.cleanId(Texts.cleanId(m.get("NAME"))));
                if (q != null) {
                    stereotype(d.entityAt(q, PumlEntity.CLASS), m.get("STEREO"));
                }
                return true;
            }
            if ((m = LOLLIPOP.match(t)) != null) {
                return lollipop(line, m);
            }
            if ((m = LINK.match(t)) != null) {
                return link(line, m);
            }
            if ((m = NOTE_ON_LINK.match(t)) != null) {
                String text;
                if (m.has("SINGLE")) {
                    text = Texts.trim(m.get("SINGLE").substring(1));
                } else {
                    List<String> body = block(NOTE_END);
                    if (body == null) {
                        d.problem(line, "No end note");
                        return true;
                    }
                    text = noteBody(body);
                }
                if (lastLink == null) {
                    d.problem(line, "No link to put the note on");
                } else {
                    lastLink.note = text;
                    lastLink.notePosition = m.has("POS") ? Texts.lowerAscii(m.get("POS")) : null;
                    lastLink.noteColor = m.get("COLOR");
                }
                return true;
            }
            if ((m = TIP_ON.match(t)) != null) {
                return tipOn(line, m);
            }
            if ((m = NOTE_ON.match(t)) != null) {
                return noteOn(line, m);
            }
            if ((m = URL_OF.match(t)) != null) {
                PumlEntity.Quark q = d.quarkInContext(true, Texts.cleanId(Texts.cleanId(m.get("CODE"))));
                if (q != null) {
                    d.entityAt(q, PumlEntity.CLASS).url = url(m.get("URL"));
                }
                return true;
            }
            if ((m = ADD_MEMBER.match(t)) != null) {
                PumlEntity.Quark q = d.quarkInContext(true, Texts.cleanId(Texts.cleanId(m.get("NAME"))));
                if (q == null) {
                    return false;
                }
                PumlEntity e = d.entityAt(q, PumlEntity.CLASS);
                addBodyLine(e, m.get("DATA") == null ? "" : m.get("DATA"));
                return true;
            }
            if ((m = DIAMOND.match(t)) != null) {
                PumlEntity.Quark q = d.quarkInContext(false, m.get("CODE"));
                if (q != null) {
                    PumlEntity e = d.entityAt(q, PumlEntity.ASSOCIATION);
                    declared(e);
                }
                return true;
            }
            if ((m = TITLE.match(t)) != null) {
                d.data.put("plantuml:title", m.get("TEXT"));
                return true;
            }
            if (TITLE_START.match(t) != null) {
                return multiLineData(line, "plantuml:title", TITLE_END);
            }
            if ((m = CAPTION.match(t)) != null) {
                d.data.put("plantuml:caption", m.get("TEXT"));
                return true;
            }
            if ((m = HEADER_FOOTER.match(t)) != null) {
                String key = "plantuml:" + Texts.lowerAscii(m.get("WHAT"));
                d.data.put(key, m.has("TEXT1") ? m.get("TEXT1") : m.get("TEXT2"));
                align(d.data, key + "-align", m.get("ALIGN"));
                return true;
            }
            if ((m = HEADER_FOOTER_START.match(t)) != null) {
                String what = Texts.lowerAscii(m.get("WHAT"));
                align(d.data, "plantuml:" + what + "-align", m.get("ALIGN"));
                return multiLineData(line, "plantuml:" + what, new Rx().add(S0 + "end" + S0 + what + S0).end("i"));
            }
            if ((m = LEGEND_START.match(t)) != null && hasEnd(LEGEND_END)) {
                legend(joinTrimmed(block(LEGEND_END)), m.get("VALIGN"), m.get("ALIGN"));
                return true;
            }
            if ((m = LEGEND.match(t)) != null) {
                legend(m.has("LEGEND1") ? m.get("LEGEND1") : m.get("LEGEND2"), null, null);
                return true;
            }
            if (CAPTION_START.match(t) != null) {
                return multiLineData(line, "plantuml:caption", CAPTION_END);
            }
            if ((m = MINWIDTH.match(t)) != null) {
                d.data.put("plantuml:minwidth", m.get("VALUE"));
                return true;
            }
            if (ROTATE.match(t) != null) {
                d.data.put("plantuml:rotate", "true");
                return true;
            }
            if ((m = PAGE.match(t)) != null) {
                d.data.put("plantuml:page", m.get("NB1") + "x" + m.get("NB2"));
                return true;
            }
            if ((m = MAINFRAME.match(t)) != null) {
                d.data.put("plantuml:mainframe", m.get("LABEL"));
                return true;
            }
            if ((m = STYLE_LINE.match(t)) != null) {
                d.addData("plantuml:style", Texts.trim(m.get("STYLE")));
                return true;
            }
            if ((m = STYLE_IMPORT.match(t)) != null) {
                d.problem(line, "Style file not read: " + m.get("PATH"));
                return true;
            }
            if ((m = SPRITE_BLOCK.match(t)) != null) {
                List<String> body = block(SPRITE_END);
                if (body == null) {
                    d.problem(line, "No end of sprite");
                    return true;
                }
                d.addData("plantuml:sprite", m.get("NAME") + (m.has("DIM") ? " " + m.get("DIM") : "") + "\n" + joinTrimmed(body));
                return true;
            }
            if ((m = SPRITE_SVG_START.match(t)) != null && SPRITE_SVG_END.match(t) == null) {
                List<String> body = block(SPRITE_SVG_END);
                if (body == null) {
                    d.problem(line, "No end of sprite");
                    return true;
                }
                // the closing line belongs to the picture
                body.add(lines.get(i).text);
                d.addData("plantuml:sprite", m.get("NAME") + "\n" + m.get("SVG") + "\n" + joinTrimmed(body));
                return true;
            }
            if ((m = SPRITE_LINE.match(t)) != null) {
                String value = Texts.trim(m.get("VALUE"));
                if (SPRITE_INLINE.match(value) == null) {
                    d.problem(line, "Sprite file not read: " + value);
                    return true;
                }
                d.addData("plantuml:sprite", m.get("NAME") + " " + value);
                return true;
            }
            if ((m = SKINPARAM_START.match(t)) != null) {
                List<String> body = block(BLOCK_END);
                if (body == null) {
                    d.problem(line, "No closing }");
                    return true;
                }
                String key = m.get("KEY") == null ? "" : Texts.trim(m.get("KEY"));
                for (String b : body) {
                    String bt = Texts.trim(b);
                    if (!bt.isEmpty()) {
                        d.addData("plantuml:skinparam", key + bt);
                    }
                }
                return true;
            }
            if ((m = SKINPARAM.match(t)) != null) {
                d.addData("plantuml:skinparam", m.get("KEY") + " " + m.get("VALUE"));
                return true;
            }
            if ((m = SKIN.match(t)) != null) {
                d.data.put("plantuml:skin", m.get("NAME"));
                return true;
            }
            if (STYLE_START.match(t) != null) {
                return multiLineData(line, "plantuml:style", STYLE_END);
            }
            if ((m = CONSTRAINT.match(t)) != null) {
                constraint(line, m.has("NOTE") ? m.get("NOTE") : "");
                return true;
            }
            if ((m = HIDE_SHOW.match(t)) != null) {
                hideShow(m);
                return true;
            }
            if ((m = ELEMENT_MULTILINES0.match(t)) != null) {
                return elementMultilines(line, m, ELEMENT_END0);
            }
            if ((m = ELEMENT_MULTILINES1.match(t)) != null) {
                return elementMultilines(line, m, ELEMENT_END1);
            }
            return false;
        }

        /**
         * As PlantUML's {@code CommandCreateElementMultilines}: the description is the rest of the first line, the
         * lines between (less the indent of the first of them) and the last line up to its quote or bracket.
         */
        private boolean elementMultilines(PumlSource.Line line, Rx.Match m, Rx.Compiled end) {
            int start = i;
            List<String> body = new ArrayList<>();
            String last = null;
            for (int k = i + 1; k < lines.size(); k++) {
                Rx.Match e = end.match(Texts.trim(lines.get(k).text));
                if (e != null) {
                    i = k;
                    last = e.has("LAST") ? e.get("LAST") : "";
                    break;
                }
                body.add(lines.get(k).text);
            }
            if (last == null) {
                i = start;
                return false;
            }
            int indent = body.isEmpty() ? 0 : leadingBlanks(body.get(0));
            List<String> display = new ArrayList<>();
            if (m.has("DESC") && !m.get("DESC").isEmpty()) {
                display.add(m.get("DESC"));
            }
            for (String s : body) {
                int cut = Math.min(indent, leadingBlanks(s));
                display.add(s.substring(cut));
            }
            if (!last.isEmpty()) {
                display.add(last);
            }
            String code = Texts.cleanId(m.get("CODE"));
            PumlEntity.Quark q = d.quarkInContext(true, code);
            if (q == null) {
                d.problem(line, "Bad name: " + code);
                return true;
            }
            PumlEntity e = q.entity;
            if (e == null) {
                e = d.entityAt(q, "DESCRIPTION");
                e.display = Texts.join(display, "\n");
                e.data.put("plantuml:symbol", Texts.lowerAscii(m.get("TYPE")));
            }
            declared(e);
            stereotype(e, m.get("STEREO"));
            if (m.has("URL")) {
                e.url = url(m.get("URL"));
            }
            e.color = m.get("COLOR");
            return true;
        }

        private int leadingBlanks(String s) {
            int n = 0;
            while (n < s.length() && (s.charAt(n) == ' ' || s.charAt(n) == '\t')) {
                n++;
            }
            return n;
        }

        private void declared(PumlEntity e) {
            e.declared = true;
        }

        /** A legend is of the package it is written in, else of the diagram, as PlantUML's {@code setLegend}. */
        private void legend(String text, @Nullable String valign, @Nullable String align) {
            Map<String, String> data = d.current.entity == null ? d.data : d.current.entity.data;
            data.put("plantuml:legend", text);
            align(data, "plantuml:legend-valign", valign);
            align(data, "plantuml:legend-align", align);
        }

        /** Where a text is put, if written; a text written anew does not keep the place of the one before. */
        private void align(Map<String, String> data, String key, @Nullable String written) {
            if (written == null || written.isEmpty()) {
                data.remove(key);
            } else {
                data.put(key, Texts.lowerAscii(written));
            }
        }

        /** As PlantUML's {@code getTwoLastLinks} and {@code constraintOnLinks}: the last two links not to notes. */
        private void constraint(PumlSource.Line line, String text) {
            List<PumlLink> two = new ArrayList<>();
            for (int k = d.links.size() - 1; k >= 0 && two.size() < 2; k--) {
                PumlLink l = d.links.get(k);
                if (!PumlEntity.NOTE.equals(l.end1.entity.kind) && !PumlEntity.NOTE.equals(l.end2.entity.kind)) {
                    two.add(l);
                }
            }
            if (two.size() < 2) {
                d.problem(line, "Cannot put constraint on two last links");
                return;
            }
            for (PumlLink l : two) {
                l.data.put("plantuml:constraint", text);
            }
        }

        /** Is there a line after this one that ends the block? */
        private boolean hasEnd(Rx.Compiled end) {
            for (int k = i + 1; k < lines.size(); k++) {
                String text = lines.get(k).text;
                if (end.match(text) != null || end.match(Texts.trim(text)) != null) {
                    return true;
                }
            }
            return false;
        }

        private boolean multiLineData(PumlSource.Line line, String key, Rx.Compiled end) {
            List<String> body = block(end);
            if (body == null) {
                d.problem(line, "No end of block");
                return true;
            }
            d.data.put(key, joinTrimmed(body));
            return true;
        }

        /**
         * A note's text, as PlantUML's {@code BlocLines.removeEmptyColumns}: the lines without the blank columns they
         * all start with; the rest as written.
         */
        private String noteBody(List<String> body) {
            int cut = 0;
            while (true) {
                boolean any = false;
                boolean blank = true;
                for (String s : body) {
                    if (s.length() <= cut) {
                        continue;
                    }
                    any = true;
                    char c = s.charAt(cut);
                    if (c != ' ' && c != '\t') {
                        blank = false;
                        break;
                    }
                }
                if (!any || !blank) {
                    break;
                }
                cut++;
            }
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < body.size(); k++) {
                String s = body.get(k);
                if (k > 0) {
                    b.append('\n');
                }
                b.append(s.length() <= cut ? "" : s.substring(cut));
            }
            return b.toString();
        }

        private String joinTrimmed(List<String> body) {
            StringBuilder b = new StringBuilder();
            for (String s : body) {
                if (b.length() > 0) {
                    b.append('\n');
                }
                b.append(Texts.trim(s));
            }
            return b.toString();
        }

        // --- declarations ---

        /**
         * As PlantUML's {@code CommandCreateClass} and, with {@code block}, {@code CommandCreateClassMultilines}: only the
         * latter gives an entity that exists already the display written.
         */
        private @Nullable PumlEntity declareClass(PumlSource.Line line, Rx.Match m, boolean block) {
            String type = Texts.lowerAscii(m.get("TYPE"));
            String kind;
            if (type.startsWith("abstract")) {
                kind = "ABSTRACT_CLASS";
            } else if (type.startsWith("static")) {
                kind = PumlEntity.CLASS;
            } else if (type.equals("diamond")) {
                kind = "STATE_CHOICE";
            } else {
                kind = Texts.upperAscii(type);
            }
            String display1 = m.get("DISPLAY1");
            String display2 = m.get("DISPLAY2");
            String code = firstNonNull(m, "CODE1", "CODE2", "CODE3", "CODE4");
            String display = display1 != null ? display1 : display2;
            // `"Shown<T>" as Name`: the generic inside the quotes wins over one after the name
            String genericInDisplay = display1 != null ? m.get("DISPLAY1_GENERIC") : m.get("DISPLAY2_GENERIC");
            String generic = genericInDisplay != null ? genericInDisplay : m.get("GENERIC");
            if (code == null) {
                return null;
            }
            code = Texts.cleanId(code);
            PumlEntity.Quark q = d.quarkInContext(false, code);
            if (q == null) {
                d.problem(line, "Bad name: " + code);
                return null;
            }
            PumlEntity e = q.entity;
            boolean created = e == null;
            if (e == null) {
                e = d.entityAt(q, kind);
            } else if (e.isPackage()) {
                d.problem(line, "Cannot create " + code + " because it already exists");
                return null;
            } else {
                e.kind = kind;
            }
            declared(e);
            if (display != null && (created || block)) {
                e.display = display;
            }
            if (type.startsWith("static")) {
                e.data.put("plantuml:static", "true");
            }
            if (generic != null) {
                e.generic = generic;
            }
            e.visibility = m.get("VISIBILITY");
            stereotype(e, m.get("STEREO"));
            e.tags.addAll(tags(m.get("TAGS1")));
            e.tags.addAll(tags(m.get("TAGS2")));
            e.url = url(m.get("URL"));
            if (m.has("COLOR")) {
                e.color = m.get("COLOR");
            }
            if (m.has("LINECOLOR")) {
                e.lineColor = m.get("LINECOLOR");
            }
            if (m.has("LINESTYLE")) {
                e.lineStyle = m.get("LINESTYLE");
            }
            d.lastEntity = e;
            extendsLinks(e, m.get("EXTENDS"), false);
            extendsLinks(e, m.get("IMPLEMENTS"), true);
            return e;
        }

        /** {@code class A extends B, C} / {@code implements I}: links, as PlantUML's {@code manageExtends}. */
        private void extendsLinks(PumlEntity e, @Nullable String codes, boolean implement) {
            if (codes == null) {
                return;
            }
            String kind2 = implement || "INTERFACE".equals(e.kind) ? "INTERFACE" : PumlEntity.CLASS;
            for (String part : Texts.split(Texts.cleanId(codes), ",")) {
                String code = Texts.trim(part);
                if (code.isEmpty()) {
                    continue;
                }
                PumlEntity.Quark q = d.quarkInContext(false, Texts.cleanId(code));
                if (q == null) {
                    continue;
                }
                PumlEntity parent = d.entityAt(q, kind2);
                PumlLink link = new PumlLink(new PumlLink.End(parent), new PumlLink.End(e));
                link.end1.decoration = "EXTENDS";
                link.line = "INTERFACE".equals(kind2) && !"INTERFACE".equals(e.kind) ? "DASHED" : "SOLID";
                link.length = 2;
                d.links.add(link);
            }
        }

        /**
         * {@code object Foo}, {@code json Foo}: name and display from PlantUML's {@code nameAndCode}. An object with a
         * body ({@code object Foo {}) whose name exists already adds to that entity, which keeps its kind.
         */
        private @Nullable PumlEntity declareNamed(PumlSource.Line line, Rx.Match m, String kind, boolean block) {
            String code = firstNonNull(m, "CODE1", "CODE2", "CODE3", "CODE4");
            if (code == null) {
                return null;
            }
            code = Texts.cleanId(Texts.cleanId(code));
            PumlEntity.Quark q = d.quarkInContext(true, code);
            if (q == null) {
                d.problem(line, "Bad name: " + code);
                return null;
            }
            PumlEntity e = q.entity;
            if (e == null) {
                e = d.entityAt(q, kind);
            } else if (block && !e.isPackage()) {
                kind = e.kind;
            } else if (!e.kind.equals(kind) && !e.kind.equals(PumlEntity.CLASS)) {
                d.problem(line, "Cannot create " + code + " because it already exists");
                return null;
            }
            e.kind = kind;
            declared(e);
            String display = firstNonNull(m, "DISPLAY1", "DISPLAY2");
            if (display != null) {
                e.display = display;
            }
            stereotype(e, m.getIfAny("STEREO"));
            e.url = url(m.getIfAny("URL"));
            if (m.getIfAny("COLOR") != null) {
                e.color = m.getIfAny("COLOR");
            }
            return e;
        }

        private boolean declareMap(PumlSource.Line line, Rx.Match m) {
            List<String> body = block(BLOCK_END);
            if (body == null) {
                d.problem(line, "No closing }");
                return true;
            }
            PumlEntity.Quark q = d.quarkInContext(false, m.get("NAME"));
            if (q == null) {
                d.problem(line, "Bad name: " + m.get("NAME"));
                return true;
            }
            PumlEntity e = d.entityAt(q, PumlEntity.MAP);
            e.kind = PumlEntity.MAP;
            declared(e);
            e.display = m.get("DISPLAY");
            stereotype(e, m.get("STEREO"));
            e.url = url(m.get("URL"));
            e.color = m.get("COLOR");
            for (String row : body) {
                String r = Texts.trim(row);
                if (r.isEmpty()) {
                    continue;
                }
                int arrow = r.indexOf("=>");
                Rx.Match linked = MAP_LINKED_ROW.match(r);
                if (arrow >= 0) {
                    e.mapRows.put(Texts.trim(r.substring(0, arrow)), Texts.trim(r.substring(arrow + 2)));
                } else if (linked != null) {
                    String key = Texts.trim(linked.get("KEY"));
                    e.mapRows.put(key, null);
                    PumlEntity.Quark tq = d.quarkInContext(true, Texts.trim(linked.get("TARGET")));
                    if (tq == null || tq.entity == null) {
                        d.problem(line, "No such entity " + linked.get("TARGET"));
                        continue;
                    }
                    PumlLink link = new PumlLink(new PumlLink.End(e), new PumlLink.End(tq.entity));
                    link.end1.port = key;
                    link.end2.decoration = "ARROW";
                    link.length = linked.get("ARROW").length() - 2;
                    d.links.add(link);
                } else {
                    d.problem(line, "Map definition should contain key => value: " + r);
                }
            }
            return true;
        }

        private boolean declareJson(PumlSource.Line line, Rx.Match m) {
            PumlEntity e = declareNamed(line, m, PumlEntity.JSON, false);
            String rest = m.get("REST");
            StringBuilder json = new StringBuilder(rest);
            if (rest.startsWith("{") || rest.startsWith("[")) {
                int depth = depth(rest);
                while (depth > 0 && i + 1 < lines.size()) {
                    i++;
                    String more = lines.get(i).text;
                    json.append('\n').append(more);
                    depth += depth(more);
                }
                if (depth > 0) {
                    d.problem(line, "No end of json");
                }
            }
            if (e != null) {
                e.json = json.toString();
            }
            return true;
        }

        /** How many more brackets {@code s} opens than closes, outside of strings. */
        private int depth(String s) {
            int depth = 0;
            boolean inString = false;
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                if (inString) {
                    if (c == '\\') {
                        k++;
                    } else if (c == '"') {
                        inString = false;
                    }
                } else if (c == '"') {
                    inString = true;
                } else if (c == '{' || c == '[') {
                    depth++;
                } else if (c == '}' || c == ']') {
                    depth--;
                }
            }
            return depth;
        }

        private @Nullable PumlEntity declareElement(PumlSource.Line line, @Nullable String name, @Nullable String code,
                                                    String kind) {
            if (name == null) {
                return null;
            }
            String id = Texts.unquote(code != null ? code : name);
            PumlEntity.Quark q = d.quarkInContext(false, id);
            if (q == null) {
                d.problem(line, "Bad name: " + id);
                return null;
            }
            PumlEntity e = d.entityAt(q, kind);
            declared(e);
            if (code != null) {
                e.display = Texts.unquote(name);
            }
            d.lastEntity = e;
            return e;
        }

        /** As PlantUML's {@code CommandCreateElementFull2}: the shape of the name may give the kind. */
        private boolean element(PumlSource.Line line, Rx.Match m) {
            if (!m.has("MIX") && !"true".equals(d.data.get("plantuml:allowmixing"))) {
                d.problem(line, "Use 'allowmixing' if you want to mix classes and other UML elements");
                return true;
            }
            String code = m.has("CODE1") ? m.get("CODE1") : m.get("CODE2");
            String display = m.has("DISPLAY2") ? Texts.cleanId(m.get("DISPLAY2")) : null;
            char codeChar = code.length() > 2 ? code.charAt(0) : 0;
            char displayChar = display != null && display.length() > 2 ? display.charAt(0) : 0;
            String symbol;
            if (code.startsWith("()")) {
                symbol = "interface";
                code = Texts.cleanId(Texts.trim(code.substring(2)));
            } else if (codeChar == '(' || displayChar == '(') {
                symbol = "usecase";
            } else if (codeChar == ':' || displayChar == ':') {
                symbol = "actor";
            } else if (codeChar == '[' || displayChar == '[') {
                symbol = "component";
            } else {
                symbol = Texts.lowerAscii(m.get("SYMBOL"));
            }
            String kind;
            if (symbol.equals("port") || symbol.equals("portin")) {
                kind = "PORTIN";
            } else if (symbol.equals("portout")) {
                kind = "PORTOUT";
            } else if (symbol.equals("usecase")) {
                kind = "USECASE";
            } else if (symbol.equals("usecase/")) {
                kind = "USECASE_BUSINESS";
            } else if (symbol.equals("state")) {
                kind = "STATE";
            } else {
                kind = "DESCRIPTION";
            }
            String id = Texts.cleanId(code);
            PumlEntity.Quark q = d.quarkInContext(true, id);
            if (q == null) {
                d.problem(line, "Bad name: " + id);
                return true;
            }
            PumlEntity e = q.entity;
            if (e == null) {
                e = d.entityAt(q, kind);
                if (kind.equals("DESCRIPTION")) {
                    e.data.put("plantuml:symbol", symbol);
                }
            }
            declared(e);
            d.lastEntity = e;
            // PlantUML sets the display every time: the one written, else the name as written
            e.display = display != null ? display : id.equals(q.name) ? null : id;
            stereotype(e, m.has("STEREO") ? m.get("STEREO") : m.get("STEREO2"));
            e.tags.addAll(tags(m.get("TAGS1")));
            e.tags.addAll(tags(m.get("TAGS2")));
            if (m.has("URL")) {
                e.url = url(m.get("URL"));
            }
            e.color = m.get("COLOR");
            return true;
        }

        /**
         * As PlantUML's {@code USymbols.fromString}: the shape a package stereotype names ({@code <<Frame>>} is
         * {@code frame}), or {@code null}.
         */
        private @Nullable String usymbol(@Nullable String stereotype) {
            if (stereotype == null) {
                return null;
            }
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < stereotype.length(); i++) {
                char c = stereotype.charAt(i);
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                    b.append(c);
                }
            }
            String s = Texts.lowerAscii(b.toString());
            // not <<Actor>>, <<Component>>, <<Entity>>, <<Circle>>: PlantUML knows those only as keywords (`component X {`)
            return USYMBOLS.contains(s) ? s : null;
        }

        /** As PlantUML's {@code gotoGroup}: the package at {@code code}, made if needed; an entity there becomes it. */
        private @Nullable PumlEntity openPackage(PumlSource.Line line, String code, @Nullable String display,
                                                 @Nullable String style, Rx.Match m) {
            code = "namespace".equals(style) ? Texts.cleanId(code) : Texts.cleanId(Texts.cleanId(code));
            if (code.isEmpty()) {
                d.problem(line, "Error in name");
                return null;
            }
            PumlEntity.Quark q = d.quarkInContext(false, code);
            if (q == null) {
                d.problem(line, "Bad name: " + code);
                return null;
            }
            PumlEntity e = q.entity;
            // a package declared before keeps its look and its display, unless given anew
            boolean reopened = e != null && PumlEntity.PACKAGE.equals(e.kind) && e.declared;
            if (e == null) {
                e = d.entityAt(q, PumlEntity.PACKAGE);
            } else {
                e.kind = PumlEntity.PACKAGE;
            }
            declared(e);
            if (!reopened || style != null) {
                e.packageStyle = style;
            }
            if (!reopened || display != null) {
                e.display = display == null ? null : Texts.cleanId(display);
            }
            e.tags.addAll(tags(m.getIfAny("TAGS1")));
            e.tags.addAll(tags(m.getIfAny("TAGS2")));
            e.url = url(m.getIfAny("URL"));
            if ((m.getIfAny("COLOR") != null)) {
                e.color = m.getIfAny("COLOR");
            }
            String block = m.getIfAny("BLOCK");
            if (block != null && !Texts.trim(block.substring(1)).equals("}")) {
                open.add(d.current);
                openTogether.add(null);
                d.together = null;
                d.current = q;
            }
            return e;
        }

        // --- bodies ---

        private void addBody(PumlEntity e, List<String> body) {
            for (String line : body) {
                addBodyLine(e, line);
            }
        }

        private void addBodyLine(PumlEntity e, String line) {
            String t = Texts.trim(line);
            if (t.isEmpty()) {
                e.members.add(PumlMember.empty());
                return;
            }
            PumlMember separator = PumlMember.separator(t);
            if (separator != null) {
                e.members.add(separator);
                return;
            }
            e.members.add(PumlMember.parse(t, PumlEntity.OBJECT.equals(e.kind)));
        }

        // --- notes ---

        private PumlEntity note(@Nullable String code, String text) {
            PumlEntity.Quark q = code != null ? d.quarkInContext(false, code) : null;
            if (q == null) {
                q = d.directChild(d.current, "GMN" + (++noteCount));
            }
            PumlEntity note = d.entityAt(q, PumlEntity.NOTE);
            note.kind = PumlEntity.NOTE;
            note.declared = true;
            note.text = text;
            return note;
        }

        /** The text of a note: after {@code :}, or the lines up to {@code end note} (or {@code }} after {@code {}). */
        private @Nullable String noteText(PumlSource.Line line, Rx.Match m) {
            if (m.has("SINGLE")) {
                return Texts.trim(m.get("SINGLE").substring(1));
            }
            List<String> body = block(m.has("BRACE") ? BRACE_END : NOTE_END);
            if (body == null) {
                d.problem(line, m.has("BRACE") ? "No closing }" : "No end note");
                return null;
            }
            return noteBody(body);
        }

        /** The side a note is on, after {@code left to right direction} turned the diagram. */
        private String position(String written) {
            String pos = Texts.lowerAscii(written);
            if (!"left-to-right".equals(d.data.get("plantuml:direction"))) {
                return pos;
            }
            switch (pos) {
                case "right":
                    return "bottom";
                case "left":
                    return "top";
                case "bottom":
                    return "right";
                default:
                    return "left";
            }
        }

        /** As PlantUML's {@code CommandFactoryNoteOnEntity}: a note, and a dashed link between it and the entity. */
        private boolean noteOn(PumlSource.Line line, Rx.Match m) {
            String text = noteText(line, m);
            if (text == null) {
                return true;
            }
            String target = m.get("ENTITY");
            PumlEntity entity;
            if (target != null) {
                PumlEntity.Quark q = d.quarkInContext(true, Texts.cleanId(target));
                entity = q == null ? null : q.entity;
                if (entity == null) {
                    d.problem(line, "Not known: " + target);
                    return true;
                }
            } else {
                entity = d.lastEntity;
                if (entity == null) {
                    d.problem(line, "Nothing to note to");
                    return true;
                }
            }
            String pos = position(m.get("POS"));
            PumlEntity note = note(null, text);
            note.color = m.get("COLOR");
            note.url = url(m.get("URL"));
            stereotype(note, m.get("STEREO"));
            note.tags.addAll(tags(m.get("TAGS1")));
            note.tags.addAll(tags(m.get("TAGS2")));
            note.data.put("plantuml:position", Texts.lowerAscii(m.get("POS")));
            boolean entityFirst = pos.equals("right") || pos.equals("bottom");
            PumlLink link = entityFirst ? new PumlLink(new PumlLink.End(entity), new PumlLink.End(note))
                    : new PumlLink(new PumlLink.End(note), new PumlLink.End(entity));
            link.line = "DASHED";
            link.length = pos.equals("left") || pos.equals("right") ? 1 : 2;
            link.data.put("plantuml:note-link", "true");
            d.links.add(link);
            return true;
        }

        /**
         * As PlantUML's {@code CommandFactoryTipOnEntity}: notes on members of one side of an entity share one entity
         * (kind TIPS, named {@code Entity$$$SIDE}), joined to the entity by a hidden link.
         */
        private boolean tipOn(PumlSource.Line line, Rx.Match m) {
            List<String> body = block(m.has("BRACE") ? BRACE_END : NOTE_END);
            if (body == null) {
                d.problem(line, m.has("BRACE") ? "No closing }" : "No end note");
                return true;
            }
            String code = m.get("ENTITY");
            PumlEntity.Quark q = d.quarkInContext(true, code);
            PumlEntity entity = q == null ? null : q.entity;
            if (entity == null) {
                d.problem(line, "Nothing to note to");
                return true;
            }
            String pos = Texts.upperAscii(position(m.get("POS")));
            PumlEntity.Quark tq = d.quarkInContext(true, Texts.unquote(code + "$$$" + pos));
            if (tq == null) {
                return true;
            }
            PumlEntity tips = tq.entity;
            if (tips == null) {
                tips = d.entityAt(tq, PumlEntity.TIPS);
                PumlLink link = pos.equals("RIGHT") ? new PumlLink(new PumlLink.End(entity), new PumlLink.End(tips))
                        : new PumlLink(new PumlLink.End(tips), new PumlLink.End(entity));
                link.hidden = true;
                link.length = 1;
                d.links.add(link);
            }
            tips.members.add(PumlMember.tip(Texts.unquote(m.get("MEMBER")), noteBody(body), Texts.lowerAscii(m.get("POS"))));
            return true;
        }

        // --- links ---

        private boolean lollipop(PumlSource.Line line, Rx.Match m) {
            String ent1 = Texts.unquote(m.get("ENT1"));
            String ent2 = Texts.unquote(m.get("ENT2"));
            boolean lollipopFirst = m.has("LOL_THEN_ENT");
            String arrow = lollipopFirst ? m.get("LOL_THEN_ENT") : m.get("ENT_THEN_LOL");
            // `Foo -() Bar`: Bar is the lollipop's name, Foo the class
            String className = lollipopFirst ? ent2 : ent1;
            String interfaceName = lollipopFirst ? ent1 : ent2;
            PumlEntity.Quark q = d.quarkInContext(true, className);
            if (q == null) {
                d.problem(line, "Bad name: " + className);
                return true;
            }
            PumlEntity type = d.entityAt(q, PumlEntity.CLASS);
            PumlEntity.Quark lq = d.directChild(d.current, type.name() + "lol" + (++noteCount));
            PumlEntity lollipop = d.entityAt(lq, PumlEntity.LOLLIPOP);
            lollipop.display = interfaceName;
            lollipop.data.put("plantuml:full", arrow.indexOf("()") >= 0 ? "true" : "false");
            PumlLink link = lollipopFirst ? new PumlLink(new PumlLink.End(lollipop), new PumlLink.End(type))
                    : new PumlLink(new PumlLink.End(type), new PumlLink.End(lollipop));
            link.end1.label = lollipopFirst ? m.get("LABEL1") : m.get("LABEL1");
            link.end2.label = m.get("LABEL2");
            link.line = arrow.indexOf('.') >= 0 ? "DASHED" : "SOLID";
            link.length = countBody(arrow);
            labelOf(link, m.get("LABEL"));
            d.links.add(link);
            lastLink = link;
            return true;
        }

        private int countBody(String arrow) {
            int n = 0;
            for (int k = 0; k < arrow.length(); k++) {
                char c = arrow.charAt(k);
                if (c == '-' || c == '.' || c == '=') {
                    n++;
                }
            }
            return n;
        }

        private boolean link(PumlSource.Line line, Rx.Match m) {
            String ent1 = m.get("ENT1");
            String ent2 = m.get("ENT2");
            // `(A, B) .. C`: an association class; both couple members must exist
            PumlEntity[] couple1 = ent1 == null ? couple(line, m.get("COUPLE1")) : null;
            PumlEntity[] couple2 = ent2 == null ? couple(line, m.get("COUPLE2")) : null;
            if ((ent1 == null && couple1 == null) || (ent2 == null && couple2 == null)) {
                return true;
            }
            // an association class's own end is unquoted only (PlantUML's executeArgSpecial1/2)
            boolean special = couple1 != null || couple2 != null;
            PumlLink.End end1 = ent1 == null ? new PumlLink.End(couple1[0])
                    : end(line, special ? Texts.unquote(ent1) : Texts.cleanId(ent1));
            PumlLink.End end2 = ent2 == null ? new PumlLink.End(couple2[0])
                    : end(line, special ? Texts.unquote(ent2) : Texts.cleanId(ent2));
            if (end1 == null || end2 == null) {
                return true;
            }
            String head1 = m.get("HEAD1") == null ? null : without(m.get("HEAD1"), '_');
            String head2 = m.get("HEAD2") == null ? null : without(m.get("HEAD2"), '_');
            String body1 = m.get("BODY1");
            String body2 = m.get("BODY2") == null ? "" : m.get("BODY2");
            String direction = m.get("DIRECTION");
            String full = (head1 == null ? "" : head1) + body1 + (direction == null ? "" : direction) + body2
                    + (head2 == null ? "" : head2);
            String dir = direction(full);

            PumlLink link = new PumlLink(end1, end2);
            end1.decoration = decoration(DECORS1, head1);
            end2.decoration = decoration(DECORS2, head2);
            end1.label = m.get("FIRST_LABEL");
            end2.label = m.get("SECOND_LABEL");
            end1.role = m.get("FIRST_ROLE") == null ? null : Texts.unquote(m.get("FIRST_ROLE"));
            end2.role = m.get("SECOND_ROLE") == null ? null : Texts.unquote(m.get("SECOND_ROLE"));
            end1.qualifier = m.get("QUALIFIER1");
            end2.qualifier = m.get("QUALIFIER2");
            link.line = (body1 + body2).indexOf('.') >= 0 ? "DASHED" : (body1 + body2).indexOf('=') >= 0 ? "BOLD" : "SOLID";
            String style = m.get("STYLE1") != null ? m.get("STYLE1") : m.get("STYLE2");
            link.lineOptions = style;
            if (style != null && (style + ",").indexOf("hidden,") >= 0) {
                link.hidden = true;
            }
            link.direction = direction == null ? null : dir;
            link.length = "left".equals(dir) || "right".equals(dir) ? 1 : countBody(body1 + body2);
            if (m.has("INSIDE")) {
                link.data.put("plantuml:inside", m.get("INSIDE"));
            }
            if (m.has("HEADER")) {
                link.data.put("plantuml:weight", m.get("HEADER"));
            }
            link.color = m.get("COLOR");
            link.url = url(m.get("URL"));
            List<String> st = stereotypes(m.get("STEREO"));
            link.stereotype = st.isEmpty() ? null : st.get(0);
            labelOf(link, m.get("LABEL"));
            if (couple1 != null || couple2 != null) {
                association(line, link, couple1, couple2);
                return true;
            }
            PumlLink stored = "left".equals(dir) || "up".equals(dir) ? inverse(link) : link;
            d.links.add(stored);
            lastLink = stored;
            return true;
        }

        /** As PlantUML's {@code Labels} and {@code StringWithArrow}: cardinalities in quotes, a direction mark. */
        private void labelOf(PumlLink link, @Nullable String written) {
            if (written == null) {
                return;
            }
            String label = written;
            boolean split = false;
            if (link.end1.label == null && link.end2.label == null) {
                Rx.Match both = BOTH_LABELS.match(label);
                Rx.Match first = FIRST_LABEL_ONLY.match(label);
                Rx.Match second = SECOND_LABEL_ONLY.match(label);
                split = both != null || first != null || second != null;
                if (both != null) {
                    link.end1.label = both.get("A");
                    link.end2.label = both.get("C");
                    label = Texts.trim(Texts.cleanId(Texts.trim(both.get("B"))));
                } else if (first != null) {
                    link.end1.label = first.get("A");
                    label = Texts.trim(Texts.cleanId(Texts.trim(first.get("B"))));
                } else if (second != null) {
                    link.end2.label = second.get("B");
                    label = Texts.trim(Texts.cleanId(Texts.trim(second.get("A"))));
                }
            }
            if (!split) {
                label = Texts.unquote(label);
            }
            // StringWithArrow unquotes once more
            label = Texts.unquote(label);
            if (label.indexOf("\\n") < 0) {
                if (label.equals("<") || label.equals(">")) {
                    link.labelDirection = label;
                    label = "";
                } else if (label.startsWith("< ") || label.startsWith("> ")) {
                    link.labelDirection = label.substring(0, 1);
                    label = Texts.trim(label.substring(2));
                } else if (label.endsWith(" >") || label.endsWith(" <")) {
                    link.labelDirection = label.substring(label.length() - 1);
                    label = Texts.trim(label.substring(0, label.length() - 2));
                }
            }
            // `: - name`: a visibility mark, shown as an icon (PlantUML's LinkArg.build, Display.manageGuillemet)
            int nl = label.indexOf("\\n");
            String firstLine = nl < 0 ? label : label.substring(0, nl);
            if (isVisibilityMark(firstLine)) {
                link.data.put("plantuml:visibility", firstLine.substring(0, 1));
                label = Texts.trim(firstLine.substring(1)) + (nl < 0 ? "" : label.substring(nl));
            }
            link.label = label.isEmpty() ? null : label;
        }

        /** As PlantUML's {@code VisibilityModifier.isVisibilityCharacter}. */
        private boolean isVisibilityMark(String s) {
            if (s.length() <= 2) {
                return false;
            }
            char c = s.charAt(0);
            return s.charAt(1) != c && "-#+~*".indexOf(c) >= 0;
        }

        private PumlLink inverse(PumlLink l) {
            PumlLink r = new PumlLink(l.end2, l.end1);
            r.line = l.line;
            r.lineOptions = l.lineOptions;
            r.direction = l.direction;
            r.length = l.length;
            r.label = l.label;
            r.labelDirection = l.labelDirection;
            r.stereotype = l.stereotype;
            r.color = l.color;
            r.url = l.url;
            r.hidden = l.hidden;
            r.data.putAll(l.data);
            return r;
        }

        /** The direction a link's arrow is written in, as PlantUML's {@code getQueueDirection}. */
        private String direction(String fullArrow) {
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < fullArrow.length(); k++) {
                char c = fullArrow.charAt(k);
                if (c == '-' || c == '.' || c == '=' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9') || c == '_') {
                    b.append(c);
                }
            }
            String s = b.toString();
            if (s.startsWith("o")) {
                s = s.substring(1);
            }
            if (s.endsWith("o")) {
                s = s.substring(0, s.length() - 1);
            }
            s = Texts.lowerAscii(s);
            if (s.contains("left")) return "left";
            if (s.contains("right")) return "right";
            if (s.contains("up")) return "up";
            if (s.contains("down")) return "down";
            if (s.contains("l")) return "left";
            if (s.contains("r")) return "right";
            if (s.contains("u")) return "up";
            if (s.contains("d")) return "down";
            if (s.length() == 1) return "right";
            return "down";
        }

        private String without(String s, char c) {
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < s.length(); k++) {
                if (s.charAt(k) != c) {
                    b.append(s.charAt(k));
                }
            }
            return b.toString();
        }

        /** A link's end: the entity, made if needed, and the port after {@code ::} if the whole is no name. */
        private PumlLink.@Nullable End end(PumlSource.Line line, String name) {
            String port = null;
            if (name.indexOf("::") >= 0 && !"::".equals(d.separator) && !knownName(name)) {
                int x = name.lastIndexOf("::");
                port = name.substring(x + 2);
                name = name.substring(0, x);
            }
            PumlEntity.Quark q = d.quarkInContext(true, name);
            if (q == null) {
                d.problem(line, "Bad name: " + name);
                return null;
            }
            PumlEntity e = d.entityAt(q, PumlEntity.CLASS);
            PumlLink.End end = new PumlLink.End(e);
            end.port = port;
            return end;
        }

        private boolean knownName(String name) {
            for (PumlEntity e : d.entities) {
                if (e.name().equals(name)) {
                    return true;
                }
            }
            return false;
        }

        /** The two entities of {@code (A, B)}; {@code null} (with a problem) if one does not exist. */
        private PumlEntity @Nullable [] couple(PumlSource.Line line, @Nullable String couple) {
            if (couple == null) {
                return null;
            }
            Rx.Match c = COUPLE_ONLY.match(couple);
            if (c == null) {
                return null;
            }
            PumlEntity[] r = new PumlEntity[2];
            String[] names = {c.get("A"), c.get("B")};
            for (int k = 0; k < 2; k++) {
                String name = Texts.cleanId(names[k]);
                PumlEntity.Quark q = d.quarkInContext(true, name);
                if (q == null || q.entity == null) {
                    d.problem(line, "No class " + name);
                    return null;
                }
                r[k] = q.entity;
            }
            return r;
        }

        // --- association classes, as PlantUML's AbstractClassOrObjectDiagram ---

        /** {@code (A, B) .. C}: A and B joined through a point, which links to C. */
        private final class Association {
            final PumlEntity entity1;
            final PumlEntity entity2;
            final PumlEntity point;
            @Nullable PumlLink entity1ToPoint;
            @Nullable PumlLink pointToEntity2;
            @Nullable PumlLink pointToAssocied;

            Association(PumlEntity entity1, PumlEntity entity2) {
                this.entity1 = entity1;
                this.entity2 = entity2;
                String id = "apoint" + (++pointCount);
                PumlEntity.Quark q = entity1.quark.parent == entity2.quark.parent ? d.directChild(entity1.quark.parent, id)
                        : d.quarkInContext(true, id);
                this.point = d.entityAt(q == null ? d.directChild(d.current, id) : q, PumlEntity.ASSOCIATION_POINT);
            }

            boolean sameCouple(PumlEntity a, PumlEntity b) {
                return (entity1 == a && entity2 == b) || (entity1 == b && entity2 == a);
            }
        }

        private final List<Association> associations = new ArrayList<>();
        private int pointCount;

        /** The last link between {@code a} and {@code b}, either way. */
        private @Nullable PumlLink foundLink(PumlEntity a, PumlEntity b) {
            for (int k = d.links.size() - 1; k >= 0; k--) {
                PumlLink l = d.links.get(k);
                if ((l.end1.entity == a && l.end2.entity == b) || (l.end1.entity == b && l.end2.entity == a)) {
                    return l;
                }
            }
            return null;
        }

        /** The link from {@code a} to {@code b} with no decoration, as PlantUML makes when there is none. */
        private PumlLink plainLink(PumlEntity a, PumlEntity b) {
            PumlLink l = new PumlLink(new PumlLink.End(a), new PumlLink.End(b));
            l.length = 2;
            return l;
        }

        /** {@code from}'s look, without its ends. */
        private void copyStyle(PumlLink from, PumlLink to) {
            to.line = from.line;
            to.lineOptions = from.lineOptions;
            to.hidden = from.hidden;
            to.color = from.color;
        }

        /** The existing link split at {@code point}: its first half keeps the label, each half its end. */
        private PumlLink[] split(PumlLink existing, PumlEntity point, int length1, int length2) {
            PumlLink toPoint = new PumlLink(new PumlLink.End(existing.end1.entity), new PumlLink.End(point));
            copyStyle(existing, toPoint);
            toPoint.end1.decoration = existing.end1.decoration;
            toPoint.end1.label = existing.end1.label;
            toPoint.end1.port = existing.end1.port;
            toPoint.label = existing.label;
            toPoint.labelDirection = existing.labelDirection;
            toPoint.note = existing.note;
            toPoint.length = length1;
            PumlLink fromPoint = new PumlLink(new PumlLink.End(point), new PumlLink.End(existing.end2.entity));
            copyStyle(existing, fromPoint);
            fromPoint.end2.decoration = existing.end2.decoration;
            fromPoint.end2.label = existing.end2.label;
            fromPoint.end2.port = existing.end2.port;
            fromPoint.length = length2;
            return new PumlLink[]{toPoint, fromPoint};
        }

        private void mark(PumlLink[] halves) {
            halves[0].data.put(PumlLink.PART, "end1");
            halves[1].data.put(PumlLink.PART, "end2");
        }

        /** {@code link} as written, with its couple end(s) now at association points. */
        private PumlLink withEnds(PumlLink written, PumlEntity e1, PumlEntity e2, int length) {
            PumlLink l = new PumlLink(new PumlLink.End(e1), new PumlLink.End(e2));
            copyStyle(written, l);
            l.end1.decoration = written.end1.decoration;
            l.end2.decoration = written.end2.decoration;
            l.end1.label = written.end1.label;
            l.end2.label = written.end2.label;
            l.label = written.label;
            l.labelDirection = written.labelDirection;
            l.stereotype = written.stereotype;
            l.url = written.url;
            l.data.putAll(written.data);
            l.length = length;
            return l;
        }

        private void association(PumlSource.Line line, PumlLink written, PumlEntity @Nullable [] couple1, PumlEntity @Nullable [] couple2) {
            if (couple1 != null && couple2 != null) {
                // `(A, B) .. (C, D)`: a point on each, linked
                if (!sameCouples(couple1).isEmpty() || !sameCouples(couple2).isEmpty()) {
                    d.problem(line, "Cannot link two associations points");
                    return;
                }
                PumlEntity p1 = new Association(couple1[0], couple1[1]).point;
                PumlEntity p2 = new Association(couple2[0], couple2[1]).point;
                insertPointBetween(couple1[0], couple1[1], p1);
                insertPointBetween(couple2[0], couple2[1], p2);
                d.links.add(withEnds(written, p1, p2, 1));
                return;
            }
            boolean mode1 = couple1 != null;
            PumlEntity[] couple = mode1 ? couple1 : couple2;
            PumlEntity associed = mode1 ? written.end2.entity : written.end1.entity;
            List<Association> same = sameCouples(couple);
            if (same.size() > 1) {
                d.problem(line, "Cannot have more than 2 assocications");
                return;
            }
            Association a = new Association(couple[0], couple[1]);
            if (same.isEmpty()) {
                PumlLink existing = foundLink(couple[0], couple[1]);
                if (existing == null) {
                    existing = plainLink(couple[0], couple[1]);
                } else {
                    d.links.remove(existing);
                }
                int length = 1;
                if (existing.length == 1 && couple[0] != couple[1]) {
                    length = 2;
                }
                if (existing.length == 2 && couple[0] == couple[1]) {
                    length = 2;
                }
                PumlLink[] halves = split(existing, a.point, existing.length, existing.length);
                halves[1].end1.label = null;
                mark(halves);
                a.entity1ToPoint = halves[0];
                a.pointToEntity2 = halves[1];
                d.links.add(halves[0]);
                d.links.add(halves[1]);
                a.pointToAssocied = mode1 ? withEnds(written, a.point, associed, length)
                        : withEnds(written, associed, a.point, length);
                a.pointToAssocied.data.put(PumlLink.PART, "class");
                d.links.add(a.pointToAssocied);
            } else {
                Association other = same.get(0);
                if (other.entity1ToPoint != null && other.entity1ToPoint.length == 1) {
                    other.entity1ToPoint.length = 2;
                    other.pointToEntity2.length = 2;
                    other.pointToAssocied.length = 1;
                }
                PumlLink existing = foundLink(couple[0], couple[1]);
                if (existing == null) {
                    existing = plainLink(couple[0], couple[1]);
                } else {
                    d.links.remove(existing);
                }
                PumlLink[] halves = split(existing, a.point, 2, 2);
                mark(halves);
                a.entity1ToPoint = halves[0];
                a.pointToEntity2 = halves[1];
                d.links.add(halves[0]);
                d.links.add(halves[1]);
                if (other.pointToAssocied.end1.entity.kind.equals(PumlEntity.ASSOCIATION_POINT)) {
                    int at = d.links.indexOf(other.pointToAssocied);
                    PumlLink inv = inverse(other.pointToAssocied);
                    inv.data.put(PumlLink.PART, "class");
                    d.links.remove(at);
                    d.links.add(inv);
                    other.pointToAssocied = inv;
                }
                a.pointToAssocied = withEnds(written, a.point, associed, 1);
                a.pointToAssocied.data.put(PumlLink.PART, "class");
                d.links.add(a.pointToAssocied);
                PumlLink between = plainLink(other.point, a.point);
                between.length = 1;
                between.hidden = true;
                d.links.add(between);
            }
            associations.add(a);
        }

        private void insertPointBetween(PumlEntity a, PumlEntity b, PumlEntity point) {
            PumlLink existing = foundLink(a, b);
            if (existing == null) {
                existing = plainLink(a, b);
            } else {
                d.links.remove(existing);
            }
            PumlLink[] halves = split(existing, point, existing.length, existing.length);
            d.links.add(halves[0]);
            d.links.add(halves[1]);
        }

        private List<Association> sameCouples(PumlEntity[] couple) {
            List<Association> same = new ArrayList<>();
            for (Association a : associations) {
                if (a.sameCouple(couple[0], couple[1])) {
                    same.add(a);
                }
            }
            return same;
        }
    }

    private static final Rx.Compiled MAP_LINKED_ROW = new Rx().group("KEY", "(.*?)").group("ARROW", "(\\*-+_?\\>)")
            .group("TARGET", "(.*)").end();
    private static final Rx.Compiled BOTH_LABELS = new Rx().add(G).group("A", "(" + NG + "+)").add(G).group("B", "(" + NG + "+)")
            .add(G).group("C", "(" + NG + "+)").add(G).end();
    private static final Rx.Compiled FIRST_LABEL_ONLY = new Rx().add(G).group("A", "(" + NG + "+)").add(G)
            .group("B", "(" + NG + "+)").end();
    private static final Rx.Compiled SECOND_LABEL_ONLY = new Rx().group("A", "(" + NG + "+)").add(G).group("B", "(" + NG + "+)")
            .add(G).end();
    private static final Rx.Compiled COUPLE_ONLY = new Rx().add("\\(" + S0).group("A", "(" + SINGLE2 + ")").add(S0 + "," + S0)
            .group("B", "(" + SINGLE2 + ")").add(S0 + "\\)").end();

}
