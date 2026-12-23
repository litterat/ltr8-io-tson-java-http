package io.ltr8.tson.rest.schema;

import io.ltr8.bind.annotation.AnnotatedMap;
import io.ltr8.bind.annotation.Typename;

/**
 * One path's endpoints, keyed by verb.
 *
 * <p>The keys are {@code String}, not {@link HttpVerb}, although the schema types them {@code rest.verb}: the
 * binder hands a map's keys back as text whatever the key type, so a {@code Map<HttpVerb, …>} component would hold
 * strings and lie about it. {@code TsonServiceDescription} converts.
 */
@Typename(name = "rest.resource")
public record Resource(AnnotatedMap<String, Endpoint> endpoints) {

    public Resource {
        endpoints = endpoints == null ? new AnnotatedMap<>() : endpoints;
    }
}
