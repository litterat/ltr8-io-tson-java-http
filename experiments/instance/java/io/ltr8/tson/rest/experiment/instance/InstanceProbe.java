package io.ltr8.tson.rest.experiment.instance;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.SchemaValidationException;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.rest.OrdersExamples;
import io.ltr8.tson.policy.TsonPolicy;
import io.ltr8.tson.rest.TsonDeploymentSchema;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.rest.TsonRoute;
import io.ltr8.tson.rest.schema.HttpProjection;
import io.ltr8.tson.schema.TsonSchema;
import io.ltr8.tson.schema.meta.ValueRef;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.service.TsonServiceSchema;
import io.ltr8.tson.service.schema.Exchange;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.tree.TsonAtom;
import io.ltr8.tson.tree.TsonMap;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.BUNDLE;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.BUNDLE_ID;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.DEPLOYMENT_BASE;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.INSTANCE;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.INSTANCE_ID;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.META_ID;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.OBJECTS;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.ORDERS_API_ID;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.SELF_LISTING_API_ID;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.WRITTEN;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.header;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.library;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.listing;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.one;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.only;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.selfListingApi;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.treeRead;
import static io.ltr8.tson.rest.experiment.instance.InstanceExamples.tson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code instance.tn} -- a listing of what a running deployment serves, keyed by concrete path, each object referring
 * back into the service description -- measured against the real {@code rest.tn} and {@code service.tn} and the real
 * orders examples ({@link OrdersExamples}). Every test pins Revision 41's outcome, and one failing after a library
 * change means the answer has moved.
 *
 * <p>Measured: the vocabulary resolves importing both layers. A listing reaches the description and the
 * vocabulary as two imports, through a schema of the deployment's own, or through a description that imports the
 * vocabulary itself, and each reads cold and warm, every reference delivered. Either of the last two routes costs a
 * description's closure {@code instance.tn} and the root name {@code instance}, where {@code deployment.tn} would cost
 * {@code deployment.tn}, {@code policy.tn} and their root names. The vocabulary spelled under the {@code
 * deployment} root merges with {@code deployment.tn} and collides where both declare a member. The key
 * admits every concrete path written and refuses a template, a relative path, a query, a fragment, a non-ASCII or
 * space-holding path, a bare {@code %} and the empty key. A path answering two verbs is one object, a path listed twice
 * and a verb stated twice are each a duplicate key. An object may refer to an exchange, a protocol or a projection by
 * name, and to no resource. The object reader keeps written order for a {@code SequencedMap} or {@code LinkedHashMap}
 * component and loses it for a {@code Map}; the tree reader keeps it.
 */
class InstanceProbe {

    static final String GET_ORDER = "orders.exchanges.get_order";

    /**
     * {@code data} read through every entry point under {@code tson}: it validates clean, the tree reader's atom at
     * {@code /objects/~1orders~142/exchanges/GET} holds a {@link ValueRef} delivered its exchange, and the object
     * reader binds each object as its kind, each reference delivered.
     */
    static Listing assertReadsDelivered(Tson tson, String data) {
        assertEquals(List.of(), tson.validate(data));
        assertEquals(List.of(), treeRead(tson, data));
        TsonAtom atom = assertInstanceOf(TsonAtom.class,
                tson.treeReader().read(data).at("/objects/~1orders~142/exchanges/GET"));
        ValueRef<?> reference = assertInstanceOf(ValueRef.class, atom.value());
        assertEquals(GET_ORDER, reference.name());
        assertEquals("order_ref", assertInstanceOf(Exchange.class, reference.get()).request().orElseThrow().name());

        Listing listing = tson.objectReader().read(data, Listing.class);
        ListedResource one = assertInstanceOf(ListedResource.class, listing.objects().get("/orders/42"));
        assertEquals(Optional.of("/orders/{id}"), one.template());
        assertEquals(GET_ORDER, one.exchanges().get("GET").name());
        assertEquals("order", one.exchanges().get("GET").get().response().orElseThrow().name());
        assertEquals(List.of(), one.exchanges().get("DELETE").get().response().stream().toList());
        ListedResource orders = assertInstanceOf(ListedResource.class, listing.objects().get("/orders"));
        assertEquals(Optional.empty(), orders.template());
        assertEquals("new_order", orders.exchanges().get("POST").get().request().orElseThrow().name());
        ListedDocument description = assertInstanceOf(ListedDocument.class,
                listing.objects().get("/2027/41/orders/orders-api-1.tn"));
        assertEquals("application/tson", description.mediaType());
        assertEquals(ORDERS_API_ID, description.identity().orElseThrow().text());
        assertEquals(Optional.empty(), assertInstanceOf(ListedDocument.class,
                listing.objects().get("/.well-known/tson-deployment")).identity());
        return listing;
    }

