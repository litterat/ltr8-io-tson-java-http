package io.ltr8.tson.rest.probe.field;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.TypeRef;

/** A method, the value a reference reaches, bound for {@code UpstreamGapsTest}'s field-step probe. */
@Typename(name = "method")
public record Method(TypeRef request) {
}
