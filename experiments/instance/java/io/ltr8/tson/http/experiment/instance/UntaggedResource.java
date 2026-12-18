package io.ltr8.tson.http.experiment.instance;

import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.schema.Exchange;

import java.util.Map;

/**
 * {@code instance.resource}'s shape with no {@code @Typename}: what the object writer tags a subtype with when its class
 * carries none. Written by {@code ListingDerivationProbe}, never bound.
 */
public record UntaggedResource(Map<String, ValueRef<Exchange>> exchanges) implements ListedObject {
}
