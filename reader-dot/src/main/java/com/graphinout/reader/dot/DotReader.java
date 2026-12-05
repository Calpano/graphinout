package com.graphinout.reader.dot;

import com.graphinout.base.gio.GioReader;
import com.graphinout.base.cj.document.impl.CjDocumentElement;
import com.graphinout.base.cj.stream.CjStream2CjWriter;
import com.graphinout.base.cj.writer.CjWriter2CjStream;
import com.graphinout.base.cj.stream.ICjStream;
import com.graphinout.base.cj.writer.Cj2JsonWriter;
import com.graphinout.base.gio.GioFileFormat;
import com.graphinout.base.cj.util.CjSchemaValidator;
import com.graphinout.foundation.pure.input.ContentError;
import com.graphinout.base.input.InputSource;
import com.graphinout.base.input.SingleInputSource;
import com.graphinout.base.input.SingleInputSourceOfString;
import com.graphinout.foundation.pure.json.writer.impl.Json2StringWriter;
import com.graphinout.base.text.TextReader;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.function.Consumer;

import static com.graphinout.foundation.pure.functional.Nullables.ifPresentAccept;
import static org.slf4j.LoggerFactory.getLogger;

public class DotReader implements GioReader {

    public static final String FORMAT_ID = "dot";
    public static final GioFileFormat FORMAT = new GioFileFormat(FORMAT_ID, "DOT Text Format", ".dot", ".gv", ".dot.txt", ".gv.txt");
    private static final Logger log = getLogger(DotReader.class);
    private Consumer<ContentError> errorHandler;

    public static String readToCjJson(InputSource inputSource) throws IOException {
        Json2StringWriter json2StringWriter = new Json2StringWriter();
        Cj2JsonWriter cj2JsonWriter = new Cj2JsonWriter(json2StringWriter);
        CjStream2CjWriter cjStream2CjWriter = new CjStream2CjWriter(cj2JsonWriter, true);
        DotReader dotReader = new DotReader();
        dotReader.read(inputSource, cjStream2CjWriter);

        String json = json2StringWriter.jsonString();
        SingleInputSourceOfString jsonInputSource = new SingleInputSourceOfString(inputSource.name() +"-parsed", json);
        assert CjSchemaValidator.isValidCjCanonical(jsonInputSource);
        return json;
    }

    @Override
    public GioFileFormat fileFormat() {
        return FORMAT;
    }

    @Override
    public void read(InputSource inputSource, ICjStream cjStream) throws IOException {
        ifPresentAccept(errorHandler, cjStream::setContentErrorHandler);
        if (inputSource.isMulti())
            throw new IllegalArgumentException("Cannot handle multi-sources");
        SingleInputSource singleInputSource = inputSource.asSingle();
        String content = singleInputSource.getContentAsUtf8String();
        DotLines2CjDocument dotLines2CjDocument = new DotLines2CjDocument(errorHandler);
        // The source verbatim: see DotLines2CjDocument.content on why DOT must not
        // have its line breaks normalised.
        dotLines2CjDocument.content(content);
        CjDocumentElement cjDoc = dotLines2CjDocument.resultDocument();
        CjWriter2CjStream cjWriter2CjStream = new CjWriter2CjStream(cjStream);
        cjDoc.fire(cjWriter2CjStream, false);
    }

    @Override
    public void setContentErrorHandler(Consumer<ContentError> errorHandler) {
        this.errorHandler = errorHandler;
    }

}
