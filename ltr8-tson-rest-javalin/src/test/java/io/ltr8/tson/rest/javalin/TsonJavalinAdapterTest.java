package io.ltr8.tson.rest.javalin;

import io.javalin.Javalin;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataNameBinder;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.SchemaFetchException;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.compiler.TsonDiagnostics;
import io.ltr8.tson.compiler.config.SchemaModelNameBinder;
import io.ltr8.tson.rest.TsonHttpCodec;
import io.ltr8.tson.rest.TsonHttpException;
import io.ltr8.tson.rest.TsonProblemSchema;
import io.ltr8.tson.rest.TsonMediaType;
import io.ltr8.tson.rest.TsonSchemaHeader;
import io.ltr8.tson.rest.schema.problem.TsonProblem;
import io.ltr8.tson.rest.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.json.Json;
import io.ltr8.tson.json.tree.JsonValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deliberately the same tests as {@code ltr8-tson-rest-jdk}'s {@code TsonJdkAdapterTest}, asserting the same
 * behaviour: two adapters over one codec should be indistinguishable from a client's side, and the only way to
 * show that is to ask them the same questions.
 */
class TsonJavalinAdapterTest {

    private static final String SCHEMA_ID = "https://schemas.example.com/2027/41/app/order-1.tn";

    private static final String SCHEMA = """
            !!id:"https://schemas.example.com/2027/41/app/order-1.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema {
                order => { sku: text  quantity: int32 }
            }""";

    /** A schema a body imports beside the one its route reads: a second member of its binding. */
    private static final String MONEY_ID = "https://schemas.example.com/2027/41/app/money.tn";

    private static final String MONEY = """
            !!id:"https://schemas.example.com/2027/41/app/money.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema { amount => { value: int32  currency: text } }""";

    @Typename(name = "order")
    public record Order(String sku, int quantity) {
    }

    private Javalin app;
    private HttpClient client;
    private String base;
    private TsonHttpCodec codec;
    private TsonHttpCodec jsonCodec;

