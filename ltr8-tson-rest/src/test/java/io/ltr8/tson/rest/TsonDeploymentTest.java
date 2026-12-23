package io.ltr8.tson.rest;

import io.ltr8.bind.DataBindException;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.compiler.TsonContentHash;
import io.ltr8.tson.base.policy.IdentifierPolicy;
import io.ltr8.tson.base.policy.LimitsPolicy;
import io.ltr8.tson.base.policy.ProcessorPolicy;
import io.ltr8.tson.base.policy.TokenPolicy;
import io.ltr8.tson.policy.TsonPolicy;
import io.ltr8.tson.policy.schema.Limits;
import io.ltr8.tson.policy.schema.Processor;
import io.ltr8.tson.rest.schema.deployment.TsonDeployment;
import io.ltr8.unicode.identifier.RestrictionLevel;
import io.ltr8.unicode.identifier.UnicodeVersion;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The deployment descriptor: what it reads, what it applies, and what it will not hand out. */
class TsonDeploymentTest {

    private static final String FULL = """
            !!import:"https://tson.io/2027/41/io/ltr8/rest/deployment.tn"
            !deployment.descriptor {
              name:     "production"
              listener: { host: "127.0.0.1"  port: 8080 }
              policy: {
                identifier_policy: { level: HIGHLY_RESTRICTIVE  per_segment: true  skeleton_distinctness: false
                                     permitting: [] }
                token_policy:      { level: MODERATELY_RESTRICTIVE  permitting: [["Latn" "cyrillic"]] }
                limits:            { max_depth: 32 }
              }
              schema_hosts: ["schemas.example.com"]
            }""";

    /** A descriptor whose policy is {@code policy}. */
    private static String withPolicy(String policy) {
        return """
                !!import:"https://tson.io/2027/41/io/ltr8/rest/deployment.tn"
                !deployment.descriptor { name: "n"  policy: %s }""".formatted(policy);
    }

    private static final String DEFAULT_IDENTIFIERS =
            "{ level: HIGHLY_RESTRICTIVE  per_segment: false  skeleton_distinctness: true  permitting: [] }";

    /**
     * {@link TsonDeploymentSchema#SHA256} is the packaged text's digest; an edit to {@code deployment.tn} says what to
     * write.
     */
    @Test
    void theDigestIsThePackagedText() {
        String actual = TsonContentHash.sha256(TsonDeploymentSchema.source().getBytes(StandardCharsets.UTF_8));
        assertEquals(actual, TsonDeploymentSchema.SHA256, () -> "deployment.tn's digest is " + actual
                + "; write it as TsonDeploymentSchema.SHA256");
    }

    /**
     * The library binds {@code deployment.tn}'s records; the {@code policy.tn} types a descriptor uses bind through
     * {@code policy.tn}'s own library, which {@link TsonDeploymentSchema#LIBRARIES} holds before it, being no standard
     * library.
     */
    @Test
    void theLibraryBindsTheDescriptorRecords() throws DataBindException {
        assertEquals(TsonDeploymentSchema.ID, TsonDeploymentSchema.LIBRARY.id());
        assertEquals(Map.of("deployment.descriptor", TsonDeployment.class, "deployment.listener",
                TsonDeployment.Listener.class, "deployment.acceptance_profile", TsonDeployment.AcceptanceProfile.class),
                TsonDeploymentSchema.LIBRARY.bound());
        assertEquals(List.of(TsonPolicy.LIBRARY, TsonDeploymentSchema.LIBRARY), TsonDeploymentSchema.LIBRARIES);
        assertEquals(Processor.class, TsonDeploymentSchema.tson().dataBindContext().nameBinder()
                .resolve("policy.processor"));
    }

