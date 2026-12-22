package io.ltr8.tson.http.experiment.instance;

import io.ltr8.internet.Iri;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.http.OrdersExamples;
import io.ltr8.tson.http.TsonHttpSchema;
import io.ltr8.tson.http.TsonMediaType;
import io.ltr8.tson.http.TsonRoute;
import io.ltr8.tson.http.TsonSchemaCatalog;
import io.ltr8.tson.http.TsonServiceDescription;
import io.ltr8.tson.http.schema.HttpVerb;
import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.TsonExchangeName;
import io.ltr8.tson.service.schema.Exchange;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.ltr8.tson.http.experiment.instance.InstanceExamples.BUNDLE;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.BUNDLE_ID;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.OBJECTS;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.ORDERS_API_ID;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.library;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.listing;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.only;
import static io.ltr8.tson.http.experiment.instance.InstanceExamples.tson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * Where a listing comes from and what it is good for without a server: derived at startup from what the main code
 * already holds -- a {@link TsonServiceDescription}'s routes and the schemas a {@link TsonSchemaCatalog} publishes --
 * written through a {@link Tson} and read back bound; and checked against the description, object by object, for what a
 * conformance client could know before it sends a request.
 *
 * <p>Measured: every static route binding an exchange and every published schema derive, and the written listing reads
 * back with each reference delivered; an instantiated template ({@code /orders/42}) derives from nothing the server
 * holds, and an {@code !http.operation} names no exchange, so the vocabulary cannot list it. A subtype writes the tag
 * its class's {@code @Typename} names, and a class carrying none writes its simple name lowercased, which the read
 * refuses. A checker holding the listing and the description knows, for each verb of each listed resource, the route
 * it instantiates, the exchange, the success status, the media types and the facts; and for a schema document, whether
 * its path is its identity's and whether the description references it. A listing the resolver admits can still
 * contradict the description, and only such a checker finds it. Whether a path answers is a request's to say.
 */
class ListingDerivationProbe {

    /** A {@code Tson} with the bundle resolved, and the bundle read as the server's description. */
    record Server(Tson tson, TsonServiceDescription description, TsonSchemaCatalog catalog) {

        static Server start() {
            Map<String, String> lib = library();
            Tson tson = InstanceExamples.tson(lib);
            tson.resolve(BUNDLE);
            TsonServiceDescription description = TsonHttpSchema.describedBy(tson, BUNDLE_ID);
            Map<String, String> layers = TsonHttpSchema.publishedById();
            TsonSchemaCatalog catalog = TsonSchemaCatalog.of(description.referencedSchemas().stream()
                    .map(id -> lib.getOrDefault(id, layers.get(id))).toList());
            return new Server(tson, description, catalog);
        }
    }

    /** What deriving a listing found: the objects, and the routes it could not list, each with the reason. */
    record Derived(Listing listing, List<String> notListed) {
    }

    static boolean isStatic(String template) {
        return !template.contains("{");
    }

    /**
     * A listing of what {@code description} and {@code catalog} already say: each static route binding an exchange, as
     * a resource keyed by its path, and each schema the catalog publishes, as a document at its identity's path.
     */
    static Derived derive(TsonServiceDescription description, TsonSchemaCatalog catalog) {
        Map<String, Map<String, ValueRef<Exchange>>> resources = new LinkedHashMap<>();
        List<String> notListed = new ArrayList<>();
        for (TsonRoute route : description.routes()) {
            if (!isStatic(route.path())) {
                notListed.add(route.key() + ": a template, and nothing the server holds names its instances");
            } else if (route.exchange().isEmpty()) {
                notListed.add(route.key() + ": binds no exchange, so there is nothing to refer back to");
            } else {
                resources.computeIfAbsent(route.path(), path -> new LinkedHashMap<>())
                        .put(route.verb().name(), ValueRef.to(route.exchange().get().toString()));
            }
        }
        Map<String, ListedObject> objects = new LinkedHashMap<>();
        resources.forEach((path, exchanges) -> objects.put(path, new ListedResource(exchanges, Optional.empty())));
        for (String identity : description.referencedSchemas()) {
            String path = URI.create(identity).getPath();
            if (catalog.find(path).isPresent()) {
                objects.put(path, new ListedDocument(TsonMediaType.APPLICATION_TSON.toString(),
                        Optional.of(Iri.parse(identity, Iri.Grammar.URI))));
            }
        }
        return new Derived(new Listing(objects), notListed);
    }

