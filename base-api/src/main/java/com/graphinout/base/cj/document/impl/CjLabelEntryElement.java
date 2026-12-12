package com.graphinout.base.cj.document.impl;

import com.graphinout.base.cj.document.CjType;
import com.graphinout.base.cj.document.ICjLabelEntryMutable;
import com.graphinout.base.cj.writer.ICjWriter;

import org.jspecify.annotations.Nullable;

public class CjLabelEntryElement extends CjHasDataElement implements ICjLabelEntryMutable {


    private @Nullable String language;
    private String value;

    @Override
    public CjType cjType() {
        return CjType.LabelEntry;
    }

    @Override
    public void fire(ICjWriter cjWriter, boolean sort) {
        cjWriter.labelEntryStart();
        // streaming order: language, value, data
        cjWriter.maybe(language, cjWriter::language);
        cjWriter.value(value);
        fireDataMaybe(cjWriter);
        cjWriter.labelEntryEnd();
    }

    public void language(@Nullable String language) {
        this.language = language;
    }

    @Nullable
    @Override
    public String language() {
        return language;
    }

    public void setLanguage(@Nullable String language) {
        this.language = language;
    }

    public void setValue(String value) {
        this.value = value;
    }

    public void value(String value) {
        this.value = value;
    }

    @Override
    public String value() {
        return value;
    }

}
