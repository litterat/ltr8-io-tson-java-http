package io.ltr8.tson.rest;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.compiler.TsonCompiledSchema;
import io.ltr8.tson.rest.schema.problem.TsonProblem;
import io.ltr8.tson.rest.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.schema.TsonLibrary;

import java.util.List;

/**
 * This project's own {@code problem.tn} -- the schema every error body is written against -- as the library a {@code
 * Tson} loads it from, which holds the source text a server serves, and as a compiled schema bound to {@link
 * TsonProblem}/{@link TsonProblemDiagnostic}.
 *
 * <p><b>{@link #source} exists because the {@code !!id} in an error body has to resolve.</b> A problem body
 * declares {@code !!import:"…/problem.tn"}, and a client that wants to validate what it received needs that
 * document. Serving it is what makes the URL in the body true rather than decorative; a server's own {@code Tson}
 * loading {@link #LIBRARY} does not give a client the document.
 *
 * <p><b>This is ltr8-tson-rest's own schema</b>, not held to {@code tson-cli}'s {@code diagnostics.tn}: a CLI reports on
 * files and a server reports on requests, so {@code problem.details} follows RFC 9457 while the CLI's envelope is
 * built around file reports. One shape across both would fit neither.
 *
 * <p><b>One root name.</b> Every type the schema declares is a member of its one root map, {@code problem}: a body is
 * {@code !problem.details { … }}, a diagnostic is a {@code problem.diagnostic}, and a business error composes {@code
 * problem.details}. In a schema importing it, {@code problem} is reserved only against a root that is no schema map:
 * a nested schema map is open ([TSON-SCHEMA] §2.2.3), so another schema's {@code problem => !schema { … }} adds its
 * members to the same map, and only a member path both declare collides.
 *
 * <p>{@link #tson} builds a fresh {@link Tson} of its own each call, with this schema loaded and bound to the wire
 * records. It is the read path, not the write path: {@link TsonHttpCodec#writeProblem} emits a problem with a plain
 * object writer, and reading that text back through this is what demonstrates the emitted body is genuinely valid
 * against a real schema rather than merely shaped like it. A client that wants to validate the error bodies it
 * receives uses the same thing.
 */
public final class TsonProblemSchema {

    /** The current error-body schema's identity -- the {@code !!id} it declares and the URL it is served at. */
    public static final String ID = "https://tson.io/2027/41/io/ltr8/rest/problem.tn";

    /**
     * The content-hash digest ([TSON-SCHEMA] §10.2) of the packaged {@code problem.tn}, which a {@code Tson} checks
     * the text against where it loads {@link #LIBRARY}. An edit to the document changes it; {@code
     * TsonProblemSchemaTest} names the digest to write.
     */
    public static final String SHA256 = "cd02282384ca7c5f10456f933c119ea73c2969f7adb435722cb92dbae5f4eb02";

    /**
     * {@code problem.tn} as a library: its packaged text, and the wire records its entries bind to, {@code
     * problem.details} to {@link TsonProblem} and {@code problem.diagnostic} to {@link TsonProblemDiagnostic}.
     */
    public static final TsonLibrary LIBRARY = TsonLibrary.of(ID, SHA256, TsonProblemSchema.class, "problem.tn")
            .binds(TsonProblem.class)
            .binds(TsonProblemDiagnostic.class)
            .build();

    /**
     * The libraries a consumer reading or writing error bodies adds after the standard ones, in import order:
     * {@link #LIBRARY} alone, since {@code problem.tn} imports only standard libraries, {@code numeric.tn} and {@code
     * net.tn}.
     */
    public static final List<TsonLibrary> LIBRARIES = List.of(LIBRARY);

    private TsonProblemSchema() {
    }

    /** The current error-body schema's own source text: {@link #LIBRARY}'s. */
    public static String source() {
        return LIBRARY.text();
    }

    /**
     * A fresh {@link Tson} over the standard libraries and {@link #LIBRARIES}, so {@code problem.tn} is loaded and
     * bound to {@link TsonProblem}/{@link TsonProblemDiagnostic} -- what a client reads an error body back through.
     */
    public static Tson tson() {
        return Libraries.tson(LIBRARIES, ProcessorConfig.defaults());
    }

    /**
     * This schema compiled in object-binding mode -- what {@code TsonProblemSchemaTest} reads the declared
     * {@code problem.diagnostic_code} members out of, so the check is against what a reader would actually enforce
     * rather than against the source text.
     */
    public static TsonCompiledSchema compiled() {
        return tson().bindRegistry().get(ID);
    }
}
