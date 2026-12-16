package com.graphinout.reader.tgf;

import com.graphinout.base.AbstractReaderTest;
import com.graphinout.base.gio.GioReader;
import com.graphinout.foundation.pure.input.ContentError;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

class TgfReaderAllResourcesTest extends AbstractReaderTest {

    protected List<ContentError> expectedErrors(String resourceName) {
        if (resourceName.endsWith("text/tgf/AFs/no-nodes.tgf")) {
            return Arrays.asList(new ContentError(ContentError.ErrorLevel.Warn, "No nodes found", null));
        }
        return Collections.emptyList();
    }

    @Override
    protected List<GioReader> readersToTest() {
        return Arrays.asList(new TgfReader());
    }

}