    @Test
    void aDescriptorReadsAsWritten() {
        TsonDeployment deployment = TsonDeploymentSchema.read(FULL);

        assertEquals("production", deployment.name());
        assertEquals(8080, deployment.listener().orElseThrow().port().orElseThrow());
        assertEquals(List.of("schemas.example.com"), deployment.schemaHosts());
        Processor policy = deployment.policy().orElseThrow();
        assertEquals(RestrictionLevel.HIGHLY_RESTRICTIVE, policy.identifierPolicy().level());
        assertTrue(policy.identifierPolicy().perSegment());
        assertEquals(32, policy.limits().maxDepth());
    }

    /**
     * The unit, the look-alike switch, the script combinations and the limit all survive into the library's own
     * types, which is the point of carrying them.
     */
    @Test
    void everyPartReachesTheLibraryPolicy() {
        ProcessorPolicy policy = TsonDeploymentSchema.read(FULL).processorPolicy().orElseThrow();

        IdentifierPolicy identifiers = policy.identifierPolicy();
        assertTrue(identifiers.isPerSegment(), "per_segment should reach perSegment()");
        assertFalse(identifiers.appliesSkeletonDistinctness(), "an explicit false should switch the rule off");
        assertEquals(32, policy.limits().maxDepth());

        // `permitting` is the narrowest relaxation §8.2 offers: Cyrillic beside Latin, without dropping a
        // level and losing the rule everywhere else. A mixed Latin/Cyrillic name is refused at Moderately
        // Restrictive and admitted once that combination is named.
        TokenPolicy tokens = policy.tokenPolicy();
        assertTrue(tokens.violation("аdmin").isEmpty(),
                () -> "LATIN+CYRILLIC was permitted: " + tokens.violation("аdmin").orElse(""));
        assertTrue(TokenPolicy.moderatelyRestrictive().violation("аdmin").isPresent(),
                "and is refused without it, or this asserts nothing");
    }

    /**
     * <b>A stated policy is what runs, and what is published.</b> A descriptor's policy applied to a config and
     * read back from the processor is the same policy, its scripts named by their long alias and stamped with the
     * processor's data version, since {@code FULL} states none -- nothing the library defaults to was filled in or
     * moved. The one change is the cap: {@code FULL} leaves its numeric literal length at {@code policy.tn}'s default,
     * 4,096, past what this processor reads, so it runs and is published at {@link
     * LimitsPolicy#MOST_NUMERIC_LITERAL_LENGTH}.
     */
    @Test
    void aStatedPolicyIsAppliedAsWritten() {
        TsonDeployment deployment = TsonDeploymentSchema.read(FULL);
        Processor stated = deployment.policy().orElseThrow();
        ProcessorPolicy inForce = deployment.applyTo(ProcessorConfig.defaults()).processorPolicy();

        Limits limits = stated.limits();
        assertEquals(4096, limits.maxNumericLiteralLength(), "policy.tn's default, past the library's ceiling");
        Limits capped = new Limits(limits.maxDepth(),
                limits.maxTokenLength(), limits.maxTextLength(), LimitsPolicy.MOST_NUMERIC_LITERAL_LENGTH,
                limits.maxBinarySize(), limits.maxDocumentSize(), limits.maxElements(), limits.maxEntries(),
                limits.maxFields(), limits.maxAnnotations(), limits.maxValues(), limits.maxImportClosure(),
                limits.maxSchemaEntries(), limits.maxAliasChain(), limits.maxSupertypeChain(), limits.maxWaitDepth());
        assertEquals(new Processor(stated.identifierPolicy(), new io.ltr8.tson.policy.schema.TokenPolicy(
                stated.tokenPolicy().level(), List.of(List.of("Cyrillic", "Latin"))),
                ProcessorPolicy.defaults().unicodeDataVersion(), capped), Processor.from(inForce));
    }

    /** A descriptor whose policy states these {@code limits} beside the default policies. */
    private static String withLimits(String limits) {
        return withPolicy("""
                { identifier_policy: %s
                  token_policy: { level: UNRESTRICTED  permitting: [] }
                  limits: %s }""".formatted(DEFAULT_IDENTIFIERS, limits));
    }

