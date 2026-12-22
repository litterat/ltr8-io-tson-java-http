package io.ltr8.tson.http.jdk.demo;

import com.sun.net.httpserver.HttpServer;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.http.TsonRoute;
import io.ltr8.tson.http.TsonHttpCodec;
import io.ltr8.tson.http.TsonHttpException;
import io.ltr8.tson.http.TsonHttpSchema;
import io.ltr8.tson.http.TsonMediaType;
import io.ltr8.tson.http.TsonSchemaCatalog;
import io.ltr8.tson.http.TsonServiceCoverage;
import io.ltr8.tson.http.TsonServiceDescription;
import io.ltr8.tson.http.jdk.TsonHandler;
import io.ltr8.tson.http.jdk.TsonSchemaHandler;
import io.ltr8.tson.http.schema.HttpVerb;
import io.ltr8.tson.http.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.service.TsonBindings;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * A runnable TSON server on the JDK's own {@code com.sun.net.httpserver}, with no external dependency of any
 * kind. {@code ./gradlew :tson-http-jdk:runDemo}
 *
 * <p>The two routes are the whole story: one that accepts a validated order, and one that publishes the schema
 * it validates against so a client can go and read it.
 */
public final class OrderServer {

    /** The identity of the order schema. It names a host; where it is served is separate. */
    public static final String SCHEMA_ID = "https://schemas.example.com/2026/40/app/order-1.tn";

    /**
     * The schema this server governs orders by, and the business errors it answers with.
     *
     * <p>{@code sku_not_found} composes {@code problem.details} (§5.8), so it carries RFC 9457's members and adds its
     * own. A record is closed under its type (§7.2), so the extension is <em>declared</em> rather than assumed
     * — which is what RFC 9457 does with an open JSON object, made explicit.
     *
     * <p>Both imports are named, which is the clearer spelling. {@code text} would arrive through
     * the problem schema's own import of {@code core.tn} either way — imports are transitive — but a schema
     * that uses a name should say where it comes from. A collision is judged by the declaring schema's own
     * identity, so naming a shared dependency twice is redundant rather than an error.
     */
    public static final String SCHEMA = schema("order-1.tn");

    /**
     * A description of this service, as a schema importing {@code http.tn}, which brings {@code service.tn} with
     * it -- published, resolved at startup, and checked by a conformance test.
     *
     * <p><b>The payload types and the exchange a binding names are references, not strings.</b> {@code request:
     * order} and {@code orders.exchanges.place_order} are resolved when this schema loads, so a description
     * naming a type or an exchange nothing declares does not start this server.
     */
    public static final String API_ID = "https://schemas.example.com/2026/40/app/orders-api-1.tn";

    public static final String API = schema("orders-api-1.tn");

    /** The one SKU this demo does not stock, so the business-error path is reachable by hand. */
    public static final String UNSTOCKED_SKU = "GONE-1";

    /**
     * A bound {@code sku_not_found}: every member of {@code problem.details}, plus this error's own {@code sku}.
     * Verbose on purpose -- a record is closed under its type, so composing one in the schema means spelling
     * the composed shape here too. {@code errors} is a component because a class bound for reading has one for
     * every field, and it is empty here: a business error carries no diagnostic, so its body omits the member.
     */
    @Typename(name = "sku_not_found")
    public record SkuNotFound(Optional<String> type, String title, int status, Optional<String> detail,
                              Optional<String> instance, Optional<List<TsonProblemDiagnostic>> errors, String sku) {

        static SkuNotFound of(String sku) {
            return new SkuNotFound(Optional.of(TsonHttpException.TYPES + "sku-not-found"), "No such SKU", 404,
                    Optional.of("'" + sku + "' is not stocked"), Optional.empty(), Optional.empty(), sku);
        }
    }

    /** A bound order. Public because binding only ever touches public constructors and methods. */
    @Typename(name = "order")
    public record Order(String sku, int quantity) {
    }


