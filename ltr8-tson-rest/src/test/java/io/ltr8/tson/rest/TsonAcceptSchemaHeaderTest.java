package io.ltr8.tson.rest;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link TsonAcceptSchemaHeader#parse} as an RFC 9651 List: {@code q} a bare item, parameters read as §4.2.3.2
 * reads them, and the whitespace around a member SP and HTAB only. What a parsed field chooses is
 * {@code TsonSchemaVersionsTest}'s.
 */
class TsonAcceptSchemaHeaderTest {

    private static final String V1 = "https://schemas.example.com/2027/41/app/order-1.tn";
    private static final String V2 = "https://schemas.example.com/2027/41/app/order-2.tn";

    private static String member(String reference, String parameters) {
        return TsonSchemaHeader.format(reference) + parameters;
    }

    private static double quality(String parameters) {
        return TsonAcceptSchemaHeader.parse(member(V1, parameters)).getFirst().quality();
    }

    private static void assertMalformed(String field) {
        TsonHttpException refused = assertThrows(TsonHttpException.class, () -> TsonAcceptSchemaHeader.parse(field),
                field);
        assertEquals(TsonHttpException.BAD_REQUEST, refused.status(), field);
        assertEquals(TsonHttpException.TYPES + "malformed-schema-header", refused.problem().type().orElseThrow(),
                field);
    }

    /** An sf-integer or sf-decimal between 0 and 1 inclusive, and 1 where the member carries no {@code q}. */
    @Test
    void readsAQualityAsAnIntegerOrDecimal() {
        assertEquals(1.0, quality(""));
        assertEquals(1.0, quality(";q=1"));
        assertEquals(0.0, quality(";q=0"));
        assertEquals(0.5, quality(";q=0.5"));
        assertEquals(1.0, quality(";q=1.000"));
        assertEquals(0.125, quality(";q=0.125"));
        assertEquals(0.0, quality(";q=-0"));
    }

    /** Anything {@code Double.parseDouble} would take but §3.3.1 and §3.3.2 do not, or outside 0 to 1, is malformed. */
    @Test
    void refusesAQualityThatIsNoIntegerOrDecimalBetweenZeroAndOne() {
        for (String bad : new String[] {"NaN", ".5", "1e0", "+0.5", "0.12345", "Infinity", "0.", "1.0001", "2",
                "-0.5", "1.001", "\"0.5\"", "?1", "high", ""}) {
            assertMalformed(member(V1, ";q=" + bad));
        }
        assertMalformed(member(V1, ";q"));
    }

    /** §4.2.3.2: a later parameter of the same key overwrites the earlier one. */
    @Test
    void aRepeatedQualityKeepsTheLast() {
        assertEquals(0.7, quality(";q=0;q=0.7"));
        assertEquals(0.0, quality(";q=0.7;q=0"));
        assertEquals(0.3, quality(";q=0.9; v=1;q=0.3"));
    }

    /** A quoted parameter value is a String and may hold {@code ;} and {@code =}, which separate nothing inside it. */
    @Test
    void aQuotedParameterValueMayHoldASeparator() {
        assertEquals(0.4, quality(";note=\"a;q=1\";q=0.4"));
        assertEquals(1.0, quality(";note=\"a;q=0\""));
        assertEquals(List.of(new TsonAcceptSchemaHeader.Acceptable(V1, 0.2),
                        new TsonAcceptSchemaHeader.Acceptable(V2, 1.0)),
                TsonAcceptSchemaHeader.parse(member(V1, ";note=\"x, y\";q=0.2") + ", " + member(V2, "")));
    }

    /** Every other bare item is read, and carries nothing here. */
    @Test
    void anotherParameterOfAnyBareItemCarriesNothing() {
        assertEquals(0.5, quality(";a=token/x:y;b=12;c=1.5;d=?0;e=:AQID:;f=@1700000000;g=%\"caf%c3%a9\";h;q=0.5"));
    }

    /** A key is §3.1.2's: a lowercase letter or {@code *}, then lowercase, digits, {@code _ - . *}. */
    @Test
    void refusesAParameterWhoseKeyOrValueItCannotRead() {
        for (String bad : new String[] {";Q=0.5", ";1q=0.5", ";=0.5", ";", ";q =0.5", ";q= 0.5", ";q=0.5 ;v=1",
                ";note=\"unterminated", ";note=\"a\"b;q=0.5", ";v=a,b", ";v={x}", "q=0.5"}) {
            assertMalformed(member(V1, bad));
        }
    }

    /**
     * Nothing stands between a String and its {@code ;} (§4.2.3.2), so a space or tab there is malformed; spaces
     * after the {@code ;}, before the key, are allowed.
     */
    @Test
    void whitespaceBeforeASemicolonIsMalformedAndAfterItIsNot() {
        for (String bad : new String[] {" ;q=0.5", "\t;q=0.5", ";q=0.5 ;v=1", ";q=0.5\t;v=1"}) {
            assertMalformed(member(V1, bad));
            assertMalformed(member(V1, bad) + ", " + member(V2, ""));
        }
        assertEquals(0.5, quality(";  q=0.5"));
        assertEquals(0.5, quality("; v=1; q=0.5"));
    }

    /** RFC 9651's OWS is SP and HTAB, so a tab beside a member is whitespace like a space. */
    @Test
    void aTabBesideAMemberIsWhitespace() {
        assertEquals(List.of(new TsonAcceptSchemaHeader.Acceptable(V1, 0.5),
                        new TsonAcceptSchemaHeader.Acceptable(V2, 1.0)),
                TsonAcceptSchemaHeader.parse("\t" + member(V1, ";q=0.5") + "\t,\t" + member(V2, "") + "\t"));
    }

    /** Any other control character outside a string is no whitespace RFC 9651 discards, so the field is malformed. */
    @Test
    void aControlCharacterBesideAMemberIsMalformed() {
        for (String control : new String[] {"\u0001", "\u000B", "\r", "\n", "\u007F"}) {
            assertMalformed(control + member(V1, ""));
            assertMalformed(member(V1, ";q=0.5") + control);
            assertMalformed(member(V1, "") + control + ", " + member(V2, ""));
        }
    }
}
