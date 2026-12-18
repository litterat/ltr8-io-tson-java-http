package io.ltr8.tson.http.experiment.events.socket;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.schema.meta.ValueRef;

import java.util.List;

/**
 * A WebSocket endpoint for protocols: the protocols a client calls, the protocols the server calls as events, the
 * path the upgrade is requested at and the subprotocol a client offers. Each reference is delivered the value of the
 * entry it names, whichever record that entry binds to.
 */
@Typename(name = "socket.projection")
public record SocketProjection(List<ValueRef<Object>> binds, List<ValueRef<Object>> emits, String path,
                               String subprotocol) {

    public SocketProjection {
        binds = List.copyOf(binds);
        emits = emits == null ? List.of() : List.copyOf(emits);
    }
}
