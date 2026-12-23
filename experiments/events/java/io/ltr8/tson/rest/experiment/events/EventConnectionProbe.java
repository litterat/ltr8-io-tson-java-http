package io.ltr8.tson.rest.experiment.events;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.rest.experiment.events.lamp.Cooled;
import io.ltr8.tson.rest.experiment.events.lamp.Heat;
import io.ltr8.tson.rest.experiment.events.lamp.Lamp;
import io.ltr8.tson.rest.experiment.events.lamp.LampFeed;
import io.ltr8.tson.rest.experiment.events.lamp.Level;
import io.ltr8.tson.rest.experiment.events.lamp.Reading;
import io.ltr8.tson.rest.experiment.events.lamp.Shapes.LampEvents;
import io.ltr8.tson.rest.experiment.events.lamp.Shapes.MeltingEvents;
import io.ltr8.tson.rest.experiment.events.lamp.Subscribed;
import io.ltr8.tson.rest.experiment.events.lamp.Subscription;
import io.ltr8.tson.rest.experiment.events.lamp.Window;
import io.ltr8.tson.service.TsonServiceProtocol;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The interaction over one {@link Connection}, a queue of TSON document text per direction, with every packet read
 * and written through a {@code Tson} and dispatched through the join and bind's handler: the lamp of {@code lamp-1.tn}
 * (events as a second protocol, the form that joins today) over {@code lamp-wire-1.tn}. {@link PacketServer}, {@link
 * PacketClient} and {@link Packets} are the draft of dispatch from a call document, and name no lamp type.
 *
 * <p>Measured: a call is answered by a return, through a client stub over the same interface the server implements;
 * a subscribe is an ordinary call whose implementation opens an emitter, and an event emitted through it reaches the
 * client's listener; a streamed response is items while the call is in scope, then the return. Refused: an event the
 * protocol does not declare (at startup, by the join, for an emitter; on receipt, by the reader), a payload violating
 * its type (at its path), an item after its stream's end (by the emitter, and on the wire by the client), a packet sent
 * the wrong way round, and a packet whose tag and address disagree.
 */
class EventConnectionProbe {

    /** The lamp: a level, a subscription opening an emitter, and a history streamed through a feed. */
    static final class LampService implements Lamp {

        final PacketServer server;
        final TsonServiceProtocol<LampEvents> events;
        final LampFeed feed;
        LampEvents subscriber;
        int level = 50;

        LampService(PacketServer server, TsonServiceProtocol<LampEvents> events) {
            this.server = server;
            this.events = events;
            this.feed = server.feed(LampFeed.class);
        }

        @Override
        public Reading reading() {
            return new Reading(level);
        }

        @Override
        public void dim(Level to) {
            level = to.percent();
        }

        @Override
        public Subscribed subscribe(Subscription subscription) {
            subscriber = server.emitter(events, "s1");
            return new Subscribed("s1");
        }

        @Override
        public void recent(Window window) {
            for (int celsius : new int[] {80, 85, 91}) {
                feed.recent(new Heat(celsius));
            }
        }
    }

    /** What a client's listener and feed received, in order. */
    static final class Received implements LampEvents, LampFeed {

        final List<Object> events = new ArrayList<>();
        final List<Object> items = new ArrayList<>();

        @Override
        public void overheated(Heat heat) {
            events.add(heat);
        }

        @Override
        public void cooled(Cooled cooled) {
            events.add(cooled);
        }

        @Override
        public void recent(Heat heat) {
            items.add(heat);
        }
    }

    /** Both ends wired over one connection, every schema resolved and both joins made first, on this thread. */
    static final class Wired {

        final Tson tson = LampExamples.resolved(Map.of(), LampExamples.LAMP_ID, LampExamples.WIRE_ID);
        final Packets packets = new Packets(tson, LampExamples.WIRE_ID);
        final TsonServiceProtocol<Lamp> calls = TsonServiceProtocol.join(tson, LampExamples.LAMP_ID, "lamp",
                Lamp.class);
        final TsonServiceProtocol<LampEvents> events = TsonServiceProtocol.join(tson, LampExamples.LAMP_ID,
                "lamp_events", LampEvents.class);
        final Connection connection = Connection.open();
        final PacketServer server = new PacketServer(packets, connection);
        final LampService service = new LampService(server, events);
        final PacketClient client = new PacketClient(packets, connection, server::pump);
        final Received received = new Received();
        final Lamp lamp;
        final List<String> toClient = new ArrayList<>();