    /** Every endpoint of the description at {@code id}, as {@code VERB path}. */
    static List<String> routes(Tson tson, String id) {
        return TsonRestSchema.describedBy(tson, id).routes().stream().map(TsonRoute::key).toList();
    }

    // ── 1: the vocabulary ───────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>{@code instance.tn} resolves importing the real {@code service.tn} and {@code rest.tn}</b>, the layers whose
     * names it writes, its {@code meta.ref<service.exchange>} judged against {@code service.tn}: a reference to a name
     * {@code service.tn} does not declare is refused at the entry declaring it.
     */
    @Test
    void theVocabularyResolvesImportingBothLayers() {
        assertEquals(List.of(), tson().validateSchema(INSTANCE));

        Diagnostic problem = only(tson().validateSchema(INSTANCE.replace("meta.ref<service.exchange>",
                "meta.ref<service.nope>")));
        assertEquals(Diagnostic.Code.SCHEMA_ERROR, problem.code());
        assertEquals(Optional.of("/instance.resource"), problem.schemaPointer());
        assertEquals("'meta.ref<service.nope>' of has an unresolved reference 'service.nope'", problem.message());
    }

    // ── 2: two imports ──────────────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A listing importing the real description and {@code instance.tn} as two imports reads through every entry
     * point</b>, cold and warm: its references through the protocol's {@code exchanges} field read as they do through
     * one import, each delivered its exchange. So the vocabulary needs no schema of the deployment's own and no
     * description importing it.
     */
    @Test
    void aListingImportingTheDescriptionAndTheVocabularyReads() {
        String twoImports = listing(OBJECTS, ORDERS_API_ID, INSTANCE_ID);
        assertReadsDelivered(tson(), twoImports);

        Tson warm = tson();
        assertEquals(List.of(), warm.validateSchema(OrdersExamples.source("orders-api-1.tn")));
        assertEquals(List.of(), warm.validateSchema(INSTANCE));
        assertReadsDelivered(warm, twoImports);
    }

    // ── 3: the routes that read ─────────────────────────────────────────────────────────────────────────────────

    /**
     * <b>A listing importing a schema of the deployment's own, which imports the description and {@code instance.tn},
     * reads through every entry point</b>, cold and warm. The schema need declare no entry: a root schema map declaring
     * nothing loads, its namespace its import closure. Read as a description it is the orders description, its routes
     * those of
     * {@code orders-api-1.tn} and its referenced schemas holding {@code instance.tn} and itself, so a server reading it
     * as its description publishes what a client needs to read the listing too.
     */
    @Test
    void aListingImportingASchemaOfTheDeploymentsOwnReads() {
        Map<String, String> lib = library();
        String empty = header(BUNDLE_ID, ORDERS_API_ID, INSTANCE_ID) + "!schema {\n}";
        lib.put(BUNDLE_ID, empty);
        assertEquals(List.of(), tson(lib).validateSchema(empty));

        String viaBundle = listing(OBJECTS, BUNDLE_ID);
        assertReadsDelivered(tson(), viaBundle);

        Tson warm = tson();
        assertEquals(List.of(), warm.validateSchema(OrdersExamples.source("orders-api-1.tn")));
        assertEquals(List.of(), warm.validateSchema(INSTANCE));
        assertEquals(List.of(), warm.validateSchema(BUNDLE));
        assertReadsDelivered(warm, viaBundle);

        assertEquals(List.of("POST /orders", "GET /orders", "GET /orders/{id}", "DELETE /orders/{id}"),
                routes(warm, BUNDLE_ID));
        assertEquals(routes(warm, ORDERS_API_ID), routes(warm, BUNDLE_ID));
        Set<String> published = TsonRestSchema.describedBy(warm, BUNDLE_ID).referencedSchemas();
        assertEquals(List.of(BUNDLE_ID, ORDERS_API_ID, TsonServiceSchema.ID, TsonRestSchema.ID,
                OrdersExamples.id("orders-1.tn"), OrdersExamples.id("orders-types-1.tn"),
                OrdersExamples.id("orders-errors-1.tn"), "https://tson.io/2027/41/io/ltr8/rest/problem.tn", INSTANCE_ID),
                List.copyOf(published));
    }