    /**
     * A demo schema, from {@code demo/schemas} on the classpath.
     *
     * <p><b>Real {@code .tn} files rather than Java text blocks</b>, shared by all three adapters' demos so a
     * change cannot land in one and not the others. They name their imports literally, as a published
     * document must -- {@link #identitiesMatchTheConstants} is what holds those literals to the constants
     * this class exposes.
     */
    private static String schema(String name) {
        try (java.io.InputStream in = OrderServer.class.getResourceAsStream("/" + name)) {
            if (in == null) {
                throw new IllegalStateException(name + " is not on the demo classpath");
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private OrderServer() {
    }

    /**
     * Starts the server on {@code port} -- 0 for an ephemeral one -- and returns it, so a test can drive the
     * real demo rather than a copy of it.
     *
     * <p><b>Every schema is resolved here, on this thread, before a request can arrive.</b> That is the shape a
     * server must use: resolution mutates the registry and is not concurrent-safe, while reads against an
     * already-compiled schema are. Resolving lazily from a handler would be a race.
     */
    public static HttpServer start(int port) throws IOException {
        Map<String, Class<?>> bindings = Map.of("order", Order.class, "sku_not_found", SkuNotFound.class);
        Map<String, String> schemas = Map.of(SCHEMA_ID, SCHEMA, API_ID, API);
        // http.tn, the service.tn it imports and problem.tn load as libraries, which bind their records to the
        // layer's classes, so the API schema below reads as bound endpoints; the bind context names only this
        // application's types.
        Tson tson = TsonHttpSchema.tson(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(schemas)))
                .withDataBindContext(TsonBindings.of(bindings)));
        tson.resolve(SCHEMA);
        // Resolving the description is what checks it: a payload type nothing declares fails startup here,
        // rather than being published as a contract no client can act on.
        tson.resolve(API);
        TsonHttpCodec codec = new TsonHttpCodec(tson);

        // From here on the description is the source of truth for what this server publishes and warms.
        TsonServiceDescription described = TsonHttpSchema.describedBy(tson, API_ID);

        // Every type this server writes, warmed now rather than on a request thread -- derived from the
        // description's payload types rather than listed, so a response type added there cannot be missed, and
        // asked of the Tson's own binder, so a type a library binds is warmed beside this application's.
        // A warm-up, not a correctness measure: a concurrent first write settles by keeping the winner's
        // descriptor, so this buys latency rather than safety.
        codec.prepareToWrite(described.boundClasses().toArray(Class<?>[]::new));

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        // Without an executor, com.sun.net.httpserver runs every handler on its dispatch thread -- one
        // request at a time, however many clients are talking to it. That is a poor demonstration of a codec
        // built to be shared across request threads, and it quietly defeats OrderServerConcurrencyTest, which
        // drives this server from many threads and could not have caught a race while only one handler ran.
        //
        // Virtual threads rather than a pool, for a reason worth knowing: HttpServer.stop() does not shut down
        // an executor you hand it, so a platform-thread pool keeps its non-daemon threads alive and the JVM
        // never exits. Virtual threads are daemons and cost nothing idle, so stop() is enough.
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());

        // The description is a contract, so hold this server to it before it accepts anything. `serving`
        // hands back the endpoint, which is where the path and the media types below come from -- and refuses
        // one the description does not declare, so a moved endpoint fails at the handler that outlived it.
        TsonServiceCoverage coverage = TsonServiceCoverage.of(described);

        // The handler never mentions validation. Reading is what validates: a body that breaks the schema
        // never reaches this code, and the client gets a 400 carrying every diagnostic at once.
        TsonRoute create = coverage.serving(HttpVerb.POST, "/orders");
        // The description says whether the endpoint speaks JSON, so the route's codec follows it rather than a
        // second statement here disagreeing with it.
        TsonHttpCodec createCodec = create.speaksJson() ? codec.acceptingJson() : codec;
        server.createContext(create.path(), TsonHandler.asHttpHandler(createCodec, exchange -> {
            exchange.requireMethod(create.verb().name());
            // A TSON body names its own schema; a JSON one cannot, so the exchange's declared request type is
            // its binding -- [TSON-JSON] §3.4's out-of-band route, with the description as the contract.
            Order order = TsonMediaType.namesJson(exchange.header("Content-Type"))
                    ? exchange.readObjectAs(SCHEMA_ID, "order", Order.class)
                    : exchange.readObject(Order.class);
            if (UNSTOCKED_SKU.equals(order.sku())) {
                // A business error is written, not thrown: it composes problem.details and carries fields no
                // problem body has, so the boundary -- which only renders a problem body -- could not produce it.
                exchange.respondDescribed(404, SkuNotFound.of(order.sku()), SCHEMA_ID, "sku_not_found");
                return;
            }
            // Self-describing: the reply names the schema governing it -- in band and in the header as TSON, in
            // the header alone as JSON -- and this server publishes that schema, so a client can validate what
            // it got without being told anything out of band.
            Order confirmed = new Order(order.sku(), order.quantity() * 2);
            // The headers a success carries are the description's, expanded against the reply's fields.
            create.expandResponseHeaders(fieldsOf(confirmed)).forEach(exchange::setHeader);
            exchange.respondDescribed(201, confirmed, SCHEMA_ID, "order");
        }));

        // Publishing the schemas at their own identity paths is what makes the URL in an !!import directive --
        // and the one in an error body -- something a client can actually dereference. The API description is
        // a schema too, so it needs no route of its own: the catalog serves it like everything else.
        // A prefix, not the declared `/{+schemaPath}`: an identity path has slashes and this framework matches
        // a prefix rather than a pattern. A claim names the declared template rather than the registered path
        // for exactly this reason -- checking the paths were equal would need a translation table per
        // framework, and a wrong entry there is a route that silently never matches.
        TsonRoute getSchema = coverage.serving(HttpVerb.GET, "/{+schemaPath}");
        server.createContext("/", TsonHandler.asHttpHandler(codec,
                schemaRoute(getSchema, catalog(described, schemas, TsonHttpSchema.publishedById()))));

        coverage.requireComplete();
        server.start();
        return server;
    }


