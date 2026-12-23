package io.ltr8.tson.rest.experiment.events.lamp;

/** {@code heat}: what the lamp reports when it overheats; the payload of {@code overheated}, the item of {@code recent}. */
public record Heat(int celsius) {
}
