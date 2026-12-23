package io.ltr8.tson.rest.probe.affordance;

import io.ltr8.tson.schema.meta.ValueRef;

/** A path holding a property's current state. */
public record ServedProperty(ValueRef<Property> property) implements Live {
}
