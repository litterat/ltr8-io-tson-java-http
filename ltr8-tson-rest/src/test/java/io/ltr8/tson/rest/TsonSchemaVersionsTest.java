package io.ltr8.tson.rest;

import io.ltr8.bind.annotation.Profile;
import io.ltr8.bind.annotation.Typename;
import io.ltr8.bind.DataBindContext;
import io.ltr8.bind.DataNameBinder;
import io.ltr8.tson.Tson;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.LimitExceededException;
import io.ltr8.tson.base.SchemaValidationException;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.compiler.TsonContentHash;
import io.ltr8.tson.compiler.config.SchemaModelNameBinder;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.tree.TsonValue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two versions of one schema, served side by side. §3.5 makes a published schema immutable, so a shape change is
 * a new document under a new name -- which means versions coexist rather than replace each other, and a server
 * that outlives one of its clients has to serve both.
 */
class TsonSchemaVersionsTest {

    private static final String V1_ID = "https://schemas.example.com/2027/41/app/order-1.tn";
    private static final String V2_ID = "https://schemas.example.com/2027/41/app/order-2.tn";

    private static final String V1 = """
            !!id:"https://schemas.example.com/2027/41/app/order-1.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema { order => { sku: text  quantity: int32 } }""";

    private static final String V2 = """
            !!id:"https://schemas.example.com/2027/41/app/order-2.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema { order => { sku: text  quantity: int32  currency: text } }""";

    private static final String V1_PROFILE = "orders-1";
    private static final String V2_PROFILE = "orders-2";

    /** A schema a body imports beside its version: a helper, not a version, and never served as one. */
    private static final String MONEY_ID = "https://schemas.example.com/2027/41/app/money.tn";

    private static final String MONEY = """
            !!id:"https://schemas.example.com/2027/41/app/money.tn"
            !!import:"https://tson.io/2027/41/m/meta.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !schema { amount => { value: int32  currency: text } }""";

    private static final Map<String, String> SCHEMAS = Map.of(V1_ID, V1, V2_ID, V2, MONEY_ID, MONEY);
    private static final SchemaSource SOURCE = SchemaSource.ofMap(SCHEMAS);

    /** v1's shape exactly. */
    @Typename(name = "order")
    public record OrderV1(String sku, int quantity) {
    }

    /** v2's shape exactly. */
    @Typename(name = "order")
    public record OrderV2(String sku, int quantity, String currency) {
    }

    /**
     * One class for both versions, holding the union of their fields with a constructor per version.
     *
     * <p>The v1 constructor supplies the default for {@code currency}, which v1 does not carry, so the class
     * is complete whichever document built it. <b>{@code fields} is required here</b>: a secondary
     * constructor's parameter names are {@code arg0}/{@code arg1} in the class file unless compiled with
     * {@code -parameters}, and this is how to supply them without that flag.
     *
     * <p>v2 needs no annotation at all — its shape <em>is</em> this class's canonical constructor, and a
     * profile with no constructor of its own falls back to that one.
     */
    @Typename(name = "order")
    public record AnyOrder(String sku, int quantity, String currency) {

        @Profile(value = V1_PROFILE, fields = {"sku", "quantity"})
        public AnyOrder(String sku, int quantity) {
            this(sku, quantity, "AUD");
        }
    }

    private TsonSchemaVersions versions;

    @BeforeEach
    void setUp() {
        versions = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", OrderV1.class))
                .version(V2_ID, V2, SOURCE, Map.of("order", OrderV2.class))
                .build();
    }

    private static InputStream body(String document) {
        return new ByteArrayInputStream(document.getBytes(StandardCharsets.UTF_8));
    }

    private static String order(String schemaId, String fields) {
        return "!!import:\"" + schemaId + "\"\n!order " + fields;
    }

    @Test
    void routesEachDocumentToTheCodecForTheVersionItDeclares() {
        var v1 = versions.route(body(order(V1_ID, "{ sku: \"A\" quantity: 1 }")));
        assertEquals(V1_ID, v1.schemaId());
        assertEquals(new OrderV1("A", 1),
                v1.codec().readObject(v1.body(), "application/tson", OrderV1.class));

        var v2 = versions.route(body(order(V2_ID, "{ sku: \"B\" quantity: 2 currency: \"AUD\" }")));
        assertEquals(V2_ID, v2.schemaId());
        assertEquals(new OrderV2("B", 2, "AUD"),
                v2.codec().readObject(v2.body(), "application/tson", OrderV2.class));
    }

