package io.ltr8.tson.http;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.service.TsonServiceSchema;

import java.util.List;

/** The one way this module's schema holders build a {@code Tson}: the standard libraries, then their own. */
final class Libraries {

    private Libraries() {
    }

    /**
     * A {@code Tson} over {@link TsonServiceSchema#STANDARD} and then {@code libraries}, in order, under {@code
     * config}.
     */
    static Tson tson(List<TsonLibrary> libraries, ProcessorConfig config) {
        return Tson.builder().libraries(TsonServiceSchema.STANDARD).libraries(libraries).config(config).build();
    }
}
