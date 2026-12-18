package io.ltr8.tson.http.experiment.events;

import io.ltr8.bind.DataExchange;
import io.ltr8.bind.DataExchangeHandler;
import io.ltr8.bind.DataProtocol;
import io.ltr8.tson.schema.meta.TypeRef;
import io.ltr8.tson.service.TsonExchangeName;
import io.ltr8.tson.service.TsonServiceProtocol;
import io.ltr8.tson.service.schema.Exchange;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.tree.TsonValue;

import java.util.concurrent.atomic.AtomicLong;

/**
 * The server end of a {@link Connection}: one joined protocol answered through bind's handler, events emitted through a
 * proxy over a joined listener, and items emitted through a proxy over a feed interface while their call is in scope.
 * Nothing in it names the lamp.
 *
 * <p>A call is answered in order: its packet is read as {@code to_server}, the exchange its pinned {@code method}
 * names is found in the join, the request is bound to the exchange's request class, and the handler is invoked with
 * {@link #CALL} bound to the call, so a feed emitting during it writes items carrying the call's id. When the handler
 * returns, the return is written; an item emitted after that finds no call in scope and is refused.
 */
final class PacketServer {

    /** The call being answered, bound around the handler as {@code design/invoke.md} binds per-call context. */
    static final ScopedValue<OpenCall> CALL = ScopedValue.newInstance();

    /** A call in scope: its id, its exchange, and the count of items it has emitted. */
    record OpenCall(String id, TsonExchangeName exchange, AtomicLong items) {
    }

    private final Packets packets;
    private final Connection connection;
    private TsonServiceProtocol<?> calls;
    private Protocol declared;
    private DataExchangeHandler handler;

    PacketServer(Packets packets, Connection connection) {
        this.packets = packets;
        this.connection = connection;
    }

    /** Serves {@code calls} by {@code implementation}; the join was made at startup. */
    <T> void serve(TsonServiceProtocol<T> calls, T implementation) {
        this.calls = calls;
        this.declared = packets.declared(calls);
        this.handler = calls.dataProtocol().handler(implementation);
    }

    /** Answers every packet waiting on the connection, in order; a refused packet throws and stops the pump. */
    void pump() {
        for (String text = connection.toServer().poll(); text != null; text = connection.toServer().poll()) {
            answer(text);
        }
    }

    private void answer(String text) {
        TsonValue packet = packets.read(text, "to_server");
        String method = packet.get("method").asString().orElseThrow();
        String id = packet.get("id").asString().orElseThrow();
        TsonExchangeName name = new TsonExchangeName(calls.name(), method);
        DataExchange exchange = calls.exchange(name).orElseThrow();
        Exchange signature = declared.exchanges().get(method);
        Object request = exchange.request().map(java -> packets.bind(packet.get("request"),
                signature.request().map(TypeRef::name).orElseThrow(), java.dataClass())).orElse(null);
        Object response;
        try {
            response = ScopedValue.where(CALL, new OpenCall(id, name, new AtomicLong()))
                    .call(() -> handler.handle(exchange, request));
        } catch (Throwable thrown) {
            throw new IllegalStateException("'" + name + "' threw, and this draft writes no fault", thrown);
        }
        connection.toClient().add(packets.ret(method, id, response));
    }

    /**
     * An emitter over the listener {@code events} joins: each call writes an event packet under {@code subscription},
     * named as the schema names the event, numbered from one.
     */
    <L> L emitter(TsonServiceProtocol<L> events, String subscription) {
        AtomicLong seq = new AtomicLong();
        return Packets.proxy(events.dataProtocol(), (exchange, payload) -> {
            String event = Packets.schemaName(events, exchange).name();
            connection.toClient().add(packets.event(events.schemaId(), event, subscription, seq.incrementAndGet(),
                    payload));
            return null;
        });
    }

    /**
     * A feed over {@code type}, whose methods are named for the streamed exchanges of the protocol served: each call
     * writes an item of the call in scope, refusing one emitted with no call in scope or under another exchange's call.
     */
    <F> F feed(Class<F> type) {
        DataProtocol<F> protocol = packets.protocol(type);
        return Packets.proxy(protocol, (exchange, item) -> {
            if (!CALL.isBound()) {
                throw new IllegalStateException(type.getSimpleName() + "." + exchange.name() + " emitted an item with "
                        + "no call in scope: an item after its stream's end, or from a thread the call did not bind");
            }
            OpenCall call = CALL.get();
            if (protocol.exchange(call.exchange().name()).orElse(null) != exchange) {
                throw new IllegalStateException(type.getSimpleName() + "." + exchange.name() + " emitted an item "
                        + "during '" + call.exchange() + "', which streams no such item");
            }
            connection.toClient().add(packets.item(call.exchange().name(), call.id(), call.items().getAndIncrement(),
                    item));
            return null;
        });
    }
}