    // ── 1: derivation ───────────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A listing of the static routes and the published schemas is derived at startup, written through the {@code
     * Tson}, and reads back bound</b>, each reference delivered. {@code /orders} answers {@code POST} and {@code GET};
     * every schema the description references is a document at its identity's path, {@code instance.tn} and the
     * bundle among them. The two routes under {@code /orders/{id}} are not derived: the server holds the template, not
     * its instances.
     */
    @Test
    void aListingOfStaticRoutesAndPublishedSchemasIsDerivedAtStartup() {
        Server server = Server.start();
        Derived derived = derive(server.description(), server.catalog());
        assertEquals(List.of("GET /orders/{id}: a template, and nothing the server holds names its instances",
                "DELETE /orders/{id}: a template, and nothing the server holds names its instances"), derived.notListed());

        String written = server.tson().objectWriter().describing(BUNDLE_ID, "instance.listing").toTson(derived.listing());
        assertEquals(List.of(), server.tson().validate(written));
        Listing read = server.tson().objectReader().read(written, Listing.class);
        assertEquals(derived.listing().objects().keySet(), read.objects().keySet());
        assertEquals(List.of("/orders", "/2026/40/experiment/instance/orders-deployment-1.tn",
                "/2026/40/orders/orders-api-1.tn", "/2026/40/io/ltr8/http/http.tn", "/2026/40/io/ltr8/http/service.tn",
                "/2026/40/orders/orders-1.tn", "/2026/40/orders/orders-types-1.tn", "/2026/40/orders/orders-errors-1.tn",
                "/2026/40/io/ltr8/http/problem.tn", "/2026/40/io/ltr8/http/instance.tn"),
                List.copyOf(derived.listing().objects().keySet()));

        ListedResource orders = assertInstanceOf(ListedResource.class, read.objects().get("/orders"));
        assertEquals("new_order", orders.exchanges().get("POST").get().request().orElseThrow().name());
        assertEquals("order_page", orders.exchanges().get("GET").get().response().orElseThrow().name());
        assertEquals(ORDERS_API_ID, assertInstanceOf(ListedDocument.class,
                read.objects().get("/2026/40/orders/orders-api-1.tn")).identity().orElseThrow().text());
    }

    /**
     * <b>An {@code !http.operation} has nothing to refer back to</b>: the inline orders description's static {@code
     * POST /orders} binds no exchange, so the vocabulary has no object for it, and its templates derive nothing.
     */
    @Test
    void anInlineOperationHasNothingToReferBackTo() {
        Tson tson = tson();
        tson.resolve(OrdersExamples.source("orders-api-inline-1.tn"));
        TsonServiceDescription inline = TsonHttpSchema.describedBy(tson, OrdersExamples.id("orders-api-inline-1.tn"));
        Derived derived = derive(inline, TsonSchemaCatalog.of(List.of()));
        assertEquals(List.of("POST /orders: binds no exchange, so there is nothing to refer back to",
                "GET /orders/{id}: a template, and nothing the server holds names its instances",
                "GET /orders/{id}/items: a template, and nothing the server holds names its instances"),
                derived.notListed());
        assertEquals(Map.of(), derived.listing().objects());
    }

    /**
     * <b>A subtype is written with the tag its class's {@code @Typename} names</b>; a class carrying none writes its
     * simple name lowercased, {@code !untaggedresource}, which the abstract slot refuses on the way back in. The bind
     * map binding {@code instance.resource} does not name the tag a write uses.
     */
    @Test
    void aSubtypeIsWrittenWithTheTagItsTypenameNames() {
        Tson tson = tson();
        tson.resolve(BUNDLE);
        Map<String, ValueRef<Exchange>> exchanges = Map.of("POST", ValueRef.to("orders.exchanges.place_order"));
        String written = tson.objectWriter().describing(BUNDLE_ID, "instance.listing")
                .toTson(new Listing(Map.of("/orders", new UntaggedResource(exchanges))));
        assertEquals("!!import:\"" + BUNDLE_ID + "\"\n!instance.listing { objects: { \"/orders\" => !untaggedresource { "
                + "exchanges: { \"POST\" => orders.exchanges.place_order } } } }", written);
        Diagnostic refused = only(tson.validate(written));
        assertEquals(Diagnostic.Code.TYPE_MISMATCH, refused.code());
        assertEquals("'untaggedresource' is not admissible at a 'instance.object' position -- 'instance.object' is "
                + "abstract and has no direct instances, so a value here is a value of one of (instance.document | "
                + "instance.resource)", refused.message());
    }

    // ── 2: what a checker knows without a server ────────────────────────────────────────────────────────────────

    /** {@code template} as a pattern over a concrete path: a {@code {var}} matches a segment, a {@code {+var}} any run. */
    static Pattern instancesOf(String template) {
        StringBuilder regex = new StringBuilder();
        Matcher expression = Pattern.compile("\\{([+]?)[A-Za-z0-9_]+\\}").matcher(template);
        int at = 0;
        while (expression.find()) {
            regex.append(Pattern.quote(template.substring(at, expression.start())));
            regex.append(expression.group(1).isEmpty() ? "[^/]+" : ".+");
            at = expression.end();
        }
        return Pattern.compile(regex.append(Pattern.quote(template.substring(at))).toString());
    }

    /**
     * What a checker knows of each listed object from the listing and the description alone, one line per verb of a
     * resource and per document, in the listing's written order; a line opening {@code !} is a contradiction.
     */
    static List<String> check(LinkedListing listing, TsonServiceDescription description) {
        List<String> known = new ArrayList<>();
        listing.objects().forEach((path, object) -> {
            switch (object) {
                case ListedResource(Map<String, ValueRef<Exchange>> exchanges, Optional<String> written) -> {
                    String template = written.orElse(path);
                    if (!instancesOf(template).matcher(path).matches()) {
                        known.add("! " + path + " does not instantiate " + template);
                        return;
                    }
                    exchanges.entrySet().stream().sorted(Comparator.comparing(entry -> HttpVerb.valueOf(entry.getKey())))
                            .forEach(entry -> {
                                HttpVerb verb = HttpVerb.valueOf(entry.getKey());
                                TsonExchangeName listed = TsonExchangeName.of(entry.getValue());
                                Optional<TsonRoute> route = description.route(verb, template);
                                if (route.isEmpty()) {
                                    known.add("! " + verb + " " + path + ": the description declares no " + verb + " "
                                            + template);
                                } else if (!route.get().exchange().equals(Optional.of(listed))) {
                                    known.add("! " + verb + " " + path + ": lists " + listed + ", and " + route.get().key()
                                            + " binds " + route.get().exchange().map(Object::toString).orElse("none"));
                                } else {
                                    TsonRoute found = route.get();
                                    known.add(verb + " " + path + " -> " + found.key() + " " + listed + " "
                                            + found.status() + " " + found.mediaTypes()
                                            + (found.safe() ? " safe" : found.idempotent() ? " idempotent" : "")
                                            + (found.destructive() ? " destructive" : ""));
                                }
                            });
                }
                case ListedDocument(String mediaType, Optional<Iri> identity) -> {
                    if (identity.isEmpty()) {
                        known.add(path + ": " + mediaType + ", no identity to hold it to");
                    } else if (!identity.get().path().equals(path)) {
                        known.add("! " + path + ": " + identity.get() + " is served at " + identity.get().path());
                    } else if (!description.referencedSchemas().contains(identity.get().text())) {
                        known.add("! " + path + ": " + identity.get() + " is no schema the description references");
                    } else {
                        known.add(path + ": " + mediaType + ", " + identity.get() + " at its identity's path, referenced");
                    }
                }
                case UntaggedResource untagged -> known.add("! " + path + ": " + untagged + " is never read");
            }
        });
        return known;
    }

    static LinkedListing readOrdered(String data) {
        Tson ordered = tson(library(), LinkedListing.class);
        ordered.resolve(BUNDLE);
        assertEquals(List.of(), ordered.validate(data));
        return ordered.objectReader().read(data, LinkedListing.class);
    }

    /**
     * <b>A checker holding the listing and the description knows each listed object's route without a request</b>:
     * for each verb of a resource, the route it instantiates ({@code /orders/42} of {@code /orders/{id}}), the exchange
     * and that the route binds it, the success status, the media types and the facts; for a schema document, that its
     * path is its identity's and that the description references it. The acceptance profile, listed with no identity,
     * has nothing to be held to. Whether {@code /orders/42} exists is a request's to say.
     */
    @Test
    void aCheckerKnowsEachObjectsRouteFromTheListingAndTheDescription() {
        Server server = Server.start();
        assertEquals(List.of(
                "GET /orders/42 -> GET /orders/{id} orders.exchanges.get_order 200 [application/tson] safe",
                "DELETE /orders/42 -> DELETE /orders/{id} orders.exchanges.cancel_order 204 [application/tson] idempotent "
                        + "destructive",
                "GET /orders -> GET /orders orders.exchanges.list_orders 200 [application/tson] safe",
                "POST /orders -> POST /orders orders.exchanges.place_order 201 [application/tson]",
                "/.well-known/tson-deployment: application/tson, no identity to hold it to",
                "/2026/40/orders/orders-api-1.tn: application/tson, " + ORDERS_API_ID
                        + " at its identity's path, referenced"),
                check(readOrdered(listing(OBJECTS, BUNDLE_ID)), server.description()));
    }

    /**
     * <b>A listing the resolver admits can contradict the description, and only the checker finds it</b>: a verb bound
     * to another exchange, a verb the template has no route for, a path that does not instantiate its template, a
     * schema served away from its identity's path, and an identity the description does not reference. Each validates
     * clean, since a path is text and the resolver relates no two fields.
     */
    @Test
    void aCheckerFindsAListingTheDescriptionContradicts() {
        Server server = Server.start();
        String contradicting = listing("""
                "/orders/42"  => !instance.resource { template: "/orders/{id}"
                                   exchanges: { GET => orders.exchanges.place_order } }
                "/orders"     => !instance.resource { exchanges: { PUT => orders.exchanges.place_order } }
                "/orders/4/2" => !instance.resource { template: "/orders/{id}"
                                   exchanges: { GET => orders.exchanges.get_order } }
                "/schemas/orders-api-1.tn" => !instance.document { media_type: "application/tson"
                                                identity: "%s" }
                "/2026/40/other-1.tn" => !instance.document { media_type: "application/tson"
                                           identity: "https://schemas.example.com/2026/40/other-1.tn" }"""
                .formatted(ORDERS_API_ID), BUNDLE_ID);
        assertEquals(List.of(
                "! GET /orders/42: lists orders.exchanges.place_order, and GET /orders/{id} binds "
                        + "orders.exchanges.get_order",
                "! PUT /orders: the description declares no PUT /orders",
                "! /orders/4/2 does not instantiate /orders/{id}",
                "! /schemas/orders-api-1.tn: " + ORDERS_API_ID + " is served at /2026/40/orders/orders-api-1.tn",
                "! /2026/40/other-1.tn: https://schemas.example.com/2026/40/other-1.tn is no schema the description "
                        + "references"),
                check(readOrdered(contradicting), server.description()));
    }
}
