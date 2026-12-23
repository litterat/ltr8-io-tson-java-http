package io.ltr8.tson.rest.experiment.events;

import io.ltr8.bind.DataExchange;
import io.ltr8.bind.DataExchangeHandler;
import io.ltr8.bind.DataProtocol;
import io.ltr8.tson.schema.meta.TypeRef;
import io.ltr8.tson.service.TsonServiceProtocol;
import io.ltr8.tson.service.schema.Exchange;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.tree.TsonValue;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The client end of a {@link Connection}: a stub over a joined protocol whose calls become call packets, a listener
 * receiving events through bind's handler, and a feed receiving a streamed exchange's items the same way. Nothing in it
 * names the lamp.
 *
 * <p>Every message is read as {@code to_client} and routed by its tag, through a table built from the protocols when
 * the client is wired: {@code <exchange>_return} completes the open call its {@code id} names, {@code
 * <exchange>_item} goes to the feed while that call is open, and {@code <event>_event} to the listener. A return or
 * an item for a call that is not open is refused, which is where an item after its stream's end is caught on the wire.
 */
final class PacketClient {

    private final Packets packets;
    private final Connection connection;
    private final Runnable transport;
    private final Map<String, Route> routes = new HashMap<>();
    private final Map<String, Object> open = new LinkedHashMap<>();
    private final Map<String, Object> answered = new HashMap<>();
    private int next;

    /** Where a received tag goes: a handler, the exchange it delivers to, and the payload's type and class. */
    private record Route(Kind kind, DataExchangeHandler handler, DataExchange exchange, String type, Class<?> bound) {
    }

    private enum Kind { RETURN, ITEM, EVENT }

    /** {@code transport} moves what this client wrote to the server and the server's answers back. */
    PacketClient(Packets packets, Connection connection, Runnable transport) {
        this.packets = packets;
        this.connection = connection;
        this.transport = transport;
    }

    /**
     * A stub over {@code calls}: each method writes a call packet, runs the transport, and reads until its return,
     * whose response it binds and answers.
     */
    <T> T stub(TsonServiceProtocol<T> calls) {
        Protocol declared = packets.declared(calls);
        calls.exchanges().forEach((name, java) -> {
            Exchange signature = declared.exchanges().get(name.name());
            routes.put(name.name() + "_return", new Route(Kind.RETURN, null, java,
                    signature.response().map(TypeRef::name).orElse(null),
                    java.response().map(response -> response.dataClass()).orElse(null)));
        });
        return Packets.proxy(calls.dataProtocol(), (java, request) -> {
            String method = Packets.schemaName(calls, java).name();
            String id = "c" + ++next;
            open.put(id, method);
            connection.toServer().add(packets.call(calls.schemaId(), method, id, request));
            transport.run();
            receive();
            if (open.containsKey(id)) {
                throw new IllegalStateException("'" + method + "' call " + id + " has no return yet");
            }
            return answered.remove(id);
        });
    }

    /** Delivers the events of {@code events} to {@code listener}. */
    <L> void listen(TsonServiceProtocol<L> events, L listener) {
        DataExchangeHandler handler = events.dataProtocol().handler(listener);
        Protocol declared = packets.declared(events);
        events.exchanges().forEach((name, java) -> routes.put(name.name() + "_event", new Route(Kind.EVENT, handler,
                java, declared.exchanges().get(name.name()).request().map(TypeRef::name).orElse(null),
                java.request().map(request -> request.dataClass()).orElse(null))));
    }

    /**
     * Delivers the items of every exchange of {@code calls} carrying {@code @socket.items} to {@code receiver}, a feed
     * whose methods are named for those exchanges.
     */
    <F> void feed(TsonServiceProtocol<?> calls, Class<F> type, F receiver) {
        DataProtocol<F> protocol = packets.protocol(type);
        DataExchangeHandler handler = protocol.handler(receiver);
        Protocol declared = packets.declared(calls);
        declared.exchanges().forEach((name, signature) -> {
            Optional<TypeRef> items = declared.exchanges().getAnnotations(name).value("socket.items", TypeRef.class);
            items.ifPresent(item -> {
                DataExchange java = protocol.exchange(name).orElseThrow(() -> new IllegalArgumentException(
                        type.getName() + " has no method for the items of '" + name + "'"));
                routes.put(name + "_item", new Route(Kind.ITEM, handler, java, item.name(),
                        java.request().orElseThrow().dataClass()));
            });
        });
    }

    /** Reads and routes every message waiting on the connection, in order; a refused message throws. */
    void receive() {
        for (String text = connection.toClient().poll(); text != null; text = connection.toClient().poll()) {
            route(text);
        }
    }

    private void route(String text) {
        TsonValue packet = packets.read(text, "to_client");
        String tag = packet.typeRef().orElseThrow();
        Route route = routes.get(tag);
        if (route == null) {
            throw new IllegalStateException("'" + tag + "' is a packet of the wire schema this client has no route "
                    + "for -- wire the protocol it belongs to");
        }
        switch (route.kind()) {
            case RETURN -> {
                String id = requireOpen(tag, packet);
                open.remove(id);
                TsonValue response = packet.get("response");
                answered.put(id, route.type() == null ? null
                        : packets.bind(response, route.type(), route.bound()));
            }
            case ITEM -> {
                requireOpen(tag, packet);
                deliver(route, packets.bind(packet.get("item"), route.type(), route.bound()));
            }
            case EVENT -> deliver(route, route.type() == null ? null
                    : packets.bind(packet.get("payload"), route.type(), route.bound()));
        }
    }

    private String requireOpen(String tag, TsonValue packet) {
        String id = packet.get("id").asString().orElseThrow();
        if (!open.containsKey(id)) {
            throw new IllegalStateException("'" + tag + "' for call " + id + ", which is not open: a return or an item "
                    + "after its call's end, or for a call this client never made");
        }
        return id;
    }

    private static void deliver(Route route, Object payload) {
        try {
            route.handler().handle(route.exchange(), payload);
        } catch (Throwable thrown) {
            throw new IllegalStateException("delivering to " + route.exchange() + " threw", thrown);
        }
    }
}
