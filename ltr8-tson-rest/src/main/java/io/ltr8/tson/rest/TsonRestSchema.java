package io.ltr8.tson.rest;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.rest.schema.ApiKey;
import io.ltr8.tson.rest.schema.ApiKeyIn;
import io.ltr8.tson.rest.schema.Binding;
import io.ltr8.tson.rest.schema.Document;
import io.ltr8.tson.rest.schema.Endpoint;
import io.ltr8.tson.rest.schema.Exemption;
import io.ltr8.tson.rest.schema.HttpAuth;
import io.ltr8.tson.rest.schema.HttpProjection;
import io.ltr8.tson.rest.schema.HttpVerb;
import io.ltr8.tson.rest.schema.Operation;
import io.ltr8.tson.rest.schema.Resource;
import io.ltr8.tson.rest.schema.SecurityScheme;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.service.TsonServiceSchema;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code rest.tn} -- the vocabulary a schema imports to describe how HTTP exposes a service -- as the library a {@code
 * Tson} loads it from, which holds the source text a server publishes and the classes its records bind to, and as
 * the reader of a description written in it.
 *
 * <h2>What this is for</h2>
 *
 * <p>A schema importing this one declares rest projections whose endpoints bind a protocol's exchanges, carry a
 * signature inline, or answer a document. {@code rest.tn} brings {@code service.tn} ({@link TsonServiceSchema}) as
 * part of its contract, since a projection is over a protocol, so a description declaring its protocols beside its
 * projections imports {@code rest.tn} alone; {@code TsonRestSchemaTest.theHttpSchemaLoadsFromItsLibrary} holds
 * {@code service.tn}'s names in its namespace. Every name {@code rest.tn} declares sits under its one root map, {@code
 * rest}, as every name {@code service.tn} declares sits under {@code service}, so a description writes each tag and
 * annotation qualified, the exchange facts under {@code service} even before a verb key:
 *
 * <pre>{@code
 * !!import:"https://tson.io/2027/41/io/ltr8/rest/rest.tn"
 * !!import:"https://schemas.example.com/2027/41/app/order-1.tn"
 * !schema {
 *   orders => !service.protocol { exchanges: { place_order => { request: order  response: order } } }
 *
 *   orders_http => !rest.projection {
 *     binds: [orders]
 *     resources: {
 *       "/orders" => { POST => !rest.binding { exchange: orders.exchanges.place_order  status: 201 } }
 *     }
 *   }
 * }
 * }</pre>
 *
 * <p><b>{@code order} there is a type reference, not a string, and {@code orders} in {@code binds} and {@code
 * orders.exchanges.place_order} are references to values</b> -- a protocol, and an exchange reached through the
 * protocol's entry, its {@code exchanges} field and the exchange's key. The compiler resolves each and refuses a name
 * nothing declares. A description is a schema because others refer into it: a data document may hold references into
 * the schemas it imports, but nothing can refer into a data document, so a binding or a coverage claim naming an
 * exchange of one would carry bare names, and every consumer would need its own resolver for them, in every language
 * that reads it.
 *
 * <h2>Wiring</h2>
 *
 * <p>{@link #LIBRARIES} is the wiring: {@code service.tn}, {@code problem.tn} and {@code rest.tn}, each after any it
 * imports, each stating its document and the classes its records bind to. A {@code Tson} built over them loads all three and
 * binds both layers' records, and {@code problem.tn}'s, to those classes, so the application's bind context names
 * only the application's types; a configured binder answering another class for a name a layer fixes is refused at
 * {@code Tson.Builder.build()}. {@link #tson} builds one over the standard libraries and these.
 *
 * <pre>{@code
 * Tson tson = TsonRestSchema.tson(ProcessorConfig.defaults()
 *         .withSchemaAccess(SchemaAccess.of(source))
 *         .withDataBindContext(TsonBindings.of(Map.of("order", Order.class))));
 * tson.resolve(description);
 * TsonServiceDescription described = TsonRestSchema.describedBy(tson, descriptionId);
 * }</pre>
 *
 * <p>Loading the layers is not publishing them: a client has the standard libraries' documents and nothing else, so a
 * server serves these documents beside its description ({@link #publishedById()}).
 */
public final class TsonRestSchema {

    /** This schema's identity -- the {@code !!id} it declares and the URL it is served at. */
    public static final String ID = "https://tson.io/2027/41/io/ltr8/rest/rest.tn";

    /**
     * The content-hash digest ([TSON-SCHEMA] §10.2) of the packaged {@code rest.tn}, which a {@code Tson} checks the
     * text against where it loads {@link #LIBRARY}. An edit to the document changes it; {@code TsonRestSchemaTest}
     * names the digest to write.
     */
    public static final String SHA256 = "e916d2672de8bd1791c53c2956cd27b4fca3ec5cd78e8526a25a17a36a50c2b0";

    /**
     * {@code rest.tn} as a library: its packaged text, and the classes in {@code io.ltr8.tson.rest.schema} its
     * records bind to: {@code rest.projection}, the one a description's projection entries apply, and what it holds;
     * and the security schemes, {@code rest.auth} and {@code rest.api_key} under the base {@code
     * rest.security_scheme}, whose value entries a projection and an endpoint name. The map type {@code
     * rest.resources} needs no class: a field it types binds to an {@code AnnotatedMap} of the value type's class. A
     * class in {@code io.ltr8.tson.rest.schema} binds only by being named here, and a record no class binds -- {@code
     * rest.placement}, folded into each endpoint -- is not listed. A description will not read without them: an
     * entry no class binds is held as a tree, and {@link #describedBy} reads bound records.
     */
    public static final TsonLibrary LIBRARY = TsonLibrary.of(ID, SHA256, TsonRestSchema.class, "rest.tn")
            .binds(HttpProjection.class)
            .binds(Resource.class)
            .binds(Endpoint.class)
            .binds(Operation.class)
            .binds(Binding.class)
            .binds(Document.class)
            .binds(Exemption.class)
            .binds(HttpVerb.class)
            .binds(SecurityScheme.class)
            .binds(HttpAuth.class)
            .binds(ApiKey.class)
            .binds(ApiKeyIn.class)
            .build();

    /**
     * The libraries a description using HTTP needs after the standard ones, each after any it imports: {@code service.tn}
     * ({@link TsonServiceSchema#LIBRARY}), which {@code rest.tn} imports; {@code problem.tn} ({@link
     * TsonProblemSchema#LIBRARY}), which a business error composes and every error body names; and {@link #LIBRARY}.
     */
    public static final List<TsonLibrary> LIBRARIES = List.of(TsonServiceSchema.LIBRARY, TsonProblemSchema.LIBRARY,
            LIBRARY);

    private TsonRestSchema() {
    }

    /** The schema source text, for a server that publishes it at {@link #ID}'s path: {@link #LIBRARY}'s. */
    public static String source() {
        return LIBRARY.text();
    }

    /**
     * The text of each of {@link #LIBRARIES}, keyed by identity: what a server publishing a description serves beside
     * it, since a client fetching {@code rest.tn} fetches its import next and one reading an error body fetches
     * {@code problem.tn}. Read from the libraries, so what is served is what is loaded.
     */
    public static Map<String, String> publishedById() {
        Map<String, String> published = new LinkedHashMap<>();
        LIBRARIES.forEach(library -> published.put(library.id(), library.text()));
        return Collections.unmodifiableMap(published);
    }

    /**
     * A {@code Tson} over the standard libraries and {@link #LIBRARIES}, under {@code config}: the bundled schemas
     * and the three layer documents are loaded, and the schema source and bind context are the config's.
     *
     * @throws IllegalArgumentException as {@code Tson.Builder.build} does, where a library cannot be composed
     */
    public static Tson tson(ProcessorConfig config) {
        return Libraries.tson(LIBRARIES, config);
    }

    /**
     * Reads the service a resolved schema describes, checking what the resolver could not.
     *
     * @param tson     a {@code Tson} over {@link #LIBRARIES}, with {@code schemaId} resolved
     * @param schemaId the identity of the description schema
     * @throws IllegalArgumentException if {@code schemaId} is not resolved in {@code tson}, or the description is
     *                                  unsound in a way only a reader can see ({@link TsonServiceDescription})
     */
    public static TsonServiceDescription describedBy(Tson tson, String schemaId) {
        return TsonServiceDescription.of(tson, schemaId);
    }
}
