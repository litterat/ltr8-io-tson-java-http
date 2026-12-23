package io.ltr8.tson.rest.probe.affordance;

import io.ltr8.tson.schema.meta.Namespace;
import io.ltr8.tson.schema.meta.ValueRef;

import java.util.List;

/** A rest projection: the protocols it binds and its resources. */
public record Http(List<ValueRef<Protocol>> binds, Namespace<Resource> resources) {
}
