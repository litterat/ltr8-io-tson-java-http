package io.ltr8.tson.rest.experiment.instance;

import java.util.SequencedMap;

/** {@code instance.listing} bound with its objects as a {@link SequencedMap}, to measure what order the reader keeps. */
public record SequencedListing(SequencedMap<String, ListedObject> objects) {
}