        Wired() {
            server.serve(calls, service);
            lamp = client.stub(calls);
            client.listen(events, received);
            client.feed(calls, LampFeed.class, received);
        }

        /** The packets waiting for the client, recorded, then received. */
        void receive() {
            toClient.addAll(connection.toClient());
            client.receive();
        }

        String packet(String body) {
            return "!!import:\"" + LampExamples.WIRE_ID + "\"\n" + body;
        }
    }

    // ── the interaction ─────────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A call packet is dispatched through the join and bind's handler and answered by a return packet.</b> The
     * client calls a stub over the interface the server implements; the request and response cross as packets the
     * reader judges. An exchange declaring no response answers {@code !void _}.
     */
    @Test
    void aCallIsDispatchedThroughTheJoinAndAnsweredByAReturn() {
        Wired wired = new Wired();
        List<String> sent = new ArrayList<>();
        Runnable record = () -> sent.addAll(wired.connection.toClient());
        assertEquals(new Reading(50), wired.lamp.reading());
        wired.lamp.dim(new Level(20));
        assertEquals(20, wired.service.level);
        assertEquals(new Reading(20), wired.lamp.reading());
        record.run();
        assertTrue(sent.isEmpty(), "the stub consumed every return it waited for");

        wired.connection.toServer().add(wired.packet(
                "!dim_call { interface: \"%s\"  method: dim  id: x1  request: { percent: 7 } }"
                        .formatted(LampExamples.LAMP_ID)));
        wired.server.pump();
        assertEquals(List.of(wired.packet("!dim_return { id: x1  response: !void _ }")),
                List.copyOf(wired.connection.toClient()));
    }

    /**
     * <b>A subscribe is an ordinary call whose implementation opens an emitter</b>, a proxy over the joined listener.
     * Each event emitted through it is written as an event packet naming the subscription, numbered from one, and the
     * client delivers it to its own listener through bind's handler, after reading the packet by its tag.
     */
    @Test
    void aSubscribeOpensAnEmitterAndEachEventReachesTheClientsListener() {
        Wired wired = new Wired();
        assertEquals(new Subscribed("s1"), wired.lamp.subscribe(new Subscription("heat")));
        wired.service.subscriber.overheated(new Heat(95));
        wired.service.subscriber.cooled(new Cooled(40));
        wired.receive();
        assertEquals(List.of(new Heat(95), new Cooled(40)), wired.received.events);
        assertEquals(wired.packet("!overheated_event { interface: \"%s\"  event: overheated  subscription: s1  seq: 1  "
                .formatted(LampExamples.LAMP_ID) + "payload: { celsius: 95 } }"), wired.toClient.getFirst());
        assertTrue(wired.toClient.get(1).contains("!cooled_event {"), wired.toClient.get(1));
        assertTrue(wired.toClient.get(1).contains("seq: 2"), wired.toClient.get(1));
    }

    /**
     * <b>A streamed response is items while the call is in scope, then the ordinary return.</b> The implementation
     * emits through a feed proxy, which takes the call's id from the scoped value the server binds around the handler;
     * the client delivers each item to its feed and completes the call on the return.
     */
    @Test
    void aStreamedResponseIsItemsThenTheReturn() {
        Wired wired = new Wired();
        wired.connection.toServer().add(wired.packet(
                "!recent_call { interface: \"%s\"  method: recent  id: r1  request: { minutes: 5 } }"
                        .formatted(LampExamples.LAMP_ID)));
        wired.server.pump();
        assertEquals(List.of(
                wired.packet("!recent_item { id: r1  seq: 0  item: { celsius: 80 } }"),
                wired.packet("!recent_item { id: r1  seq: 1  item: { celsius: 85 } }"),
                wired.packet("!recent_item { id: r1  seq: 2  item: { celsius: 91 } }"),
                wired.packet("!recent_return { id: r1  response: !void _ }")),
                List.copyOf(wired.connection.toClient()));
        wired.connection.toClient().clear();

        assertNull(invoke(() -> wired.lamp.recent(new Window(5))));
        assertEquals(List.of(new Heat(80), new Heat(85), new Heat(91)), wired.received.items);
    }

