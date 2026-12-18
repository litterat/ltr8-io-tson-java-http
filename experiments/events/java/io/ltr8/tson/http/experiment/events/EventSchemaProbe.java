package io.ltr8.tson.http.experiment.events;

import io.ltr8.bind.annotation.Annotations;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.http.TsonHttpSchema;
import io.ltr8.tson.http.experiment.events.lamp.Heat;
import io.ltr8.tson.http.experiment.events.lamp.Lamp;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.LampEvents;
import io.ltr8.tson.http.experiment.events.socket.SocketEvent;
import io.ltr8.tson.http.experiment.events.socket.SocketProjection;
import io.ltr8.tson.http.experiment.events.socket.SocketProtocol;
import io.ltr8.tson.schema.TsonSchema;
import io.ltr8.tson.schema.meta.RecordBody;
import io.ltr8.tson.schema.meta.RecordField;
import io.ltr8.tson.schema.meta.Top;
import io.ltr8.tson.schema.meta.TypeRef;
import io.ltr8.tson.schema.meta.ValueEntry;
import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.TsonExchangeName;
import io.ltr8.tson.service.TsonServiceProtocol;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.tree.TsonRecord;
import io.ltr8.tson.tree.TsonValue;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code events.tn}'s packets closed per declaration by a wire schema ({@code lamp-wire-1.tn}), the ways a
 * protocol can declare events today ({@code lamp-1.tn} and {@code lamp-socket-1.tn}), and the projection naming a
 * WebSocket endpoint ({@code socket.tn}'s {@code socket.projection}). Every test pins Revision 40's outcome.
 *
 * <p>Measured: every document resolves. An event and an item are typed by the protocol's own records, a violation
 * pointed into the payload; an event the protocol does not declare is no type of the wire; each direction is a choice
 * of the packets it carries, refusing a packet sent the wrong way; each call and event pins its address, so a tag and
 * an address that disagree are refused, at the cost of the closed entry no longer answering which parametric record it
 * applies. A return closed over {@code void} carries its response as {@code !void _}: a bare {@code _} is read as
 * absence and refused. A protocol type composing the real one with an {@code events} field loads, admits a streamed
 * exchange as a subtype value in {@code exchanges}, and is admitted wherever a {@code meta.ref<service.protocol>} is
 * wanted; but the join and the description reader read {@code service.protocol} by name and refuse it. Events as a
 * second request-only protocol load and join today, and a streamed exchange's item type rides an annotation. The
 * projection is a path, a subprotocol and the protocols it binds, and the wire schema is what the protocol determines.
 */
class EventSchemaProbe {

    static final Map<String, Class<?>> SOCKET = Map.of("socket.protocol", SocketProtocol.class, "socket.event",
            SocketEvent.class, "socket.projection", SocketProjection.class);

    static String packet(String body) {
        return "!!import:\"" + LampExamples.WIRE_ID + "\"\n" + body;
    }

    static Tson wire() {
        return LampExamples.resolved(Map.of(), LampExamples.WIRE_ID);
    }

    static Diagnostic only(List<Diagnostic> problems) {
        assertEquals(1, problems.size(), problems::toString);
        return problems.getFirst();
    }

    static Top entry(Tson tson, String id, String name) {
        return tson.schemaRegistry().get(id).orElseThrow().entries().get(name);
    }

    @Test
    void everyDocumentResolves() {
        Map<String, String> library = LampExamples.library();
        Tson tson = LampExamples.tson(library, SOCKET);
        LampExamples.FILES.keySet().forEach(id -> assertEquals(List.of(), tson.validateSchema(library.get(id)), id));
    }

    // ── packets ─────────────────────────────────────────────────────────────────────────────────────────────────

    /** An event, an item and a return are typed by the protocol's own records, and a violation points into the payload. */
    @Test
    void aPacketIsTypedByTheProtocolsOwnTypes() {
        Tson tson = wire();
        String event = packet("""
                !overheated_event {
                  interface: "%s"  event: overheated  subscription: s1  seq: 1
                  payload: { celsius: 91 }
                }""".formatted(LampExamples.LAMP_ID));
        assertEquals(List.of(), tson.validate(event));
        TsonValue read = tson.treeReader().read(event);
        assertEquals("overheated_event", read.typeRef().orElseThrow());
        assertEquals(91, read.at("/payload/celsius").asInt().orElseThrow());

        Diagnostic hot = only(tson.validate(event.replace("celsius: 91", "celsius: hot")));
        assertEquals(Diagnostic.Code.ATOM_FORM_INVALID, hot.code());
        assertEquals("/payload/celsius", hot.path().orElseThrow());

        assertEquals(List.of(), tson.validate(packet("!recent_item { id: c1  seq: 0  item: { celsius: 80 } }")));
        Diagnostic noItem = only(tson.validate(packet("!recent_item { id: c1  seq: 0 }")));
        assertEquals(Diagnostic.Code.FIELD_REQUIRED, noItem.code());
        assertEquals("/item", noItem.path().orElseThrow());
        assertEquals(List.of(), tson.validate(packet("!subscribe_return { id: c1  response: { subscription: s1 } }")));
    }

    /** A packet for an event the protocol does not declare names no type of the wire schema. */
    @Test
    void anUndeclaredEventIsNoTypeOfTheWire() {
        Tson tson = wire();
        String melted = packet("!melted_event { interface: \"https://lamp.example/\"  event: melted }");
        Diagnostic unknown = only(tson.validate(melted));
        assertEquals(Diagnostic.Code.UNKNOWN_TYPE, unknown.code());
        assertTrue(unknown.message().startsWith("'melted_event' is not in this compiled schema, whose types are ("),
                unknown.message());

        ReadException received = assertThrows(ReadException.class,
                () -> tson.treeReader().withSchema(LampExamples.WIRE_ID).readAs(melted, "to_client"));
        assertEquals("'melted_event' names no type of the scope holding 'to_client', where its tag is read -- expected "
                + "one of [reading_return, dim_return, subscribe_return, recent_item, recent_return, overheated_event, "
                + "cooled_event], or a type that IS-A exactly one ([TSON-SCHEMA] §5.4, §7.9)",
                received.diagnostic().message());
    }

    /** Each direction is a choice of the packets it carries, so a packet sent the wrong way round is no variant. */
    @Test
    void eachDirectionIsAChoiceOfThePacketsItCarries() {
        Tson tson = wire();
        String call = packet("!dim_call { interface: \"%s\"  method: dim  id: c1  request: { percent: 40 } }"
                .formatted(LampExamples.LAMP_ID));
        assertEquals("dim_call", tson.treeReader().withSchema(LampExamples.WIRE_ID).readAs(call, "to_server").typeRef()
                .orElseThrow());

        String event = packet("!cooled_event { interface: \"%s\"  event: cooled  payload: { celsius: 30 } }"
                .formatted(LampExamples.LAMP_ID));
        ReadException wrongWay = assertThrows(ReadException.class,
                () -> tson.treeReader().withSchema(LampExamples.WIRE_ID).readAs(event, "to_server"));
        assertEquals("'cooled_event' is not a declared variant of 'to_server' -- expected one of [reading_call, "
                + "dim_call, subscribe_call, recent_call], or a type that IS-A exactly one",
                wrongWay.diagnostic().message());
        assertThrows(ReadException.class,
                () -> tson.treeReader().withSchema(LampExamples.WIRE_ID).readAs(call, "to_client"));
    }

    /**
     * <b>Each call and event pins its address</b> ({@code dim_call => call<level> & { method: = dim }}), so a tag and an
     * address that disagree are a {@code FIELD_FIXED} refusal and the redundancy is checked. The address is still
     * written: omitted, it is a missing required field. The cost: a closing composed with its pin is no application,
     * so {@code applicationOf} answers nothing for it, where an unpinned closing names the parametric record it closes.
     */
    @Test
    void aPacketPinsItsAddress() {
        Tson tson = wire();
        Diagnostic method = only(tson.validate(packet(
                "!dim_call { interface: \"https://lamp.example/\"  method: reading  request: { percent: 1 } }")));
        assertEquals(Diagnostic.Code.FIELD_FIXED, method.code());
        assertEquals("/method", method.path().orElseThrow());
        assertEquals("'method' is fixed on 'dim_call' and cannot be given another value -- the schema declares it with "
                + "'=' (fixed); for a default the data may override, use '~'", method.message());

        Diagnostic event = only(tson.validate(packet(
                "!overheated_event { interface: \"https://lamp.example/\"  event: cooled  payload: { celsius: 1 } }")));
        assertEquals(Diagnostic.Code.FIELD_FIXED, event.code());
        assertEquals("/event", event.path().orElseThrow());

        Diagnostic omitted = only(tson.validate(packet(
                "!dim_call { interface: \"https://lamp.example/\"  request: { percent: 1 } }")));
        assertEquals(Diagnostic.Code.FIELD_REQUIRED, omitted.code());

        TsonSchema schema = tson.schemaRegistry().get(LampExamples.WIRE_ID).orElseThrow();
        assertTrue(schema.applicationOf("dim_call").isEmpty(), "a pinned closing is a composition, no application");
        assertTrue(schema.applicationOf("overheated_event").isEmpty());
        assertEquals("events.item", schema.applicationOf("recent_item").orElseThrow().head().name());
        assertEquals("return_plain", schema.applicationOf("dim_return").orElseThrow().head().name());
    }

    /**
     * <b>A return closed over {@code void} carries its response as {@code !void _}.</b> A bare {@code _} at the
     * response arm is read as the field's absence and refused, and an empty record is no void; so a stream's end, and
     * the return of any exchange declaring no response, is written with the tag.
     */
    @Test
    void aVoidResponseIsWrittenTagged() {
        Tson tson = wire();
        assertEquals(List.of(), tson.validate(packet("!recent_return { id: c1  response: !void _ }")));

        Diagnostic bare = only(tson.validate(packet("!recent_return { id: c1  response: _ }")));
        assertEquals(Diagnostic.Code.FIELD_REQUIRED, bare.code());
        assertEquals("'response' on 'recent_return' admits no absence", bare.message());

        Diagnostic empty = only(tson.validate(packet("!dim_return { id: c1  response: {} }")));
        assertEquals(Diagnostic.Code.TYPE_MISMATCH, empty.code());
        assertEquals("expected the void sentinel '_' for void, found {}", empty.message());

        Diagnostic none = only(tson.validate(packet("!recent_return { id: c1 }")));
        assertEquals(Diagnostic.Code.FIELD_GROUP, none.code());
    }

    // ── declaring events: (a) a protocol type composing the real one ────────────────────────────────────────────

    /**
     * <b>A protocol type composing the real one with an {@code events} field loads</b>, and a value tagged {@code
     * !socket.stream} is admitted in its {@code exchanges}, whose values are typed {@code service.exchange}. Bound to a
     * record of its own, the entry is still held as a tree: {@code exchanges} binds to {@code Namespace<Exchange>},
     * and the streamed exchange is no {@code Exchange}. Without the stream it binds.
     */
    @Test
    void aComposedProtocolLoadsAndAdmitsAStreamedExchange() {
        Map<String, String> library = LampExamples.library();
        Tson tson = LampExamples.tson(library, SOCKET);
        assertEquals(List.of(), tson.validateSchema(library.get(LampExamples.LAMP_SOCKET_ID)));
        ValueEntry lamp = assertInstanceOf(ValueEntry.class, entry(tson, LampExamples.LAMP_SOCKET_ID, "lamp"));
        assertEquals("socket.protocol", lamp.type());
        TsonRecord held = assertInstanceOf(TsonRecord.class, lamp.value());
        assertEquals("socket.stream", held.at("/exchanges/recent").typeRef().orElseThrow());
        assertEquals("heat", held.at("/exchanges/recent/items").as(TypeRef.class).orElseThrow().name());
        assertEquals("heat", held.at("/events/overheated/payload").as(TypeRef.class).orElseThrow().name());

        String noStream = library.get(LampExamples.LAMP_SOCKET_ID)
                .replace("lamp-socket-1.tn\"", "lamp-socket-2.tn\"")
                .replace("@service.safe recent     => !socket.stream { request: window  items: heat }", "");
        Map<String, String> variant = LampExamples.library();
        variant.put(LampExamples.BASE + "lamp-socket-2.tn", noStream);
        Tson bound = LampExamples.tson(variant, SOCKET);
        assertEquals(List.of(), bound.validateSchema(noStream));
        SocketProtocol protocol = assertInstanceOf(SocketProtocol.class, assertInstanceOf(ValueEntry.class,
                entry(bound, LampExamples.BASE + "lamp-socket-2.tn", "lamp")).value());
        assertEquals(List.of("reading", "dim", "subscribe"), List.copyOf(protocol.exchanges().keySet()));
        assertEquals("heat", protocol.events().get("overheated").payload().orElseThrow().name());
    }

    /**
     * <b>The resolver admits a composed protocol wherever a {@code meta.ref<service.protocol>} is wanted</b>, in a
     * socket projection's {@code binds} and an http projection's alike. What reads a protocol by its type's name does
     * not: the join refuses the entry as no {@code service.protocol}, and the description reader refuses the http
     * projection binding it, its value being no bound {@code Protocol}.
     */
    @Test
    void aComposedProtocolIsAdmittedByReferenceAndRefusedByWhatReadsItByName() {
        String httpId = LampExamples.BASE + "lamp-http-1.tn";
        String withHttp = LampExamples.source(LampExamples.LAMP_SOCKET_ID)
                .replace("lamp-socket-1.tn\"", "lamp-http-1.tn\"")
                .replace("  lamp_socket =>", """
                  lamp_http => !http.projection {
                    binds: [lamp]
                    resources: { "/lamp" => { GET => !http.binding { exchange: lamp.exchanges.reading } } }
                  }

                  lamp_socket =>""");
        Map<String, String> library = LampExamples.library();
        library.put(httpId, withHttp);
        Tson tson = LampExamples.tson(library, SOCKET);
        assertEquals(List.of(), tson.validateSchema(withHttp));
        SocketProjection socket = assertInstanceOf(SocketProjection.class,
                assertInstanceOf(ValueEntry.class, entry(tson, httpId, "lamp_socket")).value());
        assertEquals(List.of("lamp"), socket.binds().stream().map(ValueRef::name).toList());

        assertEquals("'lamp' of '" + httpId + "' is a value of 'socket.protocol', not an entry applying "
                + "service.protocol, so it cannot be joined to " + Lamp.class.getName() + " -- name an entry applying "
                + "service.protocol", assertThrows(IllegalArgumentException.class,
                () -> TsonServiceProtocol.join(tson, httpId, "lamp", Lamp.class)).getMessage());
        assertEquals("'lamp_http' binds 'lamp', whose value is not a bound " + Protocol.class.getName() + " but is "
                + "held as TsonRecord -- likely service.tn's records bind to no class here: bind them through "
                + "TsonHttpSchema.bindingsWith, or key TsonServiceSchema.bindings under service.tn's identity in "
                + "TsonBindings.bySchema", assertThrows(IllegalArgumentException.class,
                () -> TsonHttpSchema.describedBy(tson, httpId)).getMessage());
    }

    // ── declaring events: (b) a second protocol of request-only exchanges ───────────────────────────────────────

    /**
     * <b>Events as a second protocol of request-only exchanges load and join today</b>: {@code lamp} to {@link Lamp},
     * {@code lamp_events} to the listener. Nothing in either protocol says which way round it runs; the projection's
     * {@code emits} does. A streamed exchange is request-only to the shipped records, and its item type is the
     * annotation on its key, delivered as a {@code TypeRef}.
     */
    @Test
    void eventsAsASecondProtocolJoinToday() {
        Tson tson = LampExamples.resolved(SOCKET, LampExamples.LAMP_ID);
        TsonServiceProtocol<Lamp> lamp = TsonServiceProtocol.join(tson, LampExamples.LAMP_ID, "lamp", Lamp.class);
        assertEquals(List.of("reading", "dim", "subscribe", "recent"),
                lamp.exchanges().keySet().stream().map(TsonExchangeName::name).toList());
        TsonServiceProtocol<LampEvents> events = TsonServiceProtocol.join(tson, LampExamples.LAMP_ID, "lamp_events",
                LampEvents.class);
        assertEquals(List.of("overheated", "cooled"),
                events.exchanges().keySet().stream().map(TsonExchangeName::name).toList());

        Protocol declared = (Protocol) assertInstanceOf(ValueEntry.class, entry(tson, LampExamples.LAMP_ID, "lamp"))
                .value();
        Annotations onRecent = declared.exchanges().getAnnotations("recent");
        assertTrue(onRecent.has("service.safe"));
        assertEquals("heat", onRecent.value("socket.items", TypeRef.class).orElseThrow().name());
        assertTrue(declared.exchanges().get("recent").response().isEmpty());
    }

    // ── the projection ──────────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A WebSocket endpoint is documented by a record holding little more than its protocols</b>: a path, a
     * subprotocol, {@code binds} and, for events declared as a second protocol, {@code emits}. A subprotocol that is
     * no token and a path that is no absolute path are refused at load.
     */
    @Test
    void theProjectionIsAPathASubprotocolAndItsProtocols() {
        Tson tson = LampExamples.resolved(SOCKET, LampExamples.LAMP_ID);
        SocketProjection socket = assertInstanceOf(SocketProjection.class,
                assertInstanceOf(ValueEntry.class, entry(tson, LampExamples.LAMP_ID, "lamp_socket")).value());
        assertEquals(List.of("lamp"), socket.binds().stream().map(ValueRef::name).toList());
        assertEquals(List.of("lamp_events"), socket.emits().stream().map(ValueRef::name).toList());
        assertInstanceOf(Protocol.class, socket.emits().getFirst().get());
        assertEquals("/lamp", socket.path());
        assertEquals("lamp.v1.tson", socket.subprotocol());

        Diagnostic subprotocol = refusedVariant("lamp-bad-1.tn", "subprotocol:  \"lamp.v1.tson\"",
                "subprotocol:  \"lamp v1\"");
        assertEquals(Diagnostic.Code.SCHEMA_ERROR, subprotocol.code());
        assertEquals("'lamp_socket': the body is no value of the type 'socket.projection' -- at /subprotocol: "
                + "'socket.subprotocol': \"lamp v1\" does not match the required pattern [!#$%&'*+.^_`|~0-9A-Za-z-]+",
                subprotocol.message());
        Diagnostic path = refusedVariant("lamp-bad-2.tn", "path:         \"/lamp\"", "path:         \"lamp\"");
        assertEquals(Diagnostic.Code.SCHEMA_ERROR, path.code());
        assertTrue(path.message().startsWith("'lamp_socket': the body is no value of the type 'socket.projection' -- "
                + "at /path: 'http.path_template': \"lamp\" does not match the required pattern"), path.message());
    }

    /** The one refusal of {@code lamp-1.tn} rewritten at {@code file}, with {@code from} replaced by {@code to}. */
    static Diagnostic refusedVariant(String file, String from, String to) {
        String variant = LampExamples.source(LampExamples.LAMP_ID).replace("lamp-1.tn\"", file + "\"")
                .replace(from, to);
        Map<String, String> library = LampExamples.library();
        library.put(LampExamples.BASE + file, variant);
        return only(LampExamples.tson(library, SOCKET).validateSchema(variant));
    }

    /**
     * <b>A description is no scope for a bind-mode read until every value it declares binds.</b> Reading a payload as
     * {@code heat} in {@code lamp-1.tn}'s scope, with {@code socket.projection} bound to nothing, is refused naming the
     * unbound value. The wire schema declares no value, so it is the scope a packet's payload is bound in.
     */
    @Test
    void aDescriptionIsABindScopeOnlyWhenEveryValueBinds() {
        Tson tson = LampExamples.resolved(Map.of(), LampExamples.LAMP_ID, LampExamples.WIRE_ID);
        ReadException refused = assertThrows(ReadException.class, () -> tson.objectReader()
                .withSchema(LampExamples.LAMP_ID).readAs("{ celsius: 91 }", "heat", Heat.class));
        assertEquals("'lamp_socket' is a value of the type 'socket.projection', and the bind context binds no class "
                + "for it -- the schema loads and validates with the value held as a tree, and is bound only where every "
                + "value of its closure has a class to bind to: bind 'socket.projection' (and the types its fields name) "
                + "to a class", refused.diagnostic().message());
        assertEquals(new Heat(91), tson.objectReader().withSchema(LampExamples.WIRE_ID)
                .readAs("{ celsius: 91 }", "heat", Heat.class));
    }

    // ── the wire schema ─────────────────────────────────────────────────────────────────────────────────────────

    /**
     * The wire schema is <b>deterministic in the protocol</b>, so it is derived from {@code lamp-1.tn} here and the
     * hand-written file held to it: per exchange of {@code lamp} a call over its request pinning its key and a return
     * over its response; per exchange carrying {@code @socket.items} an item over that type; per exchange of {@code
     * lamp_events} an event over its request pinning its key; and each direction the choice of what it carries.
     */
    @Test
    void theWireSchemaIsWhatTheProtocolDetermines() {
        Tson tson = LampExamples.resolved(SOCKET, LampExamples.LAMP_ID, LampExamples.WIRE_ID);
        TsonSchema wire = tson.schemaRegistry().get(LampExamples.WIRE_ID).orElseThrow();
        Protocol lamp = (Protocol) assertInstanceOf(ValueEntry.class, entry(tson, LampExamples.LAMP_ID, "lamp"))
                .value();
        Protocol events = (Protocol) assertInstanceOf(ValueEntry.class,
                entry(tson, LampExamples.LAMP_ID, "lamp_events")).value();

        lamp.exchanges().forEach((name, exchange) -> {
            Map<String, RecordField> call = fields(wire, name + "_call");
            assertEquals(exchange.request().map(TypeRef::name).orElse("void"), call.get("request").type().text());
            assertEquals(name, call.get("method").value().orElseThrow().text());
            assertEquals(exchange.response().map(TypeRef::name).orElse("void"),
                    fields(wire, name + "_return").get("response").type().text());
            lamp.exchanges().getAnnotations(name).value("socket.items", TypeRef.class).ifPresentOrElse(
                    items -> assertEquals(items.name(), fields(wire, name + "_item").get("item").type().text()),
                    () -> assertTrue(!wire.entries().containsKey(name + "_item"), name + " streams nothing"));
        });
        events.exchanges().forEach((name, event) -> {
            Map<String, RecordField> packet = fields(wire, name + "_event");
            assertEquals(event.request().orElseThrow().name(), packet.get("payload").type().text());
            assertEquals(name, packet.get("event").value().orElseThrow().text());
        });
    }

    static Map<String, RecordField> fields(TsonSchema wire, String entry) {
        Top closed = wire.entries().get(entry);
        assertNotNull(closed, "the wire schema declares no '" + entry + "'");
        return assertInstanceOf(RecordBody.class, closed).fields();
    }
}
