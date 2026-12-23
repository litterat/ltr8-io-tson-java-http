package io.ltr8.tson.rest;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.schema.TsonLibrary;

import java.util.List;

/** The one way this module's schema holders build a {@code Tson}: the standard libraries, then their own. */
final class Libraries {

    private Libraries() {
    }

    /**
     * A {@code Tson} over the standard libraries ({@code Tson.Builder.standard()}) and then {@code libraries}, in
     * order, under {@code config}.
     */
    static Tson tson(List<TsonLibrary> libraries, ProcessorConfig config) {
        return Tson.builder().standard().libraries(libraries).config(config).build();
    }
}
