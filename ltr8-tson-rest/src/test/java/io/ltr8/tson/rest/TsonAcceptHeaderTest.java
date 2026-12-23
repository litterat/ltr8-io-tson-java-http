package io.ltr8.tson.rest;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TsonAcceptHeaderTest {

    /** RFC 9110 §12.5.1: no Accept means the client accepts anything. */
    @Test
    void anAbsentOrEmptyAcceptIsAnything() {
        assertTrue(TsonAcceptHeader.parse(null).acceptsTson());
        assertTrue(TsonAcceptHeader.parse("").acceptsTson());
        assertTrue(TsonAcceptHeader.parse("   ").acceptsTson());
    }

    @Test
    void wildcardsAcceptTson() {
        assertTrue(TsonAcceptHeader.parse("*/*").acceptsTson());
        assertTrue(TsonAcceptHeader.parse("application/*").acceptsTson());
        assertTrue(TsonAcceptHeader.parse("application/tson").acceptsTson());
    }

    @Test
    void aClientThatNamesOnlyOtherTypesDoesNotAcceptTson() {
        assertFalse(TsonAcceptHeader.parse("application/json").acceptsTson());
        assertFalse(TsonAcceptHeader.parse("text/*, application/json").acceptsTson());
    }

    @Test
    void readsQualityValues() {
        assertEquals(0.5, TsonAcceptHeader.parse("application/tson;q=0.5").quality(TsonMediaType.APPLICATION_TSON));
        assertEquals(1.0, TsonAcceptHeader.parse("application/tson").quality(TsonMediaType.APPLICATION_TSON));
    }

    /** A matched q=0 is a refusal, not a low preference. */
    @Test
    void qualityZeroIsARefusal() {
        assertFalse(TsonAcceptHeader.parse("*/*, application/tson;q=0").acceptsTson());
        assertFalse(TsonAcceptHeader.parse("application/tson;q=0").acceptsTson());
    }

    /**
     * §12.5.1's precedence: the most specific matching range wins, not the first or the highest. A client that
     * names application/tson exactly has said what it thinks of TSON, whatever it said about application/*.
     */
    @Test
    void specificityBeatsOrderAndMagnitude() {
        TsonAcceptHeader header = TsonAcceptHeader.parse("application/*;q=0.9, application/tson;q=0.1");
        assertEquals(0.1, header.quality(TsonMediaType.APPLICATION_TSON));

        TsonAcceptHeader reversed = TsonAcceptHeader.parse("application/tson;q=0.1, application/*;q=0.9");
        assertEquals(0.1, reversed.quality(TsonMediaType.APPLICATION_TSON));

        assertFalse(TsonAcceptHeader.parse("*/*;q=1.0, application/tson;q=0").acceptsTson());
    }

    /** A range naming parameters is more specific than the bare type/subtype it extends. */
    @Test
    void aParameterisedRangeOutranksTheBareOne() {
        TsonAcceptHeader header = TsonAcceptHeader.parse("application/tson;q=0.2, application/tson;version=1;q=0.8");
        assertEquals(0.8, header.quality(TsonMediaType.parse("application/tson; version=1")));
        assertEquals(0.2, header.quality(TsonMediaType.APPLICATION_TSON));
    }

    /** q is a property of the preference, not of the media type, so it must not distort matching. */
    @Test
    void qualityIsStrippedFromTheRangeItQualifies() {
        assertTrue(TsonAcceptHeader.parse("application/tson;q=0.5").accepts(TsonMediaType.APPLICATION_TSON));
    }

    /**
     * A header this cannot parse is a malformed statement of preference, not a refusal -- reading it as one
     * would turn a client's typo into a 406 it has no way to diagnose.
     */
    @Test
    void aMalformedAcceptIsNotARefusal() {
        assertTrue(TsonAcceptHeader.parse("!!!").acceptsTson());
        assertTrue(TsonAcceptHeader.parse(",,,").acceptsTson());
    }

    /** One bad entry among good ones is dropped; the client's other stated preferences still stand. */
    @Test
    void oneBadEntryDoesNotDiscardTheRest() {
        assertTrue(TsonAcceptHeader.parse("garbage, application/tson").acceptsTson());
        assertFalse(TsonAcceptHeader.parse("garbage, application/json").acceptsTson());
    }

    /** RFC 9110 §12.4.2's {@code qvalue}: {@code 0} or {@code 1}, each with up to three decimals, {@code 1}'s zero. */
    @Test
    void readsEveryQvalueSpelling() {
        for (String[] spelling : new String[][] {{"1", "1.0"}, {"0", "0.0"}, {"0.5", "0.5"}, {"1.000", "1.0"},
                {"0.125", "0.125"}, {"1.", "1.0"}, {"0.", "0.0"}}) {
            TsonAcceptHeader header = TsonAcceptHeader.parse("application/json, application/tson;q=" + spelling[0]);
            assertEquals(Double.parseDouble(spelling[1]), header.quality(TsonMediaType.APPLICATION_TSON),
                    spelling[0]);
        }
    }

    /**
     * <b>A {@code q} that is no {@code qvalue} makes its entry malformed, and a malformed entry is dropped</b>, as one
     * that is no media range is: the client's other preferences stand, and a header left with none is "anything".
     */
    @Test
    void anEntryWhoseQualityIsNoQvalueIsDropped() {
        for (String bad : new String[] {"NaN", ".5", "1e0", "+0.5", "0.12345", "5", "-1", "1.5", "1.001", "0x1",
                "Infinity", ""}) {
            assertFalse(TsonAcceptHeader.parse("application/json, application/tson;q=" + bad).acceptsTson(), bad);
            assertEquals(TsonAcceptHeader.ANY, TsonAcceptHeader.parse("application/tson;q=" + bad), bad);
        }
    }

    /** A repeated {@code q} keeps the last, as a repeated media-type parameter does. */
    @Test
    void aRepeatedQualityKeepsTheLast() {
        assertEquals(0.7, TsonAcceptHeader.parse("application/tson;q=0;q=0.7").quality(TsonMediaType.APPLICATION_TSON));
        assertFalse(TsonAcceptHeader.parse("application/tson;q=0.7;q=0").acceptsTson());
    }
}