    /**
     * <b>A listing importing a description that imports {@code instance.tn} itself reads through every entry
     * point</b>, cold and warm. The description is the real {@code orders-api-1.tn}, re-identified with one more
     * import; it still reads as a description, its routes unchanged.
     */
    @Test
    void aListingImportingADescriptionThatImportsTheVocabularyReads() {
        Tson tson = tson();
        assertEquals(List.of(), tson.validateSchema(selfListingApi()));
        assertEquals(List.of(), tson.validateSchema(OrdersExamples.source("orders-api-1.tn")));
        assertEquals(routes(tson, ORDERS_API_ID), routes(tson, SELF_LISTING_API_ID));

        String viaDescription = listing(OBJECTS.replace(ORDERS_API_ID, SELF_LISTING_API_ID)
                .replace("/2027/41/orders/orders-api-1.tn", "/2027/41/experiment/instance/orders-api-listing-1.tn"),
                SELF_LISTING_API_ID);
        assertEquals(List.of(), tson().validate(viaDescription));
        assertEquals(List.of(), tson.validate(viaDescription));
        Listing listing = tson.objectReader().read(viaDescription, Listing.class);
        assertEquals("order", assertInstanceOf(ListedResource.class, listing.objects().get("/orders/42")).exchanges()
                .get("GET").get().response().orElseThrow().name());
    }

    // ── 4: what each route costs ────────────────────────────────────────────────────────────────────────────────

    /** Every schema in the closure of {@code id}, bundled ones included, by canonical identity. */
    static Set<String> closure(Tson tson, String id) {
        Set<String> found = new LinkedHashSet<>();
        collect(tson, tson.loader().resolveLinked(id), found);
        return found;
    }

    private static void collect(Tson tson, TsonSchema linked, Set<String> found) {
        if (found.add(linked.identity())) {
            for (String dependency : linked.dependencies()) {
                collect(tson, tson.schemaRegistry().getByCanonicalIdentity(dependency).orElseThrow(), found);
            }
        }
    }

    static final String DEPLOYMENT_API_ID = DEPLOYMENT_BASE + "orders-api-deployment-1.tn";
    static final String MINIMAL_ID = DEPLOYMENT_BASE + "minimal-1.tn";

    /** What a minimal description importing {@code rest.tn} and {@code vocabulary}, declaring {@code entry}, reports. */
    static List<String> declaring(String vocabulary, String entry) {
        Map<String, String> lib = library();
        lib.put(TsonDeploymentSchema.ID, TsonDeploymentSchema.source());
        lib.put(TsonPolicy.ID, TsonPolicy.LIBRARY.text());
        String minimal = header(MINIMAL_ID, META_ID, TsonRestSchema.ID, vocabulary) + "!schema {\n  " + entry + "\n}";
        lib.put(MINIMAL_ID, minimal);
        return tson(lib).validateSchema(minimal).stream().map(d -> d.code() + ": " + d.message()).toList();
    }

    static String collides(String name) {
        return "SCHEMA_ERROR: '" + name + "' collides with an entry of the same name brought in by !!import";
    }

