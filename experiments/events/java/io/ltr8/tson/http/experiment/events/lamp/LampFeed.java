package io.ltr8.tson.http.experiment.events.lamp;

/**
 * The items of the lamp's streamed exchanges, one method per streamed exchange, named as it is and taking its item
 * type. Bind reads it as a protocol of request-only exchanges like any listener: the server emits through a proxy over
 * it, and the client receives through a handler over its own implementation.
 */
public interface LampFeed {

    void recent(Heat heat);
}
