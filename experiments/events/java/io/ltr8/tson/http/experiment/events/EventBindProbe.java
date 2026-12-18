package io.ltr8.tson.http.experiment.events;

import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataBindException;
import io.ltr8.bind.DataClassArray;
import io.ltr8.bind.DataExchange;
import io.ltr8.bind.DataExchangeHandler;
import io.ltr8.bind.DataProtocol;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.http.experiment.events.lamp.Cooled;
import io.ltr8.tson.http.experiment.events.lamp.Heat;
import io.ltr8.tson.http.experiment.events.lamp.Level;
import io.ltr8.tson.http.experiment.events.lamp.Reading;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.BoilerEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.IteratorEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.LampApi;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.LampEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.LampService;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.PromisedEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.PublisherEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.RecentEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.StreamEvents;
import io.ltr8.tson.http.experiment.events.lamp.Shapes.SubscribedPublisherEvents;
import io.ltr8.tson.http.experiment.events.lamp.Window;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.service.TsonExchangeName;
import io.ltr8.tson.service.TsonServiceProtocol;
import io.ltr8.tson.service.TsonServiceSchema;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What form an event can take in Java against {@code ltr8-bind} as it stands: each candidate shape read by {@link
 * DataBindContext#getProtocol}, and the one bind accepts joined by {@link TsonServiceProtocol#join} to a {@code
 * !service.protocol} of the real {@code service.tn}: the first probe of {@code experiments/events/}, and what {@code
 * proposal/affordances.md}'s "What an event kind asks of bind" cites. Its descriptions are written here, apart from the
 * experiment's documents, so each measurement holds on its own. Every test pins Revision 40's outcome, and one
 * failing after a library change means the answer has moved.
 *
 * <p>The answers measured: a listener interface of {@code void} one-record methods is a {@code DataProtocol} like
 * any other, each method an exchange with a request and no response, and a handler over an implementation delivers a
 * record and answers {@code null}. A {@code java.lang.reflect.Proxy} over the listener, built from public API alone,
 * turns each call into a {@code DataExchange} and its record, so a server can emit through it; the lookup is by the
 * Java method's name, and the exchange's name is Java's spelling, never the schema's. Every promise-shaped return a
 * stream of events might take is refused by name, except {@code Iterator}, which no rule names and the descriptor
 * analysis refuses on its own terms. A bounded {@code List} is an exchange answering an array. Nothing in bind tells
 * an event from a request-only exchange, and the join accepts a listener against a protocol whose exchanges take a
 * request and answer nothing; an {@code events} field on {@code service.protocol} itself is refused at schema load,
 * where a protocol type composing it with one loads ({@code EventSchemaProbe}).
 */
class EventBindProbe {

    static final String CORE = "https://tson.io/2026/40/m/core.tn";
    static final String ID = "https://schemas.example.com/2026/40/experiment/events/bind-1.tn";

    /** The description: the payload records, then {@code entries}, importing the real {@code service.tn}. */
    static String description(String... entries) {
        return "!!id:\"" + ID + "\"\n!!import:\"" + TsonServiceSchema.ID + "\"\n!!import:\"" + CORE + "\"\n"
                + "!schema {\n  heat    => { celsius: int32 }\n  cooled  => { celsius: int32 }\n"
                + "  level   => { percent: int32 }\n  reading => { percent: int32 }\n" + String.join("\n", entries)
                + "\n}";
    }

    /** Each event modelled today: an exchange taking the payload and answering nothing. */
    static final String LAMP_EVENTS = """
              lamp_events => !service.protocol {
                exchanges: { overheated => { request: heat }  cooled => { request: cooled } }
              }""";

    static final String BOILER_EVENTS = """
              boiler_events => !service.protocol { exchanges: { over_heated => { request: heat } } }""";

    /** The mixed service: two exchanges a client calls and one event in an exchange's clothing. */
    static final String LAMP = """
              lamp => !service.protocol {
                exchanges: {
                  @service.safe reading => { response: reading }
                  dim                   => { request: level }
                  overheated            => { request: heat }
                }
              }""";

    static final String DESCRIPTION = description(LAMP_EVENTS, BOILER_EVENTS, LAMP);

    static final Map<String, Class<?>> APPLICATION = Map.of("heat", Heat.class, "cooled", Cooled.class, "level",
            Level.class, "reading", Reading.class);

