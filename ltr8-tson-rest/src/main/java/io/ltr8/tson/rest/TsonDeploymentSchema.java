package io.ltr8.tson.rest;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.policy.TsonPolicy;
import io.ltr8.tson.rest.schema.deployment.TsonDeployment;
import io.ltr8.tson.schema.TsonLibrary;

import java.util.List;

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
 * <p>{@link #tson} builds a fresh {@link Tson} of its own each call, with this schema and {@code policy.tn} loaded and
 * bound to their records; a server whose own {@code Tson} reads or writes a descriptor or a profile adds {@link
 * #LIBRARIES} to its libraries instead. {@code policy.tn} is no standard library, so a server publishing {@code
 * deployment.tn} publishes {@code policy.tn} beside it: a client resolving the one needs the other.
 */
public final class TsonDeploymentSchema {

    /** The schema a descriptor names -- the {@code !!id} it declares and the URL it is served at. */
    public static final String ID = "https://tson.io/2027/41/io/ltr8/rest/deployment.tn";

    /**
     * The content-hash digest ([TSON-SCHEMA] §10.2) of the packaged {@code deployment.tn}, which a {@code Tson}
     * checks the text against where it loads {@link #LIBRARY}. An edit to the document changes it; {@code
     * TsonDeploymentTest} names the digest to write.
     */
    public static final String SHA256 = "101a21603a333c1631169b18769152b725cae065be1ed8c36b30073d4cb13989";

    /**
     * {@code deployment.tn} as a library: its packaged text, and the records its entries bind to, {@code
     * deployment.descriptor}, {@code deployment.listener} and {@code deployment.acceptance_profile}.
     */
    public static final TsonLibrary LIBRARY = TsonLibrary.of(ID, SHA256, TsonDeploymentSchema.class, "deployment.tn")
            .binds(TsonDeployment.class)
            .binds(TsonDeployment.Listener.class)
            .binds(TsonDeployment.AcceptanceProfile.class)
            .build();

    /**
     * The libraries a consumer reading or writing a descriptor or a profile adds after the standard ones, in import
     * order: {@code policy.tn}'s ({@link TsonPolicy#LIBRARY}), which binds {@code ltr8-tson-policy}'s records and is no
     * standard library, then {@link #LIBRARY}, since {@code deployment.tn} imports {@code numeric.tn}, {@code net.tn}
     * and {@code policy.tn}.
     */
    public static final List<TsonLibrary> LIBRARIES = List.of(TsonPolicy.LIBRARY, LIBRARY);

    private TsonDeploymentSchema() {
    }

    /** This schema's own source text, for a server that publishes it at {@link #ID}'s path: {@link #LIBRARY}'s. */
    public static String source() {
        return LIBRARY.text();
    }

    /**
     * A descriptor, read from {@code source}.
     *
     * <p>Takes text rather than a path, a name or a key: the caller decides where a descriptor comes from and that
     * decision is visible at the call site. A descriptor that is not valid against this schema, or whose policy
     * {@link TsonDeployment} refuses, stops the read.
     */
    public static TsonDeployment read(String source) {
        return tson().objectReader().read(source, TsonDeployment.class);
    }

    /** A fresh {@link Tson} over the standard libraries and {@link #LIBRARIES}: what {@link #read} reads through. */
    public static Tson tson() {
        return Libraries.tson(LIBRARIES, ProcessorConfig.defaults());
    }
}
