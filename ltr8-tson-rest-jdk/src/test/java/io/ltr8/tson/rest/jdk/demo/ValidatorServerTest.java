package io.ltr8.tson.rest.jdk.demo;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.policy.TsonPolicy;
import io.ltr8.tson.rest.TsonDeploymentSchema;
import io.ltr8.tson.rest.TsonRestSchema;
import io.ltr8.tson.rest.TsonProblemSchema;
import io.ltr8.tson.rest.jdk.demo.ValidatorServer.Outcome;
import io.ltr8.tson.rest.jdk.demo.ValidatorServer.ValidationResult;
import io.ltr8.tson.rest.schema.deployment.TsonDeployment;
import io.ltr8.tson.rest.schema.problem.TsonProblemDiagnostic;
import io.ltr8.tson.service.TsonBindings;
import io.ltr8.tson.service.TsonServiceSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the real validator demo over real HTTP.
 *
 * <p>The reply is read back <b>through the codec, against the published envelope</b> rather than by matching
 * strings: this service exists to be believed about diagnostics, so a test that asserted on substrings would
 * pass just as happily on a body no client could parse.
 */
class ValidatorServerTest {

    /** The schema a caller submits. Deliberately not this server's own — it arrives in the body like any. */
    private static final String PEOPLE = """
            !!id:"https://example.com/people.tn"
            !!import:"https://tson.io/2027/41/m/numeric.tn"
            !!import:"https://tson.io/2027/41/m/uuid.tn"
            !schema {
              non_empty_text => !text ^ { min_length: 1 }
              employee => { id: uuid  name: non_empty_text  age: uint8 }
            }""";

    private static final String CONFORMING = """
            !!import:"https://example.com/people.tn"
            !employee { id: "f81d4fae-7dec-11d0-a765-00a0c91e6bf6"  name: "Ada"  age: 36 }""";

    private com.sun.net.httpserver.HttpServer server;
    private HttpClient client;
    private String base;
    private Tson tson;

    @BeforeEach
    void startServer() throws Exception {
        server = ValidatorServer.start(0, ValidatorServer.deployment());
        base = "http://127.0.0.1:" + server.getAddress().getPort();
        client = HttpClient.newHttpClient();
        // A reader for the reply: the envelope, and the problem schema it imports loaded as its library, which binds
        // problem.diagnostic.
        tson = Tson.builder()
                .standard()
                .libraries(TsonProblemSchema.LIBRARIES)
                .config(ProcessorConfig.defaults()
                        .withSchemaAccess(SchemaAccess.of(SchemaSource.ofMap(
                                Map.of(ValidatorServer.VALIDATE_ID, ValidatorServer.VALIDATE))))
                        .withDataBindContext(TsonBindings.of(Map.of("validation_result", ValidationResult.class))))
                .build();
        tson.resolve(ValidatorServer.VALIDATE);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        client.close();
    }

    /** A request as the page builds one: both payloads as single-line quoted tokens. */
    private static String request(String schema, String data) {
        String fields = (schema == null ? "" : "  schema: " + quoted(schema) + "\n")
                + "  data:   " + quoted(data) + "\n";
        return "!!import:\"" + ValidatorServer.VALIDATE_ID + "\"\n!validation_request {\n" + fields + "}\n";
    }

    /** [TSON-DATA] §7.2.2's single-line escapes, which is all these payloads need. */
    private static String quoted(String text) {
        return '"' + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + '"';
    }

