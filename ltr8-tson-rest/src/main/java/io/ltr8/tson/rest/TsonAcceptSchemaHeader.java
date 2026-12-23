package io.ltr8.tson.rest;

import io.ltr8.tson.base.LimitExceededException;
import io.ltr8.tson.base.SchemaReference;
import io.ltr8.tson.base.SchemaValidationException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The {@code TSON-Accept-Schema} request field: which schema versions a client will accept <b>back</b>.
 *
 * <h2>Why this is not {@code TSON-Schema}</h2>
 *
 * <p>{@link TsonSchemaHeader} says what the body of <em>this</em> message is — it is the schema layer's
 * {@code Content-Type}. This says what the client wants in the reply, so it is the schema layer's
 * {@code Accept}. HTTP keeps those in separate fields for a reason a single field cannot work around: one
 * message often asks both at once, a POST sending a v1 order and wanting a v2 confirmation being the ordinary
 * case.
 *
 * <p>Overloading {@code TSON-Schema} is tempting on a GET, where there is no body for it to describe and the
 * meaning would be unambiguous by vacuity. That gives a field whose meaning depends on the method, which is
 * worse than two fields and something HTTP field semantics avoid.
 *
 * <h2>The field</h2>
 *
 * <p>An RFC 9651 sf-list of sf-strings, each optionally carrying {@code ;q=} ([TSON-JSON] §3.5) — the same
 * shape and the same meaning as {@code Accept}'s quality values, because a client may understand several
 * versions and prefer one:
 *
 * <pre>{@code
 * TSON-Accept-Schema: "https://schemas.example.com/2027/41/app/order-2.tn",
 *                     "https://schemas.example.com/2027/41/app/order-1.tn";q=0.5
 * }</pre>
 *
 * <p><b>{@code q} is an RFC 9651 bare item</b>: an sf-integer or sf-decimal (§3.3.1, §3.3.2) between 0 and 1
 * inclusive, so {@code 0}, {@code 1}, {@code 0.5} and {@code 1.000}, never {@code .5}, {@code 1e0}, {@code +0.5},
 * {@code NaN} or {@code 0.12345}. A member's parameters are read as §4.2.3.2 reads them: each key is an RFC 9651
 * key (§3.1.2), each value a bare item, quoted strings included, and a later parameter overwrites an earlier one
 * of the same key. A parameter other than {@code q} carries nothing here. A field this cannot read is malformed,
 * never a preference read some other way.
 *
 * <p><b>Absence means the server chooses</b>, as {@code Accept}'s absence means "anything". That keeps every
 * existing client working and makes this additive: a client that says nothing gets whatever the server
 * prefers, which is normally its newest version. {@code q=0} explicitly refuses a version.
 *
 * <p>The reply names what was actually chosen in its own {@code TSON-Schema} and in the body's {@code !!import},
 * so a response stays self-describing without this field having a response form. When nothing acceptable can
 * be served, the answer is {@code 406}, mirroring {@code Accept}.
 *
 * <p>Matching is by <b>canonical identity</b> (§2.2.1), so a client may write the same version with a
 * different scheme or a {@code ?sha256=} pin and still be understood.
 */
public final class TsonAcceptSchemaHeader {

    /** The field name. Registered-style spelling, no {@code X-} (RFC 6648), matching {@code TSON-Schema}. */
    public static final String NAME = "TSON-Accept-Schema";

    /** One entry: a schema reference and the quality the client attached to it. */
    public record Acceptable(String schemaReference, double quality) {

        public Acceptable {
            if (quality < 0 || quality > 1) {
                throw new IllegalArgumentException("a quality value is between 0 and 1, not " + quality);
            }
        }
    }

    private TsonAcceptSchemaHeader() {
    }

    /** An RFC 9651 key (§3.1.2). */
    private static final Pattern KEY = Pattern.compile("[a-z*][a-z0-9_.*-]*");

    /** An sf-integer (§3.3.1) or sf-decimal (§3.3.2): what a quality value is spelt as. */
    private static final Pattern NUMBER = Pattern.compile("-?(?:[0-9]{1,15}|[0-9]{1,12}\\.[0-9]{1,3})");

    /**
     * Any other RFC 9651 bare item (§3.3): a String, Token, Byte Sequence, Boolean, Date or Display String -- what a
     * parameter this field does not use may hold.
     */
    private static final Pattern OTHER_BARE_ITEM = Pattern.compile(String.join("|",
            "\"(?:[\\x20\\x21\\x23-\\x5B\\x5D-\\x7E]|\\\\[\"\\\\])*\"",
            "[A-Za-z*][!#$%&'*+.^_`|~0-9A-Za-z:/-]*",
            ":[A-Za-z0-9+/=]*:",
            "\\?[01]",
            "@-?[0-9]{1,15}",
            "%\"(?:[\\x20\\x21\\x23\\x24\\x26-\\x7E]|%[0-9a-f]{2})*\""));