    // ── the refusals ────────────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>An event the protocol does not declare cannot be emitted, and is not received.</b> An emitter is built over a
     * joined listener, and the join refuses at startup a listener whose method no event of the protocol names. A packet
     * for an undeclared event names no type of the direction the client reads, so the reader refuses it before
     * anything is delivered.
     */
    @Test
    void anUndeclaredEventIsRefusedAtStartupAndOnReceipt() {
        Wired wired = new Wired();
        assertEquals("io.ltr8.tson.rest.experiment.events.lamp.Shapes$MeltingEvents.melted is no exchange of "
                + "'lamp_events' in '" + LampExamples.LAMP_ID + "', which declares [overheated, cooled] -- declare it "
                + "in the protocol, or take the method out of the interface", assertThrows(
                IllegalArgumentException.class, () -> TsonServiceProtocol.join(wired.tson, LampExamples.LAMP_ID,
                        "lamp_events", MeltingEvents.class)).getMessage());

        wired.connection.toClient().add(wired.packet(
                "!melted_event { interface: \"%s\"  event: melted }".formatted(LampExamples.LAMP_ID)));
        ReadException refused = assertThrows(ReadException.class, wired.client::receive);
        assertTrue(refused.diagnostic().message().startsWith("'melted_event' names no type of the scope holding "
                + "'to_client', where its tag is read"), refused.diagnostic().message());
        assertEquals(List.of(), wired.received.events);
    }

    /** <b>A payload violating its type is refused at its path</b>, and the listener receives nothing. */
    @Test
    void aPayloadViolatingItsTypeIsRefusedAtItsPath() {
        Wired wired = new Wired();
        wired.connection.toClient().add(wired.packet(
                "!overheated_event { interface: \"%s\"  event: overheated  seq: 1  payload: { celsius: hot } }"
                        .formatted(LampExamples.LAMP_ID)));
        Diagnostic refused = assertThrows(ReadException.class, wired.client::receive).diagnostic();
        assertEquals(Diagnostic.Code.ATOM_FORM_INVALID, refused.code());
        assertEquals("/payload/celsius", refused.path().orElseThrow());
        assertEquals("'int32': \"hot\" is not a valid integer -- only integer and based-integer forms are accepted "
                + "(§5.6)", refused.message());
        assertEquals(List.of(), wired.received.events);
    }

    /**
     * <b>An item after its stream's end is refused at both ends.</b> No schema can state it, since a document is
     * judged alone: the server's feed finds no call in scope once the handler has returned, and the client refuses an
     * item for a call whose return it has read.
     */
    @Test
    void anItemAfterTheEndIsRefused() {
        Wired wired = new Wired();
        assertEquals("LampFeed.recent emitted an item with no call in scope: an item after its stream's end, or from a "
                + "thread the call did not bind", assertThrows(IllegalStateException.class,
                () -> wired.service.feed.recent(new Heat(70))).getMessage());

        invoke(() -> wired.lamp.recent(new Window(5)));
        wired.connection.toClient().add(wired.packet("!recent_item { id: c1  seq: 3  item: { celsius: 99 } }"));
        assertEquals("'recent_item' for call c1, which is not open: a return or an item after its call's end, or for a "
                + "call this client never made", assertThrows(IllegalStateException.class, wired.client::receive)
                .getMessage());
        assertEquals(3, wired.received.items.size());
    }

    /** <b>A packet sent the wrong way round is refused</b>: the server reads every message as a call. */
    @Test
    void aPacketSentTheWrongWayIsRefused() {
        Wired wired = new Wired();
        wired.connection.toServer().add(wired.packet(
                "!overheated_event { interface: \"%s\"  event: overheated  payload: { celsius: 90 } }"
                        .formatted(LampExamples.LAMP_ID)));
        assertEquals("'overheated_event' is not a declared variant of 'to_server' -- expected one of [reading_call, "
                + "dim_call, subscribe_call, recent_call], or a type that IS-A exactly one",
                assertThrows(ReadException.class, wired.server::pump).diagnostic().message());
    }

    /** <b>A call whose tag and address disagree is refused by the reader</b>, before anything is dispatched. */
    @Test
    void aCallWhoseTagAndAddressDisagreeIsRefused() {
        Wired wired = new Wired();
        wired.connection.toServer().add(wired.packet(
                "!dim_call { interface: \"%s\"  method: reading  id: x1  request: { percent: 7 } }"
                        .formatted(LampExamples.LAMP_ID)));
        Diagnostic refused = assertThrows(ReadException.class, wired.server::pump).diagnostic();
        assertEquals(Diagnostic.Code.FIELD_FIXED, refused.code());
        assertEquals("/method", refused.path().orElseThrow());
        assertEquals(50, wired.service.level);
        assertTrue(wired.connection.toClient().isEmpty());
    }

    /** Runs {@code call}, answering {@code null}, so a {@code void} stub call reads as an expression. */
    static Object invoke(Runnable call) {
        call.run();
        return null;
    }
}