    /**
     * <b>Every limit is a {@code policy.limit}, an {@code int64}, and reads whole.</b> A size the library holds
     * as a {@code long} reaches it unchanged, past {@link Integer#MAX_VALUE} as much as below it.
     */
    @Test
    void aSizeLimitPastIntRangeReachesTheLibraryUnchanged() {
        TsonDeployment deployment = TsonDeploymentSchema.read(withLimits("{ max_document_size: 3000000000 }"));

        assertEquals(3_000_000_000L, deployment.policy().orElseThrow().limits().maxDocumentSize());
        assertEquals(3_000_000_000L, deployment.processorPolicy().orElseThrow().limits().maxDocumentSize());
    }

    /**
     * <b>A count past what the library counts in is capped, as the library caps it.</b> {@code policy.limit}
     * admits 2<sup>63</sup>-1 and {@code LimitsPolicy} holds a count as an {@code int}, so a valid descriptor
     * stating a larger count reads, and runs at {@link Integer#MAX_VALUE}: the widest this processor counts it.
     */
    @Test
    void aCountLimitPastIntRangeIsCappedAtTheWidestTheLibraryCounts() {
        TsonDeployment deployment = TsonDeploymentSchema.read(withLimits("{ max_elements: 9223372036854775807 }"));

        assertEquals(Long.MAX_VALUE, deployment.policy().orElseThrow().limits().maxElements());
        assertEquals(Integer.MAX_VALUE, deployment.processorPolicy().orElseThrow().limits().maxElements());
    }

    /**
     * <b>A limit past what the library reads is capped at its ceiling, and published as the cap.</b> {@code
     * LimitsPolicy} refuses a numeric literal length past {@link LimitsPolicy#MOST_NUMERIC_LITERAL_LENGTH} and a
     * binary size past {@link LimitsPolicy#MOST_BINARY_SIZE}; a valid descriptor stating more reads as written, runs at
     * the ceiling, and its profile states the ceiling, the limit in force.
     */
    @Test
    void aLimitPastTheLibrarysCeilingIsCappedThereAndPublishedAsTheCap() {
        TsonDeployment deployment = TsonDeploymentSchema.read(
                withLimits("{ max_numeric_literal_length: 5000  max_binary_size: 9223372036854775807 }"));

        assertEquals(5000, deployment.policy().orElseThrow().limits().maxNumericLiteralLength());
        assertEquals(Long.MAX_VALUE, deployment.policy().orElseThrow().limits().maxBinarySize());
        LimitsPolicy inForce = deployment.processorPolicy().orElseThrow().limits();
        assertEquals(LimitsPolicy.MOST_NUMERIC_LITERAL_LENGTH, inForce.maxNumericLiteralLength());
        assertEquals(LimitsPolicy.MOST_BINARY_SIZE, inForce.maxBinarySize());
        Limits published = profileOf(deployment).policy().limits();
        assertEquals(LimitsPolicy.MOST_NUMERIC_LITERAL_LENGTH, published.maxNumericLiteralLength());
        assertEquals(LimitsPolicy.MOST_BINARY_SIZE, published.maxBinarySize());
    }

    /**
     * <b>{@code policy.tn}'s own default is past the ceiling too</b>: a descriptor leaving its numeric literal length
     * out states 4,096, which runs at {@link LimitsPolicy#MOST_NUMERIC_LITERAL_LENGTH} and is published so.
     */
    @Test
    void anOmittedNumericLiteralLengthTakesPolicyTnsDefaultAndIsCapped() {
        TsonDeployment deployment = TsonDeploymentSchema.read(withLimits("{ max_depth: 32 }"));

        assertEquals(4096, deployment.policy().orElseThrow().limits().maxNumericLiteralLength());
        assertEquals(LimitsPolicy.MOST_NUMERIC_LITERAL_LENGTH,
                deployment.processorPolicy().orElseThrow().limits().maxNumericLiteralLength());
        assertEquals(LimitsPolicy.MOST_NUMERIC_LITERAL_LENGTH,
                profileOf(deployment).policy().limits().maxNumericLiteralLength());
    }

