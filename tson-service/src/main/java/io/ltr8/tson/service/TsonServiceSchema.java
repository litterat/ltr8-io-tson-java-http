package io.ltr8.tson.service;

import io.ltr8.tson.Tson;
import io.ltr8.tson.atom.StandardLibraries;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.service.schema.Exchange;
import io.ltr8.tson.service.schema.Protocol;
import io.ltr8.tson.service.schema.Signature;

import java.util.List;

/**
 * {@code service.tn} -- the vocabulary a schema imports to describe what a service can be asked to do -- as the
 * library a {@code Tson} loads it from, which holds the source text a server publishes and the classes its records
 * bind to.
 *
 * <h2>What this is for</h2>
 *
 * <p>A schema importing this one declares protocols of exchanges, and the facts each exchange states about itself.
 * Nothing in it names a transport: how HTTP exposes a protocol is {@code http.tn}, which imports this schema and
 * whose holder is {@code tson-http}'s {@code TsonHttpSchema}, so a description using HTTP is wired through that class
 * rather than this one. Every name this layer declares sits under its one root map, {@code service}, so it reserves
 * that one root name only against a root that is no schema map: a nested schema map is open, so another schema's
 * {@code service => !schema { ... }} adds its members to this one, and only a path both declare collides. A
 * description writes each tag and annotation qualified:
 *
 * <pre>{@code
 * !!import:"https://tson.io/2026/40/io/ltr8/http/service.tn"
 * !!import:"https://schemas.example.com/2026/40/app/order-1.tn"
 * !schema {
 *   orders => !service.protocol {
 *     exchanges: { @service.safe get_order => { request: order_ref  response: order } }
 *   }
 * }
 * }</pre>
 *
 * <p><b>{@code order_ref} and {@code order} there are type references, not strings</b>; the compiler resolves each
 * and refuses a name nothing declares. A description is a schema because others refer into it: an exchange is
 * reached from outside as {@code orders.exchanges.get_order}, the protocol's entry, its {@code exchanges} field and
 * the exchange's key, and nothing can refer into a data document.
 *
 * <h2>Wiring</h2>
 *
 * <p>{@link #LIBRARY} states the document and the classes in {@code io.ltr8.tson.service.schema} that its records bind
 * to, so a {@code Tson} built over it loads {@code service.tn} and binds {@code service.protocol}, {@code
 * service.exchange} and {@code service.signature} to those classes: the library's names are asked first, so each
 * binds to the library's class whatever the application's map says, and the application's bind context needs to
 * name only the application's types. {@link #tson} builds one over {@link
 * #STANDARD} and this one, and {@link TsonServiceProtocol#join} then joins a protocol the description declares to the
 * Java interface that serves it.
 *
 * <pre>{@code
 * Tson tson = TsonServiceSchema.tson(ProcessorConfig.defaults()
 *         .withSchemaAccess(SchemaAccess.of(source))
 *         .withDataBindContext(TsonBindings.of(Map.of("order", Order.class))));
 * tson.resolve(description);
 * }</pre>
 */
public final class TsonServiceSchema {

    /** This schema's identity -- the {@code !!id} it declares and the URL it is served at. */
    public static final String ID = "https://tson.io/2026/40/io/ltr8/http/service.tn";

    /**
     * The content-hash digest ([TSON-SCHEMA] §10.2) of the packaged {@code service.tn}, which a {@code Tson} checks
     * the text against where it loads {@link #LIBRARY}. An edit to the document changes it; {@code
     * TsonServiceSchemaTest} names the digest to write.
     */
    public static final String SHA256 = "0daa16e18e0ce98303cdc63864e0e8c60cae2c1ce58d7c67641ba0a4b747ff6a";

    /**
     * {@code service.tn} as a library: its packaged text, and the classes its records bind to, {@code
     * service.protocol}, the one a description's entries apply, and what it holds, {@code service.exchange} and
     * {@code service.signature}. The namespace type {@code service.exchanges} needs no class: a field it types binds
     * to a {@code Namespace} of the value type's class. A class in {@code io.ltr8.tson.service.schema} binds only by
     * being named here. A protocol will not join without them: an entry no class binds is held as a tree, and {@link
     * TsonServiceProtocol#join} reads a bound {@link Protocol}.
     */
    public static final TsonLibrary LIBRARY = TsonLibrary.of(ID, SHA256, TsonServiceSchema.class, "/service.tn")
            .binds(Protocol.class)
            .binds(Exchange.class)
            .binds(Signature.class)
            .build();

    /**
     * The standard libraries after the kernel, which {@code Tson.builder()} starts with: what a {@code Tson} over a
     * layer of this project adds before the layer's own libraries.
     */
    public static final List<TsonLibrary> STANDARD = StandardLibraries.ALL.subList(1, StandardLibraries.ALL.size());

    /**
     * The libraries a consumer of this layer adds after {@link #STANDARD}, in import order: {@link #LIBRARY} alone,
     * since {@code service.tn} imports only the kernel.
     */
    public static final List<TsonLibrary> LIBRARIES = List.of(LIBRARY);

    private TsonServiceSchema() {
    }

    /** The schema source text, for a server that publishes it at {@link #ID}'s path: {@link #LIBRARY}'s. */
    public static String source() {
        return LIBRARY.text();
    }

    /**
     * A {@code Tson} over {@link #STANDARD} and {@link #LIBRARIES}, under {@code config}: the bundled schemas and
     * {@code service.tn} are loaded, and the schema source and bind context are the config's.
     *
     * @throws IllegalArgumentException as {@code Tson.Builder.build} does, where a library cannot be composed
     */
    public static Tson tson(ProcessorConfig config) {
        return Tson.builder().libraries(STANDARD).libraries(LIBRARIES).config(config).build();
    }
}
