package io.ltr8.tson.rest.experiment.events.lamp;

/** {@code cooled}: what the lamp reports when it has cooled, the payload of a second event. */
public record Cooled(int celsius) {
}
