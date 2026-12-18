package io.ltr8.tson.http.experiment.events.socket;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.TypeRef;

import java.util.Optional;

/** An event a {@code socket.protocol} declares: the type each delivery carries, or none. */
@Typename(name = "socket.event")
public record SocketEvent(Optional<TypeRef> payload) {
}
