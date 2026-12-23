package io.ltr8.tson.rest.probe.schemasplit;

import io.ltr8.bind.annotation.AnnotatedMap;

/** One path's endpoints keyed by verb, each verb key keeping the annotations written before it. */
public record Resource(AnnotatedMap<String, Endpoint> endpoints) {
}