    /** <b>A limit below 1 admits nothing</b>, and {@code policy.limit} refuses it where it is written. */
    @Test
    void aLimitBelowOneIsRefusedWhereItIsWritten() {
        List<Diagnostic> problems = TsonDeploymentSchema.tson().validate(withLimits("{ max_elements: 0 }"));

        assertEquals(List.of(Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION),
                problems.stream().map(Diagnostic::code).toList(), problems::toString);
    }

    /**
     * <b>A descriptor the schema refuses stops the read</b>, with the diagnostic {@code validate} reports, so no
     * record is built from a policy the schema does not admit.
     */
    @Test
    void aSchemaInvalidDescriptorStopsTheRead() {
        Diagnostic refused = assertThrows(ReadException.class,
                () -> TsonDeploymentSchema.read(withLimits("{ max_elements: 0 }"))).diagnostic();

        assertEquals(Diagnostic.Code.ATOM_CONSTRAINT_VIOLATION, refused.code(), refused::toString);
        assertEquals(Optional.of("/policy/limits/max_elements"), refused.path(), refused::toString);
    }

    /** A descriptor with this {@code schema_hosts} and, where given, this {@code listener.host}. */
    private static String withHosts(String hosts, String listenerHost) {
        return """
                !!import:"https://tson.io/2027/41/io/ltr8/rest/deployment.tn"
                !deployment.descriptor { name: "n"  %s schema_hosts: [%s] }""".formatted(
                listenerHost == null ? "" : "listener: { host: " + listenerHost + " }", hosts);
    }

    /**
     * <b>The fetch allow-list holds hosts, compared by net.tn's {@code host} equality.</b> A host name in either
     * label form, any ASCII case, or an address in any spelling, reads to one canonical text -- the U-label name,
     * the dotted-quad, RFC 5952 for IPv6 -- so the spelling an operator writes never decides what matches. A
     * {@code String} component binds that text.
     */
    @Test
    void theFetchAllowListReadsEachHostToItsCanonicalText() {
        assertEquals(List.of("example.com", "bücher.example", "bücher.example", "10.0.0.1", "::1", "::1"),
                List.of("\"Example.COM\"", "\"bücher.example\"", "\"xn--bcher-kva.example\"", "\"10.0.0.1\"",
                        "\"[::1]\"", "\"0:0:0:0:0:0:0:1\"").stream()
                        .map(host -> TsonDeploymentSchema.read(withHosts(host, null)).schemaHosts().getFirst()).toList());
    }

    /**
     * <b>It is a set, so one host twice is refused under any two spellings</b> -- which is the type's equality
     * at work, not the text's. An IPv4 address and its IPv4-mapped IPv6 form are two hosts, each family keeping
     * its own equality.
     */
    @Test
    void oneHostTwiceIsRefusedWhicheverSpellingsAreUsed() {
        for (String twice : List.of("\"bücher.example\" \"xn--bcher-kva.example\"", "\"Example.COM\" \"example.com\"",
                "\"::1\" \"[::1]\"", "\"::1\" \"0:0:0:0:0:0:0:1\"")) {
            List<Diagnostic> problems = TsonDeploymentSchema.tson().validate(withHosts(twice, null));
            assertEquals(1, problems.size(), () -> twice + ": " + problems);
            assertTrue(problems.getFirst().message().contains("unique"), problems::toString);
        }
        assertEquals(List.of("127.0.0.1", "::ffff:127.0.0.1"),
                TsonDeploymentSchema.read(withHosts("\"127.0.0.1\" \"::ffff:127.0.0.1\"", null)).schemaHosts());
    }