    @BeforeEach
    void setUp() {
        DataNameBinder binder = name -> "order".equals(name) ? Order.class
                : SchemaModelNameBinder.INSTANCE.resolve(name);
        DataBindContext bind =
                DataBindContext.builder().nameBinder(binder).build();
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(uri -> uri.endsWith("/money.tn") ? MONEY : SCHEMA))
                .withDataBindContext(bind));
        tson.resolve(SCHEMA);
        tson.resolve(MONEY);
        codec = new TsonHttpCodec(tson);
        jsonCodec = codec.acceptingJson();
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (app != null) {
            app.stop();
        }
        client.close();
    }

    /**
     * Starts a server holding {@code routes}, registered before it starts, so each test starts its own server as the
     * other two suites do. Javalin does not promise that a route added to a running server is live by the time the
     * call returns, so a test registering after start could reach a 404.
     */
    private void start(Consumer<Javalin> routes) {
        // Jetty's default request header size, 8 KiB, is under the length a schema reference may be, so Jetty itself
        // would answer a TSON-Schema naming a reference near that bound before the adapter saw the request.
        app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.jetty.modifyHttpConfiguration(http -> http.setRequestHeaderSize(16 * 1024));
        });
        routes.accept(app);
        app.start(0);
        base = "http://127.0.0.1:" + app.port();
    }

    private HttpResponse<String> post(String path, String body, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (headers.length == 0) {
            request.header("Content-Type", "application/tson");
        }
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** The error body is TSON, so read it as TSON -- asserting on substrings would prove nothing about it. */
    private TsonProblem problemFrom(HttpResponse<String> response) {
        TsonHttpCodec problems = new TsonHttpCodec(TsonProblemSchema.tson());
        return problems.readObjectAs(new ByteArrayInputStream(response.body().getBytes(StandardCharsets.UTF_8)),
                "application/tson", TsonProblemSchema.ID, "problem.details", TsonProblem.class);
    }

    @Test
    void readsAValidatedBodyAndAnswersWithTson() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            Order order = tson.readObject(Order.class);
            tson.respond(201, new Order(order.sku(), order.quantity() * 2));
        })));

        HttpResponse<String> response = post("/orders", """
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID));

        assertEquals(201, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/tson"));
        assertTrue(response.body().contains("ABC-1"), response.body());
        assertTrue(response.body().contains("6"), response.body());
    }

    @Test
    void anInvalidBodyBecomesA400CarryingEveryDiagnostic() throws Exception {
        start(javalin -> javalin.post("/orders",
                TsonHandler.asHandler(codec, tson -> tson.respond(201, tson.readObject(Order.class)))));

        HttpResponse<String> response = post("/orders", """
                !!import:"%s"
                !order { }""".formatted(SCHEMA_ID));

        assertEquals(400, response.statusCode());
        TsonProblem problem = problemFrom(response);
        assertEquals(400, problem.status());
        assertEquals(2, problem.errors().size(), "both missing fields");
        assertTrue(problem.errors().stream().allMatch(e -> e.code() == Diagnostic.Code.FIELD_REQUIRED));
        assertEquals("/sku", problem.errors().getFirst().path().orElseThrow());
    }

    @Test
    void aWrongMethodIs405WithAllow() throws Exception {
        TsonHandler onlyPost = tson -> {
            tson.requireMethod("POST");
            tson.respondEmpty(204);
        };
        start(javalin -> {
            javalin.post("/orders", TsonHandler.asHandler(codec, onlyPost));
            javalin.get("/orders", TsonHandler.asHandler(codec, onlyPost));
        });

        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(base + "/orders")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(405, response.statusCode());
        assertEquals("POST", response.headers().firstValue("Allow").orElseThrow());
    }

    @Test
    void aNonTsonBodyIs415() throws Exception {
        start(javalin -> javalin.post("/orders",
                TsonHandler.asHandler(codec, tson -> tson.respond(201, tson.readObject(Order.class)))));
        assertEquals(415, post("/orders", "{}", "Content-Type", "application/json").statusCode());
    }

    /** Checked in the boundary, so it cannot be forgotten -- and before the handler does the work. */
    @Test
    void anUnacceptableAcceptIs406AndTheHandlerNeverRuns() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            ran.set(true);
            tson.respondEmpty(204);
        })));

        HttpResponse<String> response = post("/orders", "{ a: 1 }",
                "Content-Type", "application/tson", "Accept", "application/json");

        assertEquals(406, response.statusCode());
        assertFalse(ran.get(), "the boundary must refuse before the handler does the work");
    }

    /** A gap is 501, never 400 -- a client told to fix a document that is not wrong cannot ever succeed. */
    @Test
    void aLibraryGapIs501NotABadRequest() throws Exception {
        start(javalin -> javalin.post("/gap", TsonHandler.asHandler(codec, tson -> {
            throw new UnsupportedOperationException("not implemented yet");
        })));
        assertEquals(501, post("/gap", "{ a: 1 }").statusCode());
    }

    /** An internal message can name a class, a path or an internal host, and a client is not the audience. */
    @Test
    void aServerErrorSaysNothingAboutWhy() throws Exception {
        start(javalin -> javalin.post("/boom", TsonHandler.asHandler(codec, tson -> {
            throw new IllegalArgumentException("connection to db-primary.internal:5432 refused");
        })));

        HttpResponse<String> response = post("/boom", "{ a: 1 }");

        assertEquals(500, response.statusCode());
        assertFalse(response.body().contains("db-primary.internal"), response.body());
        TsonProblem problem = problemFrom(response);
        assertEquals(TsonHttpException.TYPES + "internal-error", problem.type().orElseThrow());
        assertEquals("Internal server error", problem.title());
        assertEquals(Optional.empty(), problem.detail(), "a 5xx carries no detail");
        assertEquals(java.util.List.of(), problem.errors());
    }

    /**
     * <b>A 500 names its occurrence, and the boundary's log line names the same one.</b> The body carries a {@code
     * urn:uuid:} {@code instance} in place of the cause it withholds, and the record the boundary writes carries the
     * cause beside that id, so the id a client reports finds it. Captured on the {@code java.util.logging} logger
     * named after {@link TsonHandler}, where {@code System.Logger} lands when no other {@code LoggerFinder} is
     * present.
     */
    @Test
    void aServerErrorsInstanceIsTheOneItsLogLineCarries() throws Exception {
        start(javalin -> javalin.post("/boom", TsonHandler.asHandler(codec, tson -> {
            throw new IllegalArgumentException("connection to db-primary.internal:5432 refused");
        })));
        Queue<LogRecord> records = new ConcurrentLinkedQueue<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(TsonHandler.class.getName());
        log.addHandler(capture);
        try {
            HttpResponse<String> response = post("/boom", "{ a: 1 }");

            assertEquals(500, response.statusCode());
            String instance = problemFrom(response).instance().orElseThrow();
            assertTrue(instance.startsWith("urn:uuid:"), instance);
            List<LogRecord> logged = records.stream().filter(r -> r.getMessage().contains(instance)).toList();
            assertEquals(1, logged.size(), "one record names the occurrence: " + records.stream()
                    .map(LogRecord::getMessage).toList());
            LogRecord record = logged.getFirst();
            assertTrue(record.getMessage().contains("/boom"), record.getMessage());
            assertEquals("connection to db-primary.internal:5432 refused", record.getThrown().getMessage());
        } finally {
            log.removeHandler(capture);
        }
    }

    /**
     * <b>A schema origin's failure names its occurrence too, and the boundary's log line names the same one.</b> A
     * 502 or 504 withholds the account of the origin, host and all, so its body carries the {@code urn:uuid:} {@code
     * instance} in place of it, as a 500's does, and the record the boundary writes carries that id beside the
     * {@link SchemaFetchException} itself. The handler throws what the resolver raises for an origin that could not
     * be reached and for one that did not answer, and the boundary maps each through {@link TsonHttpException#from}.
     */
    @Test
    void aSchemaOriginFailuresInstanceIsTheOneItsLogLineCarries() throws Exception {
        start(javalin -> {
            javalin.post("/unreachable", TsonHandler.asHandler(codec, tson -> {
                throw originFailure(SchemaFetchException.Reason.TRANSPORT);
            }));
            javalin.post("/timeout", TsonHandler.asHandler(codec, tson -> {
                throw originFailure(SchemaFetchException.Reason.TIMEOUT);
            }));
        });
        Queue<LogRecord> records = new ConcurrentLinkedQueue<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger log = Logger.getLogger(TsonHandler.class.getName());
        log.addHandler(capture);
        try {
            for (Map.Entry<String, Integer> origin : Map.of("/unreachable", 502, "/timeout", 504).entrySet()) {
                HttpResponse<String> response = post(origin.getKey(), "{ a: 1 }");

                assertEquals(origin.getValue(), response.statusCode(), origin.getKey());
                assertFalse(response.body().contains("mirror.internal"), response.body());
                String instance = problemFrom(response).instance().orElseThrow();
                assertTrue(instance.startsWith("urn:uuid:"), instance);
                List<LogRecord> logged = records.stream().filter(r -> r.getMessage().contains(instance)).toList();
                assertEquals(1, logged.size(), "one record names the occurrence: " + records.stream()
                        .map(LogRecord::getMessage).toList());
                LogRecord record = logged.getFirst();
                assertTrue(record.getMessage().startsWith(origin.getValue() + " handling " + origin.getKey()),
                        record.getMessage());
                assertTrue(record.getThrown() instanceof SchemaFetchException fetch
                        && fetch.getMessage().contains("mirror.internal"), String.valueOf(record.getThrown()));
            }
        } finally {
            log.removeHandler(capture);
        }
    }

    /** What the resolver raises for an origin, behind a {@code mapHost}, that failed for {@code reason}. */
    private static SchemaFetchException originFailure(SchemaFetchException.Reason reason) {
        return new SchemaFetchException("https://mirror.internal/x.tn", reason, "mirror.internal did not serve it",
                null);
    }

    /**
     * <b>A 501 carries the violations the read did find.</b> The status says this server could not check the
     * body; it does not say nothing was learned about it. Dropping the real problems would leave a sender
     * with nothing to act on, so the next request would be byte-for-byte the same one -- a loop that cannot
     * terminate, which is the failure a 501 exists to prevent rather than cause.
     *
     * <p><b>And the {@code SCHEMA_UNREACHABLE} beside them is still withheld</b>, host and all. That is the
     * pair that shows the rule is about content: three diagnostics, one status, and what reaches the client is
     * decided per diagnostic by whom the message describes -- not by the status they arrived under. A gap
     * outranks a fetch failure, so this mixture is reachable and not contrived.
     */
    @Test
    void aGapStillReportsTheProblemsItDidFind() throws Exception {
        start(javalin -> javalin.post("/mixed", TsonHandler.asHandler(codec, tson -> {
            throw TsonHttpException.invalidDocument(java.util.List.of(
                    TsonDiagnostics.ofSchemaGap(SCHEMA_ID, "order", "parametric records are not implemented yet",
                            Optional.empty()),
                    TsonDiagnostics.ofSchemaError(SCHEMA_ID, "order", "'quantity' is required", Optional.empty()),
                    TsonDiagnostics.ofSchemaUnavailable(SCHEMA_ID, "order", new SchemaFetchException(
                            "https://mirror.internal/x.tn", SchemaFetchException.Reason.TRANSPORT,
                            "connect to mirror.internal failed", null), Optional.empty())));
        })));

        HttpResponse<String> response = post("/mixed", "{ a: 1 }");

        assertEquals(501, response.statusCode());
        TsonProblem problem = problemFrom(response);
        assertEquals(java.util.List.of(Diagnostic.Code.NOT_IMPLEMENTED, Diagnostic.Code.SCHEMA_ERROR),
                problem.errors().stream().map(TsonProblemDiagnostic::code).toList(),
                "the gap and the violation are the client's to see; the unreachable host is not");
        assertFalse(response.body().contains("mirror.internal"), response.body());
        assertTrue(problem.detail().orElseThrow().contains("could not be checked"), problem.detail().toString());
    }

    /**
     * <b>A schema origin that failed still says nothing about itself.</b> The half of the rule that does not
     * change: the message names a host, which under a {@code mapHost} is not even the identity the sender
     * wrote, so status, type and title are the whole body.
     */
    @Test
    void aSchemaOriginFailureNamesNoHost() throws Exception {
        start(javalin -> javalin.post("/origin", TsonHandler.asHandler(codec, tson -> {
            throw TsonHttpException.invalidDocument(java.util.List.of(
                    TsonDiagnostics.ofSchemaUnavailable(SCHEMA_ID, "order", new SchemaFetchException(
                            "https://mirror.internal/x.tn", SchemaFetchException.Reason.TRANSPORT,
                            "connect to mirror.internal failed", null), Optional.empty())));
        })));

        HttpResponse<String> response = post("/origin", "{ a: 1 }");

        assertEquals(502, response.statusCode());
        assertFalse(response.body().contains("mirror.internal"), response.body());
        TsonProblem problem = problemFrom(response);
        assertEquals(Optional.empty(), problem.detail());
        assertEquals(java.util.List.of(), problem.errors());
    }

    @Test
    void aClientErrorKeepsItsDetail() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            throw new TsonHttpException(409, "Conflict", "order ABC-1 already exists", List.of(), null);
        })));

        HttpResponse<String> response = post("/orders", "{ a: 1 }");
        assertEquals(409, response.statusCode());
        assertEquals("order ABC-1 already exists", problemFrom(response).detail().orElseThrow());
    }

    /**
     * <b>A {@code TSON-Schema} List agrees with a body's imports as a set</b> ([TSON-JSON] §3.5): a two-member field
     * naming the body's two imports in the other order is read under both, and the same body under a field naming
     * only one of them is a 400 {@code conflicting-schema} -- membership would let the body widen what the field
     * claims.
     */
    @Test
    void aSchemaHeaderListMustNameTheBodysWholeBinding() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            TsonSchemaHeader.Governing governing = TsonSchemaHeader.resolve(
                    tson.codec().begin(tson.context().bodyInputStream()), tson.header(TsonSchemaHeader.NAME));
            tson.respond(201, tson.codec().readObjectAs(governing.body(), tson.header("Content-Type"),
                    governing.schemas(), "order", Order.class));
        })));
        String body = """
                !!import:"%s"
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID, MONEY_ID);

        HttpResponse<String> agreed = post("/orders", body, "Content-Type", "application/tson",
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(List.of(MONEY_ID, SCHEMA_ID)));
        assertEquals(201, agreed.statusCode(), agreed.body());
        assertTrue(agreed.body().contains("ABC-1"), agreed.body());

        HttpResponse<String> narrower = post("/orders", body, "Content-Type", "application/tson",
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(SCHEMA_ID));
        assertEquals(400, narrower.statusCode());
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", problemFrom(narrower).type().orElseThrow());
    }

    /**
     * <b>A {@code TSON-Schema} sent on two field lines is one List</b> (RFC 9651 §4.2): lines that together name a
     * body's two imports are read under both, and two lines naming a schema the body does not import are a 400
     * {@code conflicting-schema}, though the first line alone would have agreed.
     */
    @Test
    void aSchemaHeaderOnTwoFieldLinesIsOneList() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            TsonSchemaHeader.Governing governing = TsonSchemaHeader.resolve(
                    tson.codec().begin(tson.context().bodyInputStream()), tson.header(TsonSchemaHeader.NAME));
            tson.respond(201, tson.codec().readObjectAs(governing.body(), tson.header("Content-Type"),
                    governing.schemas(), "order", Order.class));
        })));
        String both = """
                !!import:"%s"
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID, MONEY_ID);
        String one = """
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID);

        HttpResponse<String> agreed = post("/orders", both, "Content-Type", "application/tson",
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(SCHEMA_ID),
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(MONEY_ID));
        assertEquals(201, agreed.statusCode(), agreed.body());
        assertTrue(agreed.body().contains("ABC-1"), agreed.body());

        HttpResponse<String> wider = post("/orders", one, "Content-Type", "application/tson",
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(SCHEMA_ID),
                TsonSchemaHeader.NAME, TsonSchemaHeader.format(MONEY_ID));
        assertEquals(400, wider.statusCode(), wider.body());
        TsonProblem problem = problemFrom(wider);
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", problem.type().orElseThrow());
        assertTrue(problem.detail().orElseThrow().contains(MONEY_ID), problem.detail().orElseThrow());
    }

    /**
     * <b>A {@code TSON-Schema} member past the reference limit is a 431</b> (RFC 6585 §5), not a 413: the header
     * field went past [TSON-DATA] §9.1's bound, not the body, so the problem names the field, of type {@code
     * limit-exceeded} and carrying the {@code LIMIT_EXCEEDED} diagnostic a body past a bound carries.
     */
    @Test
    void aSchemaHeaderMemberPastTheReferenceLimitIsA431() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec, tson -> {
            TsonSchemaHeader.Governing governing = TsonSchemaHeader.resolve(
                    tson.codec().begin(tson.context().bodyInputStream()), tson.header(TsonSchemaHeader.NAME));
            tson.respond(201, tson.codec().readObjectAs(governing.body(), tson.header("Content-Type"),
                    governing.schemas(), "order", Order.class));
        })));
        String overlong = "https://schemas.example.com/2027/41/app/" + "a".repeat(9_000) + ".tn";

        HttpResponse<String> response = post("/orders", "!order { sku: \"ABC-1\"  quantity: 3 }",
                "Content-Type", "application/tson", TsonSchemaHeader.NAME, TsonSchemaHeader.format(overlong));

        assertEquals(431, response.statusCode(), response.body());
        TsonProblem problem = problemFrom(response);
        assertEquals(TsonHttpException.TYPES + "limit-exceeded", problem.type().orElseThrow());
        assertEquals("Request header field exceeds a read limit", problem.title());
        assertTrue(problem.detail().orElseThrow().contains(TsonSchemaHeader.NAME), problem.detail().orElseThrow());
        assertEquals(List.of(Diagnostic.Code.LIMIT_EXCEEDED),
                problem.errors().stream().map(TsonProblemDiagnostic::code).toList());
    }

    @Test
    void aHandlerThatAnswersNothingIsAServerError() throws Exception {
        start(javalin -> javalin.post("/silent", TsonHandler.asHandler(codec, tson -> { })));
        assertEquals(500, post("/silent", "{ a: 1 }").statusCode());
    }

    /**
     * install is for the routes not written as a TsonHandler: one application should answer failures one way,
     * whether the failure comes from a TSON route or from a service layer inside a plain Javalin one.
     */
    @Test
    void installMakesAPlainJavalinRouteFailTheSameWay() throws Exception {
        start(javalin -> {
            TsonHandler.install(javalin, codec);
            javalin.post("/plain", context -> {
                throw new TsonHttpException(409, "Conflict", "order ABC-1 already exists", List.of(), null);
            });
        });

        HttpResponse<String> response = post("/plain", "{ a: 1 }");
        assertEquals(409, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/tson"));
        assertEquals("order ABC-1 already exists", problemFrom(response).detail().orElseThrow());
    }

    /**
     * A response too large for Jetty's output buffer must go out chunked -- which is the observable proof that
     * the document was written into the stream rather than materialised first.
     *
     * <p><b>A small one is not proof of anything</b>, and this is where the two adapters visibly differ:
     * {@code com.sun.net.httpserver} chunks whatever it is given a length of 0 for, while Jetty holds a short
     * response in its buffer, discovers the length, and sends {@code Content-Length} after all. Both are
     * correct HTTP and a client must depend on neither, so the test uses a body big enough to settle it.
     */
    @Test
    void aLargeStreamedResponseIsChunked() throws Exception {
        String longSku = "A".repeat(64 * 1024);
        start(javalin -> javalin.post("/orders",
                TsonHandler.asHandler(codec, tson -> tson.respond(200, new Order(longSku, 3)))));

        HttpResponse<String> response = post("/orders", "{ a: 1 }");

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains(longSku), "the whole document must arrive");
        assertEquals(Optional.empty(), response.headers().firstValue("Content-Length"),
                "a response past the buffer cannot know its length when the headers go out");
    }

    /** A body already in hand gets a real Content-Length -- which is why both paths exist. */
    @Test
    void aBufferedResponseCarriesItsLength() throws Exception {
        start(javalin -> javalin.post("/orders", TsonHandler.asHandler(codec,
                tson -> tson.respondBytes(200, tson.codec().write(new Order("ABC-1", 3))))));
        HttpResponse<String> response = post("/orders", "{ a: 1 }");
        assertEquals(String.valueOf(response.body().length()),
                response.headers().firstValue("Content-Length").orElseThrow());
    }

    /** A route whose codec admits and produces JSON as well as TSON -- the only route of its server. */
    private void jsonRoute(String path, TsonHandler handler) {
        start(javalin -> javalin.post(path, TsonHandler.asHandler(jsonCodec, handler)));
    }

    // ── JSON responses: the same route, answering in what the client negotiated ────────────────────────

    /** Reads an order in either encoding and answers with the doubled order, naming its schema. */
    private void doublingJsonRoute() {
        jsonRoute("/orders", tson -> {
            Order order = tson.readObjectAs(SCHEMA_ID, "order", Order.class);
            tson.respondDescribed(201, new Order(order.sku(), order.quantity() * 2), SCHEMA_ID, "order");
        });
    }

    /**
     * <b>A JSON client gets JSON, and the schema in the header.</b> A JSON body has no in-band channel, so
     * {@code TSON-Schema} is the only place a reply written as JSON can name what governs it ([TSON-JSON] §3.5).
     */
    @Test
    void aJsonClientGetsJsonNamingItsSchemaInTheHeader() throws Exception {
        doublingJsonRoute();

        HttpResponse<String> response = post("/orders", "{\"sku\": \"ABC-1\", \"quantity\": 3}",
                "Content-Type", "application/tson+json", "Accept", "application/tson+json");

        assertEquals(201, response.statusCode(), response.body());
        assertEquals("application/tson+json", mediaType(response));
        assertEquals(TsonSchemaHeader.format(SCHEMA_ID),
                response.headers().firstValue(TsonSchemaHeader.NAME).orElseThrow());
        JsonValue order = Json.parse(response.body());
        assertEquals("ABC-1", order.get("sku").asString());
        assertEquals(6, order.get("quantity").asInt());
    }

    /** The same route answers a client with no preference in TSON, the encoding that describes itself in band. */
    @Test
    void aClientWithNoPreferenceGetsSelfDescribingTson() throws Exception {
        doublingJsonRoute();

        HttpResponse<String> response = post("/orders", "{\"sku\": \"ABC-1\", \"quantity\": 3}",
                "Content-Type", "application/json", "Accept", "*/*");

        assertEquals(201, response.statusCode(), response.body());
        assertEquals("application/tson", mediaType(response));
        assertTrue(response.body().contains("!!import:\"" + SCHEMA_ID + "\""), response.body());
    }

    /**
     * <b>A JSON client's problem is RFC 9457's own format</b>: {@code problem.tn}'s {@code problem.details} written as
     * JSON is an {@code application/problem+json} body, labelled so where the client accepts that type and with
     * the JSON type it asked for where it does not.
     */
    @Test
    void aJsonClientsProblemIsRfc9457Json() throws Exception {
        doublingJsonRoute();

        HttpResponse<String> labelled = post("/orders", "{}", "Content-Type", "application/json",
                "Accept", "application/json, application/problem+json");
        assertEquals(400, labelled.statusCode());
        assertEquals("application/problem+json", mediaType(labelled));
        JsonValue problem = Json.parse(labelled.body());
        assertEquals(400, problem.get("status").asInt());
        assertEquals(2, problem.get("errors").asList().size(), "both missing fields");
        assertEquals("FIELD_REQUIRED", problem.get("errors").get(0).get("code").asString());
        assertEquals(TsonSchemaHeader.format(TsonProblemSchema.ID),
                labelled.headers().firstValue(TsonSchemaHeader.NAME).orElseThrow(),
                "the header is the only place a JSON problem can name its schema");

        HttpResponse<String> plain = post("/orders", "{}", "Content-Type", "application/json",
                "Accept", "application/json");
        assertEquals(400, plain.statusCode());
        assertEquals("application/json", mediaType(plain));
    }

    /**
     * <b>A response only TSON can carry is sent as TSON wherever the client takes it at all</b> -- a server may
     * send any representation the client accepts -- and is a 406 where it takes none, answered in the JSON it
     * did ask for.
     */
    @Test
    void aTsonOnlyResponseFallsBackToTsonOrIsA406() throws Exception {
        jsonRoute("/bytes", tson -> tson.respondBytes(200, tson.codec().write(new Order("ABC-1", 3))));

        HttpResponse<String> fallback = post("/bytes", "{ a: 1 }",
                "Content-Type", "application/tson", "Accept", "application/json, application/tson;q=0.1");
        assertEquals(200, fallback.statusCode());
        assertEquals("application/tson", mediaType(fallback));

        HttpResponse<String> refused = post("/bytes", "{ a: 1 }",
                "Content-Type", "application/tson", "Accept", "application/json");
        assertEquals(406, refused.statusCode());
        assertEquals("application/json", mediaType(refused));
        assertEquals(406, Json.parse(refused.body()).get("status").asInt());
    }

    /**
     * <b>An {@code Accept} sent on two field lines is one list</b> (RFC 9110 §5.3): the second line's TSON is
     * negotiated, though the first line alone would have been a 406.
     */
    @Test
    void anAcceptOnTwoFieldLinesIsOneList() throws Exception {
        jsonRoute("/bytes", tson -> tson.respondBytes(200, tson.codec().write(new Order("ABC-1", 3))));

        HttpResponse<String> joined = post("/bytes", "{ a: 1 }", "Content-Type", "application/tson",
                "Accept", "application/json", "Accept", "application/tson;q=0.1");
        assertEquals(200, joined.statusCode(), joined.body());
        assertEquals("application/tson", mediaType(joined));
    }

    /** A response's media type without parameters -- a framework may add a {@code charset} of its own. */
    private static String mediaType(HttpResponse<String> response) {
        TsonMediaType type = TsonMediaType.parse(response.headers().firstValue("Content-Type").orElseThrow());
        return type.type() + "/" + type.subtype();
    }
}
