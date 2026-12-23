package io.ltr8.tson.rest.experiment.instance;

import java.util.LinkedHashMap;

/** {@code instance.listing} bound with its objects as a {@link LinkedHashMap}, to measure what order the reader keeps. */
public record LinkedListing(LinkedHashMap<String, ListedObject> objects) {
}
