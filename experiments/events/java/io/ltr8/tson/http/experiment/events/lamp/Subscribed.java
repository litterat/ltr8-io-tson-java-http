package io.ltr8.tson.http.experiment.events.lamp;

/** {@code subscribed}: the response of {@code subscribe}, naming the subscription later events are delivered under. */
public record Subscribed(String subscription) {
}
