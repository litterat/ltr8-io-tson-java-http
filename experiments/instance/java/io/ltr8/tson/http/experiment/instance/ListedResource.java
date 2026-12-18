package io.ltr8.tson.http.experiment.instance;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.schema.Exchange;

import java.util.Map;
import java.util.Optional;

/**
 * {@code instance.resource}: a path answering one exchange per verb, each a reference into the description, and the
 * path template it instantiates when it is not the template itself. {@link Typename} is the tag the object writer
 * writes for it at the abstract {@code instance.object} slot.
 */
@Typename(name = "instance.resource")
public record ListedResource(Map<String, ValueRef<Exchange>> exchanges, Optional<String> template)
        implements ListedObject {
}
