package io.ltr8.tson.rest.experiment.events;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.rest.OrdersExamples;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.rest.experiment.events.lamp.Cooled;
import io.ltr8.tson.rest.experiment.events.lamp.Heat;
import io.ltr8.tson.rest.experiment.events.lamp.Level;
import io.ltr8.tson.rest.experiment.events.lamp.Reading;
import io.ltr8.tson.rest.experiment.events.lamp.Subscribed;
import io.ltr8.tson.rest.experiment.events.lamp.Subscription;
import io.ltr8.tson.rest.experiment.events.lamp.Window;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.temporal.TsonTemporal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The experiment's documents, each served at the identity its own {@code !!id} declares, beside the {@code rpc.tn}
 * they import, and the {@code Tson} that resolves them, over the shipped layers' libraries, which hold the layers and
 * {@code problem.tn}. The lamp's records bind by their names in {@code lamp-types-1.tn}.
 */
final class LampExamples {

    static final String RPC_ID = "https://tson.io/2027/41/io/ltr8/rest/rpc.tn";
    static final String EVENTS_ID = "https://tson.io/2027/41/io/ltr8/rest/events.tn";
    static final String SOCKET_ID = "https://tson.io/2027/41/io/ltr8/rest/socket.tn";
    static final String BASE = "https://schemas.example.com/2027/41/experiment/events/";
    static final String TYPES_ID = BASE + "lamp-types-1.tn";
    /** The lamp with the shipped protocol record: events as a second protocol, the form that joins today. */
    static final String LAMP_ID = BASE + "lamp-1.tn";
    /** The lamp with events beside its exchanges, in a {@code socket.protocol}. */
    static final String LAMP_SOCKET_ID = BASE + "lamp-socket-1.tn";
    static final String WIRE_ID = BASE + "lamp-wire-1.tn";

    /** The experiment's own documents, dependencies first, by identity. */
    static final Map<String, String> FILES = filesById();

    /** The lamp's payload records by the names {@code lamp-types-1.tn} declares. */
    static final Map<String, Class<?>> APPLICATION = Map.of("heat", Heat.class, "cooled", Cooled.class, "level",
            Level.class, "reading", Reading.class, "subscription", Subscription.class, "subscribed", Subscribed.class,
            "window", Window.class);

    private LampExamples() {
    }

    private static Map<String, String> filesById() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put(EVENTS_ID, "events.tn");
        files.put(SOCKET_ID, "socket.tn");
        files.put(TYPES_ID, "lamp-types-1.tn");
        files.put(LAMP_ID, "lamp-1.tn");
        files.put(LAMP_SOCKET_ID, "lamp-socket-1.tn");
        files.put(WIRE_ID, "lamp-wire-1.tn");
        return files;
    }

    /** A file of {@code experiments/<experiment>/}. */
    static String read(String experiment, String file) {
        try {
            return Files.readString(Path.of(System.getProperty("experiments.dir", "../experiments"))
                    .resolve(experiment).resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The source of the document at {@code id}, one of {@link #FILES}. */
    static String source(String id) {
        return read("events", FILES.get(id));
    }

    /** Every document this experiment resolves, by identity; mutable, so a test can add a variant. */
    static Map<String, String> library() {
        Map<String, String> library = OrdersExamples.library();
        library.put(RPC_ID, read("rpc", "rpc.tn"));
        FILES.forEach((id, file) -> library.put(id, read("events", file)));
        return library;
    }

    /**
     * A {@code Tson} over the shipped layers' libraries and temporal.tn's, which the wire's {@code rpc.tn} imports, and
     * {@code library}, binding the lamp's records and {@code extra}.
     */
    static Tson tson(Map<String, String> library, Map<String, Class<?>> extra) {
        Map<String, Class<?>> application = new LinkedHashMap<>(APPLICATION);
        application.putAll(extra);
        return Tson.builder().standard().library(TsonTemporal.LIBRARY).libraries(TsonRestSchema.LIBRARIES)
                .config(ProcessorConfig.defaults()
                        .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(library)))
                        .withDataBindContext(TsonBindings.of(application)))
                .build();
    }

    /** A {@code Tson} over {@link #library()} with every document in {@code ids} resolved, each refusing nothing. */
    static Tson resolved(Map<String, Class<?>> extra, String... ids) {
        Map<String, String> library = library();
        Tson tson = tson(library, extra);
        for (String id : ids) {
            List<?> problems = tson.validateSchema(library.get(id));
            if (!problems.isEmpty()) {
                throw new AssertionError(id + ": " + problems);
            }
        }
        return tson;
    }
}