    private HttpResponse<String> validate(String schema, String data) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + "/validate"))
                        .header("Content-Type", "application/tson")
                        .POST(HttpRequest.BodyPublishers.ofString(request(schema, data), StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private ValidationResult resultOf(HttpResponse<String> response) {
        assertEquals(200, response.statusCode(), response.body());
        return tson.objectReader().read(response.body(), ValidationResult.class);
    }

    @Test
    void aConformingDocumentIsReportedAsConforming() throws Exception {
        ValidationResult result = resultOf(validate(PEOPLE, CONFORMING));

        assertEquals(Outcome.ACCEPTED, result.outcome(), () -> "expected no diagnostics, got " + result.diagnostics());
        assertEquals(ValidatorServer.Phase.DATA, result.phase());
        assertEquals(List.of(), result.diagnostics());
    }

    /**
     * <b>A document that does not conform is a 200, and that is the endpoint's central decision.</b> The
     * request was well-formed and the service answered it; the diagnostics <em>are</em> the answer. Answering
     * 4xx would leave a client unable to tell "you asked badly" from "the thing you asked about is bad" —
     * which is exactly the distinction this service exists to report.
     */
    @Test
    void aFaultingDocumentIsAnAnswerRatherThanAFailure() throws Exception {
        ValidationResult result = resultOf(validate(PEOPLE, """
                !!import:"https://example.com/people.tn"
                !employee { id: "not-a-uuid"  name: ""  age: 300  nickname: "Countess" }"""));

        assertEquals(Outcome.REJECTED, result.outcome());
        assertEquals(ValidatorServer.Phase.DATA, result.phase());
        // Every fault in one pass, which is the claim the page makes: three bad values and one field nobody
        // declared, not the first of them.
        //
        // The three bad values are not all one code, and the split is §5.2's: "not-a-uuid" is a token uuid's
        // grammar rejects, so it is ATOM_FORM_INVALID, where an empty name and an age of 300 parse fine and
        // then violate their ranges.
        assertEquals(List.of(Diagnostic.Code.ATOM_FORM_INVALID, Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION,
                        Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION, Diagnostic.Code.UNRECOGNIZED_FIELD),
                result.diagnostics().stream().map(TsonProblemDiagnostic::code).toList());
        // Both ends located: the value in the data, and the rule in the schema.
        TsonProblemDiagnostic first = result.diagnostics().getFirst();
        assertTrue(first.dataPosition().isPresent(), "the data end should be located");
        assertTrue(first.schemaPosition().isPresent(), "the schema end should be located");
    }

    /**
     * A broken schema stops the run, and {@code phase} is what says so. Without it a client cannot tell a
     * document that passed from one that was never checked.
     */
    @Test
    void aBrokenSchemaIsReportedAndTheDataIsNotChecked() throws Exception {
        ValidationResult result = resultOf(validate("""
                !!id:"https://example.com/people.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { employee => { name: no_such_type } }""", CONFORMING));

        assertEquals(ValidatorServer.Phase.SCHEMA, result.phase());
        assertEquals(List.of(Diagnostic.Code.SCHEMA_ERROR),
                result.diagnostics().stream().map(TsonProblemDiagnostic::code).toList());
    }

    /** No schema submitted is a class 1 read: base syntax plus whatever the document's own type-refs name. */
    @Test
    void anAbsentSchemaAsksForAClassOneRead() throws Exception {
        ValidationResult result = resultOf(validate(null, "{ when: !date 2026-13-45  free: bare }"));

        assertEquals(ValidatorServer.Phase.DATA, result.phase());
        // A month of 13 and a day of 45 are not a date the grammar admits at all, so this is the form code.
        assertEquals(List.of(Diagnostic.Code.ATOM_FORM_INVALID),
                result.diagnostics().stream().map(TsonProblemDiagnostic::code).toList());
    }

    /**
     * <b>The isolation the whole design rests on.</b> Two callers submit different schemas under one
     * {@code !!id}, and each is answered about their own.
     *
     * <p>A shared {@link Tson} behind a lock fails this, and fails it quietly: {@code validateSchema}
     * registers a sound schema, so the second caller is told {@code SCHEMA_ERROR: a schema is already
     * registered under '…'} — a complaint about their schema that is really about someone else's — and their
     * document is then checked against the first caller's shape. The per-request instance is what makes that
     * unreachable, and this is the test that would notice it being optimised away.
     */
    @Test
    void twoCallersSharingASchemaIdDoNotSeeEachOther() throws Exception {
        String mine = """
                !!id:"https://example.com/people.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { employee => { handle: text } }""";
        String theirs = """
                !!id:"https://example.com/people.tn"
                !!import:"https://tson.io/2027/41/m/meta.tn"
                !schema { employee => { nickname: text } }""";
        String document = """
                !!import:"https://example.com/people.tn"
                !employee { handle: "ada" }""";

        assertEquals(Outcome.ACCEPTED, resultOf(validate(mine, document)).outcome());
        // The same document against the other caller's shape: `handle` is unknown there, `nickname` missing.
        assertEquals(Outcome.REJECTED, resultOf(validate(theirs, document)).outcome());
        // And back again -- neither call left anything behind for the other to trip over.
        assertEquals(Outcome.ACCEPTED, resultOf(validate(mine, document)).outcome(),
                "a previous caller's schema is still registered somewhere");
    }

    /**
     * <b>The page's own copy of the undetermined set is held to {@link Diagnostic.Code}.</b> The browser shows
     * those codes as a caution rather than an error -- nothing present could judge the document, so nothing
     * rejected it -- and it has to name them itself, having no way to ask a Java enum. They are the codes
     * that are neither a {@link Diagnostic.Code#verdict()} nor a {@link Diagnostic.Code#isRefusal()}.
     *
     * <p>Nothing else would catch a stale copy. A code added upstream and forgotten here renders as an error,
     * which tells someone comparing two implementations that this one rejected what it never judged. The
     * headline itself is the server's {@code outcome}, so only the per-code colour rides on this copy.
     *
     * <p>Read out of the page rather than duplicated here: a third copy would only prove two of them agree.
     */
    @Test
    void thePagesUndeterminedSetMatchesTheEnum() throws Exception {
        String page = new String(Objects.requireNonNull(
                ValidatorServer.class.getResourceAsStream("validator.html"),
                "validator.html is not on the demo classpath").readAllBytes(), StandardCharsets.UTF_8);

        Matcher declaration = Pattern.compile("const UNDETERMINED = new Set\\(\\[(.*?)]\\);", Pattern.DOTALL)
                .matcher(page);
        assertTrue(declaration.find(), "validator.html no longer declares an UNDETERMINED set");
        Set<String> shown = Pattern.compile("'([A-Z_]+)'").matcher(declaration.group(1)).results()
                .map(m -> m.group(1)).collect(Collectors.toSet());

        Set<String> undetermined = Arrays.stream(Diagnostic.Code.values())
                .filter(c -> !c.verdict() && !c.isRefusal()).map(Enum::name).collect(Collectors.toSet());
        assertEquals(undetermined, shown,
                "validator.html's UNDETERMINED must be exactly the codes that neither are a verdict nor a refusal, "
                        + "or the page colours a rejection as a caution or the reverse");
    }

    /**
     * <b>The outcome is the {@code tson} CLI's rule</b>: one verdict or refusal rejects, whatever else went
     * unjudged beside it; only what nobody present could judge leaves a document undetermined.
     */
    @Test
    void anOutcomeIsRejectedByOneRejectionAndUndeterminedOnlyWithoutOne() {
        Diagnostic notFound = coded(Diagnostic.Code.SCHEMA_NOT_FOUND);
        assertEquals(Outcome.ACCEPTED, Outcome.of(List.of()));
        assertEquals(Outcome.UNDETERMINED, Outcome.of(List.of(notFound)));
        assertEquals(Outcome.REJECTED, Outcome.of(List.of(notFound,
                coded(Diagnostic.Code.TYPE_MISMATCH))));
        assertEquals(Outcome.REJECTED, Outcome.of(List.of(coded(Diagnostic.Code.LIMIT_EXCEEDED))));
    }

    private static Diagnostic coded(Diagnostic.Code code) {
        return new Diagnostic(Optional.empty(), Optional.empty(), "", code, "m", "", "", Optional.empty(),
                Optional.empty());
    }

    /**
     * <b>The service fetches nothing.</b> A schema identity in a submitted document is an untrusted URL, so a
     * document naming a schema the caller did not paste is refused rather than resolved off the network. An
     * endpoint that fetched it would be a request forger for anyone who could reach it.
     *
     * <p>{@code SCHEMA_NOT_PERMITTED}, a refusal, and so {@code REJECTED}: this service will not supply that
     * schema, and the caller's fix is to paste it -- where a schema the world could not supply would leave the
     * document undetermined.
     */
    @Test
    void aSchemaThatWasNotSubmittedIsNeverFetched() throws Exception {
        ValidationResult result = resultOf(validate(PEOPLE, """
                !!import:"https://example.com/somewhere-else.tn"
                !employee { id: "f81d4fae-7dec-11d0-a765-00a0c91e6bf6" }"""));

        assertEquals(List.of(Diagnostic.Code.SCHEMA_NOT_PERMITTED),
                result.diagnostics().stream().map(TsonProblemDiagnostic::code).toList(),
                "ofMap holds only the submitted schema, so any other identity is a miss it refuses by "
                        + "contract -- nothing here goes to the network to find out");
        assertEquals(Outcome.REJECTED, result.outcome());
    }

    /**
     * <b>A 400 here is always about the envelope, never about the document under test.</b> That is what keeps
     * the two answerable apart: this body is not a {@code validation_request} at all, so there was no question
     * to answer.
     */
    @Test
    void aMalformedEnvelopeIsTheOneThingAnsweredFourHundred() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(base + "/validate"))
                        .header("Content-Type", "application/tson")
                        .POST(HttpRequest.BodyPublishers.ofString("!!import:\"" + ValidatorServer.VALIDATE_ID
                                + "\"\n!validation_request { data: 1  unexpected: 2 }", StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertEquals(400, response.statusCode(), response.body());
        assertTrue(response.body().contains("problem.tn"), response.body());
    }

    /** The page is served at the path its own description declares, and is not answered as TSON. */
    @Test
    void thePageIsServedAtTheRoot() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(base + "/")).header("Accept", "text/html").GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertEquals(200, response.statusCode());
        assertEquals("text/html; charset=utf-8",
                response.headers().firstValue("Content-Type").orElse(""));
        assertTrue(response.body().contains("<title>"), "expected the validator page");
    }

    /**
     * The demo's own schemas resolve from the running server, so the identity in a reply's {@code !!import}
     * is something a client can actually dereference -- the same loop every other demo here proves.
     */
    @Test
    void theEnvelopeIsPublishedAtItsOwnIdentityPath() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                        URI.create(base + "/2027/41/app/validate-1.tn")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertEquals(200, response.statusCode());
        assertTrue(response.body().startsWith("!!id:\"" + ValidatorServer.VALIDATE_ID + "\""), response.body());
    }

    /**
     * <b>The deployment descriptor is a decision, not a description, and this is where that shows.</b> The
     * demo's descriptor sets {@code token_policy: { level: SINGLE_SCRIPT  permitting: [] }}, so a value
     * mixing scripts is refused -- by this deployment, under a policy another one need not apply. Lower the
     * level to {@code UNRESTRICTED} and the same document conforms.
     */
    @Test
    void theDeploymentsTokenPolicyDecidesTheVerdict() throws Exception {
        // Latin "dmin" behind a Cyrillic first letter: the homograph the rule exists for.
        ValidationResult mixed = resultOf(validate(null, "{ display: \"\u0430dmin\" }"));

        assertEquals(Outcome.REJECTED, mixed.outcome());
        assertEquals(List.of(Diagnostic.Code.RESTRICTED_SCRIPT),
                mixed.diagnostics().stream().map(TsonProblemDiagnostic::code).toList());
        // The refusal carries its code and nothing about the policy: the level and the Unicode data version
        // are the processor's, stated once at /.well-known/tson-deployment rather than on each refusal.

        // Wholly Cyrillic is one script, so it is admitted -- the rule is about mixing, not about Cyrillic.
        assertEquals(Outcome.ACCEPTED,
                resultOf(validate(null, "{ display: \"\u0430\u0434\u043c\u0438\u043d\" }")).outcome());
    }

    /**
     * <b>The policy judges the document under test and not the envelope carrying it</b>, which a validator
     * forces: the request above puts that same mixed-script text in its own {@code data} field, so a token
     * policy applied to the envelope would refuse the one service that exists to give a verdict on such a
     * document. Text a service acts on and text it is asked about are different surfaces.
     *
     * <p>Asserted by the test above passing at all -- this one states the reason, and fails the day someone
     * applies the deployment to the service's own {@link io.ltr8.tson.Tson} as well as to the probe.
     */
    @Test
    void theEnvelopeIsNotJudgedByThePolicyItCarries() throws Exception {
        HttpResponse<String> response = validate(null, "{ display: \"\u0430dmin\" }");

        assertEquals(200, response.statusCode(),
                "the envelope carries the refused text and must still be read: " + response.body());
    }

    /**
     * <b>What a counterparty may see is a projection, never the descriptor.</b> The policies go out; the fetch
     * allow-list and the listener do not -- which origins a deployment trusts is nobody else's business.
     */
    @Test
    void theAcceptanceProfileIsPublishedAndDropsTheTrustConfiguration() throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                        URI.create(base + "/.well-known/tson-deployment")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        assertEquals(200, response.statusCode());
        assertEquals("application/tson", response.headers().firstValue("Content-Type").orElse(""));
        assertTrue(response.body().contains("SINGLE_SCRIPT"), response.body());
        // §9.1's limits go out for the same reason the policies do: a sender that reads the bound first
        // never writes past it, where a 413 tells it only after the fact.
        assertTrue(response.body().contains("max_depth"), response.body());
        // Self-describing, and the schema it names is published, so a client can check what it got.
        assertTrue(response.body().contains(TsonDeploymentSchema.ID), response.body());
        assertTrue(response.body().contains("!deployment.acceptance_profile"), response.body());
        assertFalse(response.body().contains("schema_hosts"), response.body());
        assertFalse(response.body().contains("listener"), response.body());
    }

    /**
     * <b>The warm-up reaches a type a library binds.</b> {@code deployment.acceptance_profile}, the well-known
     * route's response, binds through deployment.tn's library and appears in no map the application configures, so
     * only the form asking the server's own {@code Tson} finds it among what {@code start} warms.
     */
    @Test
    void theWarmUpReachesTheAcceptanceProfileALibraryBinds() {
        List<Class<?>> warmed = TsonRestSchema.describedBy(ValidatorServer.tson(), ValidatorServer.API_ID)
                .boundClasses();

        assertTrue(warmed.contains(TsonDeployment.AcceptanceProfile.class), () -> "" + warmed);
        assertTrue(warmed.contains(ValidationResult.class), () -> "" + warmed);
    }

    /**
     * The validator's description imports {@code rest.tn}, which imports {@code service.tn}, so a client resolving it
     * fetches both, and {@code problem.tn}, which every error body names: each is published at its own identity
     * path, though the server loads all three as libraries.
     */
    @Test
    void publishesBothServiceLayersAtTheirIdentityPaths() throws Exception {
        for (Map.Entry<String, String> layer : TsonRestSchema.publishedById().entrySet()) {
            HttpResponse<String> schema = client.send(HttpRequest.newBuilder(
                            URI.create(base + URI.create(layer.getKey()).getPath())).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, schema.statusCode(), layer.getKey());
            assertEquals(layer.getValue(), schema.body(), layer.getKey());
        }
        assertEquals(Set.of(TsonRestSchema.ID, TsonServiceSchema.ID, TsonProblemSchema.ID),
                TsonRestSchema.publishedById().keySet());
    }

    /** The descriptor governs the demo but is not itself served -- deployment.tn's rule 2. */
    @Test
    void theDescriptorIsNeverServed() throws Exception {
        HttpResponse<String> schema = client.send(HttpRequest.newBuilder(
                        URI.create(base + "/2027/41/io/ltr8/rest/deployment.tn")).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, schema.statusCode(), "the schema is published, so a profile can be validated");

        // And nothing anywhere serves an instance of it: the descriptor is not in the catalog under any path.
        assertFalse(schema.body().contains("validator-demo"),
                "the schema path served the descriptor rather than the schema");
    }

    /**
     * deployment.tn imports policy.tn, which is no standard library, so a client validating the profile fetches it too:
     * it is served at its identity path, as the policy library's own text.
     */
    @Test
    void policyTnIsServedBesideDeploymentTn() throws Exception {
        HttpResponse<String> schema = client.send(HttpRequest.newBuilder(
                        URI.create(base + URI.create(TsonPolicy.ID).getPath())).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, schema.statusCode());
        assertEquals(TsonPolicy.LIBRARY.text(), schema.body());
    }

    /** The identities the demo publishes are the ones its Java constants name. */
    @Test
    void identitiesMatchTheConstants() {
        assertTrue(ValidatorServer.VALIDATE.startsWith("!!id:\"" + ValidatorServer.VALIDATE_ID + "\""),
                ValidatorServer.VALIDATE.lines().findFirst().orElse(""));
        assertTrue(ValidatorServer.API.startsWith("!!id:\"" + ValidatorServer.API_ID + "\""),
                ValidatorServer.API.lines().findFirst().orElse(""));
    }
}
