package io.ltr8.tson.rest.probe.affordance;

import io.ltr8.bind.annotation.Field;
import io.ltr8.tson.schema.meta.ValueRef;

import java.util.List;
import java.util.Optional;

/** An endpoint reading or writing a property, by the verb it sits under. */
public record State(Optional<Integer> status, @Field("media_types") List<String> mediaTypes,
                    ValueRef<Property> property) implements Endpoint {
}