    /**
     * <b>What is not a host is refused when the descriptor is read, and the refusal names the fix</b> -- a port,
     * a URL, percent-encoding, a trailing dot, an uppercase letter beyond ASCII, a zone identifier. Each would
     * otherwise be an entry that matches nothing.
     */
    @Test
    void whatIsNotAHostIsRefusedWithItsFix() {
        for (String notAHost : List.of("example.com:443", "https://example.com", "b%C3%BCcher.example",
                "example.com.", "BÜCHER.example", "fe80::1%eth0")) {
            List<Diagnostic> problems = TsonDeploymentSchema.tson().validate(withHosts("\"" + notAHost + "\"", null));
            assertEquals(List.of(Diagnostic.Code.ATOM_FORM_INVALID), problems.stream().map(Diagnostic::code).toList(),
                    () -> notAHost + ": " + problems);
        }
        String uppercase = TsonDeploymentSchema.tson().validate(withHosts("\"BÜCHER.example\"", null)).getFirst()
                .message();
        assertTrue(uppercase.contains("write \"bücher.example\""), uppercase);
    }

    /**
     * <b>A listener's host is a name or an address, written untagged.</b> net.tn's {@code host} is one
     * string-class type, so the choice {@code ( hostname | ipv4 | ipv6 )} -- not disjoint under §5.4, and so
     * needing a tag on every value -- is not needed.
     */
    @Test
    void aListenerHostIsANameOrAnAddressUntagged() {
        assertEquals(List.of("localhost", "127.0.0.1", "::1"),
                List.of("localhost", "\"127.0.0.1\"", "\"[::1]\"").stream()
                        .map(host -> TsonDeploymentSchema.read(withHosts("", host)).listener().orElseThrow().host()
                                .orElseThrow()).toList());
    }

    /**
     * <b>An absent policy leaves the library's defaults alone rather than meaning "no policy".</b> The two
     * defaults point opposite ways for reasons §8.2 gives, so overwriting them with something permissive would
     * be a decision nobody made.
     */
    @Test
    void anAbsentPolicyIsNotAPermissiveOne() {
        TsonDeployment deployment = TsonDeploymentSchema.read("""
                !!import:"https://tson.io/2027/41/io/ltr8/rest/deployment.tn"
                !deployment.descriptor { name: "minimal" }""");

        assertTrue(deployment.processorPolicy().isEmpty());
        assertEquals(List.of(), deployment.schemaHosts(), "an omitted list is empty, not null");
        ProcessorConfig config = ProcessorConfig.defaults();
        assertEquals(config, deployment.applyTo(config));
    }

    /**
     * <b>A policy is stated whole or not at all.</b> A descriptor setting only the token policy is refused by
     * the schema: there is no partial override for the library's defaults to fill in, since a default is the
     * library's to move and the descriptor is what is meant to say what runs.
     */
    @Test
    void aPolicyStatesEveryPart() {
        List<Diagnostic> problems = TsonDeploymentSchema.tson().validate(
                withPolicy("{ token_policy: { level: SINGLE_SCRIPT  permitting: [] } }"));

        assertEquals(List.of(Diagnostic.Code.FIELD_REQUIRED, Diagnostic.Code.FIELD_REQUIRED),
                problems.stream().map(Diagnostic::code).toList(),
                () -> "expected identifier_policy and limits to be required, got " + problems);
    }

    /**
     * <b>A token policy cannot be given a unit.</b> A value has no segments — {@code _} and {@code -} separate
     * a name's words and are ordinary characters in a value, so segmenting one would admit UTS #39's own
     * {@code Toys-Я-Us} — and {@code policy.tn}'s {@code token_policy} has no {@code per_segment} to write.
     */
    @Test
    void aTokenPolicyCannotBeGivenAUnit() {
        List<Diagnostic> problems = TsonDeploymentSchema.tson().validate(withPolicy("""
                { identifier_policy: %s
                  token_policy: { level: HIGHLY_RESTRICTIVE  per_segment: true  permitting: [] }
                  limits: { max_depth: 64 } }""".formatted(DEFAULT_IDENTIFIERS)));

        assertEquals(List.of(Diagnostic.Code.UNRECOGNIZED_FIELD),
                problems.stream().map(Diagnostic::code).toList(),
                () -> "expected the unit to be refused, got " + problems);
    }

