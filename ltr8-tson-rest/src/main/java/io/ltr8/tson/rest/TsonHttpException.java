package io.ltr8.tson.rest;

import io.ltr8.tson.base.BindMismatchException;
import io.ltr8.tson.base.Diagnostic;
import io.ltr8.tson.base.LimitExceededException;
import io.ltr8.tson.base.ReadException;
import io.ltr8.tson.base.SchemaFetchException;
import io.ltr8.tson.base.SchemaRefusalException;
import io.ltr8.tson.base.SchemaValidationException;
import io.ltr8.tson.compiler.TsonDiagnostics;
import io.ltr8.tson.rest.schema.problem.TsonProblem;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A request that cannot be fulfilled, carrying the status it earns and the diagnostics that produced it. An
 * adapter catches this, writes {@link #problem()} as the body, and sets {@link #status()}.
 *
 * <p><b>This class is the whole status policy, in one place.</b> {@link #from} mirrors the classification
 * tson-java already makes -- and must not invent a second one -- and the factories beside it answer what a caller
 * finds before the library is reached:
 *
 * <ul>
 *   <li>a request schema header that does not parse, past a read limit, or naming no schema identity ({@link
 *       #malformedSchemaHeader}, {@link #headerLimitExceeded}, {@link #unusableSchemaReference});</li>
 *   <li>two statements of what governs a body that disagree ({@link #conflictingSchema});</li>
 *   <li>a message {@link TsonSchemaVersions} cannot route ({@link #noSchemaDeclared}, {@link
 *       #unsupportedSchemaVersion}, {@link #notASchemaIdentity}, {@link #conflictingSchema});</li>
 *   <li>a body this handler cannot read, or a client that accepts nothing it writes ({@link
 *       #unsupportedMediaType}, {@link #notAcceptable});</li>
 *   <li>a path a schema catalog publishes nothing at ({@link #noSuchSchema}), and a method a route does not
 *       answer ({@link #methodNotAllowed});</li>
 *   <li>a failure nothing classifies, which an adapter's boundary answers as {@link #internalError}.</li>
 * </ul>
 *
 * <p>A caller names what it found by the factory it calls, and the factory decides the status; an adapter calls
 * {@link #methodNotAllowed} and {@link #internalError} and decides none itself. Every value a request supplied is
 * echoed in a detail at most {@link #ECHOED} code points long, whatever its length on the wire. The public
 * constructors carry a status the caller states, which is what an application's own business error -- a 409 for
 * an order that already exists -- needs, since no library outcome produces one.
 *
 * <p>How {@link #from} answers each library exception:
 *
 * <table border="1">
 * <caption>Library exception to HTTP status</caption>
 * <tr><th>Upstream</th><th>Means</th><th>Status</th></tr>
 * <tr><td>{@link ReadException}</td><td>this document breaks its schema, unless its code says
 * otherwise</td><td>400</td></tr>
 * <tr><td>{@link SchemaRefusalException}</td><td>the schema it names has a name this deployment's §8.2 policy
 * refuses -- typed by the rule, as a collected refusal is</td><td>400</td></tr>
 * <tr><td>{@link SchemaValidationException}</td><td>the schema it names is wrong or unavailable</td><td>400</td></tr>
 * <tr><td>{@link UnsupportedOperationException}</td><td>the library hasn't implemented that yet</td><td>501</td></tr>
 * <tr><td>{@link IllegalStateException}</td><td>an internal invariant broke</td><td>500</td></tr>
 * <tr><td>{@link LimitExceededException}</td><td>a reference a body's {@code !!import} names past the length this
 * deployment reads one ([TSON-DATA] §9.1) -- answered as a collected {@code LIMIT_EXCEEDED} is; a request header's
 * own reference is {@link #headerLimitExceeded}'s 431</td><td>413</td></tr>
 * <tr><td>a base-syntax failure</td><td>the body doesn't lex, doesn't parse, or isn't data</td><td>400</td></tr>
 * <tr><td>{@link SchemaFetchException}</td><td>see below -- 400, 502 or 504 by code</td><td>4xx/5xx</td></tr>
 * </table>
 *
 * <p><b>A fetch failure splits by whose fault it is.</b> A document naming a schema this server will not load, or
 * one that does not exist, is the document's problem: 400. A permitted origin that is unreachable, oversized or
 * slow is this server's dependency failing while the request was perfectly good, which is what 502 and 504 are
 * for. Collapsing these into one status would either blame a client for an outage or hide an outage as a client
 * error -- and the retry advice differs: a 400 says fix the document, a 502 says try again.
 *
 * <p><b>That row is reached mostly at startup.</b> Every read through {@link TsonHttpCodec} collects, so a
 * fetch failure during a request is reported as one of the five {@code SCHEMA_*} codes rather than thrown --
 * leaving this branch to {@code preload} and {@code prepareToRead}, which do fail fast. Both channels answer
 * from {@link #fetchFailure}, this one mapping its {@code Reason} with {@link Diagnostic.Code#of} first, so the
 * agreement is a property of one table rather than something two tables are held to by test.
 *
 * <p><b>The last row cannot be written as a {@code catch} here.</b> A document that fails before any reader sees
 * a value throws rather than reporting, and two of the three exception types involved live in {@code
 * tson-compiler}'s unexported {@code lexer} package -- no caller in another module can name them. {@link
 * TsonDiagnostics#ofBaseSyntaxError} exists for exactly that reason: it classifies those three and rethrows anything
 * else, which is also what keeps an unexpected fault from being laundered into a false verdict about the request.
 *
 * <p><b>A gap must never be reported as a client error.</b> That is the load-bearing row. tson-java's
 * classification test is "a schema error's verdict doesn't change when this library improves; a gap's does", and
 * the CLI rides exit 1 against exit 70 on it. Answering 400 for a gap tells a client to fix a document that is
 * not wrong, and sends them round a retry loop that cannot terminate. 501 says what is true: the request was
 * fine and this server cannot do it yet.
 *
 * <p><b>Which is why the exception type is not enough, and the row above carries a caveat.</b> A read gap does
 * not travel as its own exception type: it is reported like any other problem, so it reaches a collecting
 * caller as a {@code NOT_IMPLEMENTED} diagnostic among the rest and a fail-fast one as a {@link
 * ReadException} carrying that same code. Both channels therefore hand this class a verdict and a gap in
 * one shape, and only {@link Diagnostic#code()} separates them -- so {@link #invalidDocument} asks the code,
 * and {@link #from} routes every {@code ReadException} through it rather than assuming a verdict. The
 * {@code UnsupportedOperationException} row is for the gaps raised outside a read.
 *
 * <p><b>A thrown limit is answered as a collected one, unless a request header carried it.</b> A reader reports
 * a §9.1 refusal as a {@code LIMIT_EXCEEDED} diagnostic; a caller parsing a reference outside a read catches the
 * {@link LimitExceededException} and hands it here. A reference a body's {@code !!import} names, peeked before the
 * read, is the body's, so {@link #from} shapes it with {@link Diagnostic#ofLimitExceeded} into the same {@link
 * #limitExceeded} the collected channel reaches: a 413. A member of a request header such as {@code TSON-Schema}
 * goes to {@link #headerLimitExceeded} instead, a 431 of the same type and code, since the field and not the
 * content went past the bound. A schema id an application hands {@link TsonSchemaVersions#codecFor} past the same
 * length is an id that endpoint does not serve, and goes to {@link #unsupportedSchemaVersion}. The caller says
 * where the reference came from, by the entry point it calls, and this class decides what that is worth.
 *
 * <p>Anything not in the table is not classified here at all -- {@link #from} rethrows it, so an unexpected fault
 * reaches the adapter's own handler with its stack trace intact rather than being laundered into a false verdict
 * about the request.
 *
 * <p><b>Every 500 this layer builds has one shape</b>: type {@code internal-error} under {@link #TYPES}, title
 * "Internal server error", an {@link #instance()} naming the occurrence, and no detail or diagnostics on the wire. A
 * bind mismatch, collected or thrown, an {@link IllegalStateException} through {@link #from}, and {@link
 * #internalError} all build it in one place, so a client cannot tell one server fault from another, and need not:
 * none is a client's to act on. What tells them apart is the detail, the diagnostics and the cause, which {@link
 * #problem()} withholds and the adapter boundary logs under {@link #logMessage}, a line carrying the same instance.
 * A client reports the instance it was sent, and an operator finds the cause by it; nothing about the cause reaches
 * the wire.
 *
 * <p><b>The instance accompanies a withheld account</b>, not a status or a builder. Every failure whose account
 * {@link #problem()} withholds carries one, minted by the constructor: every 5xx but 501, so a 500, a 502 or 504
 * whose message names the origin that failed, and an application's own server fault through a public constructor,
 * beside the type and title it states. A 501 discloses its account and carries none, as no 4xx does. One predicate
 * decides both the withholding and the minting, so a body cannot lose its account without gaining the id that leads
 * to it.
 */
public final class TsonHttpException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The document, or the request framing around it, is wrong. */
    public static final int BAD_REQUEST = 400;

    /** Nothing is published at the request's path. */
    public static final int NOT_FOUND = 404;

    /** The resource at the request's path does not answer its method. */
    public static final int METHOD_NOT_ALLOWED = 405;

    /** The request body is not TSON, or claims an encoding TSON documents are never in. */
    public static final int UNSUPPORTED_MEDIA_TYPE = 415;

    /** The client will not take an {@code application/tson} response. */
    public static final int NOT_ACCEPTABLE = 406;

    /**
     * The request body exceeded a bound this deployment reads within ([TSON-DATA] §9.1) -- with {@link
     * #REQUEST_HEADER_FIELDS_TOO_LARGE}, a status about what reading would <em>cost</em> rather than about what
     * the request says.
     */
    public static final int CONTENT_TOO_LARGE = 413;

    /**
     * A request header field exceeded a bound this deployment reads within ([TSON-DATA] §9.1), a schema reference
     * longer than this processor reads one (RFC 6585 §5): the field is what to shorten, not the content.
     */
    public static final int REQUEST_HEADER_FIELDS_TOO_LARGE = 431;

    /** A fault in this server or the library under it. */
    public static final int INTERNAL_SERVER_ERROR = 500;

    /** The request is well-formed and this implementation does not support it yet. */
    public static final int NOT_IMPLEMENTED = 501;

    /** A dependency of this server -- the origin holding a schema -- failed or answered with nonsense. */
    public static final int BAD_GATEWAY = 502;

    /** A dependency of this server did not answer in time. */
    public static final int GATEWAY_TIMEOUT = 504;

    /**
     * Where this project's problem-type identifiers live. They dereference to nothing; the point is that they
     * are stable and matchable where a title is prose.
     *
     * <p>Under {@code ltr8.io}, not {@code tson.io}: a problem type is a fact about this implementation's
     * behaviour, where a schema identity under {@code tson.io} is a fact about the format. The two hosts keep
     * that apart -- the specification's, and the implementation resource that stands beside it.
     */
    public static final String TYPES = "https://ltr8.io/2027/41/rest/problems/";

    /** RFC 9457's own default: no semantics beyond the status code. */
    public static final String ABOUT_BLANK = "about:blank";

    private final int status;
    private final String type;
    private final String title;
    private final transient List<Diagnostic> diagnostics;
    private final String instance;

    /**
     * A failure with no more specific type than its status code. Prefer the overload naming one: {@code type}
     * is what a client matches on, and defaulting it silently is how it never gets set.
     */
    public TsonHttpException(int status, String title, String detail, List<Diagnostic> diagnostics, Throwable cause) {
        this(status, ABOUT_BLANK, title, detail, diagnostics, cause);
    }

    /**
     * A failure of the class {@code type} names. A {@code status} whose account {@link #problem()} withholds, every
     * 5xx but 501, mints this occurrence's {@link #instance()} here, whoever builds it, so an application's own server
     * fault is found in the log as the layer's are.
     *
     * @param type a URI reference identifying the class of failure (RFC 9457 {@code type}) -- stable, unlike
     *             {@code title}, which is prose
     */
    public TsonHttpException(int status, String type, String title, String detail, List<Diagnostic> diagnostics,
                             Throwable cause) {
        super(detail == null || detail.isBlank() ? title : detail, cause);
        this.status = status;
        this.type = type;
        this.title = title;
        this.diagnostics = List.copyOf(diagnostics);
        this.instance = describesThisDeployment() ? "urn:uuid:" + UUID.randomUUID() : null;
    }

    /** The class of failure, as a URI reference. See {@link #TYPES}. */
    public String type() {
        return type;
    }

    /** The status this failure earns. */
    public int status() {
        return status;
    }

    /** A short, stable phrase for the class of failure -- not the per-occurrence detail, which is the message. */
    public String title() {
        return title;
    }

    /** Every diagnostic that produced this failure, empty for one that produced none. */
    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    /**
     * The identity of this one occurrence (RFC 9457 {@code instance}), a {@code urn:uuid:} minted afresh for every
     * failure whose account {@link #problem()} withholds -- every 5xx but 501, whichever factory or constructor built
     * it -- and absent wherever the account is disclosed, a 501 and every 4xx. The body carries it in place of the
     * account it withholds, and the boundary's log line carries it beside that account, so the id a client reports
     * leads an operator to the cause.
     */
    public Optional<String> instance() {
        return Optional.ofNullable(instance);
    }

    /**
     * The line an adapter boundary logs this failure under, the cause beside it: the status, what was being handled,
     * and the {@link #instance()} where there is one, as {@code 502 handling /orders, instance urn:uuid:…}.
     *
     * @param handling what the boundary was answering, as the request's path
     */
    public String logMessage(String handling) {
        return status + " handling " + handling + (instance == null ? "" : ", instance " + instance);
    }

    /**
     * <b>This failure as the body a client may see</b>, which is not always all of it. There is no unredacted
     * overload on purpose: an adapter that had a choice here is an adapter that can make the wrong one, and
     * this filter would then be three near-copies of one security decision. What a boundary logs it takes from
     * the exception itself, which keeps everything.
     *
     * <p><b>Redacted by content, not by status.</b> The thing being withheld is text that describes <em>this
     * deployment</em> -- a bound Java class, an internal host reached through {@code mapHost}, a path or a
     * query -- and a client is not the audience for any of it. Which failures those are is a property of what
     * the message says, so cutting on {@code >= 500} both over- and under-shoots: it drops a
     * {@code NOT_IMPLEMENTED} whose message upstream writes as a workaround for the author to read, while it
     * would keep every diagnostic on a 4xx that ever came to carry one.
     *
     * <p><b>The filter runs at two levels</b>, because a failure and the diagnostics under it can differ.
     * {@link #describesThisDeployment} asks whether this failure's own account is about the deployment -- a
     * 500 is our wiring and a 502/504 is our dependency, so both answer with status, type and title alone, and
     * the {@link #instance()} that stands in for the account -- and {@link #disclosable} then drops the individual
     * diagnostics that describe the deployment from whatever is left. Both are needed: a 501 outranks a fetch
     * failure, so a gap's diagnostics can carry a {@code SCHEMA_UNREACHABLE} naming a host beside the violations
     * that are the client's to fix.
     *
     * <p><b>A 501 is the case this exists for.</b> It says the request was fine and this server could not
     * check it, and it carries the violations the read did find, so the sender's next request need not be the
     * same one. A gap does not make the other problems untrue -- upstream states that it does not -- it only
     * means the list is incomplete, which is what the status and the detail say.
     */
    public TsonProblem problem() {
        TsonProblem body = describesThisDeployment()
                ? TsonProblem.of(type, status, title, null, List.of())
                : TsonProblem.of(type, status, title, getMessage(), disclosable(diagnostics));
        return instance == null ? body : body.at(instance);
    }

    /**
     * Whether this failure's own account is about this deployment rather than about the request.
     *
     * <p>A 500 is this server's wiring or a fault in it; a 502 or 504 is its dependency, and the message names
     * the host -- which under a {@code mapHost} is not even the identity the sender wrote. A 501 is the one
     * 5xx that is not: it describes a construct in the request body that this library cannot handle, and
     * saying which is the whole use a client has for it.
     *
     * <p>The same answer decides whether the constructor mints an {@link #instance()}, so the withheld account and
     * the id that leads to it cannot drift apart. It reads only {@code status}, which the constructor assigns first.
     */
    private boolean describesThisDeployment() {
        return status >= INTERNAL_SERVER_ERROR && status != NOT_IMPLEMENTED;
    }

    /**
     * The diagnostics a client may see: everything except those whose message describes this deployment rather
     * than the request.
     *
     * <p>{@code BIND_MISMATCH} names a bound Java class. {@code SCHEMA_UNREACHABLE} and {@code SCHEMA_TIMEOUT}
     * name the host that failed. The other two fetch codes are <em>not</em> on this list and are disclosed:
     * {@code SCHEMA_NOT_PERMITTED} and {@code SCHEMA_NOT_FOUND} are about a reference the sender wrote, which
     * is why they are 400s in the first place.
     *
     * <p><b>Not keyed on {@link Diagnostic.Code#verdict()}</b>, though it is the near-miss and reads like the
     * right answer. That asks whether the document was judged; this asks who the message is about, and the two
     * cut differently in both directions -- {@code SCHEMA_NOT_FOUND} is not a verdict and is disclosed,
     * {@code NOT_IMPLEMENTED} is not a verdict and is disclosed. Keying on it would withhold exactly the
     * messages a client acts on.
     *
     * <p>Applied at every status, not only above 500. It is a no-op below that -- a diagnostic on this
     * list forces a 5xx, so none can reach a 4xx body -- and it is written unconditionally so that stays true
     * by construction rather than by the ranking happening to hold.
     */
    private static List<Diagnostic> disclosable(List<Diagnostic> diagnostics) {
        return diagnostics.stream().filter(d -> switch (d.code()) {
            case BIND_MISMATCH, SCHEMA_UNREACHABLE, SCHEMA_TIMEOUT -> false;
            default -> true;
        }).toList();
    }

    /**
     * A document that read but did not validate -- the diagnostics say what was wrong with it.
     *
     * <p><b>Unless one of them is a library gap, in which case this is a 501 and not a 400.</b> A gap travels
     * as {@link Diagnostic.Code#NOT_IMPLEMENTED} in the same list as ordinary problems, so that one
     * unimplemented construct does not cost the author every other declaration's verdict. That puts a decision
     * here: a list this method is handed may be mixed.
     *
     * <p>A mixed list is a gap, deliberately, and this is the HTTP wearing of the rule the CLI rides its exit
     * codes on -- any {@code NOT_IMPLEMENTED} makes a run 70 rather than 1. The ordinary problems are real
     * and are still carried in the body, but something in the document went unchecked, so <em>"your request
     * was invalid"</em> is not a verdict this server is entitled to give. Telling a client 400 would have
     * them fix a request that may be perfectly good.
     *
     * <p><b>{@code BIND_MISMATCH} outranks both</b>, and is a 500. It is neither a verdict on the document
     * nor a gap in the library: a schema and the Java class bound to it disagree, which is this server's own
     * wiring and nothing the client can act on. It is checked first because it is the one an operator has to
     * fix, and the only one whose message names a server type -- which is why 5xx drops the body's detail.
     *
     * <p><b>The five {@code SCHEMA_*} fetch codes are the third kind that is not a verdict</b>, and the ones
     * whose status depends on <em>whose</em> doing it was: {@link #fetchFailure} splits them across 400, 502 and
     * 504, and {@link #from} answers a thrown fetch failure from that same table. Nobody would supply the
     * schema, so the body was never read against one and whether it would have passed is unknown -- but a
     * reference this deployment will not supply ({@code SCHEMA_NOT_PERMITTED}, {@code SCHEMA_TOO_LARGE}, both
     * refusals) or that names nothing ({@code SCHEMA_NOT_FOUND}) is the sender's to fix, where a host that timed
     * out is not. The three that are the sender's rank below a gap and above everything else the sender can act
     * on, as the {@code tson} CLI's 69 does; {@link #REFERENCE_CODES} orders them.
     *
     * <p><b>The origin's two rank last</b>: {@code SCHEMA_UNREACHABLE} (502) and {@code SCHEMA_TIMEOUT} (504)
     * answer only when they are all that is wrong, as the CLI's 75 does. A retry is advice only when nothing
     * else needs fixing -- every other fix ends in a resend, which retries the origin for free, while a bare
     * retry of a body holding anything else the sender must change reaches the same refusal. Beside such a
     * problem the answer is that problem's 4xx, the {@code detail} saying part of the body went unchecked. A
     * gap and a bind mismatch keep their place above everything: an operator must act first, and a server
     * fault answered 4xx would leave nothing to log.
     *
     * <p><b>A [TSON-DATA] §9.1 limit refusal is a 413</b>, ranked below the fetch codes and above a §8.2
     * refusal. Both are §8.1's fifth outcome -- this processor declined, and is no verdict -- but nothing past
     * the bound was read, where a refused name was found by a reader that finished the document and checked
     * the rest of it. {@link #limitExceeded} carries it out.
     *
     * <p><b>A [TSON-DATA] §8.2 refusal is a 400 of its own type</b>, one per code, ranked below those three
     * and above an ordinary violation. Like a limit it is no verdict -- {@link Diagnostic.Code#verdict()} is
     * false, and a processor configured otherwise may accept the same body. It is still the sender's to fix,
     * but the fix may be a rename, a character, or a look at what this deployment admits -- and the type is
     * what tells a client which. The body carries nothing about the policy itself, for the reason the
     * diagnostic carries no data version: the level and the version are the processor's, stated once at
     * {@code /.well-known/tson-deployment}, which is where the type's documentation sends a client. {@link
     * #policyRefusal} carries it out.
     */
    public static TsonHttpException invalidDocument(List<Diagnostic> diagnostics) {
        return invalidDocument(diagnostics, diagnostics.size() == 1 ? "the request body has 1 problem"
                : "the request body has " + diagnostics.size() + " problems", null);
    }

    /**
     * The rule itself, shared by both channels a diagnostic can arrive through: collected into a list, or
     * carried by a single {@link ReadException} on a fail-fast read. Asking the <em>code</em> is what lets
     * one rule serve both -- the exception type does not distinguish a gap from a verdict, because a read gap
     * travels as a {@code NOT_IMPLEMENTED} diagnostic whichever receiver is in use.
     *
     * @param detail what to say for the 400 case; the 500 and the 501 write their own
     * @param cause  the exception this came from, or {@code null} when the diagnostics were collected
     */
    private static TsonHttpException invalidDocument(List<Diagnostic> diagnostics, String detail, Throwable cause) {
        // This server's own wiring, and the most serious of the three for whoever runs it. Its message names
        // a server class, so the detail here exists to be logged: problem() drops both detail and diagnostics
        // from a 500's body, which is what keeps it off the wire.
        List<Diagnostic> mismatches = diagnostics.stream()
                .filter(d -> d.code() == Diagnostic.Code.BIND_MISMATCH).toList();
        if (!mismatches.isEmpty()) {
            return serverFault("a schema and the class bound to it disagree: " + mismatches.stream()
                    .map(Diagnostic::message).toList(), diagnostics, cause);
        }
        long gaps = diagnostics.stream().filter(d -> d.code() == Diagnostic.Code.NOT_IMPLEMENTED).count();
        if (gaps > 0) {
            return new TsonHttpException(NOT_IMPLEMENTED, TYPES + "not-implemented", "Not implemented",
                    "this server's TSON library has not implemented a construct the request body uses, so the "
                            + "body could not be checked" + (gaps == diagnostics.size() ? ""
                            : "; the other " + (diagnostics.size() - gaps) + " problem(s) reported are real"),
                    diagnostics, cause);
        }
        // A reference the sender must change, ranked below a gap on upstream's own precedent: its CLI ranks 70
        // over 69, because retrying reaches the gap again. REFERENCE_CODES is scanned in its own order rather
        // than in the document's, so a mixed failure's status does not depend on which reference came first.
        for (Diagnostic.Code code : REFERENCE_CODES) {
            List<Diagnostic> unusable = diagnostics.stream().filter(d -> d.code() == code).toList();
            if (!unusable.isEmpty()) {
                return fetchFailure(code, "the schema governing the request body could not be obtained, so the "
                        + "body was not checked: " + unusable.stream().map(Diagnostic::message).toList(),
                        diagnostics, cause);
            }
        }
        // Above a §8.2 refusal because nothing below the bound was read at all, where a refused name was found
        // by a reader that finished the document. Below the reference codes, whose fix comes first: nothing is
        // read against a schema until there is one.
        List<Diagnostic> overLimit = diagnostics.stream()
                .filter(d -> d.code() == Diagnostic.Code.LIMIT_EXCEEDED).toList();
        String unjudged = diagnostics.stream().anyMatch(d -> isOriginFailure(d.code()))
                ? "; part of the body went unchecked, a schema it names being unobtainable from here" : "";
        if (!overLimit.isEmpty()) {
            return limitExceeded(overLimit, diagnostics, unjudged, cause);
        }
        List<Diagnostic> refused = diagnostics.stream().filter(d -> d.code().isNameRefusal()).toList();
        if (!refused.isEmpty()) {
            return policyRefusal(refused, diagnostics, unjudged, cause);
        }
        // The origin's failures last, and only when they are all that is wrong: beside anything else the
        // sender must change, a 502 or 504 would advertise a retry that cannot succeed.
        if (diagnostics.stream().allMatch(d -> isOriginFailure(d.code()))) {
            for (Diagnostic.Code code : ORIGIN_CODES) {
                List<Diagnostic> unreached = diagnostics.stream().filter(d -> d.code() == code).toList();
                if (!unreached.isEmpty()) {
                    return fetchFailure(code, "the schema governing the request body could not be obtained, so "
                            + "the body was not checked: " + unreached.stream().map(Diagnostic::message).toList(),
                            diagnostics, cause);
                }
            }
        }
        return new TsonHttpException(BAD_REQUEST, TYPES + "invalid-document", "Invalid TSON document",
                detail + unjudged, diagnostics, cause);
    }

    /** The two fetch codes that are the origin's doing rather than the reference's, and so worth a retry. */
    private static boolean isOriginFailure(Diagnostic.Code code) {
        return code == Diagnostic.Code.SCHEMA_UNREACHABLE || code == Diagnostic.Code.SCHEMA_TIMEOUT;
    }

    /**
     * A body this deployment declined to read to the end, under [TSON-DATA] §9.1's limits policy.
     *
     * <p><b>413 rather than 400, and the difference is one a client can act on without reading the body.</b>
     * Every other 4xx here says something about what the document <em>means</em>; this one says only that
     * reading it would have cost more than this server spends, which is exactly RFC 9110 §15.5.14's subject --
     * content larger than the server is willing to process. Nesting depth is a dimension of larger, and the
     * diagnostic carries the pair a sender needs: the depth admitted against the depth reached.
     *
     * <p><b>Not a verdict, and still the sender's to fix</b>, which is the same shape {@code SCHEMA_TOO_LARGE}
     * has and the reason both are 4xx. {@link Diagnostic.Code#verdict()} reports it false and is right -- the
     * body went unchecked past the point it was stopped, so any problem beyond that point is unknown and the
     * detail says so. What it is not is a fault in this server: the bound is configuration, published in the
     * acceptance profile at {@code /.well-known/tson-deployment} so a sender can read it before writing rather
     * than after being refused.
     *
     * <p><b>The body's, never a header's.</b> A reference a request header names past the same bound is {@link
     * #headerLimitExceeded}'s 431, of this type and code: the same fix class, in a different part of the request.
     */
    private static TsonHttpException limitExceeded(List<Diagnostic> overLimit, List<Diagnostic> diagnostics,
                                                   String unjudged, Throwable cause) {
        return new TsonHttpException(CONTENT_TOO_LARGE, TYPES + "limit-exceeded", "Request body exceeds a read limit",
                "read within this deployment's limits policy, published at /.well-known/tson-deployment: "
                        + overLimit.stream().map(Diagnostic::message).toList()
                        + "; the body past that point was not read, so it may hold problems not reported here"
                        + unjudged, diagnostics, cause);
    }

    /**
     * A schema reference request header field {@code field} names, longer than this processor reads one under
     * [TSON-DATA] §9.1's limits policy.
     *
     * <p><b>431 rather than 413</b> (RFC 6585 §5): what went past the bound is a header field, so the field is
     * what a sender shortens, and a client can tell that from a body too large by the status alone. The type is
     * {@code limit-exceeded}, as for a body, since the code and the fix class are the same: a refusal under this
     * deployment's configuration, published at {@code /.well-known/tson-deployment}, and no verdict on the
     * reference. The detail names the field and says nothing of the body.
     *
     * <p>A header parser hands its refusal here rather than to {@link #from}, which cannot tell a header's
     * reference from a body's; the parser states where the reference came from, and this decides its status.
     *
     * @param field the request header field that named the reference, as {@link TsonSchemaHeader#NAME}
     * @param limit the refusal {@code SchemaReference.parse} threw for it
     */
    public static TsonHttpException headerLimitExceeded(String field, LimitExceededException limit) {
        Diagnostic overLimit = Diagnostic.ofLimitExceeded(limit);
        return new TsonHttpException(REQUEST_HEADER_FIELDS_TOO_LARGE, TYPES + "limit-exceeded",
                "Request header field exceeds a read limit", "the " + field + " header names a schema reference "
                        + "past this deployment's limits policy, published at /.well-known/tson-deployment: "
                        + overLimit.message(), List.of(overLimit), limit);
    }

    /**
     * A refusal under this deployment's §8.2 policy, typed by the rule that fired.
     *
     * <p>The type is the code's own name in the {@link #TYPES} namespace ({@code …/restricted-script}), so
     * a client matching on it matches on the same three-way split it would route on in the body. <b>The
     * first refusal found decides</b>, and unlike the fetch codes these are deliberately not ranked: two rules
     * firing on one document is possible, all three are the same status, and the fix differs by rule rather
     * than in severity -- so there is no ordering between them that is right in general, where among the fetch
     * codes there is one and {@link #REFERENCE_CODES} and {@link #ORIGIN_CODES} state it. A
     * mixed list -- a refusal beside ordinary violations -- takes the refusal's type, since it is the one class
     * where the fix may not be in the document, and says in {@code detail} that the rest are real.
     */
    private static TsonHttpException policyRefusal(List<Diagnostic> refused, List<Diagnostic> diagnostics,
                                                   String unjudged, Throwable cause) {
        Diagnostic.Code code = refused.getFirst().code();
        String detail = "refused under this deployment's name policy, published at /.well-known/tson-deployment: "
                + refused.stream().map(Diagnostic::message).toList()
                + (refused.size() == diagnostics.size() ? ""
                : "; the other " + (diagnostics.size() - refused.size()) + " problem(s) reported are real")
                + unjudged;
        return new TsonHttpException(BAD_REQUEST, TYPES + code.name().toLowerCase(Locale.ROOT).replace('_', '-'),
                refusalTitle(code), detail, diagnostics, cause);
    }

    private static String refusalTitle(Diagnostic.Code code) {
        return switch (code) {
            case CONFUSABLE_NAMES -> "Names refused as confusable";
            case RESTRICTED_CHARACTER -> "Name refused: character outside the identifier profile";
            case RESTRICTED_SCRIPT -> "Name refused under script policy";
            default -> throw new IllegalArgumentException(code + " is not a refusal");
        };
    }

    /**
     * The three fetch codes whose fix is the sender's -- a reference this deployment will not supply, one that
     * names nothing, one past the size cap -- in the order they are scanned. They share a status and a type,
     * so the order only decides whose messages the detail quotes; it is {@link Diagnostic.Code}'s.
     *
     * <p><b>The scan is in a fixed order, never a first-wins pick.</b> Taking whichever reason was reported
     * first would make the answer to a document naming two bad references depend on which one the reader
     * reached first.
     */
    private static final List<Diagnostic.Code> REFERENCE_CODES = List.of(
            Diagnostic.Code.SCHEMA_NOT_PERMITTED, Diagnostic.Code.SCHEMA_NOT_FOUND, Diagnostic.Code.SCHEMA_TOO_LARGE);

    /**
     * The origin's two, most permanent first: an origin answering with something that is not a document is
     * less likely to right itself than one that was merely slow. Answered only when nothing else is wrong.
     */
    private static final List<Diagnostic.Code> ORIGIN_CODES = List.of(
            Diagnostic.Code.SCHEMA_UNREACHABLE, Diagnostic.Code.SCHEMA_TIMEOUT);

    /**
     * A schema that could not be obtained, answered by <b>whose doing it was</b>.
     *
     * <p><b>This is the only fetch-failure status table.</b> Both channels route through it: a collected
     * diagnostic arrives with its code already, and {@link #from} maps a thrown {@link
     * SchemaFetchException}'s {@code Reason} with {@link Diagnostic.Code#of}. One failure reaches a
     * consumer two ways -- thrown at startup, collected on every read through the codec -- and a consumer
     * picking a status has to get the same answer from both. Two tables over one vocabulary are free to
     * drift, one failure answering 400 thrown and 502 collected.
     *
     * <p><b>The split is who must act.</b> A reference this deployment will not fetch, one nothing serves,
     * and one whose document exceeds the size a schema may be are all the document's own doing: it named
     * them, and it is the sender who can name something else, so all three are 400. An origin that was
     * unreachable or slow is this server's dependency failing while the request was perfectly good, which
     * is what 502 and 504 are for.
     *
     * <p><b>{@code SCHEMA_TOO_LARGE} is a 400 even though nothing was checked</b>, and it is the case that
     * shows the axis. {@link Diagnostic.Code#verdict()} reports all five as non-verdicts, correctly -- the
     * body went unread. But {@code verdict()} answers <em>was the document judged</em> and a status answers
     * <em>who must act</em>, and for a bad reference those differ. Retrying shrinks a schema no more than it
     * conjures a missing one, so the retry a 502 advertises would be false.
     */
    private static TsonHttpException fetchFailure(Diagnostic.Code code, String detail,
                                                  List<Diagnostic> diagnostics, Throwable cause) {
        return switch (code) {
            case SCHEMA_NOT_PERMITTED, SCHEMA_NOT_FOUND, SCHEMA_TOO_LARGE -> new TsonHttpException(BAD_REQUEST,
                    TYPES + "unusable-schema-reference", "Unusable schema reference", detail, diagnostics, cause);
            case SCHEMA_TIMEOUT -> new TsonHttpException(GATEWAY_TIMEOUT, TYPES + "schema-origin-timeout",
                    "Schema origin timed out", detail, diagnostics, cause);
            case SCHEMA_UNREACHABLE -> new TsonHttpException(BAD_GATEWAY, TYPES + "schema-origin-failed",
                    "Schema origin failed", detail, diagnostics, cause);
            default -> throw new IllegalArgumentException(code + " is not a fetch failure");
        };
    }

    /** The request body is not something this handler can read. */
    public static TsonHttpException unsupportedMediaType(String detail) {
        return new TsonHttpException(UNSUPPORTED_MEDIA_TYPE, TYPES + "unsupported-media-type",
                "Unsupported media type", detail, List.of(), null);
    }

    /** The client's {@code Accept} rules out the only representation this handler produces. */
    public static TsonHttpException notAcceptable(String detail) {
        return new TsonHttpException(NOT_ACCEPTABLE, TYPES + "not-acceptable", "Not acceptable", detail,
                List.of(), null);
    }

    /**
     * A message naming no schema, in a {@code TSON-Schema} header or an {@code !!import}, sent to an endpoint that
     * serves several versions of one and has no default: nothing says which version governs it, and the sender is
     * who can say. A 400 {@code no-schema-declared}.
     *
     * @param served the identities the endpoint serves, named in the detail
     */
    static TsonHttpException noSchemaDeclared(Set<String> served) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "no-schema-declared", "No schema declared",
                "this endpoint serves several schema versions, so a message must name the one that governs it -- in a "
                        + TsonSchemaHeader.NAME + " header or an !!import directive; it serves " + served, List.of(),
                null);
    }

    /**
     * References none of which is a version this endpoint serves. A 400 {@code unsupported-schema-version}: the
     * sender named a contract this endpoint does not hold, and naming one it does is the fix.
     *
     * <p>A reference longer than this processor reads one is answered here too when an application, not a request,
     * hands it over, since every version served was parsed within that limit when it was registered. The detail
     * echoes at most {@link #ECHOED} code points of each reference, since a reference may be as long as it likes.
     *
     * @param named  the references the message named, or the one the application asked for
     * @param served the identities the endpoint serves, named in the detail
     */
    static TsonHttpException unsupportedSchemaVersion(List<String> named, Set<String> served) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "unsupported-schema-version", "Unsupported schema version",
                "this endpoint does not serve " + quotedEchoes(named) + "; it serves " + served, List.of(), null);
    }

    /**
     * A reference to a versioned endpoint that is no schema identity, and so names no version. A 400 of {@link
     * #unsupportedSchemaVersion}'s type, echoing at most {@link #ECHOED} code points of {@code reference}.
     *
     * <p>The parser's own reason follows only for a reference within that bound, since its message quotes the
     * reference whole; past it the detail is the bounded echo alone, and the reason stays on {@code cause}.
     *
     * @param cause the refusal {@code SchemaReference.parse} threw for it
     */
    static TsonHttpException notASchemaIdentity(String reference, SchemaValidationException cause) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "unsupported-schema-version", "Unsupported schema version",
                notAnIdentityDetail(reference, cause), List.of(), cause);
    }

    /**
     * A message naming several versions an endpoint serves. A 400 {@code conflicting-schema}: two versions of one
     * schema cannot be read as one namespace, so at most one of them governs the message, and the sender is who
     * knows which.
     *
     * @param versions the registered identities of the versions the message named
     */
    static TsonHttpException conflictingSchema(List<String> versions) {
        return conflictingSchema("this message names " + TsonSchemaHeader.quoted(versions) + ", several versions this "
                + "endpoint serves; at most one of them governs it");
    }

    /**
     * Two statements of what governs a body that name different sets of schemas, compared as canonical identities.
     * A 400 {@code conflicting-schema}: at most one of them describes what the body is, so it is reported rather
     * than one chosen, which is [TSON-DATA] §2.2.1's rule for conflicting content hashes applied to the same shape
     * of problem. The detail echoes at most {@link #ECHOED} code points of each reference.
     *
     * @param claim   how the first set was stated, as {@code "the TSON-Schema header names"}
     * @param claimed the first set, as stated
     * @param other   how the second set was stated, as {@code "the body imports"}
     * @param others  the second set, as stated
     */
    static TsonHttpException conflictingSchema(String claim, List<String> claimed, String other, List<String> others) {
        return conflictingSchema(claim + " " + quotedEchoes(claimed) + " and " + other + " " + quotedEchoes(others)
                + "; at most one of them governs it");
    }

    private static TsonHttpException conflictingSchema(String detail) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "conflicting-schema", "Conflicting schema", detail,
                List.of(), null);
    }

    /**
     * A request schema header whose value is not the grammar its field takes. A 400 {@code malformed-schema-header},
     * echoing at most {@link #ECHOED} code points of {@code fieldValue}.
     *
     * @param field      the header field, as {@link TsonSchemaHeader#NAME} or {@link TsonAcceptSchemaHeader#NAME}
     * @param fieldValue the field value as received
     * @param expected   what the value is not, as {@code "a valid RFC 9651 sf-list"}
     * @param why        what is wrong with it; any part of the value it quotes is {@link #echoed} by the caller
     */
    static TsonHttpException malformedSchemaHeader(String field, String fieldValue, String expected, String why) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "malformed-schema-header", "Malformed " + field + " header",
                "the " + field + " header '" + echoed(fieldValue) + "' is not " + expected + ": " + why, List.of(),
                null);
    }

    /**
     * A reference a request header names that is no schema identity, and so governs nothing. A 400 {@code
     * unusable-schema-reference}, the type a reference this deployment will not supply has, since in both the
     * sender's fix is to name another. The detail echoes at most {@link #ECHOED} code points of {@code reference},
     * and the parser's own reason follows only within that bound, since its message quotes the reference whole.
     *
     * @param cause the refusal {@code SchemaReference.parse} threw for it
     */
    static TsonHttpException unusableSchemaReference(String reference, SchemaValidationException cause) {
        return new TsonHttpException(BAD_REQUEST, TYPES + "unusable-schema-reference", "Unusable schema reference",
                notAnIdentityDetail(reference, cause), List.of(), cause);
    }

    /**
     * A path under which a schema catalog publishes nothing. A 404 {@code no-such-schema}, echoing at most {@link
     * #ECHOED} code points of {@code path}.
     */
    static TsonHttpException noSuchSchema(String path) {
        return new TsonHttpException(NOT_FOUND, TYPES + "no-such-schema", "No such schema",
                "this server publishes no schema at '" + echoed(path) + "'", List.of(), null);
    }

    /**
     * A request whose method the route does not answer. A 405 {@code method-not-allowed}, echoing at most {@link
     * #ECHOED} code points of {@code method}. RFC 9110 §15.5.6 requires an {@code Allow} header beside it, which is
     * the adapter's to set, since only it holds the response: {@code String.join(", ", allowed)}.
     *
     * @param method  the request's method
     * @param allowed the methods the route answers, in the order the {@code Allow} header lists them
     */
    public static TsonHttpException methodNotAllowed(String method, List<String> allowed) {
        return new TsonHttpException(METHOD_NOT_ALLOWED, TYPES + "method-not-allowed", "Method not allowed",
                echoed(method) + " is not allowed here; try " + String.join(", ", allowed), List.of(), null);
    }

    /**
     * A failure {@link #from} declines to classify, or a checked exception a handler let escape: a fault in this
     * server, answered as every 500 is, type {@code internal-error}, title "Internal server error" and the fresh
     * {@link #instance()} every withheld account carries. It carries no detail, so its body is status, type, title
     * and instance alone, and {@code cause} is kept for the boundary's log, which names the same instance.
     */
    public static TsonHttpException internalError(Throwable cause) {
        return serverFault(null, List.of(), cause);
    }

    /**
     * The one 500 this class builds, whatever the fault: type {@code internal-error}, title "Internal server error",
     * and the {@link #instance()} minted for every withheld account. {@code detail} and {@code diagnostics} are for
     * the boundary's log; {@link #problem()} keeps both off the wire and writes the instance.
     */
    private static TsonHttpException serverFault(String detail, List<Diagnostic> diagnostics, Throwable cause) {
        return new TsonHttpException(INTERNAL_SERVER_ERROR, TYPES + "internal-error", "Internal server error",
                detail, diagnostics, cause);
    }

    /** {@link TsonSchemaHeader#quoted} over each reference {@link #echoed}. */
    private static String quotedEchoes(List<String> references) {
        return TsonSchemaHeader.quoted(references.stream().map(TsonHttpException::echoed).toList());
    }

    /**
     * {@code reference} as no schema identity: the bounded echo, and the parser's reason where the reference is
     * within the bound, since that message quotes it whole.
     */
    private static String notAnIdentityDetail(String reference, SchemaValidationException cause) {
        String echo = echoed(reference);
        return "'" + echo + "' is not a schema identity" + (echo.equals(reference) ? ": " + cause.getMessage() : "");
    }

    /** The most code points of a request-supplied value a detail echoes. */
    private static final int ECHOED = 200;

    /**
     * {@code value} whole, or its first {@link #ECHOED} code points and an ellipsis: how a detail quotes anything a
     * request supplied, a reference, a field value, a path or a method, since each may be as long as the sender
     * likes.
     */
    static String echoed(String value) {
        if (value.codePointCount(0, value.length()) <= ECHOED) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, ECHOED)) + "\u2026";
    }

    /**
     * Classifies an exception from the library into a status. See the class note for the table and for why the
     * gap row is the one that matters.
     *
     * @throws RuntimeException {@code e} itself, unclassified, when it is none of the kinds the table lists
     */
    public static TsonHttpException from(RuntimeException e) {
        return switch (e) {
            // Through Code.of into fetchFailure, so this channel and the collected one read one table
            // rather than two that agree by test.
            case SchemaFetchException fetch -> fetchFailure(Diagnostic.Code.of(fetch.reason()),
                    fetch.getMessage(), List.of(), fetch);
            // A misconfiguration of this server, not a fault in the request: the schema is fine and the class
            // is fine, and they have been pointed at each other by mistake. The client's document may be
            // perfectly valid, so 400 would send them to fix something that is not wrong -- and the message
            // names a server class, which is not a client's business. A 500 carries no detail for that reason.
            case BindMismatchException mismatch -> serverFault(null, List.of(), mismatch);
            // Not unconditionally a 400: a fail-fast read reports a library gap through this same type, with
            // the code as the only thing telling the two apart. Routing on it is what keeps the two channels
            // answering alike -- see invalidDocument.
            case ReadException read -> invalidDocument(List.of(read.diagnostic()), read.getMessage(), read);
            // A §9.1 refusal thrown outside a read, a reference a body's !!import names: shaped as the reader shapes
            // a collected one, so this status is decided where the collected one is. A request header's own
            // reference is headerLimitExceeded's, which its parser calls instead.
            case LimitExceededException limit -> {
                Diagnostic overLimit = Diagnostic.ofLimitExceeded(limit);
                yield limitExceeded(List.of(overLimit), List.of(overLimit), "", limit);
            }
            // Before its supertype, and not folded into it: §8.2 requires a refusal be told from a malformed schema,
            // and the collected channel types one by its rule, so the thrown channel must answer alike.
            case SchemaRefusalException refusal -> {
                Diagnostic refused = new Diagnostic(Optional.empty(), Optional.empty(), "", refusal.code(),
                        refusal.getMessage(), "", "", Optional.empty(), Optional.empty());
                yield policyRefusal(List.of(refused), List.of(refused), "", refusal);
            }
            case SchemaValidationException schema -> new TsonHttpException(BAD_REQUEST,
                    TYPES + "invalid-schema", "Invalid TSON schema", schema.getMessage(), List.of(), schema);
            case UnsupportedOperationException gap -> new TsonHttpException(NOT_IMPLEMENTED,
                    TYPES + "not-implemented", "Not implemented", gap.getMessage(), List.of(), gap);
            case IllegalStateException fault -> serverFault(fault.getMessage(), List.of(), fault);
            // Not a fallthrough: ofBaseSyntaxError classifies the three base-syntax failures and rethrows
            // anything else, so an unclassified fault still leaves here as itself.
            default -> {
                Diagnostic syntax = TsonDiagnostics.ofBaseSyntaxError(e);
                yield new TsonHttpException(BAD_REQUEST, TYPES + "malformed-document", "Malformed TSON document",
                        e.getMessage(), List.of(syntax), e);
            }
        };
    }
}
