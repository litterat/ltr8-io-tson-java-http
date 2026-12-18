package io.ltr8.tson.http.experiment.instance;

import io.ltr8.bind.annotation.Field;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.internet.Iri;

import java.util.Optional;

/**
 * {@code instance.document}: a document at a path, its media type and, for a schema, its {@code !!id}. {@link
 * Typename} is the tag the object writer writes for it at the abstract {@code instance.object} slot.
 */
@Typename(name = "instance.document")
public record ListedDocument(@Field("media_type") String mediaType, Optional<Iri> identity) implements ListedObject {
}