    /** Each version validates against its own schema: v2's currency is required, v1 has no such field. */
    @Test
    void eachVersionEnforcesItsOwnSchema() {
        var missing = versions.route(body(order(V2_ID, "{ sku: \"B\" quantity: 2 }")));
        TsonHttpException rejected = assertThrows(TsonHttpException.class,
                () -> missing.codec().readObject(missing.body(), "application/tson", OrderV2.class));
        assertEquals(TsonHttpException.BAD_REQUEST, rejected.status());
        assertTrue(rejected.getMessage().contains("problem"), rejected.getMessage());

        var extra = versions.route(body(order(V1_ID, "{ sku: \"A\" quantity: 1 currency: \"AUD\" }")));
        assertThrows(TsonHttpException.class,
                () -> extra.codec().readObject(extra.body(), "application/tson", OrderV1.class));
    }

    /**
     * <b>The reason routing exists: a codec from the wrong version is refused, not silent.</b> A v1 codec
     * handed a v2 document would otherwise bind it to a class with no {@code currency} component and return
     * {@code OrderV1[sku=A, quantity=1]} with the field gone. For an order that is the wrong currency rather
     * than a rejected request.
     *
     * <p>Strict binding refuses it. Routing is the guard -- this codec should never have seen this document --
     * and strict binding keeps the library from quietly doing the wrong thing when the guard is bypassed.
     */
    @Test
    void aCodecFromTheWrongVersionIsRefusedRatherThanDroppingFieldsSilently() {
        TsonHttpCodec v1Only = versions.codecFor(V1_ID);

        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> v1Only.readObject(body(order(V2_ID, "{ sku: \"A\" quantity: 1 currency: \"AUD\" }")),
                        "application/tson", OrderV1.class));

