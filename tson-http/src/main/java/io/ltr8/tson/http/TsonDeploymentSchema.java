package io.ltr8.tson.http;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.http.schema.deployment.TsonDeployment;
import io.ltr8.tson.schema.TsonLibrary;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.unicode.identifier.RestrictionLevel;

import java.util.List;
import java.util.Map;

/**
 * This project's own {@code deployment.tn} -- the schema a deployment descriptor is written against -- as the library
 * a {@code Tson} loads it from, which holds the source text a server publishes, and as the reader of a descriptor
 * written in it.
 *
 * <p><b>The schema is published; a descriptor never is.</b> A server serves {@link #source} at {@link #ID}'s path
 * like any other schema, and publishes the {@link TsonDeployment.AcceptanceProfile} its descriptor derives, never the
 * descriptor. Nothing here registers a descriptor with a schema source, so no document can name one.
 *
 * <p><b>A processor is handed a descriptor.</b> There is no {@code load()} that searches a path, a classpath or an
 * environment variable, and there will not be one: a descriptor is diffable where an environment variable is not, but
 * a runtime that loads whatever it finds still lets a container image change a security policy with no code diff.
 * {@link #read} takes the source text and the caller says where it came from.
 *
 * <p>{@link #tson} builds a fresh {@link Tson} of its own each call, with this schema loaded and bound to its
 * records; a server whose own {@code Tson} reads or writes a descriptor or a profile adds {@link #LIBRARIES} to its
 * libraries and {@link #policyBindings} to its map instead.
 */
public final class TsonDeploymentSchema {

    /** The schema a descriptor names -- the {@code !!id} it declares and the URL it is served at. */
    public static final String ID = "https://tson.io/2026/40/io/ltr8/http/deployment.tn";

    /**
     * The content-hash digest ([TSON-SCHEMA] §10.2) of the packaged {@code deployment.tn}, which a {@code Tson}
     * checks the text against where it loads {@link #LIBRARY}. An edit to the document changes it; {@code
     * TsonDeploymentTest} names the digest to write.
     */
    public static final String SHA256 = "938eb6567051d34fe2e5939ddbef1f91d5199d2a5022eef3a38b72fc2c0175a0";

    /**
     * {@code deployment.tn} as a library: its packaged text, and the records its entries bind to, {@code
     * deployment.descriptor}, {@code deployment.listener} and {@code deployment.acceptance_profile}.
     */
    public static final TsonLibrary LIBRARY = TsonLibrary.of(ID, SHA256, TsonDeploymentSchema.class, "/deployment.tn")
            .binds(TsonDeployment.class)
            .binds(TsonDeployment.Listener.class)
            .binds(TsonDeployment.AcceptanceProfile.class)
            .build();

    /**
     * The libraries a consumer reading or writing a descriptor or a profile adds after the standard ones, in import
     * order: {@link #LIBRARY} alone, since {@code deployment.tn} imports core.tn and policy.tn.
     */
    public static final List<TsonLibrary> LIBRARIES = List.of(LIBRARY);

    private static final Map<String, Class<?>> POLICY_BINDINGS = Map.of(
            "policy.restriction_level", RestrictionLevel.class,
            "policy.processor", TsonDeployment.Policy.class,
            "policy.identifier_policy", TsonDeployment.Policy.Identifiers.class,
            "policy.token_policy", TsonDeployment.Policy.Tokens.class,
            "policy.limits", TsonDeployment.Policy.Limits.class);

    private TsonDeploymentSchema() {
    }

    /** This schema's own source text, for a server that publishes it at {@link #ID}'s path: {@link #LIBRARY}'s. */
    public static String source() {
        return LIBRARY.text();
    }

    /**
     * The bindings for the {@code policy.tn} types a descriptor uses, by qualified name, for a server whose own
     * {@link Tson} reads or writes a descriptor or a profile: they go in its bind context's map, beside {@link
     * #LIBRARIES} in its libraries. {@code policy.tn}'s library binds no class, so its names are data, the consumer's
     * to bind, and a library cannot bind them.
     */
    public static Map<String, Class<?>> policyBindings() {
        return POLICY_BINDINGS;
    }

    /**
     * A descriptor, read from {@code source}.
     *
     * <p>Takes text rather than a path, a name or a key: the caller decides where a descriptor comes from and that
     * decision is visible at the call site. A descriptor that is not valid against this schema, or whose policy
     * {@link TsonDeployment}'s records refuse, stops the read.
     */
    public static TsonDeployment read(String source) {
        return tson().objectReader().read(source, TsonDeployment.class);
    }

    /**
     * A fresh {@link Tson} over the standard libraries and {@link #LIBRARIES}, binding {@link #policyBindings()} --
     * what {@link #read} reads through.
     */
    public static Tson tson() {
        return Libraries.tson(LIBRARIES, ProcessorConfig.defaults()
                .withDataBindContext(TsonBindings.of(POLICY_BINDINGS)));
    }
}
