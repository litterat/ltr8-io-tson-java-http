package io.ltr8.tson.rest.probe.operationrefinement;

import java.util.Map;

/** A rest projection: its resources keyed by path template. */
public record Http(Map<String, Resource> resources) {
}
