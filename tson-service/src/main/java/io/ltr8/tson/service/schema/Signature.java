package io.ltr8.tson.service.schema;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.TypeRef;

import java.util.List;
import java.util.Optional;

/**
 * The transport-neutral contract of one request-and-reply: what {@link Exchange} and an inline {@code Operation}
 * share. Its slots are typed {@code meta.type_ref}, so each name is a type the resolver judged; nothing here
 * declares that.
 */
@Typename(name = "service.signature")
public record Signature(Optional<TypeRef> request, Optional<TypeRef> response, List<TypeRef> errors) {

    public Signature {
        errors = errors == null ? List.of() : List.copyOf(errors);
    }
}
