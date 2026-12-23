package io.ltr8.tson.rest;

import io.ltr8.bind.annotation.Typename;
import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataNameBinder;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.MissingBindingException;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.base.SchemaFetchException;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.compiler.TsonDiagnostics;
import io.ltr8.tson.compiler.config.SchemaModelNameBinder;
import io.ltr8.tson.rest.schema.problem.TsonProblem;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.tree.TsonValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TsonHttpCodecTest {

    private static final String SCHEMA_ID = "https://example.com/2027/41/app/order-1.tn";

    private static final String SCHEMA = """
            !!id:"https://example.com/2027/41/app/order-1.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema {
                order => { sku: text  quantity: int32 }
            }""";

    /** A second schema a body may import beside the first: a helper, not a version. */
    private static final String MONEY_ID = "https://example.com/2027/41/app/money.tn";

    private static final String MONEY = """
            !!id:"https://example.com/2027/41/app/money.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema { amount => { value: int32  currency: text } }""";

    /**
     * Public deliberately: tson-java declares no {@code opens} and binding only ever touches public
     * constructors and methods, so a package-private record fails analysis with a bare "Failed to resolve".
     */
    @Typename(name = "order")
    public record Order(String sku, int quantity) {
    }

    private TsonHttpCodec codec;

    /**
     * Every schema resolved before the codec is built and shared -- the shape CLAUDE.md fixes for a server, and
     * the one these tests exercise, rather than resolving lazily from what stands in for a handler here.
     */
    @BeforeEach
    void setUp() {
        // Object binding needs the schema type name mapped to a class; the class handed to readObject is the
        // expected result, not the mapping. Without this, `order` compiles fine and then has no reader.
        DataNameBinder binder = name -> "order".equals(name) ? Order.class
                : SchemaModelNameBinder.INSTANCE.resolve(name);
        DataBindContext bind =
                DataBindContext.builder().nameBinder(binder).build();
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(uri -> uri.endsWith("/money.tn") ? MONEY : SCHEMA))
                .withDataBindContext(bind));
        tson.resolve(SCHEMA);
        tson.resolve(MONEY);
        codec = new TsonHttpCodec(tson);
    }

    private static InputStream body(String document) {
        return new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void readsASelfDescribingBodyIntoATree() {
        TsonValue order = codec.readTree(body("""
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID)), "application/tson");
        assertEquals("ABC-1", order.get("sku").asString().orElseThrow());
        assertEquals(3, order.at("/quantity").asInt().orElseThrow());
    }

    @Test
    void readsABodyIntoABoundObject() {
        Order order = codec.readObject(body("""
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 3 }""".formatted(SCHEMA_ID)), "application/tson", Order.class);
        assertEquals(new Order("ABC-1", 3), order);
    }

    @Test
    void rejectsADocumentThatBreaksItsSchema() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class, () -> codec.readTree(body("""
                !!import:"%s"
                !order { sku: "ABC-1"  quantity: 99999999999 }""".formatted(SCHEMA_ID)), "application/tson"));
        assertEquals(TsonHttpException.BAD_REQUEST, rejected.status());
        assertEquals(1, rejected.diagnostics().size());
    }

    /**
     * The headline claim of collecting rather than failing fast: a client told about one error per round trip
     * needs one round trip per error, and the target consumer is a generate-validate-retry loop.
     */
    @Test
    void reportsEveryProblemInOneResponseNotJustTheFirst() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class, () -> codec.readTree(body("""
                !!import:"%s"
                !order { }""".formatted(SCHEMA_ID)), "application/tson"));
        assertEquals(TsonHttpException.BAD_REQUEST, rejected.status());
        assertEquals(2, rejected.diagnostics().size(), "both missing fields, not only the first");
        assertTrue(rejected.diagnostics().stream().allMatch(d -> d.code() == Diagnostic.Code.FIELD_REQUIRED));
        assertEquals(List.of("/sku", "/quantity"),
                rejected.diagnostics().stream().map(d -> d.path().orElseThrow()).toList());
    }

    /**
     * A {@code text} field accepts any token's text, including {@code 42} and {@code true} -- [TSON-DATA] §4
     * says base type resolution does not apply at a schema-typed position, and §7.1's "form is not meaning"
     * makes a type contract operate on the token's text rather than on how it was written. Only a value that is
     * not a token at all fails. Pinned because it reliably reads as a bug: a client arriving from JSON Schema
     * expects `text` to reject a number, and a handler that needs it to must say so with a `pattern`.
     */
    @Test
    void aTextFieldAcceptsAnyTokenButNotAContainer() {
        assertDoesNotThrow(() -> codec.readTree(body("""
                !!import:"%s"
                !order { sku: 42  quantity: 1 }""".formatted(SCHEMA_ID)), "application/tson"));

        TsonHttpException rejected = assertThrows(TsonHttpException.class, () -> codec.readTree(body("""
                !!import:"%s"
                !order { sku: [1]  quantity: 1 }""".formatted(SCHEMA_ID)), "application/tson"));
        assertEquals(Diagnostic.Code.TYPE_MISMATCH, rejected.diagnostics().getFirst().code());
    }

    /**
     * A document that will not parse reports like any other bad document -- through the collector, carrying
     * everything found rather than the first thing thrown. {@code TsonHttpException.from}'s base-syntax branch
     * is still there as a net, classifying three exception types that no caller here could catch and rethrowing
     * anything else; this asserts the path that should be taken instead.
     */
    @Test
    void rejectsMalformedTsonAsABadRequestCarryingItsDiagnostics() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> codec.readTree(body("!order { sku: "), "application/tson"));
        assertEquals(TsonHttpException.BAD_REQUEST, rejected.status());
        assertFalse(rejected.diagnostics().isEmpty(), "a malformed body reports what was wrong with it");
        assertTrue(rejected.diagnostics().stream()
                        .anyMatch(d -> d.code() == Diagnostic.Code.VALIDATION_ERROR),
                () -> "expected a base-syntax diagnostic, got " + rejected.diagnostics());
    }

    @Test
    void rejectsABodyThatIsNotTson() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> codec.readTree(body("{}"), "application/json"));
        assertEquals(TsonHttpException.UNSUPPORTED_MEDIA_TYPE, rejected.status());
    }

    /** §7.1 fixes the encoding at UTF-8, so a charset naming anything else describes a document TSON has not got. */
    @Test
    void rejectsAnEncodingTsonDocumentsAreNeverIn() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> codec.readTree(body("{ a: 1 }"), "application/tson; charset=iso-8859-1"));
        assertEquals(TsonHttpException.UNSUPPORTED_MEDIA_TYPE, rejected.status());
    }

    @Test
    void acceptsARedundantUtf8CharsetAndAVersionParameter() {
        assertDoesNotThrow(() -> codec.readTree(body("{ a: 1 }"), "application/tson; charset=utf-8"));
        assertDoesNotThrow(() -> codec.readTree(body("{ a: 1 }"), "application/tson; version=1"));
    }

    /** RFC 9110 §8.3 permits examining the content when no Content-Type is given, and §7.1 makes that possible. */
    @Test
    void readsABodyThatDeclaredNoContentType() {
        TsonValue value = codec.readTree(body("{ a: 1 }"), null);
        assertEquals(1, value.at("/a").asInt().orElseThrow());
    }

    @Test
    void refusesToProduceTsonForAClientThatWillNotTakeIt() {
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> codec.requireTsonAcceptable("application/json"));
        assertEquals(TsonHttpException.NOT_ACCEPTABLE, rejected.status());

        assertDoesNotThrow(() -> codec.requireTsonAcceptable(null));
        assertDoesNotThrow(() -> codec.requireTsonAcceptable("*/*"));
        assertDoesNotThrow(() -> codec.requireTsonAcceptable("application/tson"));
    }

    @Test
    void writesABoundObjectAsUtf8Bytes() {
        byte[] written = codec.write(new Order("ABC-1", 3));
        String document = new String(written, StandardCharsets.UTF_8);
        assertTrue(document.contains("ABC-1"), document);
        assertEquals("application/tson", codec.contentType().toString());
    }

    /**
     * Streaming and buffering must produce the same document, byte for byte -- otherwise which one an adapter
     * happens to call becomes observable to a client.
     */
    @Test
    void streamingAndBufferingProduceTheSameBytes() {
        Order order = new Order("ABC-1", 3);
        var streamed = new java.io.ByteArrayOutputStream();
        codec.writeTo(order, streamed);
        assertArrayEquals(codec.write(order), streamed.toByteArray());
    }

    /** The stream belongs to the adapter: the writer must flush what it buffered, and must not close it. */
    @Test
    void writingFlushesTheStreamAndLeavesItOpen() {
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        var sink = new java.io.ByteArrayOutputStream() {
            @Override
            public void close() {
                closed.set(true);
            }
        };
        codec.writeTo(new Order("ABC-1", 3), sink);
        assertTrue(sink.size() > 0, "a short document must not be left in the encoder's buffer");
        assertFalse(closed.get(), "the response stream belongs to the adapter");
    }

    /** What is written must read back -- the round trip is the only thing that proves the writer agrees with the reader. */
    @Test
    void whatItWritesItCanReadBack() {
        var streamed = new java.io.ByteArrayOutputStream();
        codec.writeTo(new Order("ABC-1", 3), streamed);
        byte[] written = streamed.toByteArray();
        Order read = codec.readObjectAs(new ByteArrayInputStream(written), "application/tson", SCHEMA_ID, "order",
                Order.class);
        assertEquals(new Order("ABC-1", 3), read);
    }
    // ── a stated schema and the body's own ──

    /**
     * <b>A body stating a schema of its own must state the one it is read as.</b> The reader lets a stated schema
     * override a document's {@code !!import} and leaves the comparison to its caller, so the codec makes it: the
     * body is peeked, and a disagreement is a 400 of its own type rather than a document validated against a
     * schema it never claimed. Both modes, since both readers override alike.
     */
    @Test
    void aBodyNamingAnotherSchemaThanTheStatedOneIsA400() {
        String elsewhere = """
                !!import:"https://example.com/2027/41/app/other-1.tn"
                !order { sku: "A"  quantity: 1 }""";

        TsonHttpException bound = assertThrows(TsonHttpException.class, () -> codec.readObjectAs(body(elsewhere),
                "application/tson", SCHEMA_ID, "order", Order.class));
        assertEquals(TsonHttpException.BAD_REQUEST, bound.status());
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", bound.problem().type().orElseThrow());

        assertEquals(TsonHttpException.BAD_REQUEST, assertThrows(TsonHttpException.class,
                () -> codec.readTreeAs(body(elsewhere), "application/tson", SCHEMA_ID, "order")).status());
    }

    /**
     * <b>The stated schema must be the body's whole binding, not one of its imports.</b> A body importing the
     * stated schema and one more would be read under a wider namespace than the one stated ([TSON-JSON] §3.4), so
     * membership is refused: the sets are compared whole.
     */
    @Test
    void aBodyImportingTheStatedSchemaAndAnotherIsA400() {
        String wider = "!!import:\"" + SCHEMA_ID + "\"\n!!import:\"" + MONEY_ID + "\"\n"
                + "!order { sku: \"A\"  quantity: 1 }";

        TsonHttpException bound = assertThrows(TsonHttpException.class, () -> codec.readObjectAs(body(wider),
                "application/tson", SCHEMA_ID, "order", Order.class));
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", bound.problem().type().orElseThrow());
        assertTrue(bound.getMessage().contains("money.tn"), bound.getMessage());
        assertEquals(TsonHttpException.BAD_REQUEST, assertThrows(TsonHttpException.class,
                () -> codec.readTreeAs(body(wider), "application/tson", SCHEMA_ID, "order")).status());
    }

    /**
     * Stated as the same set, in another order and spelling, the body is read under both -- one namespace over
     * their closures, the root type from the caller.
     */
    @Test
    void aBodyImportingTheStatedSetIsReadUnderAllOfIt() {
        String both = "!!import:\"" + SCHEMA_ID + "\"\n!!import:\"" + MONEY_ID + "\"\n"
                + "!order { sku: \"A\"  quantity: 1 }";
        List<String> stated = List.of(MONEY_ID.replace("https://", "http://"), SCHEMA_ID);

        assertEquals(new Order("A", 1), codec.readObjectAs(codec.begin(unmarkable(both)), "application/tson",
                stated, "order", Order.class));
        assertEquals("A", codec.readTreeAs(codec.begin(body(both)), "application/tson", stated, "order")
                .get("sku").asString().orElseThrow());
        TsonHttpException narrower = assertThrows(TsonHttpException.class, () -> codec.readObjectAs(
                codec.begin(body("!!import:\"" + SCHEMA_ID + "\"\n!order { sku: \"A\"  quantity: 1 }")),
                "application/tson", stated, "order", Order.class));
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", narrower.problem().type().orElseThrow());
    }

    /**
     * Agreement is by canonical identity (§2.2.1): a body naming the same schema under another scheme, or with a
     * pin, agrees -- and one naming none is read against the stated schema, which is what stating one is for.
     */
    @Test
    void aBodyAgreeingByIdentityOrNamingNoneIsRead() {
        for (String header : List.of("!!import:\"" + SCHEMA_ID + "\"\n",
                "!!import:\"" + SCHEMA_ID.replace("https://", "http://") + "\"\n", "")) {
            assertEquals(new Order("A", 1), codec.readObjectAs(unmarkable(header + "!order { sku: \"A\"  quantity: 1 }"),
                    "application/tson", SCHEMA_ID, "order", Order.class), header);
        }
    }

    /**
     * <b>The peek costs the body nothing.</b> Checking agreement reads the header and the object reader continues
     * from just past it -- over a stream that cannot be rewound, which is the fixture that would have caught a
     * peek eating the body.
     */
    @Test
    void theAgreementCheckReadsTheBodyOnce() {
        assertEquals(new Order("A", 1), codec.readObjectAs(
                unmarkable("!!import:\"" + SCHEMA_ID + "\"\n!order { sku: \"A\"  quantity: 1 }"),
                "application/tson", SCHEMA_ID, "order", Order.class));
    }

    /** A stream that cannot be rewound: {@code markSupported} false and a {@code reset} that throws. */
    private static InputStream unmarkable(String document) {
        return new java.io.FilterInputStream(body(document)) {
            @Override
            public boolean markSupported() {
                return false;
            }

            @Override
            public synchronized void reset() throws java.io.IOException {
                throw new java.io.IOException("this stream cannot be rewound");
            }
        };
    }

    // ── a library gap inside a diagnostics list ──

    private static Diagnostic aGap() {
        return TsonDiagnostics.ofSchemaGap("s.example.com/x-1.tn", "op",
                "a container sugar form must be lifted to an entry before resolution", Optional.empty());
    }

    private static Diagnostic anOrdinaryProblem() {
        return TsonDiagnostics.ofSchemaError("s.example.com/x-1.tn", "y", "unresolved reference 'q'",
                Optional.empty());
    }

    /**
     * <b>A gap is a 501 even when it arrives as a diagnostic rather than an exception.</b> A gap travels
     * in the same list as ordinary problems -- so that one unimplemented construct does not cost every other
     * declaration its verdict -- which means a list reaching the status policy may contain one. Answering 400
     * would tell a client its request was invalid when the truth is that this server could not check it.
     */
    @Test
    void aNotImplementedDiagnosticIsAGapNotABadRequest() {
        TsonHttpException thrown = TsonHttpException.invalidDocument(List.of(aGap()));

        assertEquals(TsonHttpException.NOT_IMPLEMENTED, thrown.status());
        assertTrue(thrown.type().endsWith("not-implemented"), thrown.type());
    }

    /**
     * <b>And a mixed list is a gap too</b>, deliberately -- the HTTP wearing of the rule the CLI rides its
     * exit codes on, where any {@code NOT_IMPLEMENTED} makes a run 70 rather than 1. The ordinary problems
     * are real and still travel in the body, but something went unchecked, so "invalid" is not a verdict this
     * server is entitled to give.
     */
    @Test
    void aMixedListIsAGapAndStillCarriesTheOrdinaryProblems() {
        TsonHttpException thrown =
                TsonHttpException.invalidDocument(List.of(anOrdinaryProblem(), aGap(), anOrdinaryProblem()));

        assertEquals(TsonHttpException.NOT_IMPLEMENTED, thrown.status());
        assertEquals(3, thrown.diagnostics().size(), "the real problems are still reported");
        assertTrue(thrown.getMessage().contains("2 problem(s) reported are real"), thrown.getMessage());
    }

    /** Ordinary problems alone stay a 400 -- the common case is unchanged. */
    @Test
    void ordinaryProblemsAreStillABadRequest() {
        TsonHttpException thrown =
                TsonHttpException.invalidDocument(List.of(anOrdinaryProblem(), anOrdinaryProblem()));

        assertEquals(TsonHttpException.BAD_REQUEST, thrown.status());
        assertTrue(thrown.getMessage().contains("2 problems"), thrown.getMessage());
    }

    /**
     * <b>A type nothing binds is this server's misconfiguration, not a library gap.</b> It surfaces as a
     * {@code MissingBindingException}, and 500 is the honest answer: a 501 would tell a client the library could
     * not do something, when a line of configuration is simply missing.
     *
     * <p>Deferred to the read of that specific type, deliberately: a schema legitimately declares types a
     * given consumer never binds, as most of the standard libraries' are, so failing the compile would make bind mode
     * unusable.
     */
    @Test
    void aTypeNothingBindsIsAServerFaultNotALibraryGap() {
        String schema = """
                !!id:"https://example.test/thing-1.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { thing => { a: text } }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(uri -> schema))
                .withDataBindContext(TsonBindings.of(Map.of())));
        tson.resolve(schema);
        TsonHttpCodec bare = new TsonHttpCodec(tson);
        InputStream body = new ByteArrayInputStream(
                ("!!import:\"https://example.test/thing-1.tn\"\n!thing { a: \"x\" }")
                        .getBytes(StandardCharsets.UTF_8));

        TsonHttpException thrown = org.junit.jupiter.api.Assertions.assertThrows(TsonHttpException.class,
                () -> bare.readObject(body, "application/tson", Object.class));

        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, thrown.status());
        assertTrue(thrown.getMessage() == null || !thrown.getMessage().contains("thing"),
                "a 5xx carries no detail: " + thrown.getMessage());
    }

    /** A bound class stricter than its schema: the schema admits any {@code int32}, the class only a positive one. */
    public record Positive(int n) {
        public Positive {
            if (n <= 0) {
                throw new IllegalArgumentException("n must be positive");
            }
        }
    }

    /**
     * <b>A bound class refusing a value its schema admits is this server's fault, a 500.</b> Under a schema the
     * reader reports what a constructor throws as {@code BIND_MISMATCH} -- the class disagrees with the contract
     * it is bound to -- so the sender, whose body the schema accepted, is not told it was wrong. A constraint a
     * client should be held to belongs in the schema, where it is a 400 with a diagnostic the client can act on.
     */
    @Test
    void aBoundClassRefusingWhatItsSchemaAdmitsIsAServerFault() {
        String schema = """
                !!id:"https://example.test/positive-1.tn"
                !!import:"https://tson.io/2027/41/m/numeric.tn"
                !schema { positive => { n: int32 } }""";
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(uri -> schema))
                .withDataBindContext(TsonBindings.of(Map.of("positive", Positive.class))));
        tson.resolve(schema);
        TsonHttpCodec codec = new TsonHttpCodec(tson);
        InputStream body = new ByteArrayInputStream(
                ("!!import:\"https://example.test/positive-1.tn\"\n!positive { n: 0 }")
                        .getBytes(StandardCharsets.UTF_8));

        TsonHttpException thrown = org.junit.jupiter.api.Assertions.assertThrows(TsonHttpException.class,
                () -> codec.readObject(body, "application/tson", Positive.class));

        assertEquals(List.of(Diagnostic.Code.BIND_MISMATCH),
                thrown.diagnostics().stream().map(Diagnostic::code).toList());
        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, thrown.status());
    }

    private static Diagnostic aBindMismatch() {
        return TsonDiagnostics.ofSchemaError("s.example.com/x-1.tn", "order",
                "'order' and com.example.OrderV1 do not agree: no component for field 'currency'",
                Optional.empty());
    }

    /**
     * <b>A bind mismatch is a 500 and outranks a gap.</b> It is neither a verdict on the document nor a gap
     * in the library — a schema and the class bound to it disagree, which is this server's own wiring. It is
     * checked first because it is the one an operator has to fix, and the only one whose message names a
     * server type.
     */
    @Test
    void aBindMismatchDiagnosticIsAServerFaultAndOutranksAGap() {
        TsonHttpException thrown = TsonHttpException.invalidDocument(
                List.of(anOrdinaryProblem(), aGap(), withCode(aBindMismatch(), Diagnostic.Code.BIND_MISMATCH)));

        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, thrown.status());
    }

    /**
     * <b>The same rule reaches a gap that arrives fail-fast, not only one collected into a list.</b> A read
     * gap is reported rather than thrown, so it reaches a fail-fast caller as a {@code ReadException}
     * carrying {@code NOT_IMPLEMENTED} -- the very type a schema violation arrives as. Classifying by
     * exception type therefore answers 400 for a gap, which is the one verdict this policy may never give.
     * Only the code separates them, so {@code from} routes on it.
     */
    @Test
    void aFailFastReadGapIsAGapNotABadRequest() {
        var thrown = TsonHttpException.from(new ReadException(withCode(aGap(),
                Diagnostic.Code.NOT_IMPLEMENTED)));

        assertEquals(TsonHttpException.NOT_IMPLEMENTED, thrown.status());
        assertTrue(thrown.type().endsWith("not-implemented"), thrown.type());
    }

    /** And a fail-fast bind mismatch is this server's wiring, on the same reasoning as the collected one. */
    @Test
    void aFailFastBindMismatchDiagnosticIsAServerFault() {
        var thrown = TsonHttpException.from(new ReadException(withCode(aBindMismatch(),
                Diagnostic.Code.BIND_MISMATCH)));

        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, thrown.status());
    }

    /**
     * <b>The ordinary fail-fast case is unchanged</b>, and keeps the diagnostic's own message as the detail
     * rather than the collected channel's problem count -- a fail-fast read has exactly one to describe.
     */
    @Test
    void anOrdinaryFailFastReadFailureIsStillABadRequest() {
        var read = new ReadException(anOrdinaryProblem());
        var thrown = TsonHttpException.from(read);

        assertEquals(TsonHttpException.BAD_REQUEST, thrown.status());
        assertEquals(List.of(read.diagnostic()), thrown.diagnostics());
        assertEquals(read.getMessage(), thrown.getMessage());
        assertSame(read, thrown.getCause(), "the cause survives, so a 5xx sibling can be logged with a trace");
    }

    /**
     * <b>A reference the sender must change outranks an origin's failure.</b> Two bad references in one document
     * -- one this deployment will not supply, one whose origin hung -- and the sender has to change the first
     * whatever the origin does, so a 504 would advertise a retry that reaches the same refusal. The {@code tson}
     * CLI ranks them alike, 69 over 75. A reference that names nothing outranks it the same way: the sender most
     * likely holds that fix too. Written with the origin's failure first, so a first-wins pick would fail.
     *
     * <p>The two origin codes rank between themselves only when nothing else is wrong, unreachable first.
     */
    @Test
    void aReferenceTheSenderMustChangeOutranksAnOriginsFailure() {
        for (Diagnostic.Code reference : List.of(Diagnostic.Code.SCHEMA_NOT_PERMITTED,
                Diagnostic.Code.SCHEMA_NOT_FOUND, Diagnostic.Code.SCHEMA_TOO_LARGE)) {
            TsonHttpException thrown = TsonHttpException.invalidDocument(List.of(
                    withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT), withCode(aGap(), reference)));

            assertEquals(TsonHttpException.BAD_REQUEST, thrown.status(), reference::name);
            assertTrue(thrown.type().endsWith("unusable-schema-reference"), thrown.type());
        }

        TsonHttpException origins = TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT), withCode(aGap(), Diagnostic.Code.SCHEMA_UNREACHABLE)));
        assertEquals(TsonHttpException.BAD_GATEWAY, origins.status());
    }

    /**
     * <b>The code decides the status, and the collected channel answers exactly as the thrown one does.</b>
     * One failure reaches a consumer two ways -- thrown at startup, collected on every read through this codec
     * -- and they must not diverge: {@code NOT_PERMITTED} is a 400 whichever channel carries it.
     *
     * <p><b>There is one table and this pins that there is.</b> The two channels do not speak the same
     * enum -- thrown carries a {@link SchemaFetchException.Reason}, collected carries a {@link
     * Diagnostic.Code} -- so the agreement rests on {@code from} mapping through {@link Diagnostic.Code#of}
     * into the same switch, rather than on two switches being kept in step.
     *
     * <p>Asserted against {@link TsonHttpException#from}'s own answer rather than against literal statuses,
     * so the invariant under test is that the two channels agree rather than what they happen to agree on.
     */
    @Test
    void aFetchDiagnosticIsAnsweredByItsCode() {
        for (SchemaFetchException.Reason reason : SchemaFetchException.Reason.values()) {
            TsonHttpException collected = TsonHttpException.invalidDocument(
                    List.of(withCode(aGap(), Diagnostic.Code.of(reason))));
            TsonHttpException thrown = TsonHttpException.from(
                    new SchemaFetchException("https://example.com/x.tn", reason, "test", null));

            assertEquals(thrown.status(), collected.status(), reason::name);
            assertEquals(thrown.type(), collected.type(), reason::name);
        }
    }

    /**
     * <b>A rejection outranks an origin's failure.</b> A body holding a verdict or a refusal will not be accepted
     * however the origin answers -- the {@code tson} CLI reports it {@code REJECTED}, one rejection settling it --
     * so a 502 or 504 would advertise a retry that cannot succeed. The answer is the rejection's own 4xx, saying
     * that part of the body went unchecked. Written with the origin's failure first, so a first-wins pick fails.
     */
    @Test
    void aRejectionOutranksAnOriginsFailure() {
        TsonHttpException invalid = TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT), anOrdinaryProblem()));
        assertEquals(TsonHttpException.BAD_REQUEST, invalid.status());
        assertTrue(invalid.type().endsWith("invalid-document"), invalid.type());
        assertTrue(invalid.getMessage().contains("part of the body went unchecked"), invalid.getMessage());

        TsonHttpException refused = TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_UNREACHABLE),
                withCode(anOrdinaryProblem(), Diagnostic.Code.RESTRICTED_SCRIPT)));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertTrue(refused.type().endsWith("restricted-script"), refused.type());

        TsonHttpException overLimit = TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT),
                withCode(anOrdinaryProblem(), Diagnostic.Code.LIMIT_EXCEEDED)));
        assertEquals(TsonHttpException.CONTENT_TOO_LARGE, overLimit.status());

        // Nothing rejects the body here, so the origin's failure is still the answer.
        assertEquals(TsonHttpException.GATEWAY_TIMEOUT, TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT))).status());
        // And an operator still acts first: a gap beside a rejection and a timeout is a 501.
        assertEquals(TsonHttpException.NOT_IMPLEMENTED, TsonHttpException.invalidDocument(List.of(
                withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT), anOrdinaryProblem(), aGap())).status());
    }

    /** A gap outranks it, on upstream's own precedent: retrying reaches the gap again, the origin may recover. */
    @Test
    void aGapOutranksAnUnavailableSchema() {
        TsonHttpException thrown = TsonHttpException.invalidDocument(
                List.of(withCode(aGap(), Diagnostic.Code.SCHEMA_UNREACHABLE), aGap()));

        assertEquals(TsonHttpException.NOT_IMPLEMENTED, thrown.status());
    }

    /**
     * <b>Name hygiene is no verdict on the document, and still a 400.</b> [TSON-DATA] §8.1 puts a §8.2
     * refusal in its fifth outcome: this processor declined under its own policy, and the next one along may
     * accept the same body in full -- so {@link Diagnostic.Code#verdict()} is false for all three codes, and
     * that half is asserted too, since a status keyed on it would turn these into 5xx. They are the first
     * codes this project can meet because of its <em>own</em> configuration ({@code
     * ProcessorConfig.tokenPolicy} decides which scripts a value may carry), which is exactly why the status
     * is worth pinning rather than left to the fall-through. A body refused under a raised policy is refused
     * as one over a depth limit is, and it is still the client's to fix: nothing went unchecked for want of
     * this server, which is what the 5xx codes have in common and these do not.
     *
     * <p><b>But a 400 of its own type, one per code</b> -- the fix may be a rename, a character, or a look at
     * what this deployment admits, and the type is what tells a client which. The body carries nothing about
     * the policy: that is stated once at {@code /.well-known/tson-deployment}, where the type's documentation
     * points. A refusal beside an ordinary violation takes the refusal's type, being the one class whose fix
     * may not be in the document.
     */
    @Test
    void nameHygieneIsARefusalTheSenderFixes() {
        for (Diagnostic.Code code : List.of(Diagnostic.Code.CONFUSABLE_NAMES,
                Diagnostic.Code.RESTRICTED_CHARACTER, Diagnostic.Code.RESTRICTED_SCRIPT)) {
            TsonHttpException thrown = TsonHttpException.invalidDocument(List.of(withCode(anOrdinaryProblem(), code)));

            assertFalse(code.verdict(), () -> code + " is a refusal, which §8.1 makes no verdict");
            assertEquals(TsonHttpException.BAD_REQUEST, thrown.status(), code::name);
            assertEquals(TsonHttpException.TYPES + code.name().toLowerCase().replace('_', '-'), thrown.type());
        }

        TsonHttpException mixed = TsonHttpException.invalidDocument(List.of(anOrdinaryProblem(),
                withCode(anOrdinaryProblem(), Diagnostic.Code.RESTRICTED_SCRIPT)));
        assertEquals(TsonHttpException.TYPES + "restricted-script", mixed.type());
        assertTrue(mixed.getMessage().contains("the other 1 problem(s) reported are real"), mixed.getMessage());
    }

    /**
     * <b>A refusal thrown at schema load answers as a collected one does.</b> A fail-fast resolve reports a
     * §8.2 refusal as a {@code SchemaRefusalException}, a subtype of {@code SchemaValidationException}; matched
     * as its supertype it would be an "invalid schema", where §8.2 requires a refusal be told from a malformed
     * schema and the collected channel types it by its rule.
     */
    @Test
    void aThrownSchemaRefusalIsAnsweredAsACollectedOneIs() {
        for (Diagnostic.Code code : Arrays.stream(Diagnostic.Code.values()).filter(Diagnostic.Code::isNameRefusal)
                .toList()) {
            TsonHttpException thrown = TsonHttpException.from(
                    new io.ltr8.tson.base.SchemaRefusalException(code, "the schema has a name this processor refuses",
                            null));
            TsonHttpException collected = TsonHttpException.invalidDocument(
                    List.of(withCode(anOrdinaryProblem(), code)));

            assertEquals(collected.status(), thrown.status(), code::name);
            assertEquals(collected.type(), thrown.type(), code::name);
            assertEquals(List.of(code), thrown.diagnostics().stream().map(Diagnostic::code).toList());
        }
    }

    /**
     * <b>Every code earns a status, and no verdict is ever laundered into a 5xx.</b> That direction is the
     * load-bearing one: a 5xx tells a client the request was fine and this server was not, so answering it
     * for a document that really was checked and really was wrong sends a sender away from the fix and round
     * a retry loop that cannot terminate. It is the failure the whole classification exists to prevent.
     *
     * <p><b>The converse is deliberately not asserted</b>, because it is false and the falseness is the
     * design. {@link Diagnostic.Code#verdict()} reports the five {@code SCHEMA_*} codes as non-verdicts --
     * correctly, nothing was read against a schema -- and three of them are 400s anyway; so are §8.1's four
     * refusals, which are 400s and a 413. {@code verdict()} answers <em>was the document judged</em>; a
     * status answers <em>who must act</em>; for a reference this deployment will not fetch, cannot find, or
     * finds too large, and for a body this deployment's policy declined, those differ.
     *
     * <p>Exhaustive over {@link Diagnostic.Code} on purpose. A code added upstream lands here rather than
     * falling into the trailing 400, which is the one outcome that would be silent -- an unclassified code
     * would simply be reported as the sender's fault.
     */
    @Test
    void everyCodeEarnsAStatusAndNoVerdictBecomesAServerFault() {
        for (Diagnostic.Code code : Diagnostic.Code.values()) {
            TsonHttpException thrown =
                    TsonHttpException.invalidDocument(List.of(withCode(anOrdinaryProblem(), code)));

            assertTrue(thrown.status() >= 400, () -> code + " earned " + thrown.status());
            if (code.verdict()) {
                assertEquals(TsonHttpException.BAD_REQUEST, thrown.status(),
                        () -> code + " is a verdict on the document and must never be answered 5xx");
            }
        }
    }

    /**
     * The same rule reached the way a client reaches it: a schemaless record whose two field names a reader
     * cannot tell apart -- Latin {@code pass} beside its all-Cyrillic spelling. §8.2 names the record's own
     * field set as the one naming scope at the data layer, and a Class 1 record is where it has to be caught,
     * no declaration standing behind those names.
     *
     * <p><b>Each name is single-script, and that is what makes the fixture isolate this rule.</b> A field name
     * is a name and meets all three of §8.2's rules, so a within-word homograph -- Latin {@code admin} beside
     * a Cyrillic-{@code \u0430} one -- is refused as a restricted script first, per name, before the set is
     * looked at. The look-alike rule is a property of a *set*, so reaching it needs two names each of which
     * the identifier policy admits on its own.
     */
    @Test
    void twoConfusableFieldNamesInASchemalessBodyAreABadRequest() {
        // `pass` written р а ѕ ѕ -- single-script Cyrillic, so Highly Restrictive admits it, and
        // skeleton-equal to the Latin spelling beside it.
        String cyrillicPass = new String(new int[] {0x0440, 0x0430, 0x0455, 0x0455}, 0, 4);
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> codec.readTree(body("{ pass: 1  " + cyrillicPass + ": 2 }"), "application/tson"));

        assertEquals(TsonHttpException.BAD_REQUEST, rejected.status());
        assertEquals(TsonHttpException.TYPES + "confusable-names", rejected.type());
        assertTrue(rejected.diagnostics().stream().anyMatch(d -> d.code() == Diagnostic.Code.CONFUSABLE_NAMES),
                () -> "expected a CONFUSABLE_NAMES diagnostic, got " + rejected.diagnostics());
    }

    /**
     * <b>A list-typed field is every line it was sent on</b> (RFC 9651 §4.2, RFC 9110 §5.3): {@code Accept},
     * {@code TSON-Schema} and {@code TSON-Accept-Schema} are their lines joined in order, matched by name
     * case-insensitively. Any other field is its first line, so a singleton sent twice never becomes one value.
     */
    @Test
    void aListFieldIsItsLinesJoinedAndAnyOtherItsFirst() {
        List<String> lines = List.of("\"a\"", "\"b\"");
        assertEquals("\"a\", \"b\"", TsonHttpCodec.fieldValue(TsonSchemaHeader.NAME, lines));
        assertEquals("\"a\", \"b\"", TsonHttpCodec.fieldValue("tson-schema", lines));
        assertEquals("\"a\", \"b\"", TsonHttpCodec.fieldValue(TsonAcceptSchemaHeader.NAME, lines));
        assertEquals("application/json, application/tson",
                TsonHttpCodec.fieldValue("accept", List.of("application/json", "application/tson")));

        assertEquals("application/tson",
                TsonHttpCodec.fieldValue("Content-Type", List.of("application/tson", "application/json")));
        assertEquals("\"a\"", TsonHttpCodec.fieldValue(TsonSchemaHeader.NAME, List.of("\"a\"")));
        assertEquals(null, TsonHttpCodec.fieldValue(TsonSchemaHeader.NAME, List.of()));
        assertEquals(null, TsonHttpCodec.fieldValue("Content-Type", null));
    }

    /**
     * Rebuilds a diagnostic under {@code code} -- the factories fix theirs, and these tests need codes no
     * fixture produces. It is the whole of what a status turns on: a fetch failure carries its reason as
     * its code, so there is no second component to set.
     */
    private static Diagnostic withCode(Diagnostic d, Diagnostic.Code code) {
        return new Diagnostic(d.path(), d.schemaPointer(), d.schemaId(), code, d.message(), d.expected(),
                d.actual(), d.dataPosition(), d.schemaPosition());
    }


    /**
     * The refusals an adapter or a catalog raises quote what the request supplied at most 200 code points long, as
     * the schema headers' do; a short value is quoted whole, so an ordinary 405 reads as it always has.
     */
    @Test
    void aPathOrAMethodIsEchoedBoundedly() {
        String run = "x".repeat(1_000);
        TsonHttpException miss = TsonSchemaCatalog.of(TsonProblemSchema.source()).noSuchSchema("/" + run);
        assertEquals(TsonHttpException.NOT_FOUND, miss.status());
        assertEquals(TsonHttpException.TYPES + "no-such-schema", miss.problem().type().orElseThrow());
        TsonHttpException refused = TsonHttpException.methodNotAllowed("X" + run, List.of("GET", "HEAD"));
        assertEquals(TsonHttpException.METHOD_NOT_ALLOWED, refused.status());
        assertEquals(TsonHttpException.TYPES + "method-not-allowed", refused.problem().type().orElseThrow());
        for (TsonHttpException echoed : List.of(miss, refused)) {
            assertTrue(echoed.getMessage().contains("x".repeat(100) + "\u2026"), echoed.getMessage());
            assertFalse(echoed.getMessage().contains("x".repeat(200)), "a value is echoed past the bound");
        }
        assertEquals("POST is not allowed here; try GET, HEAD",
                TsonHttpException.methodNotAllowed("POST", List.of("GET", "HEAD")).getMessage());
    }

    /**
     * <b>Every 500 has one shape</b>: a collected bind mismatch, an {@code IllegalStateException} through {@code
     * from}, and a failure nothing classifies each answer type {@code internal-error} and title "Internal server
     * error", with no detail or diagnostics in the body. The cause, and the detail where there is one, are kept for
     * the boundary's log.
     *
     * <p><b>So a bound class's name never reaches the wire.</b> A bind mismatch's detail names one, and exists to be
     * logged; {@link TsonHttpException#problem()} is what drops a 500's detail and diagnostics, so it is asserted
     * here as the body the boundary sends.
     *
     * <p><b>What the body carries instead is the occurrence.</b> Each 500 has an {@code instance} that is a {@code
     * urn:uuid:} of its own, written into the body and into the line the boundary logs, so the id a client reports
     * finds the cause in the log.
     */
    @Test
    void everyServerFaultIsOneInternalError() {
        IllegalStateException broken = new IllegalStateException("an invariant broke in com.example.Thing");
        IllegalArgumentException unclassified = new IllegalArgumentException("names a server class");
        TsonHttpException mismatch = TsonHttpException.invalidDocument(
                List.of(withCode(aBindMismatch(), Diagnostic.Code.BIND_MISMATCH)));
        TsonHttpException fault = TsonHttpException.from(broken);
        TsonHttpException internal = TsonHttpException.internalError(unclassified);

        for (TsonHttpException each : List.of(mismatch, fault, internal)) {
            assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, each.status());
            assertEquals(TsonHttpException.TYPES + "internal-error", each.type());
            assertEquals("Internal server error", each.title());
            TsonProblem sent = each.problem();
            assertEquals(TsonHttpException.TYPES + "internal-error", sent.type().orElseThrow());
            assertEquals("Internal server error", sent.title());
            assertEquals(Optional.empty(), sent.detail(), "a 500 carries no detail");
            assertEquals(List.of(), sent.errors(), "a 500 carries no diagnostics");
            String instance = each.instance().orElseThrow();
            assertTrue(instance.startsWith("urn:uuid:"), instance);
            assertDoesNotThrow(() -> UUID.fromString(instance.substring("urn:uuid:".length())), instance);
            assertEquals(Optional.of(instance), sent.instance(), "the body carries the occurrence");
            assertTrue(each.logMessage("/orders").contains(instance), "the log line carries it too");
        }
        assertEquals(3, Set.of(mismatch.instance().orElseThrow(), fault.instance().orElseThrow(),
                internal.instance().orElseThrow()).size(), "each fault is its own occurrence");
        assertNotEquals(TsonHttpException.internalError(unclassified).instance(), internal.instance(),
                "one cause twice is two occurrences");
        assertTrue(mismatch.getMessage().contains("OrderV1"), "the log gets it: " + mismatch.getMessage());
        assertEquals(broken.getMessage(), fault.getMessage());
        assertSame(broken, fault.getCause());
        assertEquals("Internal server error", internal.getMessage());
        assertSame(unclassified, internal.getCause());
    }

    /**
     * <b>Every withheld account names its occurrence, and nothing else does.</b> A failure whose account {@link
     * TsonHttpException#problem()} withholds -- a 500, a 502 or 504 from a fetch thrown or collected, and an
     * application's own 503 through a public constructor -- carries a fresh {@code urn:uuid:} instance in the
     * exception, the body and the log line, whoever builds it. A 4xx carries its detail and diagnostics, which is
     * everything a sender acts on, and a 501 the violations the read found; neither withholds, so neither carries an
     * {@code instance}, and the line the boundary logs for one is the status and the path alone.
     */
    @Test
    void everyWithheldAccountAndNothingElseCarriesAnInstance() {
        List<TsonHttpException> withheld = List.of(
                new TsonHttpException(500, "Ledger unavailable", "ledger db-primary.internal refused", List.of(), null),
                TsonHttpException.from(new SchemaFetchException("https://example.com/x.tn",
                        SchemaFetchException.Reason.TRANSPORT, "test", null)),
                TsonHttpException.from(new SchemaFetchException("https://example.com/x.tn",
                        SchemaFetchException.Reason.TIMEOUT, "test", null)),
                TsonHttpException.invalidDocument(List.of(withCode(aGap(), Diagnostic.Code.SCHEMA_UNREACHABLE))),
                TsonHttpException.invalidDocument(List.of(withCode(aGap(), Diagnostic.Code.SCHEMA_TIMEOUT))),
                new TsonHttpException(503, "Ledger draining", "ledger db-primary.internal is in maintenance",
                        List.of(), null));
        assertEquals(List.of(500, 502, 504, 502, 504, 503), withheld.stream().map(TsonHttpException::status).toList());
        for (TsonHttpException each : withheld) {
            String instance = each.instance().orElseThrow(() -> new AssertionError(each.status() + " has no instance"));
            assertTrue(instance.startsWith("urn:uuid:"), instance);
            assertDoesNotThrow(() -> UUID.fromString(instance.substring("urn:uuid:".length())), instance);
            TsonProblem sent = each.problem();
            assertEquals(Optional.of(instance), sent.instance(), each::title);
            assertEquals(Optional.empty(), sent.detail(), "the instance stands in for the account: " + each.title());
            assertEquals(each.status() + " handling /orders, instance " + instance, each.logMessage("/orders"));
        }
        assertEquals(withheld.size(), withheld.stream().map(e -> e.instance().orElseThrow()).distinct().count(),
                "each failure is its own occurrence");

        List<TsonHttpException> disclosed = List.of(
                TsonHttpException.methodNotAllowed("POST", List.of("GET")),
                TsonHttpException.from(new UnsupportedOperationException("not yet")),
                TsonHttpException.from(new SchemaFetchException("https://example.com/x.tn",
                        SchemaFetchException.Reason.NOT_FOUND, "test", null)),
                new TsonHttpException(409, "Conflict", "order ABC-1 already exists", List.of(), null));
        assertEquals(List.of(405, 501, 400, 409), disclosed.stream().map(TsonHttpException::status).toList());
        for (TsonHttpException each : disclosed) {
            assertEquals(Optional.empty(), each.instance(), each::title);
            assertEquals(Optional.empty(), each.problem().instance(), each::title);
            assertEquals(each.status() + " handling /orders", each.logMessage("/orders"));
        }
    }
}
