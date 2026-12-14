package com.graphinout.reader.plantuml.pure;

import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.text.StringLocated;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.google.common.truth.Truth.assertThat;
import static com.google.common.truth.Truth.assertWithMessage;

/**
 * The preprocessor gives the same lines as PlantUML's, which is the oracle here: each snippet is run through both.
 */
class PumlPreprocessorTest {

    static {
        System.setProperty("PLANTUML_SECURITY_PROFILE", "SANDBOX");
        System.setProperty("java.awt.headless", "true");
    }

    /** Snippets, each the body of one diagram. */
    private static final String[] SNIPPETS = {
            // legacy defines, concatenation
            """
            !define ENTITY class
            !define table(x) class x << (T,#FFAAAA) >>
            !define pk(x) <u>x</u>
            !define pre(a,b) a##_##b
            ENTITY Foo
            table(Bar) {
              pk(id) : int
              pre(my, field) : int
            }
            """,
            // definelong
            """
            !definelong box(name, kind)
            class name
            note right of name : kind
            !enddefinelong
            box(A, first)
            box(B, second)
            """,
            // variables, arithmetic, strings, conditional assignment
            """
            !$n = 3
            !$s = "Abc"
            !$n ?= 7
            !$m ?= 2 * $n + 1
            !$t = $s + "-" + $n
            class C$n
            class $t
            class "M $m"
            """,
            // conditions
            """
            !$mode = "full"
            !$level = 2
            !if $mode == "full" && $level > 1
            class Full
            !elseif $mode == "short"
            class Short
            !else
            class Other
            !endif
            !ifdef UNDEFINED
            class Never
            !else
            class Always
            !endif
            !define FLAG
            !ifdef FLAG || OTHER
            class Flagged
            !endif
            !undef FLAG
            !ifndef FLAG
            class Unflagged
            !endif
            !if (1 + 2) * 3 == 9
            !if %not(0)
            class Nested
            !endif
            !endif
            """,
            // loops
            """
            !$i = 0
            !while $i < 3
            class W$i
            !$i = $i + 1
            !endwhile
            !foreach $x in ["a", "b", "c"]
            class F_$x
            !endfor
            !foreach $k in {"one": 1, "two": 2}
            class K_$k
            !endfor
            """,
            // JSON data
            """
            !$data = {"name": "Shop", "items": [{"id": 1, "label": "Cart"}, {"id": 2, "label": "Order"}]}
            class $data.name
            class $data.items[1].label
            !foreach $it in $data.items
            class "$it.label" as I$it.id
            !endfor
            !$multi = {
              "a": "Alpha",
              "b": ["x", "y"]
            }
            class $multi.a
            class %size($multi.b)
            """,
            // functions and procedures
            """
            !function $double($x)
            !return $x * 2
            !endfunction
            !function $greet($who, $greeting = "Hello") return $greeting + " " + $who
            !procedure $cls($name, $stereo = "")
            class $name <<$stereo>>
            !endprocedure
            !unquoted procedure Pair(a, b)
            a --> b
            !endprocedure
            class "D %string($double(21))"
            class "$greet('World')"
            class "$greet($greeting = 'Hi', $who = 'You')"
            $cls("Proc", "s1")
            $cls(Named, $stereo = "s2")
            Pair(Left, Right)
            """,
            // a procedure called within a line, local and global variables
            """
            !procedure $emit($x)
            !local $y = $x + "_local"
            !global $g = $x + "_global"
            class $y
            !endprocedure
            note as N1
            before $emit("P") after
            end note
            class $g
            """,
            // built-in functions
            """
            !$s = "Hello World"
            class "%strlen($s) %strpos($s, 'World') %substr($s, 6) %substr($s, 0, 5)"
            class "%upper($s) %lower($s) %intval('42') %mod(17, 5) %chr(65) %dec2hex(255) %hex2dec('ff')"
            !$parts = %splitstr("a,b;c", ",;")
            class "%size($parts) $parts[2] %get_json_type($parts)"
            class "%boolval('true') %function_exists('$f') %variable_exists('$s') %true() %false()"
            !$dummy = %set_variable_value("$dyn", "set")
            class "%get_variable_value('$dyn') %eval('2 * 3 + 1') %ord('A') %dollar()%percent()"
            !$obj = {"k": 1}
            class "%json_key_exists($obj, 'k') %json_key_exists($obj, 'z')"
            !function $f($a)
            !return $a + "!"
            !endfunction
            class "%call_user_func('$f', 'called')"
            """,
            // an error: PlantUML stops there too
            """
            class Before
            class "%get_json_keys(%str2json('{\\"q\\": 1}'))"
            class After
            """,
            // newlines in displays
            """
            class "First%newline()Second"
            class A
            A --> A : one%n()two
            """,
            // subs, assert, log, a function declared in a false branch
            """
            !startsub PART
            class InSub
            !endsub
            !includesub PART
            !assert 1 + 1 == 2 : "math"
            !log logged
            !if %false()
            !function $hidden()
            !return "Hidden"
            !endfunction
            !endif
            class $hidden()
            """,
    };