    /** An order's fields as text, by name: what a response header's template expands from. */
    private static Function<String, String> fieldsOf(Order order) {
        return Map.of("sku", order.sku(), "quantity", String.valueOf(order.quantity()))::get;
    }

    /**
     * The schema route, setting the headers its description declares on a success, before the catalog answers: a
     * document's headers are literals, checked at startup, and a miss or a refused method is the error boundary's,
     * carrying none of them.
     */
    private static TsonHandler schemaRoute(TsonRoute route, TsonSchemaCatalog catalog) {
        TsonSchemaHandler served = TsonSchemaHandler.of(catalog);
        return exchange -> {
            if ((exchange.method().equals("GET") || exchange.method().equals("HEAD"))
                    && catalog.find(exchange.uri().getPath()).isPresent()) {
                route.responseHeaders().forEach(exchange::setHeader);
            }
            served.handle(exchange);
        };
    }

    /**
     * What this server publishes, <b>derived from its own description</b> rather than listed: the description,
     * the layers governing it, and its imports transitively -- everything a client needs to resolve the contract
     * it was given. The bundled standard library is excluded; a client already has it. The layers' documents are
     * loaded from their libraries rather than the schema source, so their text is {@code layers}, the libraries'
     * own.
     *
     * <p>Deriving makes what is published and what the description references the same thing, so a schema
     * referenced but not published is impossible rather than merely tested for.
     *
     * <p>§3.5 still applies to what goes in: when a published schema is superseded, both versions stay served,
     * because a document that named the old one must go on resolving.
     */
    private static TsonSchemaCatalog catalog(TsonServiceDescription described, Map<String, String> schemas,
                                             Map<String, String> layers) {
        List<String> published = new ArrayList<>();
        for (String id : described.referencedSchemas()) {
            String source = schemas.getOrDefault(id, layers.get(id));
            if (source == null) {
                // Reachable only if a schema resolved from somewhere this map does not hold -- which would
                // mean publishing a description a client cannot follow.
                throw new IllegalStateException("the description references '" + id + "', which this server "
                        + "has no source for");
            }
            published.add(source);
        }
        return TsonSchemaCatalog.of(published);
    }

    public static void main(String[] args) throws IOException {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        HttpServer server = start(port);
        Demo.announce("JDK com.sun.net.httpserver", server.getAddress().getPort());
    }
}
