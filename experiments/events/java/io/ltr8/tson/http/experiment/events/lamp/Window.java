package io.ltr8.tson.http.experiment.events.lamp;

/** The request of a bounded read of past events: how far back to look. */
public record Window(int minutes) {
}
