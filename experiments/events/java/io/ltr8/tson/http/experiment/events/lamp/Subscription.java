package io.ltr8.tson.http.experiment.events.lamp;

/** A request record a subscribing method takes: which events the caller wants. */
public record Subscription(String topic) {
}