    /**
     * Parses the field, in the order written. A field sent on several lines is parsed as their join
     * ({@link TsonHttpCodec#fieldValue}).
     *
     * @return the versions it names, empty if the message carried no such header — which means "any"
     * @throws TsonHttpException 400 if the value is present but malformed
     */
    public static List<Acceptable> parse(String fieldValue) {
        if (fieldValue == null || TsonSchemaHeader.ows(fieldValue).isEmpty()) {
            return List.of();
        }
        Function<String, TsonHttpException> malformed = why -> malformed(fieldValue, why);
        List<Acceptable> parsed = new ArrayList<>();
        for (String member : TsonSchemaHeader.members(fieldValue, malformed)) {
            int end = TsonSchemaHeader.endOfString(member, malformed);
            String reference = TsonSchemaHeader.string(member.substring(0, end + 1), malformed);
            // Nothing stands between a String and its parameters (§4.2.3.2), so a space there ends the Item.
            String rest = member.substring(end + 1);
            parsed.add(new Acceptable(reference, quality(parameters(rest, malformed), malformed)));
        }
        return List.copyOf(parsed);
    }

    /**
     * Chooses from {@code available} the version this client most prefers, or empty if it will take none of
     * them — which is a 406, not a fallback.
     *
     * <p>An empty {@code acceptable} means the client said nothing, so {@code preferred} is used. Ties in
     * quality are broken by the order the client wrote them, which is what a client's own ordering is for.
     *
     * @param acceptable what the client will take, from {@link #parse}
     * @param available  the schema identities this endpoint can produce
     * @param preferred  what to serve when the client expressed no preference
     */
    public static Optional<String> choose(List<Acceptable> acceptable, List<String> available,
                                          String preferred) {
        if (acceptable.isEmpty()) {
            return Optional.of(preferred);
        }
        List<Acceptable> ranked = new ArrayList<>(acceptable);
        // Stable, so equal qualities keep the client's own order.
        ranked.sort(Comparator.comparingDouble(Acceptable::quality).reversed());
        for (Acceptable wanted : ranked) {
            if (wanted.quality() == 0) {
                continue;   // q=0 is a refusal, not a weak preference.
            }
            for (String candidate : available) {
                if (sameIdentity(wanted.schemaReference(), candidate)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    /** {@code references} as a field value, in the order given, each quoted as an sf-string. */
    public static String format(List<String> references) {
        return TsonSchemaHeader.format(references);
    }

    private static boolean sameIdentity(String wanted, String candidate) {
        try {
            return SchemaReference.parse(wanted).identity().equals(
                    SchemaReference.parse(candidate).identity());
        } catch (SchemaValidationException | LimitExceededException notAnIdentity) {
            // A reference that is not a legal identity names no version this server serves; it is simply not
            // a match. Refusing the whole header for one bad member would deny a client its other choices.
            return false;
        }
    }

    /**
     * A member's parameters, each key to its bare item as written, a later key overwriting an earlier one
     * (§4.2.3.2). A key with no {@code =} is the Boolean {@code ?1}.
     *
     * @param rest what follows the member's String, empty or opening with {@code ;}
     * @throws TsonHttpException from {@code malformed} for anything that is not a run of parameters
     */
    private static Map<String, String> parameters(String rest, Function<String, TsonHttpException> malformed) {
        Map<String, String> parameters = new HashMap<>();
        int i = 0;
        while (i < rest.length()) {
            if (rest.charAt(i) != ';') {
                throw malformed.apply("members are separated by commas");
            }
            i++;
            while (i < rest.length() && rest.charAt(i) == ' ') {
                i++;
            }
            int keyStart = i;
            while (i < rest.length() && rest.charAt(i) != '=' && rest.charAt(i) != ';') {
                i++;
            }
            String key = rest.substring(keyStart, i);
            if (!KEY.matcher(key).matches()) {
                throw malformed.apply("'" + key + "' is not an RFC 9651 parameter key");
            }
            String value = "?1";
            if (i < rest.length() && rest.charAt(i) == '=') {
                int valueStart = ++i;
                int quote = rest.startsWith("%\"", i) ? i + 1 : i;
                if (quote < rest.length() && rest.charAt(quote) == '"') {
                    // A quoted value may hold ';', so it ends at its closing quote, not at the next separator.
                    i = quote + TsonSchemaHeader.endOfString(rest.substring(quote), malformed) + 1;
                } else {
                    while (i < rest.length() && rest.charAt(i) != ';') {
                        i++;
                    }
                }
                value = rest.substring(valueStart, i);
                if (!NUMBER.matcher(value).matches() && !OTHER_BARE_ITEM.matcher(value).matches()) {
                    throw malformed.apply("'" + value + "' is not an RFC 9651 bare item");
                }
            }
            parameters.put(key, value);
        }
        return parameters;
    }

    /** The member's {@code q}, 1 where it carries none. */
    private static double quality(Map<String, String> parameters, Function<String, TsonHttpException> malformed) {
        String q = parameters.get("q");
        if (q == null) {
            return 1.0;
        }
        if (!NUMBER.matcher(q).matches()) {
            throw malformed.apply("'" + q + "' is not a quality value: an sf-integer or sf-decimal is expected");
        }
        double quality = Double.parseDouble(q) + 0.0;   // + 0.0 turns -0 into 0
        if (quality < 0 || quality > 1) {
            throw malformed.apply("a quality value is between 0 and 1, not " + q);
        }
        return quality;
    }

    private static TsonHttpException malformed(String fieldValue, String why) {
        return new TsonHttpException(TsonHttpException.BAD_REQUEST,
                TsonHttpException.TYPES + "malformed-schema-header", "Malformed " + NAME + " header",
                "the " + NAME + " header '" + fieldValue + "' is not a valid RFC 9651 sf-list: " + why,
                List.of(), null);
    }
}
