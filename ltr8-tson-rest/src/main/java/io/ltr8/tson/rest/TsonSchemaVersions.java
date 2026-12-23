package io.ltr8.tson.rest;

import io.ltr8.tson.Tson;
import io.ltr8.tson.base.LimitExceededException;
import io.ltr8.tson.base.ProcessorConfig;
import io.ltr8.tson.base.SchemaReference;
import io.ltr8.tson.base.SchemaValidationException;
import io.ltr8.tson.base.source.SchemaAccess;
import io.ltr8.tson.base.source.SchemaSource;
import io.ltr8.tson.compiler.TsonDocumentPeek;
import io.ltr8.tson.service.TsonBindings;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Several versions of one schema served side by side, each with its own {@link TsonHttpCodec}, and a request
 * routed to the right one by the schema its document declares.
 *
 * <h2>Why a codec per version, and not one codec for all of them</h2>
 *
 * <p>Because a version is chosen by routing (below), and each codec reads and writes under its version alone. The
 * binder does not need it for a class per version: it is asked a type within the canonical identity of the schema
 * declaring it, so one context binds two versions' {@code order} to two classes ({@code TsonBindings.bySchema}). A
 * name-only map binds {@code order} to one class for both, and reading the other version is loud: <em>"the schema's
 * root type `order` binds to OrderV1, which is not assignable to the requested OrderV2"</em>. A context per version is
 * what one class serving both needs, since its {@code @Profile} is fixed when a context is built.
 *
 * <p>Tree-mode reads have no such problem -- no classes are involved, and one {@code Tson} happily holds every
 * version at once. This exists for the binding case.
 *
 * <h2>The reason routing is a safety feature, not a convenience</h2>
 *
 * <p><b>A codec built for v1 will read a v2 document and silently drop what its class has no component for.</b>
 * Given {@code order-2.tn} adding a {@code currency} field, a v1 codec that can reach that schema returns
 * {@code OrderV1[sku=A, quantity=1]} -- no error, and <em>no diagnostic even under a collecting receiver</em>.
 * The document was read correctly against its own schema; it is the bind to a class
 * with fewer components that discards the field. For an order, that is the wrong currency rather than a
 * rejected request.
 *
 * <p>So {@link #route} refuses a document whose schemas include no version this endpoint serves, one naming no
 * schema at all, and one naming two of its versions, rather than letting any of them fall through to a codec that
 * will quietly do the wrong thing. That refusal is the whole point.
 *
 * <h2>Two ways to model the Java side</h2>
 *
 * <ul>
 *   <li><b>A class per version</b> ({@code OrderV1}, {@code OrderV2}), switching on {@link Routed#schemaId()}.
 *       Explicit, and each class exactly matches its schema.</li>
 *   <li><b>One class across versions</b>, holding the union of every version's fields with a
 *       {@code @Profile}-annotated constructor per version, served by
 *       {@link Builder#version(String, String, SchemaSource, Map, String)}. Each constructor supplies the
 *       default for the field its own version does not carry, so the class is complete whichever document
 *       built it. This needs the profile: without one, strict binding refuses the class outright, because the
 *       union is a shape no version's schema declares.</li>
 * </ul>
 *
 * <p><b>A constructor is selected by profile, and by nothing else.</b> An unannotated second constructor is
 * invisible to binding -- the canonical one is always used, so a record with two shapes and no {@code @Profile}
 * binds through the wrong one or not at all. Naming the profile is what makes the choice, and it is matched by
 * equality against the context's own.
 *
 * <h2>A JSON body is routed by its header alone</h2>
 *
 * <p>A JSON body carries no directive, so its version comes from the {@code TSON-Schema} header ([TSON-JSON]
 * §3.4's out-of-band route, §3.5's carrier) or the default, and nothing is peeked: a peek is the TSON reader's
 * continuation of a header a JSON document does not have. {@link #route(InputStream, String, String)} takes the
 * {@code Content-Type} to know which it is, and {@link Routed#readObjectAs} reads whichever arrived, so a handler
 * switching on the version writes one read per version rather than one per version per encoding. Every
 * version's codec must admit JSON for a JSON body to be read -- {@link Builder#acceptingJson} -- and one that
 * does not answers 415, as it would unrouted.
 *
 * <h2>Major versions across separate servers</h2>
 *
 * <p>Nothing here requires one process. Routing by declared schema works the same whether the versions are
 * codecs in one server or hosts behind a proxy. A gateway that needs only the routing answer, without a codec,
 * calls {@code Tson.begin} directly and reads the header off the peek it hands back -- the body streaming on
 * from just past it, so a one-shot body survives being looked at. A helper returning the schema alone would be
 * wrong: it would leave the caller a body read to the end.
 */
public final class TsonSchemaVersions {

    /** The most code points of a caller's reference {@link #unknownSchema} echoes. */
    private static final int ECHOED = 200;

    private final Map<String, TsonHttpCodec> byIdentity;
    private final Map<String, String> declaredIds;
    private final Optional<String> defaultSchemaId;
    private final String preferredResponseId;

    private TsonSchemaVersions(Map<String, TsonHttpCodec> byIdentity, Map<String, String> declaredIds,
                               Optional<String> defaultSchemaId, String preferredResponseId) {
        this.byIdentity = Map.copyOf(byIdentity);
        this.declaredIds = Map.copyOf(declaredIds);
        this.defaultSchemaId = defaultSchemaId;
        this.preferredResponseId = preferredResponseId;
    }

    /**
     * The version to answer in, from the request's {@code TSON-Accept-Schema}.
     *
     * <p><b>Reading is governed by the document; writing is negotiated.</b> A request body names the schema
     * that governs it and {@link #route} obeys that. A <em>response</em> has no such anchor — a GET carries no
     * body at all — so the client asks for what it can read and the server picks from what it serves. That is
     * {@code Accept}/{@code Content-Type} at the schema layer, and it is why the request field is a different
     * one from {@link TsonSchemaHeader}.
     *
     * <p><b>Saying nothing is the ordinary case and gets the preferred version</b>, which is the newest
     * registered unless {@link Builder#preferredResponseVersion} says otherwise. So an existing client that
     * has never heard of this field keeps working, and a client that pins a version opts in.
     *
     * @param fieldValue the {@code TSON-Accept-Schema} header value, or {@code null}
     * @return the registered identity to answer in -- never a reference the client happened to spell
     * @throws TsonHttpException 400 if the field is malformed, 406 if this endpoint serves nothing the client
     *                           will accept
     */
    public String chooseResponseVersion(String fieldValue) {
        List<String> available = new ArrayList<>(declaredIds.values());
        return TsonAcceptSchemaHeader.choose(TsonAcceptSchemaHeader.parse(fieldValue), available,
                preferredResponseId).orElseThrow(() -> TsonHttpException.notAcceptable(
                        "this endpoint can answer in " + schemaIds() + ", and the "
                                + TsonAcceptSchemaHeader.NAME + " header accepts none of them"));
    }

    /** The version answered when a request expresses no preference. */
    public String preferredResponseVersion() {
        return preferredResponseId;
    }

    /**
     * A document routed to the codec for the version it declares, and the body that codec continues.
     *
     * <p>{@link #schemaId()} is this endpoint's <b>registered</b> identity for the matched version, not the
     * reference the document happened to spell. A client may write the same identity with a different scheme or
     * a {@code ?sha256=} pin (§2.2.1), and a caller switching on the version must not see that; the registered id
     * is the stable value to switch on.
     *
     * <p><b>A TSON body arrives as a peek, a JSON one as its stream.</b> {@link #readObjectAs} reads either, and is
     * the read to reach for; {@link #body()} is the peek, for a caller continuing a TSON body some other way.
     */
    public static final class Routed {

        private final String schemaId;
        private final List<String> schemas;
        private final TsonHttpCodec codec;
        private final TsonDocumentPeek peek;
        private final InputStream json;
        private final String contentType;

        private Routed(String schemaId, List<String> schemas, TsonHttpCodec codec, TsonDocumentPeek peek,
                       InputStream json, String contentType) {
            this.schemaId = schemaId;
            this.schemas = List.copyOf(schemas);
            this.codec = codec;
            this.peek = peek;
            this.json = json;
            this.contentType = contentType;
        }

        /** The registered identity of the version this was routed to. */
        public String schemaId() {
            return schemaId;
        }

        /**
         * The binding the body is read under: {@link #schemaId()} and every other schema the message named beside
         * it, one per canonical identity, the others spelt as the message spelt them. A message naming the version
         * alone, or none and taking the default, has the version alone.
         */
        public List<String> schemas() {
            return schemas;
        }

        /** The codec for that version. */
        public TsonHttpCodec codec() {
            return codec;
        }

        /** Whether the body is JSON, routed by its header and never peeked. */
        public boolean json() {
            return json != null;
        }

        /**
         * The TSON body as the peek {@link #route} opened -- the header read, the rest to follow.
         *
         * @throws IllegalStateException for a JSON body, which is never peeked -- read it with {@link #readObjectAs}
         */
        public TsonDocumentPeek body() {
            if (peek == null) {
                throw new IllegalStateException("a JSON body is never peeked -- read it with readObjectAs");
            }
            return peek;
        }

        /**
         * Reads the body into {@code targetClass} through this version's codec, whichever encoding it arrived in,
         * at {@code rootTypeName} under {@link #schemas()} -- a JSON body from its stream, a TSON one continuing
         * the peek. So a TSON body that named its schemas only in the header is still read under them, where
         * reading it by its own binding would read it schemaless.
         *
         * <p>A JSON body is read against {@link #schemaId()} alone: the JSON reader states one schema, so a header
         * naming others beside the version adds nothing to the namespace a JSON body is read in.
         *
         * @throws TsonHttpException 400 if the body is invalid, 415 if it is JSON and this version's codec does not
         *                           admit JSON
         */
        public <T> T readObjectAs(String rootTypeName, Class<T> targetClass) {
            if (json != null) {
                return codec.readObjectAs(json, contentType, schemaId, rootTypeName, targetClass);
            }
            return codec.readObjectAs(peek, contentType, schemas, rootTypeName, targetClass);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * A codec to open a request body's peek with, before the header says which version will read it.
     *
     * <p>Any of them will do, and that is a property of how they are built rather than a coincidence: every
     * version {@link Builder#version(String, String, SchemaSource, Map, String)} makes starts from
     * {@code ProcessorConfig.defaults()}, so they share one processor policy, and a peek is only refused by a
     * reader whose policy differs. A caller registering a codec of their own is held to the same by the read
     * that continues, which says so plainly rather than reading under the wrong policy.
     */
    private TsonHttpCodec peekWith() {
        return byIdentity.values().iterator().next();
    }

    /** The schema identities this serves, as declared. */
    public Set<String> schemaIds() {
        return Set.copyOf(declaredIds.values());
    }

    /**
     * The codec for {@code schemaId}, matched by canonical identity (§2.2.1 -- scheme and any {@code ?sha256=}
     * pin do not count).
     *
     * <p>A reference longer than this processor reads one is a schema this endpoint does not serve: every version
     * served was parsed within that limit when it was registered, so none is longer. It is answered as any other
     * unserved schema, with no body involved to be called unread.
     *
     * @throws TsonHttpException 400 {@code unsupported-schema-version} if this endpoint serves no such schema, a
     *                           reference longer than this processor reads one included; 400 of the same type if
     *                           {@code schemaId} is no schema identity
     */
    public TsonHttpCodec codecFor(String schemaId) {
        String identity;
        try {
            identity = SchemaReference.parse(schemaId).identity();
        } catch (LimitExceededException overlong) {
            throw unknownSchema(schemaId);
        } catch (SchemaValidationException notAnIdentity) {
            throw notAnIdentity(schemaId, notAnIdentity);
        }
        TsonHttpCodec codec = byIdentity.get(identity);
        if (codec == null) {
            throw unknownSchema(schemaId);
        }
        return codec;
    }

    /** {@link #route(InputStream, String)} for a message carrying no {@code TSON-Schema} header. */
    public Routed route(InputStream body) {
        return route(body, null, null);
    }

    /** {@link #route(InputStream, String, String)} for a TSON body, or one with no {@code Content-Type}. */
    public Routed route(InputStream body, String fieldValue) {
        return route(body, fieldValue, null);
    }

    /**
     * Routes {@code body} to the codec for the version that governs it -- the request stream read once, forwards.
     *
     * <p><b>A TSON body is peeked.</b> Its binding comes from the {@code TSON-Schema} header, its own {@code
     * !!import}s, or both -- and where both are present they must name the same set of schemas, which {@link
     * TsonSchemaHeader#resolve} enforces. A header cannot be trusted over a directive that contradicts it, so
     * verification costs the same read it always did; the header's value is to whatever routed the request
     * <em>here</em> -- a gateway that will not parse a body, and cannot parse a compressed one.
     *
     * <p><b>The version is the member of that binding this endpoint serves.</b> A binding is a set of schemas, of
     * which the version is one; the others are schemas the body also uses, and are not the version question. So
     * the binding must name exactly one served version: none is a 400 ({@code unsupported-schema-version}, or
     * {@code no-schema-declared} for a message naming no schema at all, where a configured default answers
     * instead), and two is a 400 {@code conflicting-schema}, since two versions of one schema cannot be read as
     * one namespace.
     *
     * <p><b>A JSON body is not peeked.</b> It carries no directive this reads, so the header is its only channel
     * and there is nothing to agree with; see the class note.
     *
     * @param body        the message body
     * @param fieldValue  the {@code TSON-Schema} header value, or {@code null}
     * @param contentType the {@code Content-Type} header value, or {@code null} -- which is read as TSON
     * @throws TsonHttpException 400 if nothing names a schema and no default is configured, if the header and the
     *                           body disagree, or if the binding names no version this endpoint serves, or two;
     *                           {@link TsonHttpException#headerLimitExceeded}'s 431 if the header names a reference
     *                           longer than this processor reads one, and what {@link TsonHttpException#from}
     *                           answers that limit if the body's own {@code !!import} does
     */
    public Routed route(InputStream body, String fieldValue, String contentType) {
        if (TsonMediaType.namesJson(contentType)) {
            List<String> named = TsonSchemaHeader.distinctMembers(fieldValue);
            String schemaId = servedVersion(named);
            return new Routed(schemaId, readUnder(named, schemaId), byIdentity.get(identityOf(schemaId)), null,
                    body, contentType);
        }
        // Any registered codec may open the peek: every version this builder makes shares one processor
        // policy, and a caller registering their own codec is held to the same by the read that continues.
        TsonSchemaHeader.Governing governing =
                TsonSchemaHeader.resolve(peekWith().begin(body), fieldValue);
        String schemaId = servedVersion(governing.schemas());
        return new Routed(schemaId, readUnder(governing.schemas(), schemaId), byIdentity.get(identityOf(schemaId)),
                governing.body(), null, contentType);
    }

    /**
     * The registered id of the one member of {@code named} this endpoint serves, else the default for a message
     * naming nothing, else the 400 that says which was wrong. The registered id, not what the message spelled --
     * see {@link Routed}'s own note.
     */
    private String servedVersion(List<String> named) {
        if (named.isEmpty()) {
            return defaultSchemaId.map(id -> declaredIds.get(identityOf(id))).orElseThrow(() -> new TsonHttpException(
                    TsonHttpException.BAD_REQUEST, TsonHttpException.TYPES + "no-schema-declared",
                    "No schema declared", "this endpoint serves several schema versions, so a message must name the "
                            + "one that governs it -- in a " + TsonSchemaHeader.NAME + " header or an !!import "
                            + "directive; it serves " + schemaIds(), List.of(), null));
        }
        List<String> served = named.stream().map(TsonSchemaVersions::identityOrNull)
                .filter(identity -> identity != null && byIdentity.containsKey(identity)).map(declaredIds::get)
                .toList();
        if (served.isEmpty()) {
            if (named.size() == 1) {
                identityOf(named.getFirst()); // a reference that is no identity says so
            }
            throw new TsonHttpException(TsonHttpException.BAD_REQUEST,
                    TsonHttpException.TYPES + "unsupported-schema-version", "Unsupported schema version",
                    "this endpoint does not serve " + TsonSchemaHeader.quoted(named) + "; it serves " + schemaIds(),
                    List.of(), null);
        }
        if (served.size() > 1) {
            throw new TsonHttpException(TsonHttpException.BAD_REQUEST,
                    TsonHttpException.TYPES + "conflicting-schema", "Conflicting schema",
                    "this message names " + TsonSchemaHeader.quoted(served) + ", several versions this endpoint "
                            + "serves; at most one of them governs it", List.of(), null);
        }
        return served.getFirst();
    }

    /**
     * What a routed body is read under: {@code named} with its served version written as the registered id, or
     * the version alone where the message named nothing and the default answered.
     */
    private static List<String> readUnder(List<String> named, String schemaId) {
        if (named.isEmpty()) {
            return List.of(schemaId);
        }
        String version = identityOf(schemaId);
        return named.stream().map(reference -> version.equals(identityOrNull(reference)) ? schemaId : reference)
                .toList();
    }

    /** Canonical identity, or {@code null} for a reference that is no identity -- which no version is. */
    private static String identityOrNull(String reference) {
        try {
            return SchemaReference.parse(reference).identity();
        } catch (SchemaValidationException | LimitExceededException notAnIdentity) {
            return null;
        }
    }

    /**
     * The 400 for a schema this endpoint does not serve. The detail echoes at most {@link #ECHOED} code points of
     * {@code schemaId}, since a caller's reference may be as long as it likes.
     */
    private TsonHttpException unknownSchema(String schemaId) {
        return new TsonHttpException(TsonHttpException.BAD_REQUEST,
                TsonHttpException.TYPES + "unsupported-schema-version", "Unsupported schema version",
                "this endpoint does not serve '" + echoed(schemaId) + "'; it serves " + schemaIds(), List.of(), null);
    }

    /** {@code reference} whole, or its first {@link #ECHOED} code points and an ellipsis. */
    private static String echoed(String reference) {
        if (reference.codePointCount(0, reference.length()) <= ECHOED) {
            return reference;
        }
        return reference.substring(0, reference.offsetByCodePoints(0, ECHOED)) + "\u2026";
    }

    private static TsonHttpException notAnIdentity(String schemaId, SchemaValidationException notAnIdentity) {
        return new TsonHttpException(TsonHttpException.BAD_REQUEST,
                TsonHttpException.TYPES + "unsupported-schema-version", "Unsupported schema version",
                "'" + schemaId + "' is not a schema identity: " + notAnIdentity.getMessage(), List.of(),
                notAnIdentity);
    }

    /**
     * Canonical identity, or a 400 -- a reference that is not a legal identity names no version. A reference
     * longer than this processor reads one is a refusal rather than a verdict, answered by {@link
     * TsonHttpException#from}.
     */
    private static String identityOf(String schemaId) {
        try {
            return SchemaReference.parse(schemaId).identity();
        } catch (LimitExceededException limit) {
            throw TsonHttpException.from(limit);
        } catch (SchemaValidationException notAnIdentity) {
            throw notAnIdentity(schemaId, notAnIdentity);
        }
    }

    /** Builds a {@link TsonSchemaVersions}. */
    public static final class Builder {

        private final Map<String, TsonHttpCodec> byIdentity = new LinkedHashMap<>();
        private final Map<String, String> declaredIds = new LinkedHashMap<>();
        private Optional<String> defaultSchemaId = Optional.empty();
        private Optional<String> preferredResponseId = Optional.empty();
        private boolean acceptingJson;

        private Builder() {
        }

        /**
         * Every version's codec admits and produces JSON -- {@link TsonHttpCodec#acceptingJson} applied at {@link
         * #build} to each one that does not already, so it holds whatever order the versions were declared in.
         * Off by default, for the reason that method gives.
         */
        public Builder acceptingJson() {
            this.acceptingJson = true;
            return this;
        }

        /**
         * Serves {@code schemaId} through {@code codec} -- for a caller that has already wired its own
         * {@code Tson}. Each version must have its own, for the reason in the class note.
         */
        public Builder version(String schemaId, TsonHttpCodec codec) {
            String identity = identityOf(schemaId);
            if (byIdentity.putIfAbsent(identity, codec) != null) {
                throw new IllegalArgumentException("'" + schemaId + "' is already served; two codecs for one "
                        + "canonical identity would make routing arbitrary");
            }
            declaredIds.put(identity, schemaId);
            return this;
        }

        /**
         * Serves {@code schemaText}, building the {@code Tson} and its own bind context from {@code bindings}
         * -- the per-version wiring, which {@code ProcessorConfig.bindings} reduced to one call.
         *
         * @param schemaId the schema's identity, as documents will name it
         * @param source   where this version's schema and its imports come from
         * @param bindings this version's schema type names to their Java classes
         */
        public Builder version(String schemaId, String schemaText, SchemaSource source,
                               Map<String, Class<?>> bindings) {
            return version(schemaId, schemaText, source, bindings, null);
        }

        /**
         * The same, under a <b>binding profile</b> -- which is what lets one Java class serve several
         * versions, with a constructor per version marked {@code @Profile}.
         *
         * <p>The profile is a label the caller chose and is matched by equality; nothing in the binder knows
         * what schema it stands for. Prefer a stable one ({@code "api-1"}) to a schema identity, because an
         * identity changes with the version and the annotation should not have to. A class with no
         * constructor for this profile falls back to its canonical (or {@code @Record}) one, which is how a
         * version whose shape is the class's own needs no annotation at all.
         *
         * <p><b>Selection does not replace the agreement check.</b> The profile picks a constructor and
         * strict binding then verifies that constructor against this version's schema, so a profile pointed
         * at the wrong version fails here rather than binding the other version's shape -- which is why
         * {@link TsonHttpCodec#prepareToRead} is called below and this is a startup failure.
         *
         * @param profile the binding profile for this version, or {@code null} for none
         */
        public Builder version(String schemaId, String schemaText, SchemaSource source,
                               Map<String, Class<?>> bindings, String profile) {
            Map<String, Class<?>> copy = Map.copyOf(bindings);
            Tson tson = Tson.of(ProcessorConfig.defaults()
                    .withSchemaAccess(SchemaAccess.of(source))
                    .withDataBindContext(TsonBindings.of(copy, profile)));
            tson.resolve(schemaText);
            TsonHttpCodec codec = new TsonHttpCodec(tson);
            copy.values().forEach(target -> codec.prepareToWrite(target));
            // Bind-mode compile now: a class that disagrees with the schema it is registered against is a
            // startup failure here, not a 500 on the first request that happens to read one.
            codec.prepareToRead(schemaId);
            return version(schemaId, codec);
        }

        /**
         * The version to assume for a message naming no schema, in a {@code TSON-Schema} header or an {@code
         * !!import}. A message naming schemas none of which is a version served here is refused, not defaulted.
         *
         * <p>Off by default, and worth leaving off. A document that names no version is one whose author has
         * not said which contract they are writing to, and picking for them is how a v2 client silently gets
         * v1 behaviour -- the failure this whole class exists to prevent. Configure it only where an older
         * unversioned client has to keep working.
         *
         * <p><b>Read a defaulted body with {@link Routed#readObjectAs}</b>, which states the version's schema. The
         * body names none, so reading it by its own binding reads it schemaless, and a schemaless read refuses its
         * root tag as outside the built-in vocabulary.
         */
        public Builder defaultVersion(String schemaId) {
            this.defaultSchemaId = Optional.of(schemaId);
            return this;
        }

        /**
         * The version to answer in when a request's {@code TSON-Accept-Schema} expresses no preference.
         *
         * <p>Defaults to the <b>last</b> {@link #version} registered, so declaring them oldest-first gets the
         * newest by default. Unlike {@link #defaultVersion}, this is not optional in effect: a response has to
         * be in some version, so there is always a choice to make and the only question is who makes it.
         */
        public Builder preferredResponseVersion(String schemaId) {
            this.preferredResponseId = Optional.of(schemaId);
            return this;
        }

        public TsonSchemaVersions build() {
            if (byIdentity.isEmpty()) {
                throw new IllegalStateException("no versions declared");
            }
            preferredResponseId.ifPresent(id -> {
                if (!byIdentity.containsKey(identityOf(id))) {
                    throw new IllegalArgumentException("the preferred response version '" + id + "' is not "
                            + "one of the versions served: " + declaredIds.values());
                }
            });
            defaultSchemaId.ifPresent(id -> {
                if (!byIdentity.containsKey(identityOf(id))) {
                    throw new IllegalArgumentException("the default version '" + id + "' is not one of the "
                            + "versions served: " + declaredIds.values());
                }
            });
            String preferred = preferredResponseId.map(id -> declaredIds.get(identityOf(id)))
                    .orElseGet(() -> List.copyOf(declaredIds.values()).getLast());
            Map<String, TsonHttpCodec> codecs = new LinkedHashMap<>(byIdentity);
            if (acceptingJson) {
                codecs.replaceAll((identity, codec) -> codec.admitsJson() ? codec : codec.acceptingJson());
            }
            return new TsonSchemaVersions(codecs, declaredIds, defaultSchemaId, preferred);
        }

        private static String identityOf(String schemaId) {
            try {
                return SchemaReference.parse(schemaId).identity();
            } catch (SchemaValidationException | LimitExceededException e) {
                throw new IllegalArgumentException("'" + schemaId + "' is not a schema identity: "
                        + e.getMessage(), e);
            }
        }
    }
}