    /**
     * <b>A stated data version is forced, and one this processor holds no tables for stops the read.</b> {@link
     * Processor#toPolicy()} judges the policy by the Unicode version it names, so a descriptor naming one this
     * processor carries runs under that version's tables and its profile states it; one it does not carry would
     * describe a processor that does not exist, so the read stops.
     */
    @Test
    void aStatedDataVersionIsForcedAndAnUnheldOneStopsTheRead() {
        String policy = """
                { identifier_policy: %s
                  token_policy: { level: UNRESTRICTED  permitting: [] }
                  unicode_data_version: "%s"
                  limits: { max_depth: 64 } }""";

        RuntimeException stopped = assertThrows(RuntimeException.class, () -> TsonDeploymentSchema.read(
                withPolicy(policy.formatted(DEFAULT_IDENTIFIERS, "1.1"))));
        Diagnostic unheld = refusalOf(stopped);
        assertTrue(unheld.actual().contains("'1.1'"), unheld::toString);

        String other = Arrays.stream(UnicodeVersion.values()).map(UnicodeVersion::toString)
                .filter(version -> !version.equals(ProcessorPolicy.defaults().unicodeDataVersion())).findFirst()
                .orElseThrow();
        TsonDeployment deployment = TsonDeploymentSchema.read(withPolicy(policy.formatted(DEFAULT_IDENTIFIERS, other)));
        assertEquals(other, deployment.processorPolicy().orElseThrow().unicodeDataVersion());
        assertEquals(other, profileOf(deployment).policy().unicodeDataVersion());
    }

    /**
     * <b>The profile is derived, and drops what a counterparty has no business seeing.</b> Which origins a
     * deployment will fetch schemas from is internal topology; publishing it would hand an attacker the
     * allow-list to aim at.
     */
    @Test
    void theProfileCarriesThePolicyAndNotTheTrustConfiguration() {
        TsonDeployment.AcceptanceProfile profile = profileOf(TsonDeploymentSchema.read(FULL));

        assertEquals("production", profile.name());
        assertEquals(RestrictionLevel.MODERATELY_RESTRICTIVE, profile.policy().tokenPolicy().level());

        // Nothing about what this deployment trusts, and nothing about where it listens.
        String written = TsonDeploymentSchema.tson().objectWriter()
                .describing(TsonDeploymentSchema.ID, "deployment.acceptance_profile").toTson(profile);
        assertFalse(written.contains("schemas.example.com"), written);
        assertFalse(written.contains("127.0.0.1"), written);
        assertFalse(written.contains("8080"), written);
    }

    /** The profile of a processor configured from the library's defaults with {@code deployment} applied. */
    private static TsonDeployment.AcceptanceProfile profileOf(TsonDeployment deployment) {
        return deployment.profile(deployment.applyTo(ProcessorConfig.defaults()).processorPolicy());
    }

    /**
     * <b>A descriptor stating no policy still publishes one</b>: the library's defaults, since the profile is
     * what is enforced rather than what the descriptor said, and a client needs no library's defaults to know
     * what applies.
     */
    @Test
    void aDescriptorWithNoPolicyPublishesTheDefaults() {
        Processor policy = profileOf(TsonDeploymentSchema.read("""
                !!import:"https://tson.io/2027/41/io/ltr8/rest/deployment.tn"
                !deployment.descriptor { name: "minimal" }""")).policy();

        assertEquals(Processor.from(ProcessorPolicy.defaults()), policy);
        assertEquals(RestrictionLevel.HIGHLY_RESTRICTIVE, policy.identifierPolicy().level());
        assertEquals(RestrictionLevel.UNRESTRICTED, policy.tokenPolicy().level());
        assertEquals(64, policy.limits().maxDepth());
    }