    static Tson tson(String description) {
        Map<String, String> documents = new LinkedHashMap<>(TsonServiceSchema.publishedById());
        documents.put(ID, description);
        return Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(documents)))
                .withDataBindContext(TsonBindings.of(TsonServiceSchema.bindingsWith(APPLICATION))));
    }

    /** A {@code Tson} with {@link #DESCRIPTION} resolved; its bind context reads every interface here. */
    static Tson resolved() {
        Tson tson = tson(DESCRIPTION);
        assertEquals(List.of(), tson.validateSchema(DESCRIPTION));
        return tson;
    }

    /** {@code type} as bind reads it; a refusal fails the test, since every caller expects acceptance. */
    static <T> DataProtocol<T> protocol(Class<T> type) {
        try {
            return resolved().dataBindContext().getProtocol(type);
        } catch (DataBindException refused) {
            throw new AssertionError(refused);
        }
    }

    static String refusal(Class<?> type) {
        DataBindContext context = resolved().dataBindContext();
        return assertThrows(DataBindException.class, () -> context.getProtocol(type)).getMessage();
    }

    /** What a listener implementation received, in order. */
    static final class Recorder implements LampEvents {

        final List<Object> received = new ArrayList<>();

        @Override
        public void overheated(Heat heat) {
            received.add(heat);
        }

        @Override
        public void cooled(Cooled cooled) {
            received.add(cooled);
        }
    }

    // ── 1: a listener interface ─────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A listener interface is a {@code DataProtocol}, each method an exchange with a request record, no response
     * and no errors.</b> A handler over an implementation delivers a record to the method its exchange names and
     * answers {@code null}, as for any exchange declaring no response.
     */
    @Test
    void aListenerInterfaceIsAProtocolOfRequestOnlyExchanges() throws Throwable {
        DataProtocol<LampEvents> events = protocol(LampEvents.class);
        assertEquals(List.of("cooled", "overheated"), events.exchanges().stream().map(DataExchange::name).toList(),
                "ordered by name, not as declared");
        DataExchange overheated = events.exchange("overheated").orElseThrow();
        assertSame(Heat.class, overheated.request().orElseThrow().dataClass());
        assertEquals(Optional.empty(), overheated.response());
        assertEquals(List.of(), overheated.errors());
        assertSame(Cooled.class, events.exchange("cooled").orElseThrow().request().orElseThrow().dataClass());

        Recorder recorder = new Recorder();
        DataExchangeHandler handler = events.handler(recorder);
        assertNull(handler.handle(overheated, new Heat(91)));
        assertNull(handler.handle(events.exchange("cooled").orElseThrow(), new Cooled(40)));
        assertEquals(List.of(new Heat(91), new Cooled(40)), recorder.received);
    }

    // ── 2: emitting through the listener ────────────────────────────────────────────────────────────────────────

    /** A listener as an emitter: each call becomes the exchange its method's name finds and the record it took. */
    @SuppressWarnings("unchecked")
    static <T> T emitter(DataProtocol<T> protocol, BiConsumer<DataExchange, Object> sink) {
        Class<T> type = protocol.typeClass();
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> "emitter over " + type.getName();
                };
            }
            DataExchange exchange = protocol.exchange(method.getName()).orElseThrow();
            sink.accept(exchange, args == null ? null : args[0]);
            return null;
        });
    }

    /**
     * <b>A {@code Proxy} over the listener interface, built from public API alone, is an emitter.</b> Each call is
     * turned into the {@code DataExchange} {@code protocol.exchange(method.getName())} finds and the record passed, and
     * handed to a function; here the function is a handler over a subscriber, so the call reaches it unchanged. The
     * exchange found is the instance {@code exchanges()} lists. Its name is Java's: {@code over_heated}, {@code
     * overHeated} and {@code over_Heated} all find {@code overHeated}, and the exchange answers {@code overHeated} as
     * its name, so the schema's spelling comes back only through the join.
     */
    @Test
    void aProxyOverTheListenerEmitsEachCallAsAnExchangeAndItsRecord() throws Throwable {
        DataProtocol<LampEvents> events = protocol(LampEvents.class);
        List<String> emitted = new ArrayList<>();
        Recorder subscriber = new Recorder();
        DataExchangeHandler deliver = events.handler(subscriber);
        LampEvents publish = emitter(events, (exchange, record) -> {
            assertTrue(events.exchanges().contains(exchange));
            emitted.add(exchange.name() + " " + record);
            try {
                assertNull(deliver.handle(exchange, record));
            } catch (Throwable thrown) {
                throw new AssertionError(thrown);
            }
        });
        publish.overheated(new Heat(95));
        publish.cooled(new Cooled(35));
        assertEquals(List.of("overheated Heat[celsius=95]", "cooled Cooled[celsius=35]"), emitted);
        assertEquals(List.of(new Heat(95), new Cooled(35)), subscriber.received);
        assertTrue(publish.toString().startsWith("emitter over "));

        DataProtocol<BoilerEvents> boiler = protocol(BoilerEvents.class);
        DataExchange overHeated = boiler.exchange("overHeated").orElseThrow();
        assertEquals("overHeated", overHeated.name());
        assertSame(overHeated, boiler.exchange("over_heated").orElseThrow());
        assertSame(overHeated, boiler.exchange("over_Heated").orElseThrow());
        assertEquals(Optional.empty(), boiler.exchange("overheated"), "case is kept: the rule upper-cases after _ only");
        List<String> names = new ArrayList<>();
        emitter(boiler, (exchange, record) -> names.add(exchange.name())).overHeated(new Heat(99));
        assertEquals(List.of("overHeated"), names);
    }

    // ── 3: a publisher-returning method ─────────────────────────────────────────────────────────────────────────

    /**
     * <b>Every promise-shaped return an event stream might take is refused, but {@code Iterator}.</b> {@code
     * Flow.Publisher} (taking nothing or a request record), {@code Stream} and {@code CompletionStage} are refused by
     * name as "a value and not a promise of one". {@code Iterator} is on no list, and is refused by the descriptor
     * analysis instead.
     */
    @Test
    void aPublisherStreamOrPromiseReturnIsRefused() {
        String at = "io.ltr8.tson.http.experiment.events.lamp.Shapes$";
        String heat = "<io.ltr8.tson.http.experiment.events.lamp.Heat>";
        String promise = ": a response is a value and not a promise of one";
        assertEquals(at + "PublisherEvents.overheated returns java.util.concurrent.Flow$Publisher" + heat + ", a "
                + "java.util.concurrent.Flow$Publisher" + promise, refusal(PublisherEvents.class));
        assertEquals(at + "SubscribedPublisherEvents.overheated returns java.util.concurrent.Flow$Publisher" + heat
                + ", a java.util.concurrent.Flow$Publisher" + promise, refusal(SubscribedPublisherEvents.class),
                "the request record describes; the return is what is refused");
        assertEquals(at + "StreamEvents.overheated returns java.util.stream.Stream" + heat + ", a "
                + "java.util.stream.BaseStream" + promise, refusal(StreamEvents.class));
        assertEquals(at + "PromisedEvents.overheated returns java.util.concurrent.CompletionStage" + heat + ", a "
                + "java.util.concurrent.CompletionStage" + promise, refusal(PromisedEvents.class));
        assertEquals(at + "IteratorEvents.overheated's response java.util.Iterator" + heat + " cannot be described: "
                + "Unable to find a valid data conversion for class: interface java.util.Iterator",
                refusal(IteratorEvents.class));
    }

    // ── 4: a bounded sequence ───────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A bounded sequence answered whole is an exchange answering an array.</b> {@code List<Heat> recent(Window)}
     * is accepted; its response is an array descriptor whose element is {@code Heat}.
     */
    @Test
    void aBoundedListIsAnExchangeAnsweringAnArray() {
        DataExchange recent = protocol(RecentEvents.class).exchange("recent").orElseThrow();
        assertSame(Window.class, recent.request().orElseThrow().dataClass());
        DataClassArray answered = assertInstanceOf(DataClassArray.class, recent.response().orElseThrow());
        assertSame(Heat.class, answered.arrayDataClass().dataClass());
        assertEquals(List.of(), recent.errors());
    }

    // ── 5: one interface holding both ───────────────────────────────────────────────────────────────────────────

    /**
     * <b>Nothing in bind tells an event from a request-only exchange.</b> In one interface, {@code dim} (a call a
     * client makes) and {@code overheated} (meant as an event) describe alike: a request record, no response, no
     * errors. Kept apart, the service's exchanges and the listener's events are two protocols, and a handler of one
     * refuses an exchange of the other.
     */
    @Test
    void oneInterfaceHoldingExchangesAndEventsCannotTellThemApart() {
        DataProtocol<LampService> mixed = protocol(LampService.class);
        assertEquals(List.of("dim", "overheated", "reading"), mixed.exchanges().stream().map(DataExchange::name)
                .toList());
        DataExchange dim = mixed.exchange("dim").orElseThrow();
        DataExchange overheated = mixed.exchange("overheated").orElseThrow();
        assertEquals(dim.request().isPresent(), overheated.request().isPresent());
        assertEquals(dim.response(), overheated.response());
        assertEquals(dim.errors(), overheated.errors());

        DataProtocol<LampApi> api = protocol(LampApi.class);
        DataProtocol<LampEvents> events = protocol(LampEvents.class);
        assertEquals(List.of("dim", "reading"), api.exchanges().stream().map(DataExchange::name).toList());
        assertEquals(List.of("cooled", "overheated"), events.exchanges().stream().map(DataExchange::name).toList());
        DataExchangeHandler apiHandler = api.handler(new LampApi() {
            @Override
            public Reading reading() {
                return new Reading(50);
            }

            @Override
            public void dim(Level level) {
            }
        });
        DataExchange event = events.exchange("overheated").orElseThrow();
        assertEquals("DataExchange [io.ltr8.tson.http.experiment.events.lamp.Shapes$LampEvents.overheated] is not an "
                + "exchange of this protocol over io.ltr8.tson.http.experiment.events.lamp.Shapes$LampApi",
                assertThrows(IllegalArgumentException.class, () -> apiHandler.handle(event, new Heat(90))).getMessage());
    }

    // ── 6: the join as it stands ────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>The join accepts a listener against a protocol whose exchanges take a request and answer nothing</b>: an
     * event modelled today as an exchange the other side serves. The schema's {@code over_heated} is joined to {@code
     * overHeated}, and only the join holds that pair. The mixed service joins too, so neither side says which of its
     * exchanges is an event.
     */
    @Test
    void theJoinAcceptsAListenerAgainstRequestOnlyExchanges() throws DataBindException {
        Tson tson = resolved();
        TsonServiceProtocol<LampEvents> lamp = TsonServiceProtocol.join(tson, ID, "lamp_events", LampEvents.class);
        assertEquals(List.of("overheated", "cooled"), lamp.exchanges().keySet().stream().map(TsonExchangeName::name)
                .toList());
        DataExchange overheated = lamp.exchange(new TsonExchangeName("lamp_events", "overheated")).orElseThrow();
        assertSame(Heat.class, overheated.request().orElseThrow().dataClass());
        assertSame(lamp.dataProtocol(), tson.dataBindContext().getProtocol(LampEvents.class));

        TsonServiceProtocol<BoilerEvents> boiler = TsonServiceProtocol.join(tson, ID, "boiler_events",
                BoilerEvents.class);
        assertEquals("overHeated", boiler.exchange(new TsonExchangeName("boiler_events", "over_heated")).orElseThrow()
                .name());

        TsonServiceProtocol<LampService> mixed = TsonServiceProtocol.join(tson, ID, "lamp", LampService.class);
        assertEquals(List.of("reading", "dim", "overheated"), mixed.exchanges().keySet().stream()
                .map(TsonExchangeName::name).toList());
    }

    /**
     * <b>A protocol entry with an {@code events} field is refused at schema load</b>, since the real {@code
     * service.protocol} has the one field {@code exchanges}; the join never runs, and asked anyway it finds the schema
     * unresolved.
     */
    @Test
    void aProtocolWithAnEventsFieldIsRefusedAtSchemaLoad() {
        String withEvents = description("""
                  lamp_events => !service.protocol {
                    exchanges: {}
                    events:    { overheated => { payload: heat } }
                  }""");
        Tson tson = tson(withEvents);
        List<Diagnostic> problems = tson.validateSchema(withEvents);
        assertEquals(1, problems.size(), () -> "" + problems);
        assertEquals(Diagnostic.Code.SCHEMA_ERROR, problems.getFirst().code());
        assertEquals("'lamp_events': the body is no value of the type 'service.protocol' -- at /events: unknown field "
                + "'events' on 'service.protocol' -- a record is closed under its type (§7.2), whose fields are "
                + "(exchanges)", problems.getFirst().message());
        assertEquals("'" + ID + "' is not resolved -- resolve it before joining its protocol 'lamp_events' to "
                + "io.ltr8.tson.http.experiment.events.lamp.Shapes$LampEvents", assertThrows(IllegalArgumentException.class,
                () -> TsonServiceProtocol.join(tson, ID, "lamp_events", LampEvents.class)).getMessage());
    }
}