    @Test
    void sameLinesAsPlantUml() {
        List<String> differing = new ArrayList<>();
        for (String snippet : SNIPPETS) {
            String text = "@startuml\n" + snippet + "@enduml\n";
            List<String> theirs = theirs(text);
            List<String> ours = ours(text);
            if (!theirs.equals(ours)) {
                differing.add("---\n" + snippet + "PlantUML: " + theirs + "\nours:     " + ours);
            }
        }
        assertWithMessage("snippets preprocessed differently").that(differing).isEmpty();
    }

    @Test
    void neverReadsFilesOrEnvironment() {
        String text = """
                @startuml
                !include /etc/passwd
                !include_once https://example.com/x.puml
                !includeurl https://example.com/y.puml
                !import lib.zip
                !includedef DEF
                !includesub other.puml!PART
                !theme cerulean from https://example.com/themes
                class "%getenv('HOME') %load_json('a.json') %file_exists('/etc/passwd') %filename()"
                @enduml
                """;
        List<PumlSource.Line> lines = PumlSource.diagrams(text).get(0);
        List<String> problems = new ArrayList<>();
        for (PumlSource.Line line : lines) {
            if (line.problem != null) {
                problems.add(line.problem);
            }
        }
        assertThat(problems).hasSize(10);
        PumlDiagram d = PumlClassParser.parse(lines);
        assertThat(d.data).containsEntry("plantuml:theme", "cerulean");
    }

    @Test
    void errorsStopThePreprocessing() {
        List<PumlSource.Line> lines = PumlSource.diagrams("""
                @startuml
                class Before
                !assert 1 == 2 : "broken"
                class After
                @enduml
                """).get(0);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1).problem).isEqualTo("Assertion error : broken");
    }

    private static List<String> theirs(String text) {
        List<String> out = new ArrayList<>();
        List<StringLocated> data = new SourceStringReader(text).getBlocks().get(0).getData();
        for (StringLocated sl : data) {
            if (sl.getPreprocessorError() != null) {
                out.add("PROBLEM");
                continue;
            }
            String s = sl.getString()
                    .replace("\uE100", "\\n").replace("\uE101", "\\l").replace("\uE102", "\\r")
                    .replace("\uE110", "\\\\").replace("\uE111", "\t");
            String t = s.trim();
            if (!t.isEmpty() && !t.startsWith("@startuml") && !t.startsWith("@enduml")) {
                out.add(t);
            }
        }
        return out;
    }

    private static List<String> ours(String text) {
        List<String> out = new ArrayList<>();
        for (PumlSource.Line line : PumlSource.diagrams(text).get(0)) {
            String t = line.problem != null ? "PROBLEM" : line.text.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

}
