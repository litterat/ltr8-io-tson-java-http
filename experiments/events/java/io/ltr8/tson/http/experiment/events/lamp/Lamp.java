package io.ltr8.tson.http.experiment.events.lamp;

/**
 * The exchanges a client calls on the lamp, joined to {@code lamp-1.tn}'s {@code lamp}. {@code subscribe} is an
 * ordinary exchange; what makes it a subscription is that its implementation opens an emitter. {@code recent} is
 * request-only to bind, since bind refuses a publisher-returning method: its items go out through a {@link LampFeed}
 * emitter while the call is in scope, and its return follows when the method returns.
 */
public interface Lamp {

    Reading reading();

    void dim(Level level);

    Subscribed subscribe(Subscription subscription);

    void recent(Window window);
}
