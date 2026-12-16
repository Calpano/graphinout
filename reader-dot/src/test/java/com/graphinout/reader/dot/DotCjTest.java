package com.graphinout.reader.dot;

import com.graphinout.base.cj.CjAssert;
import com.graphinout.base.cj.document.CjDocuments;
import com.graphinout.base.cj.document.ICjDocument;
import com.graphinout.testdata.TestFileUtil;
import com.graphinout.foundation.pure.input.ContentError;
import com.graphinout.base.input.SingleInputSourceOfString;
import com.graphinout.base.text.TextReader;
import com.graphinout.base.text.TextWriterOnStringBuilder;
import io.github.classgraph.Resource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.slf4j.LoggerFactory.getLogger;

/**
 * Round-trips every DOT fixture through CJ.
 * <p>
 * Both tests skip the fixtures tagged {@code --INVALIDdot}. Graphviz' own {@code dot} reports a syntax error for each:
 * <ul>
 *   <li>{@code edge-mid-attrs}: {@code A -> B [color=red] -> C}: an attribute list ends the statement, so it cannot
 *       stand in the middle of an edge chain</li>
 *   <li>{@code edge-multi-mid-attrs}: the same, twice in one chain</li>
 *   <li>{@code node-attrs-before-edge}: {@code A [label="x"] -> B}: the same, after the first node</li>
 *   <li>{@code group-with-subgraph}: <code>{ B, subgraph { C; D } }</code>: a comma list holds node ids, not
 *       subgraphs</li>
 *   <li>{@code gen12-html-gt-in-text}: {@code <<B>2 > 1</B>>}: unescaped {@code >} in the text of an HTML label</li>
 *   <li>{@code gen15-html-attr-gt}: {@code <B title=">">}: unescaped {@code >} in an HTML attribute</li>
 *   <li>{@code gen16-html-attr-lt}: {@code <B title="<">}: unescaped {@code <} in an HTML attribute</li>
 *   <li>{@code simple2}: {@code A -- B} in a {@code digraph}, which only allows {@code ->}</li>
 * </ul>
 */
class DotCjTest {

    private static final Logger log = getLogger(DotCjTest.class);

    @ParameterizedTest(name = "{index}: {0}")
    @MethodSource("com.graphinout.reader.dot.DotTests#dotResources")
    @DisplayName("Test DOT->CjDoc->DOT (all)")
    void test_Dot_Cj_Dot(String displayName, Resource resource) throws IOException {
        // A --INVALIDdot fixture is rejected by the parser, so there is no CJ document to round-trip here.
        // An abort records a real skip with a reason; a bare `return` would report a PASS having asserted
        // nothing. That the rejection HAPPENS is asserted by DotTextReaderTest#shouldWorkAsIntended.
        Assumptions.assumeFalse(TestFileUtil.isInvalid(resource, "dot"),
                () -> "fixture is tagged --INVALIDdot; rejection is asserted in DotTextReaderTest: " + resource.getPath());

        String dotText1 = resource.getContentAsString();

        // DOT -> CJ
        ICjDocument cjDoc1;
        List<ContentError> contentErrors1 = new ArrayList<>();
        {
            DotLines2CjDocument dotLines2CjDocument = new DotLines2CjDocument(contentErrors1::add);
            TextReader.read(dotText1, dotLines2CjDocument);
            cjDoc1 = dotLines2CjDocument.resultDocument();
        }

        TextWriterOnStringBuilder textWriterOnStringBuilder = new TextWriterOnStringBuilder();
        CjDocument2Dot.toDotSyntax(cjDoc1, textWriterOnStringBuilder);
        String dotText2 = textWriterOnStringBuilder.toString();

        DotAssert.xAssertThatIsSameDotStrong(dotText2, dotText1, null);

        log.info("CJ: " + CjDocuments.toJsonString(cjDoc1));

    }

    @ParameterizedTest(name = "{index}: {0}")
    @MethodSource("com.graphinout.reader.dot.DotTests#dotResources")
    @DisplayName("Test DOT->CjDoc->DOT (all)")
    void test_Dot_Cj_Dot_Cj(String displayName, Resource resource) throws IOException {
        // A --INVALIDdot fixture is rejected by the parser, so there is no CJ document to round-trip here.
        // An abort records a real skip with a reason; a bare `return` would report a PASS having asserted
        // nothing. That the rejection HAPPENS is asserted by DotTextReaderTest#shouldWorkAsIntended.
        Assumptions.assumeFalse(TestFileUtil.isInvalid(resource, "dot"),
                () -> "fixture is tagged --INVALIDdot; rejection is asserted in DotTextReaderTest: " + resource.getPath());
        String dotText1 = resource.getContentAsString();
        SingleInputSourceOfString inputSource = SingleInputSourceOfString.of("test", dotText1);

        // DOT -> CJ
        ICjDocument cjDoc1;
        List<ContentError> contentErrors1 = new ArrayList<>();
        {
            DotLines2CjDocument dotLines2CjDocument = new DotLines2CjDocument(contentErrors1::add);
            TextReader.read(dotText1, dotLines2CjDocument);
            cjDoc1 = dotLines2CjDocument.resultDocument();
        }

        TextWriterOnStringBuilder textWriterOnStringBuilder = new TextWriterOnStringBuilder();
        CjDocument2Dot.toDotSyntax(cjDoc1, textWriterOnStringBuilder);
        String dotText2 = textWriterOnStringBuilder.toString();
        ICjDocument cjDoc2;
        List<ContentError> contentErrors2 = new ArrayList<>();
        {
            DotLines2CjDocument dotLines2CjDocument = new DotLines2CjDocument(contentErrors2::add);
            TextReader.read(dotText2, dotLines2CjDocument);
            cjDoc2 = dotLines2CjDocument.resultDocument();
        }

        CjAssert.xAssertThatIsSameCj(cjDoc2, cjDoc1, ()->{
            log.info("Resource: {}", resource.getURI());
            log.info("---CJ 1:\n----\n{}", CjDocuments.toJsonString(cjDoc1));
        });
    }


}
