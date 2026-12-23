package io.ltr8.tson.rest.experiment.events.socket;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.Namespace;
import io.ltr8.tson.service.schema.Exchange;

/**
 * A protocol with events beside its exchanges, the value of an entry applying {@code socket.protocol}. {@code events}
 * is {@code null} where the protocol declares none.
 */
@Typename(name = "socket.protocol")
public record SocketProtocol(Namespace<Exchange> exchanges, Namespace<SocketEvent> events) {
}