        // 500, not 400: the document is valid v2 and this codec should never have seen it, so the fault is
        // this server's. The adapter boundary drops the detail and the diagnostics from any 5xx body, which
        // is what keeps the class name off the wire -- it is here for the log.
        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, refused.status());
        assertTrue(refused.diagnostics().stream()
                        .anyMatch(d -> d.code() == io.ltr8.tson.base.Diagnostic.Code.BIND_MISMATCH),
                () -> "expected a BIND_MISMATCH diagnostic, got " + refused.diagnostics());
    }

    /** And the guard: routing refuses before that can happen. */
    @Test
    void routingRefusesAVersionThisEndpointDoesNotServe() {
        String unknown = "https://schemas.example.com/2027/41/app/order-3.tn";
        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> versions.route(body(order(unknown, "{ sku: \"A\" quantity: 1 }"))));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertTrue(refused.getMessage().contains("order-3"), refused.getMessage());
        assertTrue(refused.getMessage().contains("order-1"), "and says what it does serve");
    }

    /** A document naming no version is refused rather than assigned one -- see defaultVersion's own note. */
    @Test
    void routingRefusesADocumentThatNamesNoVersion() {
        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> versions.route(body("!order { sku: \"A\" quantity: 1 }")));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertTrue(refused.getMessage().contains("!!import"), refused.getMessage());
    }

    /**
     * <b>A document naming no version is read against the default one</b> -- through {@link
     * TsonSchemaVersions.Routed#readObjectAs}, which states the version's schema. Reading the body by its own
     * binding reads it schemaless, since it names no schema, and a schemaless read refuses a tag outside the
     * built-in vocabulary: the second half pins that, so a handler taking that path gets a 400 rather than an
     * unchecked document, rather than a schemaless bind accepting a tag naming the bound class.
     */
    @Test
    void anExplicitDefaultVersionIsUsedWhenADocumentNamesNone() {
        TsonSchemaVersions withDefault = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", OrderV1.class))
                .version(V2_ID, V2, SOURCE, Map.of("order", OrderV2.class))
                .defaultVersion(V1_ID)
                .build();

        var routed = withDefault.route(body("!order { sku: \"A\" quantity: 1 }"));
        assertEquals(V1_ID, routed.schemaId());
        assertEquals(new OrderV1("A", 1), routed.readObjectAs("order", OrderV1.class));

        var unchecked = withDefault.route(body("!order { sku: \"A\" quantity: 1 }"));
        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> unchecked.codec().readObject(unchecked.body(), "application/tson", OrderV1.class));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertEquals(List.of(Diagnostic.Code.UNKNOWN_TYPE_REF),
                refused.diagnostics().stream().map(Diagnostic::code).toList());
    }

    // ── a binding of several schemas: the version is the member this endpoint serves ──────────────────────

    private static String orderWithMoney(String version, String fields) {
        return "!!import:\"" + version + "\"\n!!import:\"" + MONEY_ID + "\"\n!order " + fields;
    }

    /**
     * <b>A body importing its version and another schema routes on the version.</b> The binding is a set, and the
     * version is its one member this endpoint serves; the other is a schema the body also uses, read in the same
     * namespace, and is not the version question.
     */
    @Test
    void aBodyImportingItsVersionAndAnotherSchemaRoutesOnTheVersion() {
        var routed = versions.route(body(orderWithMoney(V1_ID, "{ sku: \"A\" quantity: 1 }")));
        assertEquals(V1_ID, routed.schemaId());
        assertEquals(List.of(V1_ID, MONEY_ID), routed.schemas());
        assertEquals(new OrderV1("A", 1), routed.readObjectAs("order", OrderV1.class));

        var headed = versions.route(body(orderWithMoney(V2_ID, "{ sku: \"B\" quantity: 2 currency: \"AUD\" }")),
                TsonSchemaHeader.format(List.of(MONEY_ID, V2_ID)));
        assertEquals(V2_ID, headed.schemaId());
        assertEquals(new OrderV2("B", 2, "AUD"), headed.readObjectAs("order", OrderV2.class));
    }

    /** The same set named by the header alone is read under all of it, the version written as registered. */
    @Test
    void aHeaderOfSeveralGovernsABodyNamingNone() {
        String http = MONEY_ID.replace("https://", "http://");
        var routed = versions.route(body("!order { sku: \"A\" quantity: 1 }"),
                TsonSchemaHeader.format(List.of(http, V1_ID.replace("https://", "http://"))));
        assertEquals(V1_ID, routed.schemaId());
        assertEquals(List.of(http, V1_ID), routed.schemas());
        assertEquals(new OrderV1("A", 1), routed.readObjectAs("order", OrderV1.class));
    }

    /** Two versions of one schema in one binding cannot be one namespace, and neither is chosen. */
    @Test
    void aBindingNamingTwoServedVersionsIsRefused() {
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> versions.route(
                body("!!import:\"" + V1_ID + "\"\n!!import:\"" + V2_ID + "\"\n!order { sku: \"A\" quantity: 1 }")));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", refused.problem().type().orElseThrow());
        assertTrue(refused.getMessage().contains("order-1") && refused.getMessage().contains("order-2"),
                refused.getMessage());
    }

    /**
     * A binding naming schemas, none of them a version served here, is refused -- and the default does not
     * answer it, because the message did name its binding and the version is not in it.
     */
    @Test
    void aBindingNamingNoServedVersionIsRefusedEvenWithADefault() {
        TsonSchemaVersions withDefault = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", OrderV1.class))
                .version(V2_ID, V2, SOURCE, Map.of("order", OrderV2.class))
                .defaultVersion(V1_ID)
                .build();
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> withDefault.route(
                body("!!import:\"" + MONEY_ID + "\"\n!order { sku: \"A\" quantity: 1 }")));
        assertEquals(TsonHttpException.TYPES + "unsupported-schema-version", refused.problem().type().orElseThrow());
        assertTrue(refused.getMessage().contains("money.tn"), refused.getMessage());
    }

    /** A reference longer than this processor reads one, for a body or a header to name. */
    private static final String OVERLONG = "https://schemas.example.com/2027/41/app/" + "a".repeat(9_000) + ".tn";

    /**
     * A schema id an application hands {@link TsonSchemaVersions#codecFor} past the read limit is one this endpoint
     * does not serve, since every version served was parsed within the limit. No body is involved, so it is no
     * limit refusal: the 400 {@code unsupported-schema-version}, echoing a prefix of the id.
     */
    @Test
    void codecForAnOverlongIdIsAnUnservedSchema() {
        TsonHttpException unserved = assertThrows(TsonHttpException.class, () -> versions.codecFor(OVERLONG));
        assertEquals(TsonHttpException.BAD_REQUEST, unserved.status());
        assertEquals(TsonHttpException.TYPES + "unsupported-schema-version", unserved.problem().type().orElseThrow());
        assertEquals(List.of(), unserved.diagnostics());
        assertTrue(unserved.getMessage().contains(OVERLONG.substring(0, 200) + "\u2026"), unserved.getMessage());
        assertFalse(unserved.getMessage().contains(OVERLONG), "the reference is echoed whole");
    }

    /** A schema id that is no identity names no version, and the detail echoes a bounded prefix of it. */
    @Test
    void codecForANonIdentityEchoesABoundedPrefix() {
        String notAnIdentity = "not a uri " + "x".repeat(1_000);
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> versions.codecFor(notAnIdentity));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertEquals(TsonHttpException.TYPES + "unsupported-schema-version", refused.problem().type().orElseThrow());
        assertInstanceOf(SchemaValidationException.class, refused.getCause());
        assertTrue(refused.getMessage().contains(notAnIdentity.substring(0, 200) + "…"), refused.getMessage());
        assertFalse(refused.getMessage().contains(notAnIdentity), "the reference is echoed whole");
    }

    /**
     * A reference longer than this processor reads one names no version, answered by where the reference came from.
     * A TSON body's own {@code !!import} is a §9.1 refusal of type {@code limit-exceeded}, answered as {@link
     * TsonHttpException#from} answers the limit, a 413; a {@code TSON-Schema} header naming it, on a JSON body or a
     * TSON one, as {@link TsonHttpException#headerLimitExceeded} does, a 431.
     */
    @Test
    void aReferencePastTheLimitIsAnsweredAsTheLimit() {
        TsonHttpException body = assertThrows(TsonHttpException.class, () -> versions.route(
                body("!!import:\"" + OVERLONG + "\"\n!order { sku: \"A\" quantity: 1 }")));
        LimitExceededException bodyLimit = assertInstanceOf(LimitExceededException.class, body.getCause());
        assertEquals(TsonHttpException.from(bodyLimit).status(), body.status());
        assertEquals(TsonHttpException.CONTENT_TOO_LARGE, body.status());
        assertEquals(TsonHttpException.TYPES + "limit-exceeded", body.problem().type().orElseThrow());
        assertEquals(List.of(Diagnostic.Code.LIMIT_EXCEEDED),
                body.diagnostics().stream().map(Diagnostic::code).toList());
        List<TsonHttpException> header = List.of(
                assertThrows(TsonHttpException.class, () -> versions.route(body("{}"),
                        TsonSchemaHeader.format(OVERLONG), "application/json")),
                assertThrows(TsonHttpException.class, () -> versions.route(
                        body("!order { sku: \"A\" quantity: 1 }"), TsonSchemaHeader.format(OVERLONG))));
        for (TsonHttpException refused : header) {
            LimitExceededException limit = assertInstanceOf(LimitExceededException.class, refused.getCause());
            assertEquals(TsonHttpException.headerLimitExceeded(TsonSchemaHeader.NAME, limit).status(),
                    refused.status());
            assertEquals(TsonHttpException.REQUEST_HEADER_FIELDS_TOO_LARGE, refused.status());
            assertEquals(TsonHttpException.TYPES + "limit-exceeded", refused.problem().type().orElseThrow());
            assertEquals("Request header field exceeds a read limit", refused.title());
            assertEquals(List.of(Diagnostic.Code.LIMIT_EXCEEDED),
                    refused.diagnostics().stream().map(Diagnostic::code).toList());
        }
    }

    /** A JSON body's header of several routes the same way, on the member this endpoint serves. */
    @Test
    void aJsonBodysHeaderOfSeveralRoutesOnTheServedMember() {
        var routed = versions.route(body("{\"sku\": \"A\", \"quantity\": 1}"),
                TsonSchemaHeader.format(List.of(MONEY_ID, V1_ID)), "application/json");
        assertEquals(V1_ID, routed.schemaId());
        assertEquals(TsonHttpException.TYPES + "conflicting-schema", assertThrows(TsonHttpException.class,
                () -> versions.route(body("{}"), TsonSchemaHeader.format(List.of(V1_ID, V2_ID)), "application/json"))
                .problem().type().orElseThrow());
    }

    /**
     * §2.2.1: scheme and a {@code ?sha256=} pin are not identity, so a reference carrying either still routes.
     *
     * <p>The pin is the document's real content hash, because routing is not the only thing that reads it: the
     * loader verifies a declared pin against what it fetched, so an invented one fails there instead -- which
     * says nothing about whether routing ignored it.
     */
    @Test
    void routesByCanonicalIdentityNotByReferenceSpelling() {
        String pin = TsonContentHash.sha256(V1.getBytes(StandardCharsets.UTF_8));
        var pinned = versions.route(body(order(V1_ID + "?sha256=" + pin, "{ sku: \"A\" quantity: 1 }")));
        assertEquals(V1_ID, pinned.schemaId(),
                "the registered id, not the pinned reference the client wrote -- switching on it must be stable");
        assertEquals(new OrderV1("A", 1),
                pinned.codec().readObject(pinned.body(), "application/tson", OrderV1.class));

        var httpScheme = versions.route(body(order(V1_ID.replace("https://", "http://"),
                "{ sku: \"A\" quantity: 1 }")));
        assertEquals(versions.codecFor(V1_ID), httpScheme.codec());
    }

    /**
     * <b>One class serving every version, which binding profiles unblocked.</b> {@link AnyOrder} holds the
     * union of both versions' fields; the profile on each version's {@code DataBindContext} picks the
     * constructor that matches that version's schema, and strict binding then checks the one it picked. The
     * two mechanisms have to hold together: selection without checking binds whatever it chose, and checking
     * without selection has only one shape to check.
     */
    @Test
    void oneClassServesEveryVersionThroughABindingProfile() {
        TsonSchemaVersions shared = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", AnyOrder.class), V1_PROFILE)
                .version(V2_ID, V2, SOURCE, Map.of("order", AnyOrder.class), V2_PROFILE)
                .build();

        var v1 = shared.route(body(order(V1_ID, "{ sku: \"A\" quantity: 1 }")));
        assertEquals(new AnyOrder("A", 1, "AUD"),
                v1.codec().readObject(v1.body(), "application/tson", AnyOrder.class),
                "v1's constructor ran and supplied the default for the field its version lacks");

        var v2 = shared.route(body(order(V2_ID, "{ sku: \"B\" quantity: 2 currency: \"NZD\" }")));
        assertEquals(new AnyOrder("B", 2, "NZD"),
                v2.codec().readObject(v2.body(), "application/tson", AnyOrder.class),
                "v2's shape is the canonical constructor, which serves a profile that names none");

        assertEquals(new AnyOrder("A", 1, "AUD"),
                v1.codec().readObject(body(order(V1_ID, "{ sku: \"A\" quantity: 1 }")),
                        "application/tson", AnyOrder.class),
                "and the older reader is unchanged by the newer one having run");
    }

    /**
     * <b>Without a profile the same class is refused, which is the safety half.</b> The union is a shape no
     * version's schema declares, so strict binding rejects it at startup rather than half-filling it. That
     * refusal is what makes the profile a decision rather than a default.
     */
    @Test
    void theSameClassWithoutAProfileIsRefusedAtStartup() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> TsonSchemaVersions.builder()
                        .version(V1_ID, V1, SOURCE, Map.of("order", AnyOrder.class))
                        .build());

        assertTrue(refused.getMessage().contains("currency"), refused.getMessage());
        assertTrue(refused.getMessage().contains(V1_ID), refused.getMessage());
    }

    /**
     * <b>And a profile pointed at the wrong version fails rather than binding the other one's constructor.</b>
     * Were another profile's constructor eligible, this would have found v1's, matched it against v2's schema
     * and bound a v1 shape under a v2 profile with nothing to say about it.
     */
    @Test
    void aProfilePointedAtTheWrongVersionFails() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> TsonSchemaVersions.builder()
                        .version(V2_ID, V2, SOURCE, Map.of("order", AnyOrder.class), V1_PROFILE)
                        .build());

        assertTrue(refused.getMessage().contains("currency"), refused.getMessage());
    }

    /**
     * <b>Multiple constructors still do not select a version</b>, measured against the version whose shape
     * {@link AnyOrder} does match. Binding always uses the canonical constructor — the sole public one, or
     * the {@code @Record}-annotated one — so the marker the two-argument constructor stamps never appears.
     * A second constructor is for your own code and is invisible to binding.
     */
    @Test
    void bindingNeverSelectsAVersionSpecificConstructor() {
        TsonSchemaVersions shared = TsonSchemaVersions.builder()
                .version(V2_ID, V2, SOURCE, Map.of("order", AnyOrder.class))
                .build();

        var routed = shared.route(body(order(V2_ID, "{ sku: \"A\" quantity: 1 currency: \"AUD\" }")));
        AnyOrder read = routed.codec().readObject(routed.body(), "application/tson", AnyOrder.class);

        assertEquals("AUD", read.currency(), "the canonical constructor ran, not the two-argument one");
    }

    /**
     * Tree mode has none of this difficulty: no classes, so one Tson holds every version and each document is
     * validated against the one it names. Worth stating, because reaching for this class in tree mode is
     * solving a problem you do not have.
     */
    @Test
    void treeModeNeedsNoneOfThis() {
        Tson tson = Tson.of(ProcessorConfig.defaults().withSchemaAccess(SchemaAccess.of(SOURCE)));
        tson.resolve(V1);
        tson.resolve(V2);
        TsonHttpCodec codec = new TsonHttpCodec(tson);

        TsonValue v1 = codec.readTree(body(order(V1_ID, "{ sku: \"A\" quantity: 1 }")), "application/tson");
        assertEquals("A", v1.get("sku").asString().orElseThrow());

        TsonValue v2 = codec.readTree(body(order(V2_ID, "{ sku: \"B\" quantity: 2 currency: \"AUD\" }")),
                "application/tson");
        assertEquals("AUD", v2.get("currency").asString().orElseThrow());

        assertThrows(TsonHttpException.class,
                () -> codec.readTree(body(order(V2_ID, "{ sku: \"B\" quantity: 2 }")), "application/tson"));
    }

    /**
     * The failure a binder answering by name alone gives, one class for {@code order} in both versions; a binder
     * keyed by schema ({@code TsonBindings.bySchema}) binds the two apart.
     */
    @Test
    void oneBinderCannotServeTwoVersionsOfOneTypeName() {
        DataNameBinder binder = name -> "order".equals(name) ? OrderV1.class
                : SchemaModelNameBinder.INSTANCE.resolve(name);
        DataBindContext context =
                DataBindContext.builder().nameBinder(binder).build();
        Tson tson = Tson.of(ProcessorConfig.defaults()
                .withSchemaAccess(SchemaAccess.of(SOURCE))
                .withDataBindContext(context));
        tson.resolve(V1);
        tson.resolve(V2);
        TsonHttpCodec codec = new TsonHttpCodec(tson);

        TsonHttpException failed = assertThrows(TsonHttpException.class, () -> codec.readObject(
                body(order(V2_ID, "{ sku: \"B\" quantity: 2 currency: \"AUD\" }")), "application/tson",
                OrderV2.class));
        // A misconfiguration of this server, so 5xx -- the client's v2 document is entirely valid.
        assertEquals(TsonHttpException.INTERNAL_SERVER_ERROR, failed.status());
        // The clash is reported, not silently resolved -- which is the saving grace of this configuration.
        // The clash is reported, not silently resolved. Strict binding names both sides and what to do:
        // "'order' and OrderV1 do not agree: no component for field 'currency'."
        assertTrue(failed.diagnostics().stream().anyMatch(d -> d.message().contains("do not agree")
                        && d.message().contains("currency")),
                "expected a bind-disagreement diagnostic, got: " + failed.diagnostics());
    }
    // ── choosing the version to answer in ──

    /**
     * <b>Saying nothing is the ordinary case</b>, and gets the newest registered. That is what keeps this
     * additive: a client that has never heard of the field keeps working exactly as before.
     */
    @Test
    void aRequestExpressingNoPreferenceGetsThePreferredVersion() {
        assertEquals(V2_ID, versions.chooseResponseVersion(null));
        assertEquals(V2_ID, versions.chooseResponseVersion(""));
        assertEquals(V2_ID, versions.preferredResponseVersion(), "the last version registered");
    }

    /** Declaring the preference explicitly overrides registration order. */
    @Test
    void thePreferredVersionCanBeDeclared() {
        TsonSchemaVersions oldestPreferred = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", OrderV1.class))
                .version(V2_ID, V2, SOURCE, Map.of("order", OrderV2.class))
                .preferredResponseVersion(V1_ID)
                .build();

        assertEquals(V1_ID, oldestPreferred.chooseResponseVersion(null));
    }

    /** A well-formed pin: 64 lowercase hex digits. */
    static final String PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    /** A client that names one version gets it, matched by canonical identity rather than by spelling. */
    @Test
    void aNamedVersionIsChosen() {
        assertEquals(V1_ID, versions.chooseResponseVersion(TsonAcceptSchemaHeader.format(List.of(V1_ID))));

        // §2.2.1: the scheme is a transport hint and a ?sha256= pin is not part of the name.
        assertEquals(V1_ID, versions.chooseResponseVersion(
                TsonAcceptSchemaHeader.format(List.of(V1_ID.replace("https://", "http://") + "?sha256=" + PIN))));
    }

    /**
     * A member that is no schema reference names no version, so it matches nothing rather than refusing the header: a
     * malformed pin, a pin in uppercase, and any query other than one {@code sha256=} pin are each no reference
     * ([TSON-DATA] §2.2.1), and a later member that is one still chooses.
     */
    @Test
    void aMemberWithAMalformedPinOrAnotherQueryMatchesNoVersion() {
        for (String query : List.of("?sha256=abc123", "?sha256=" + PIN.toUpperCase(Locale.ROOT), "?v=1",
                "?sha256=" + PIN + "&v=1")) {
            assertThrows(TsonHttpException.class, () -> versions.chooseResponseVersion(
                    TsonAcceptSchemaHeader.format(List.of(V1_ID + query))), query);
            assertEquals(V2_ID, versions.chooseResponseVersion(
                    TsonAcceptSchemaHeader.format(List.of(V1_ID + query, V2_ID))), query);
        }
    }

    /**
     * A {@code TSON-Accept-Schema} member longer than this processor reads a reference names no version, as one that
     * is no reference names none: it matches nothing rather than refusing the header, so alone it is a 406 and
     * beside a served version that version is chosen. No 431 here, since no member is read as more than a candidate.
     */
    @Test
    void anAcceptSchemaMemberPastTheReferenceLimitMatchesNoVersion() {
        String overlong = "https://schemas.example.com/2027/41/app/" + "a".repeat(9_000) + ".tn";
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> versions.chooseResponseVersion(
                TsonAcceptSchemaHeader.format(List.of(overlong))));
        assertEquals(TsonHttpException.NOT_ACCEPTABLE, refused.status());
        assertEquals(V1_ID, versions.chooseResponseVersion(TsonAcceptSchemaHeader.format(List.of(overlong, V1_ID))));
    }

    /** Quality values order the choice, and the client's own order breaks a tie. */
    @Test
    void qualityValuesOrderTheChoice() {
        assertEquals(V1_ID, versions.chooseResponseVersion(
                "\"" + V2_ID + "\";q=0.2, \"" + V1_ID + "\";q=0.9"));
        assertEquals(V2_ID, versions.chooseResponseVersion(
                "\"" + V2_ID + "\", \"" + V1_ID + "\""), "equal quality keeps the order written");
    }

    /** {@code q=0} refuses a version rather than merely ranking it low. */
    @Test
    void zeroQualityRefusesAVersion() {
        assertEquals(V1_ID, versions.chooseResponseVersion(
                "\"" + V2_ID + "\";q=0, \"" + V1_ID + "\""));
    }

    /** A version this endpoint does not serve is ignored, so the client's other choices still count. */
    @Test
    void anUnknownVersionDoesNotSpoilTheRest() {
        assertEquals(V1_ID, versions.chooseResponseVersion(
                "\"https://schemas.example.com/2027/41/app/order-9.tn\", \"" + V1_ID + "\""));
    }

    /**
     * <b>Nothing acceptable is a 406, not a fallback.</b> Answering in a version the client said it cannot
     * read would be worse than refusing: the client gets a body it will fail to parse, at a status that says
     * everything went well.
     */
    @Test
    void nothingAcceptableIs406() {
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> versions.chooseResponseVersion(
                "\"https://schemas.example.com/2027/41/app/order-9.tn\""));

        assertEquals(TsonHttpException.NOT_ACCEPTABLE, refused.status());
        assertTrue(refused.getMessage().contains("order-1"), refused.getMessage());
    }

    /** A malformed field is the client's error, and is not silently treated as "any". */
    @Test
    void aMalformedAcceptSchemaFieldIsRefused() {
        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> versions.chooseResponseVersion("https://unquoted.example/order-1.tn"));

        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertTrue(refused.getMessage().contains("sf-list"), refused.getMessage());
    }


    // ── a JSON body: routed by its header, never peeked ──────────────────────────────────────────────────

    /**
     * <b>A JSON body is routed on the {@code TSON-Schema} header alone</b>, since it can carry no directive, and is
     * read from its stream at the root type the caller names: each version reads into its own class, which is the
     * safety routing exists for.
     */
    @Test
    void aJsonBodyIsRoutedByItsHeaderAndReadAtTheNamedRootType() {
        TsonSchemaVersions json = TsonSchemaVersions.builder()
                .version(V1_ID, V1, SOURCE, Map.of("order", OrderV1.class))
                .version(V2_ID, V2, SOURCE, Map.of("order", OrderV2.class))
                .acceptingJson()
                .build();

        var v1 = json.route(body("{\"sku\": \"A\", \"quantity\": 1}"), TsonSchemaHeader.format(V1_ID),
                "application/tson+json");
        assertEquals(V1_ID, v1.schemaId());
        assertTrue(v1.json());
        assertEquals(new OrderV1("A", 1), v1.readObjectAs("order", OrderV1.class));

        var v2 = json.route(body("{\"sku\": \"B\", \"quantity\": 2, \"currency\": \"AUD\"}"),
                TsonSchemaHeader.format(V2_ID), "application/json");
        assertEquals(new OrderV2("B", 2, "AUD"), v2.readObjectAs("order", OrderV2.class));
    }

    /** A JSON body is never peeked, so asking for the peek is the caller's mistake, said as one. */
    @Test
    void aJsonBodyHasNoPeek() {
        var routed = versions.route(body("{}"), TsonSchemaHeader.format(V1_ID), "application/json");
        assertThrows(IllegalStateException.class, routed::body);
    }

    /** Without the opt-in a JSON body is routed, then refused by the read -- the 415 it would get unrouted. */
    @Test
    void aJsonBodyIsA415WhereTheVersionsDoNotAdmitJson() {
        var routed = versions.route(body("{\"sku\": \"A\", \"quantity\": 1}"), TsonSchemaHeader.format(V1_ID),
                "application/json");
        assertEquals(TsonHttpException.UNSUPPORTED_MEDIA_TYPE, assertThrows(TsonHttpException.class,
                () -> routed.readObjectAs("order", OrderV1.class)).status());
    }

    /** With no header there is nothing to route by, and no directive to fall back on. */
    @Test
    void aJsonBodyNamingNoVersionIsA400() {
        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> versions.route(body("{}"), null, "application/json"));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
    }

    /**
     * <b>A TSON body naming its version only in the header is read against that version's schema.</b> The peek
     * finds no directive, so reading it by its own binding would read it schemaless; {@code readObjectAs} reads it
     * at the route's root type against the version the header named, and the diagnostics say which schema judged
     * it.
     */
    @Test
    void aTsonBodyRoutedByTheHeaderAloneIsReadAgainstThatVersion() {
        var routed = versions.route(body("!order { sku: \"B\" quantity: 2 }"), TsonSchemaHeader.format(V2_ID));
        assertEquals(V2_ID, routed.schemaId());

        TsonHttpException refused = assertThrows(TsonHttpException.class,
                () -> routed.readObjectAs("order", OrderV2.class));
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status());
        assertTrue(refused.diagnostics().stream().anyMatch(d -> d.code() == Diagnostic.Code.FIELD_REQUIRED
                        && d.schemaId().endsWith("order-2.tn")),
                () -> "v2's missing currency, judged by v2's schema: " + refused.diagnostics());

        var complete = versions.route(body("!order { sku: \"B\" quantity: 2 currency: \"AUD\" }"),
                TsonSchemaHeader.format(V2_ID));
        assertEquals(new OrderV2("B", 2, "AUD"), complete.readObjectAs("order", OrderV2.class));
    }
}