    /**
     * <b>A description importing {@code instance.tn} gains that schema in its closure and the reserved root name
     * {@code instance}, and nothing else</b>, since {@code rest.tn}, which the vocabulary imports, is in its closure
     * already. Importing {@code deployment.tn} instead adds {@code deployment.tn} and {@code policy.tn} to the orders
     * closure, which holds {@code numeric.tn} and {@code net.tn}, the libraries {@code deployment.tn} imports, already;
     * a minimal description importing it loses the roots {@code deployment} and {@code policy}, and neither {@code
     * title}, {@code docs.tn}'s, nor {@code date}, {@code temporal.tn}'s, since {@code deployment.tn} imports neither.
     * A root declared as a schema map is open under either. {@code media_type} is
     * refused under both, being {@code http.tn}'s, which {@code rest.tn} imports.
     */
    @Test
    void whatEachVocabularyAddsToADescriptionsClosure() {
        Map<String, String> lib = library();
        lib.put(TsonDeploymentSchema.ID, TsonDeploymentSchema.source());
        lib.put(TsonPolicy.ID, TsonPolicy.LIBRARY.text());
        String viaDeployment = selfListingApi().replace(INSTANCE_ID, TsonDeploymentSchema.ID)
                .replace(SELF_LISTING_API_ID, DEPLOYMENT_API_ID);
        lib.put(DEPLOYMENT_API_ID, viaDeployment);
        Tson tson = tson(lib);
        tson.resolve(OrdersExamples.source("orders-api-1.tn"));
        tson.resolve(selfListingApi());
        tson.resolve(viaDeployment);

        Set<String> plain = closure(tson, ORDERS_API_ID);
        Set<String> viaInstance = new LinkedHashSet<>(closure(tson, SELF_LISTING_API_ID));
        viaInstance.removeAll(plain);
        assertEquals(Set.of("schemas.example.com/2027/41/experiment/instance/orders-api-listing-1.tn",
                "tson.io/2027/41/io/ltr8/rest/instance.tn"), viaInstance);
        Set<String> viaDeploymentTn = new LinkedHashSet<>(closure(tson, DEPLOYMENT_API_ID));
        viaDeploymentTn.removeAll(plain);
        assertEquals(Set.of("schemas.example.com/2027/41/experiment/instance/orders-api-deployment-1.tn",
                "tson.io/2027/41/io/ltr8/rest/deployment.tn", "tson.io/2027/41/m/policy.tn"), viaDeploymentTn);

        for (String admitted : List.of("title => text", "date => text", "deployment => text", "policy => text",
                "listing => text", "path => text", "instance => !schema { extra => text }")) {
            assertEquals(List.of(), declaring(INSTANCE_ID, admitted), admitted);
        }
        assertEquals(List.of(collides("instance")), declaring(INSTANCE_ID, "instance => text"));
        assertEquals(List.of(collides("media_type")), declaring(INSTANCE_ID, "media_type => text"));

        for (String reserved : List.of("deployment", "policy", "media_type")) {
            assertEquals(List.of(collides(reserved)), declaring(TsonDeploymentSchema.ID, reserved + " => text"));
        }
        for (String admitted : List.of("title => text", "date => text", "instance => text", "listing => text",
                "deployment => !schema { extra => text }")) {
            assertEquals(List.of(), declaring(TsonDeploymentSchema.ID, admitted), admitted);
        }
    }

    // ── 5: under the deployment root instead ────────────────────────────────────────────────────────────────────

    static final String UNDER_ID = DEPLOYMENT_BASE + "instance-under-deployment-1.tn";
    static final String BOTH_ID = DEPLOYMENT_BASE + "deployment-and-listing-1.tn";

    /** {@code instance.tn} re-identified and spelled under the root map {@code deployment}. */
    static String underDeployment(String extraMember) {
        return INSTANCE.replace("!!id:\"" + INSTANCE_ID, "!!id:\"" + UNDER_ID)
                .replace("instance => !schema {", "deployment => !schema {\n    " + extraMember)
                .replace("instance.", "deployment.");
    }

    /**
     * <b>The vocabulary spelled under the {@code deployment} root is a small schema of its own that merges with {@code
     * deployment.tn}</b>: it resolves without importing {@code deployment.tn}, and a schema importing both reaches
     * {@code deployment.listing} and {@code deployment.descriptor} alike, a nested schema map being open. It collides
     * where both declare a member: spelled with a {@code listener}, which {@code deployment.tn} declares, it still
     * resolves alone, and the schema importing both is refused naming the two declarers. So a member {@code
     * deployment.tn} adds later can break every schema importing both, which a root of the vocabulary's own avoids.
     */
    @Test
    void theVocabularyUnderTheDeploymentRootMergesWithDeploymentTn() {
        assertEquals(List.of(), importingBoth(""));
        assertEquals(List.of("SCHEMA_ERROR: 'deployment.listener' is declared by two different schemas reached through "
                + "!!import ('tson.io/2027/41/io/ltr8/rest/deployment.tn' and "
                + "'schemas.example.com/2027/41/experiment/instance/instance-under-deployment-1.tn') -- distinct types "
                + "cannot share one name in the flat namespace; import one of them, or a version of each that agrees on "
                + "where 'deployment.listener' is declared"), importingBoth("listener => text\n"));
    }