    /**
     * <b>The profile is {@code policy.tn}'s {@code policy.processor}</b>, the shape {@code tson policy} and the CLI's
     * report state one in, so a client reads one format. Written and read back against the published schema,
     * which imports the bundled one: a field this project names differently would not validate.
     */
    @Test
    void theProfileIsWrittenInPolicyTnsShape() {
        String written = TsonDeploymentSchema.tson().objectWriter()
                .describing(TsonDeploymentSchema.ID, "deployment.acceptance_profile")
                .toTson(profileOf(TsonDeploymentSchema.read(FULL)));

        assertEquals(List.of(), TsonDeploymentSchema.tson().validate(written), written);
        assertTrue(written.contains("!deployment.acceptance_profile"), written);
        assertTrue(written.contains("identifier_policy") && written.contains("token_policy"), written);
    }

    /**
     * <b>The profile states the data version, read from the library rather than copied.</b> §8.3 marks all
     * three of §8.2's rules unstable across Unicode releases, so two conforming processors may legitimately
     * disagree about one name and the version is what explains it. A refusal does not name it; the profile
     * states it once, for a client that would rather know before it sends than after it is refused.
     */
    @Test
    void theProfileStatesTheUnicodeDataVersion() {
        assertEquals(ProcessorPolicy.defaults().unicodeDataVersion(),
                profileOf(TsonDeploymentSchema.read(FULL)).policy().unicodeDataVersion());
        assertFalse(ProcessorPolicy.defaults().unicodeDataVersion().isBlank());
    }

    /**
     * <b>Script names are canonicalised against the authoritative table, not by the schema.</b> [UAX #24]
     * gives every script a long alias and an ISO 15924 short alias, matched case-insensitively, so {@code
     * Latn} and {@code cyrillic} name the same two scripts as {@code Latin} and {@code Cyrillic}. The descriptor's
     * record holds them as written; the policy in force, and so the profile, holds each combination by long alias
     * and sorted -- so two descriptors naming one set publish alike, and look like the CLI's report of it.
     */
    @Test
    void scriptNamesAreCanonicalisedWhicheverAliasIsWritten() {
        TsonDeployment deployment = TsonDeploymentSchema.read(FULL);

        assertEquals(List.of(List.of("Latn", "cyrillic")),
                deployment.policy().orElseThrow().tokenPolicy().permitting());
        assertEquals(List.of(List.of("Cyrillic", "Latin")),
                profileOf(deployment).policy().tokenPolicy().permitting());
    }

    /**
     * A typo in a security setting stops the read, rather than being carried as a policy quietly missing a
     * script -- {@code policy.tn} types a script name as {@code text}, so only the authoritative table can
     * refuse {@code Cyrrilic}, or a {@code 42}, which a {@code text} position admits.
     */
    @Test
    void anUnknownScriptNameStopsTheRead() {
        for (String name : List.of("\"Cyrrilic\"", "42")) {
            RuntimeException stopped = assertThrows(RuntimeException.class, () -> TsonDeploymentSchema.read(
                    withPolicy("""
                    { identifier_policy: %s
                      token_policy: { level: SINGLE_SCRIPT  permitting: [[%s]] }
                      limits: { max_depth: 64 } }""".formatted(DEFAULT_IDENTIFIERS, name))));

            Diagnostic unknown = refusalOf(stopped);
            assertTrue(unknown.actual().contains("'" + name.replace("\"", "") + "'"), unknown::toString);
        }
    }

    /**
     * The diagnostic {@code stopped} carries, held to be the policy record's own {@link IllegalArgumentException}: a
     * value {@code policy.tn} admits and its tables do not hold. The read reports the constructor's exception as a
     * {@code BIND_MISMATCH} whose message names it and whose {@code actual} is its message, and carries no cause, so
     * the diagnostic is where the exception's type and message are.
     */
    private static Diagnostic refusalOf(RuntimeException stopped) {
        Diagnostic refused = assertInstanceOf(ReadException.class, stopped).diagnostic();
        assertEquals(Diagnostic.Code.BIND_MISMATCH, refused.code(), refused::toString);
        assertTrue(refused.message().contains(IllegalArgumentException.class.getName() + ": " + refused.actual()),
                refused::toString);
        return refused;
    }
}
