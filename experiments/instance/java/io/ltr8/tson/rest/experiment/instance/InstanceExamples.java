package io.ltr8.tson.rest.experiment.instance;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.DiagnosticsReceiver;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.rest.OrdersExamples;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.service.TsonBindings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The documents the instance probes share: {@code instance.tn} read from this experiment's directory, the real orders
 * examples read from the classpath ({@link OrdersExamples}), and the two schemas through which a listing reaches both
 * -- a schema of the deployment's own importing the description and {@code instance.tn}, and the real {@code
 * orders-api-1.tn} re-identified with {@code instance.tn} as one more import.
 */
final class InstanceExamples {

    static final String INSTANCE_ID = "https://tson.io/2027/41/io/ltr8/rest/instance.tn";
    static final String META_ID = "https://tson.io/2027/41/m/meta.tn";
    static final String ORDERS_API_ID = OrdersExamples.id("orders-api-1.tn");
    static final String DEPLOYMENT_BASE = "https://schemas.example.com/2027/41/experiment/instance/";

    /** A schema of the deployment's own, importing the description and {@code instance.tn}. */
    static final String BUNDLE_ID = DEPLOYMENT_BASE + "orders-deployment-1.tn";
    static final String BUNDLE = header(BUNDLE_ID, ORDERS_API_ID, INSTANCE_ID)
            + "!schema {\n  served => instance.listing\n}";

    /** {@code orders-api-1.tn}, re-identified, importing {@code instance.tn} beside its own imports. */
    static final String SELF_LISTING_API_ID = DEPLOYMENT_BASE + "orders-api-listing-1.tn";

    private InstanceExamples() {
    }

    static String header(String id, String... imports) {
        StringBuilder text = new StringBuilder("!!id:\"" + id + "\"\n");
        for (String one : imports) {
            text.append("!!import:\"").append(one).append("\"\n");
        }
        return text.toString();
    }

    /** A file of this experiment's directory. */
    static String read(String file) {
        try {
            return Files.readString(Path.of(System.getProperty("experiments.dir", "../experiments"))
                    .resolve("instance").resolve(file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static final String INSTANCE = read("instance.tn");

    /** The real {@code orders-api-1.tn}, its {@code !!id} replaced and {@code instance.tn} imported beside its own. */
    static String selfListingApi() {
        String api = OrdersExamples.source("orders-api-1.tn");
        String own = "!!id:\"" + ORDERS_API_ID + "\"\n";
        if (!api.startsWith(own)) {
            throw new IllegalStateException("orders-api-1.tn no longer opens with its !!id");
        }
        return "!!id:\"" + SELF_LISTING_API_ID + "\"\n!!import:\"" + INSTANCE_ID + "\"\n" + api.substring(own.length());
    }

    /** Every orders example, {@code instance.tn} and the two schemas reaching it; the layers load as libraries. */
    static Map<String, String> library() {
        Map<String, String> lib = OrdersExamples.library();
        lib.put(INSTANCE_ID, INSTANCE);
        lib.put(BUNDLE_ID, BUNDLE);
        lib.put(SELF_LISTING_API_ID, selfListingApi());
        return lib;
    }

    /**
     * The listing's kinds and {@code listing} bound to {@code listing}; the layers' records bind through their
     * libraries.
     */
    static Map<String, Class<?>> bindings(Class<?> listing) {
        Map<String, Class<?>> own = new LinkedHashMap<>();
        own.put("instance.listing", listing);
        own.put("instance.object", ListedObject.class);
        own.put("instance.resource", ListedResource.class);
        own.put("instance.document", ListedDocument.class);
        return own;
    }

    static Tson tson(Map<String, String> library, Class<?> listing) {
        return TsonRestSchema.tson(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(library)))
                .withDataBindContext(TsonBindings.of(bindings(listing))));
    }

    static Tson tson(Map<String, String> library) {
        return tson(library, Listing.class);
    }

    static Tson tson() {
        return tson(library());
    }

    /** A listing importing {@code imports}, holding {@code objects}. */
    static String listing(String objects, String... imports) {
        StringBuilder text = new StringBuilder();
        for (String one : imports) {
            text.append("!!import:\"").append(one).append("\"\n");
        }
        return text + "!instance.listing { objects: {\n" + objects + "\n} }";
    }

    /**
     * The orders deployment's objects: a static resource answering two verbs, an instantiated template answering two,
     * the acceptance profile, and the description's identity path. Written in an order neither sorted nor hashed.
     */
    static final String OBJECTS = """
              "/orders/42"                      => !instance.resource { template: "/orders/{id}"
                                                     exchanges: { GET => orders.exchanges.get_order
                                                                  DELETE => orders.exchanges.cancel_order } }
              "/orders"                         => !instance.resource {
                                                     exchanges: { POST => orders.exchanges.place_order
                                                                  GET => orders.exchanges.list_orders } }
              "/.well-known/tson-deployment"    => !instance.document { media_type: "application/tson" }
              "/2027/41/orders/orders-api-1.tn" => !instance.document { media_type: "application/tson"
                                                     identity: "%s" }""".formatted(ORDERS_API_ID);

    /** The keys of {@link #OBJECTS}, in written order. */
    static final List<String> WRITTEN = List.of("/orders/42", "/orders", "/.well-known/tson-deployment",
            "/2027/41/orders/orders-api-1.tn");

    static List<Diagnostic> treeRead(Tson tson, String data) {
        var problems = DiagnosticsReceiver.collecting();
        tson.treeReader().withDiagnostics(problems).read(data);
        return problems.diagnostics();
    }

    static Diagnostic only(List<Diagnostic> problems) {
        assertEquals(1, problems.size(), () -> "" + problems);
        return problems.getFirst();
    }

    /** The one diagnostic a tree read of {@code data} reports, as its code and message. */
    static String one(Tson tson, String data) {
        Diagnostic problem = only(treeRead(tson, data));
        return problem.code() + ": " + problem.message();
    }
}