    /**
     * What a schema importing {@code deployment.tn} and the vocabulary spelled under its root, with {@code extraMember}
     * added, reports, once the spelled vocabulary is held to resolve on its own.
     */
    static List<String> importingBoth(String extraMember) {
        Map<String, String> lib = library();
        lib.put(TsonDeploymentSchema.ID, TsonDeploymentSchema.source());
        lib.put(TsonPolicy.ID, TsonPolicy.LIBRARY.text());
        lib.put(UNDER_ID, underDeployment(extraMember));
        String both = header(BOTH_ID, TsonDeploymentSchema.ID, UNDER_ID)
                + "!schema {\n  served => deployment.listing\n  configured => deployment.descriptor\n}";
        lib.put(BOTH_ID, both);
        assertEquals(List.of(), tson(lib).validateSchema(lib.get(UNDER_ID)));
        return tson(lib).validateSchema(both).stream().map(d -> d.code() + ": " + d.message()).toList();
    }

    // ── 6: the key ──────────────────────────────────────────────────────────────────────────────────────────────

    static final String PATH_PATTERN = "/([A-Za-z0-9._~-]|[!$&'()*+,;=]|[:@/]|%[0-9A-Fa-f]{2})*";

    /**
     * <b>A plain map keyed by an ASCII-exact text family admits every concrete path written</b>: the root, a digit
     * segment, the well-known path and a schema's identity path, each holding a dot, and a percent-encoded octet. It
     * refuses a template, a relative path, a query, a fragment, a non-ASCII letter, a space, a bare {@code %} and the
     * empty key, each as no match of the pattern, naming no character.
     */
    @Test
    void aConcretePathKeyIsAnAsciiTextFamilyAdmittingDots() {
        Tson tson = tson();
        assertEquals(List.of(), treeRead(tson, listing(OBJECTS, BUNDLE_ID)));
        for (String key : List.of("/", "/%41", "/orders/42", "/.well-known/tson-deployment")) {
            assertEquals(List.of(), treeRead(tson, listing("\"" + key + "\" => !instance.document { media_type: "
                    + "\"text/html\" }", BUNDLE_ID)), key);
        }
        for (String key : List.of("/orders/{id}", "orders/42", "/orders/42?x=1", "/orders/42#f", "/pаth", "/a b", "/%zz",
                "")) {
            assertEquals("ATOM_CONSTRAINT_VIOLATION: 'instance.path': \"" + key + "\" does not match the required "
                    + "pattern " + PATH_PATTERN, one(tson, listing("\"" + key + "\" => !instance.document { "
                    + "media_type: \"text/html\" }", BUNDLE_ID)), key);
        }
    }

    /**
     * <b>A listing may write its map alone</b>: {@code instance.listing} has one bare required field, so the positional
     * form admits {@code !instance.listing { "/orders" => … }}.
     */
    @Test
    void aListingMayWriteItsMapAlone() {
        assertEquals(List.of(), tson().validate("!!import:\"" + BUNDLE_ID + "\"\n!instance.listing {\n" + OBJECTS + "\n}"));
    }

    // ── 7: refusals at the object ───────────────────────────────────────────────────────────────────────────────

    static String object(String value) {
        return listing("\"/o\" => " + value, BUNDLE_ID);
    }

