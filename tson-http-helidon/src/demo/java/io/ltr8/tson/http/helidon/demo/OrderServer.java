package io.ltr8.tson.http.helidon.demo;

import io.helidon.http.media.MediaContext;
import io.helidon.webserver.WebServer;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.http.TsonRoute;
import io.ltr8.tson.http.TsonHttpCodec;
import io.ltr8.tson.http.TsonHttpException;
import io.ltr8.tson.http.TsonHttpSchema;
import io.ltr8.tson.http.TsonSchemaCatalog;
import io.ltr8.tson.http.TsonSchemaHeader;
import io.ltr8.tson.http.TsonServiceCoverage;
import io.ltr8.tson.http.TsonServiceDescription;
import io.ltr8.tson.http.helidon.TsonHandler;
import io.ltr8.tson.http.helidon.TsonMediaSupport;
import io.ltr8.tson.http.helidon.TsonSchemaHandler;
import io.ltr8.tson.http.schema.HttpVerb;
import io.ltr8.tson.http.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.service.TsonBindings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * The same server as the JDK and Javalin demos, on Helidon 4 SE. {@code ./gradlew :tson-http-helidon:runDemo}
 *
 * <p><b>The order route is a plain Helidon handler.</b> Because {@link TsonMediaSupport} registers TSON with
 * Helidon's own entity machinery, {@code content().as(Order.class)} and {@code send(order)} do both halves --
 * there is no TSON-specific code in the handler at all, and it still validates. That is what this adapter has
 * and the other two cannot: their frameworks have no equivalent seam.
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
     * Starts the server on {@code port} -- 0 for an ephemeral one -- and returns it.
     *
     * <p><b>Every schema is resolved here, on this thread, before a request can arrive.</b> Resolution mutates
     * the registry and is not concurrent-safe; reads against an already-compiled schema are. Resolving lazily
     * from a handler would be a race.
     */
    public static WebServer start(int port) {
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

        // The description is a contract, so hold this server to it before it accepts anything. `serving`
        // hands back the endpoint, which is where the path and the media types below come from -- and refuses
        // one the description does not declare, so a moved endpoint fails at the handler that outlived it.
        TsonServiceCoverage coverage = TsonServiceCoverage.of(described);

        // The description says whether the endpoint speaks JSON, so the codec its entities go through follows
        // it rather than a second statement here disagreeing with it.
        TsonRoute create = coverage.serving(HttpVerb.POST, "/orders");
        TsonHttpCodec entities = create.speaksJson() ? codec.acceptingJson() : codec;

        return WebServer.builder()
                .port(port)
                .mediaContext(MediaContext.builder()
                        .addMediaSupport(TsonMediaSupport.create(entities))
                        .build())
                .routing(routing -> {
                    // Not optional alongside TsonMediaSupport: the read happens inside Helidon's entity
                    // machinery, before any handler code runs, so there is no handler boundary to catch a
                    // rejection. Without this, a body that breaks the schema loses its diagnostics to
                    // Helidon's own error page.
                    TsonHandler.install(routing, entities);

                    // Left as a plain Helidon handler, and so *not* self-describing, unlike the JDK and
                    // Javalin demos: the write goes through TsonMediaSupport's EntityWriter, which is handed a
                    // value and a stream and has nowhere to learn a schema URI from. Naming one would mean
                    // configuring the media support per type, which is its own design question. The honest
                    // demonstration is that the native seam costs this, and that a route wanting a
                    // self-describing reply writes through the codec directly, as the other two demos do.
                    //
                    // The same seam costs a JSON body its schema on the way in: the EntityReader is handed a
                    // class and nothing else, so a JSON order is bound by Order's own shape rather than read
                    // against order-1.tn, where the other two demos read it at the declared request type.
                    routing.post(create.path(), (request, response) -> {
                        Order order = request.content().as(Order.class);
                        if (UNSTOCKED_SKU.equals(order.sku())) {
                            // Written, not thrown: a business error composes problem.details and carries
                            // fields no problem body has, so the error boundary could not produce it.
                            response.status(404)
                                    .header(TsonSchemaHeader.NAME, TsonSchemaHeader.format(SCHEMA_ID))
                                    .send(SkuNotFound.of(order.sku()));
                            return;
                        }
                        Order confirmed = new Order(order.sku(), order.quantity() * 2);
                        // The headers a success carries are the description's, expanded against the reply's fields.
                        create.expandResponseHeaders(fieldsOf(confirmed)).forEach(response::header);
                        response.status(201).send(confirmed);
                    });

                    // Publishing at the identity path is what makes an !!import URL dereferenceable. any(),
                    // because the paths served are the schemas' own, not routes Helidon knows about -- and
                    // not the declared `{+schemaPath}` either, which is why a claim names the declared template.
                    // The API description is a schema too, so the catalog serves it like everything else.
                    TsonRoute getSchema = coverage.serving(HttpVerb.GET, "/{+schemaPath}");
                    routing.any(TsonHandler.asHandler(codec,
                            schemaRoute(getSchema, catalog(described, schemas, TsonHttpSchema.publishedById()))));
                    coverage.requireComplete();
                })
                .build()
                .start();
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
        return context -> {
            if ((context.method().equals("GET") || context.method().equals("HEAD"))
                    && catalog.find(context.path()).isPresent()) {
                route.responseHeaders().forEach(context::setHeader);
            }
            served.handle(context);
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

    public static void main(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;
        WebServer server = start(port);
        Demo.announce("Helidon 4 SE", server.port());
    }
}