    /**
     * <b>A missing key, the wrong kind, an unknown verb, a malformed template and an untagged object are refused at
     * the object</b>, each by the type it fails: the reference, {@code rest.verb}, {@code rest.path_template} and the
     * abstract {@code instance.object}.
     */
    @Test
    void aMissingKeyTheWrongKindAnUnknownVerbAndAnUntaggedObjectAreRefusedAtTheObject() {
        Tson tson = tson();
        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'meta.ref<service.exchange>': this reference names "
                + "'orders.exchanges.nope', and 'orders.exchanges' has no key 'nope' -- it holds place_order, get_order, "
                + "list_orders, cancel_order",
                one(tson, object("!instance.resource { exchanges: { GET => orders.exchanges.nope } }")));
        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'meta.ref<service.exchange>': this reference wants a "
                + "'service.exchange', and 'orders' is an entry whose body is built by 'service.protocol', which is no "
                + "'service.exchange'", one(tson, object("!instance.resource { exchanges: { GET => orders } }")));
        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'rest.verb': \"FETCH\" is not a member of this enum -- expected one of "
                + "[GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS]",
                one(tson, object("!instance.resource { exchanges: { FETCH => orders.exchanges.get_order } }")));
        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'rest.path_template': \"o/{id}\" does not match the required pattern "
                + "/([A-Za-z0-9._~-]|[!$&'()*+,;=]|[:@/]|%[0-9A-Fa-f]{2}|\\{[+]?[A-Za-z0-9_]+\\})*",
                one(tson, object("!instance.resource { template: \"o/{id}\"  exchanges: { GET => "
                        + "orders.exchanges.get_order } }")));
        assertEquals("TYPE_MISMATCH: 'instance.object' is abstract and has no direct instances, so a value here must "
                + "name its type -- one of (instance.document | instance.resource)",
                one(tson, object("{ exchanges: { GET => orders.exchanges.get_order } }")));
    }

    /**
     * <b>A path answering two verbs is one object, and a path listed twice is refused</b>, as is a verb stated twice in
     * one object: each a {@code DUPLICATE_MAP_KEY}. So an object naming one exchange could not list {@code /orders},
     * which answers {@code POST} and {@code GET}; keyed by verb it is one object, as it is one resource in the
     * projection.
     */
    @Test
    void aPathAnsweringTwoVerbsIsOneObjectAndAPathListedTwiceIsRefused() {
        Tson tson = tson();
        assertEquals("DUPLICATE_MAP_KEY: duplicate key '/orders' in 'instance.objects' -- a map states each key at most "
                + "once (§2.6), and the repeat states an entry for nothing", one(tson, listing("""
                "/orders" => !instance.resource { exchanges: { POST => orders.exchanges.place_order } }
                "/orders" => !instance.resource { exchanges: { GET => orders.exchanges.list_orders } }""", BUNDLE_ID)));
        assertEquals("DUPLICATE_MAP_KEY: duplicate key 'POST' in '{rest.verb => meta.ref<service.exchange>}' -- a map "
                + "states each key at most once (§2.6), and the repeat states an entry for nothing", one(tson, listing("""
                "/orders" => !instance.resource { exchanges: { POST => orders.exchanges.place_order
                                                               POST => orders.exchanges.list_orders } }""", BUNDLE_ID)));
    }

    // ── 8: what an object can refer back to ─────────────────────────────────────────────────────────────────────

    static final String REFERENTS_ID = DEPLOYMENT_BASE + "referents-1.tn";
    static final String REFERENTS = header(REFERENTS_ID, META_ID, TsonServiceSchema.ID, TsonRestSchema.ID, ORDERS_API_ID,
            INSTANCE_ID) + """
            !schema {
              by_projection => { projection: meta.ref<rest.projection> }
              by_protocol   => { protocol: meta.ref<service.protocol> }
              by_resource   => { resource: meta.ref<rest.resource> }
            }""";

    /**
     * <b>An object can refer to an exchange, a protocol or a projection by name, and to no resource</b>: a {@code
     * meta.ref<rest.projection>} naming {@code orders_http} is delivered the bound {@code HttpProjection}, and a {@code
     * meta.ref<service.protocol>} its protocol. A resource sits under a path in a plain map, which no reference enters:
     * the path quoted whole is refused, and so is the map itself, being no resource.
     */
    @Test
    void anObjectCanReferToAnExchangeAProtocolOrAProjectionAndToNoResource() {
        Map<String, String> lib = library();
        lib.put(REFERENTS_ID, REFERENTS);
        Tson tson = tson(lib);
        assertEquals(List.of(), tson.validateSchema(REFERENTS));
        String head = "!!import:\"" + REFERENTS_ID + "\"\n";

        String byProjection = head + "!by_projection { projection: orders_http }";
        assertEquals(List.of(), tson.validate(byProjection));
        ValueRef<?> projection = assertInstanceOf(ValueRef.class, assertInstanceOf(TsonAtom.class,
                tson.treeReader().read(byProjection).get("projection")).value());
        assertEquals(List.of("orders"), assertInstanceOf(HttpProjection.class, projection.get()).binds()
                .stream().map(ValueRef::name).toList());
        String byProtocol = head + "!by_protocol { protocol: orders }";
        assertEquals(List.of(), tson.validate(byProtocol));
        assertInstanceOf(Protocol.class, assertInstanceOf(ValueRef.class, assertInstanceOf(TsonAtom.class,
                tson.treeReader().read(byProtocol).get("protocol")).value()).get());

        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'meta.ref<rest.resource>': this reference names "
                + "'orders_http.resources./orders', and 'orders_http.resources' is a 'rest.resources', a map that is no "
                + "namespace, so it is not entered by name -- a segment selects a key of a namespace value or a field of a "
                + "record value", one(tson, head + "!by_resource { resource: \"orders_http.resources./orders\" }"));
        assertEquals("ATOM_CONSTRAINT_VIOLATION: 'meta.ref<rest.resource>': this reference wants a 'rest.resource', and "
                + "'orders_http.resources' is a 'rest.resources', which is no 'rest.resource'",
                one(tson, head + "!by_resource { resource: orders_http.resources }"));
    }

    // ── 9: order ────────────────────────────────────────────────────────────────────────────────────────────────

    static final List<String> UNSORTED = List.of("/c", "/b", "/a");

    static String unsorted() {
        StringBuilder objects = new StringBuilder();
        UNSORTED.forEach(key -> objects.append("\"").append(key).append("\" => !instance.document { media_type: "
                + "\"text/html\" }\n"));
        return listing(objects.toString(), BUNDLE_ID);
    }

    /**
     * <b>The object reader keeps written order only where the component asks for it</b>: a {@code Map} component binds
     * a {@link HashMap}, which reorders {@code /c, /b, /a}; a {@code SequencedMap} or a {@code LinkedHashMap} component
     * binds a {@link LinkedHashMap} in written order. The tree reader's {@link TsonMap} keeps written order.
     */
    @Test
    void theObjectReaderKeepsWrittenOrderOnlyForAnOrderedComponent() {
        String data = unsorted();
        Map<String, ListedObject> plain = tson().objectReader().read(data, Listing.class).objects();
        assertEquals(HashMap.class, plain.getClass());
        assertEquals(Set.copyOf(UNSORTED), plain.keySet());
        assertNotEquals(UNSORTED, new ArrayList<>(plain.keySet()));

        Map<String, ListedObject> sequenced = tson(library(), SequencedListing.class).objectReader()
                .read(data, SequencedListing.class).objects();
        assertEquals(LinkedHashMap.class, sequenced.getClass());
        assertEquals(UNSORTED, new ArrayList<>(sequenced.keySet()));
        Map<String, ListedObject> linked = tson(library(), LinkedListing.class).objectReader()
                .read(data, LinkedListing.class).objects();
        assertEquals(LinkedHashMap.class, linked.getClass());
        assertEquals(UNSORTED, new ArrayList<>(linked.keySet()));

        TsonMap tree = assertInstanceOf(TsonMap.class, tson().treeReader().read(data).get("objects"));
        assertEquals(UNSORTED, tree.entries().stream().map(entry -> entry.key().asString().orElseThrow()).toList());
        TsonMap orders = assertInstanceOf(TsonMap.class, tson().treeReader().read(listing(OBJECTS, BUNDLE_ID))
                .get("objects"));
        assertEquals(WRITTEN, orders.entries().stream().map(entry -> entry.key().asString().orElseThrow()).toList());
    }

    // ── 10: what TsonDeploymentSchema's Tson would meet ─────────────────────────────────────────────────────────

    /**
     * <b>A schema access answering one source for every URI cannot resolve {@code instance.tn}</b> where the layers
     * are not loaded as libraries: its import of {@code service.tn} is answered with {@code instance.tn}'s own text,
     * whose {@code !!id} is not the identity asked, and the resolver refuses it. A listing is read with the
     * application's {@code Tson}, which resolves the description.
     */
    @Test
    void aSchemaAccessAnsweringOneSourceForEveryUriCannotResolveTheVocabulary() {
        String mismatch = "identity mismatch: reference \"" + TsonServiceSchema.ID + "\" (identity "
                + "\"tson.io/2027/41/io/ltr8/service/service.tn\") resolved to a document whose own !!id is \"" + INSTANCE_ID
                + "\" (identity \"tson.io/2027/41/io/ltr8/rest/instance.tn\") -- refusing content obtained under the "
                + "wrong identity ([TSON-DATA] §2.2.1)";
        Tson oneSource = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(uri -> INSTANCE))
                .withDataBindContext(TsonBindings.of(InstanceExamples.bindings(Listing.class))));
        Diagnostic problem = only(oneSource.validateSchema(INSTANCE));
        assertEquals(Diagnostic.Code.SCHEMA_ERROR, problem.code());
        assertEquals(mismatch, problem.message());
        assertEquals(mismatch, assertThrows(SchemaValidationException.class, () -> oneSource.resolve(INSTANCE))
                .getMessage());
    }
}
