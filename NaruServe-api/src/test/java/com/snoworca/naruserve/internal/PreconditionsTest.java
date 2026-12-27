package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.ResourceResolver;
import com.snoworca.naruserve.testing.RecordingExchange;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

/** The engine-free evaluator of If-Match, If-Unmodified-Since and the If-None-Match list. */
public class PreconditionsTest {

    private static final long MODIFIED = 1700000000123L;
    private static final String SAME_SECOND = "Tue, 14 Nov 2023 22:13:20 GMT";
    private static final String SECOND_BEFORE = "Tue, 14 Nov 2023 22:13:19 GMT";
    /** Earlier than every time a wrongly evaluated unknown time or missing file could stand for. */
    private static final String BEFORE_1970 = "Fri, 31 Dec 1965 23:59:59 GMT";

    private static List<String> lines(String... values) {
        return Arrays.asList(values);
    }

    /** If-Match alone, against {@code etag} and an unknown modification time. */
    private static boolean ifMatch(@Nullable String etag, String... values) {
        return Preconditions.hold(lines(values), null, etag, -1);
    }

    /** If-Unmodified-Since alone, against {@code modified}. */
    private static boolean unmodifiedSince(String date, long modified) {
        return Preconditions.hold(Collections.<String>emptyList(), date, "\"a\"", modified);
    }

    // FR-HTTP-039 AC-1
    @Test
    public void FR_HTTP_039_AC1_ifMatchComparesStrongly() {
        assertTrue(ifMatch("\"a\"", "\"a\""));
        assertFalse(ifMatch("\"a\"", "\"b\""));
        assertFalse(ifMatch("\"a\"", "\"A\""));
        assertFalse(ifMatch("\"a\"", "W/\"a\""));
        assertFalse(ifMatch("W/\"a\"", "\"a\""));
        assertFalse(ifMatch("W/\"a\"", "W/\"a\""));
    }

    // FR-HTTP-039 AC-2
    @Test
    public void FR_HTTP_039_AC2_oneMatchingMemberOfTheListHolds() {
        assertTrue(ifMatch("\"a\"", "\"x\", \"a\", \"y\""));
        assertTrue(ifMatch("\"a\"", "\"x\",\t\"a\" ,\"y\""));
        assertFalse(ifMatch("\"a\"", "\"x\", \"y\""));
    }

    // FR-HTTP-039 AC-3
    @Test
    public void FR_HTTP_039_AC3_commaInsideAQuotedTagDoesNotSplitIt() {
        assertTrue(ifMatch("\"a,b\"", "\"x\", \"a,b\""));
        assertTrue(ifMatch("\"a,b\"", "\"a,b\", \"x\""));
        assertFalse(ifMatch("\"a\"", "\"a,b\""));
        assertFalse(ifMatch("\"b\"", "\"a,b\""));
        assertFalse(ifMatch("\",\"", "\"a,b\""));
    }

    // FR-HTTP-039 AC-3: a member that is no entity tag matches nothing and does not hide the members after it
    @Test
    public void FR_HTTP_039_AC3_malformedMembersAreSkipped() {
        assertFalse(ifMatch("\"a\"", ""));
        assertFalse(ifMatch("\"a\"", "a"));
        assertFalse(ifMatch("\"a\"", "\"a\"b"));
        assertFalse(ifMatch("\"a\"", "\"a"));
        assertFalse(ifMatch("\"a\"", "w/\"a\", W/, \""));
        assertTrue(ifMatch("\"a\"", ",, a, \"x, \"a\""));
        assertTrue(ifMatch("\"a\"", "\"x\"y, \"a\""));
    }

    // FR-HTTP-039 AC-4
    @Test
    public void FR_HTTP_039_AC4_severalHeaderLinesAreOneList() {
        assertTrue(ifMatch("\"a\"", "\"a\"", "\"x\""));
        assertTrue(ifMatch("\"a\"", "\"x\"", "\"y\", \"a\""));
        assertFalse(ifMatch("\"a\"", "\"x\"", "\"y\""));
    }

    // FR-HTTP-039 AC-5
    @Test
    public void FR_HTTP_039_AC5_starHoldsForEveryExistingResource() {
        assertTrue(ifMatch("\"a\"", "*"));
        assertTrue(ifMatch("W/\"a\"", " * "));
        assertTrue(ifMatch(null, "*"));
        assertFalse(ifMatch(null, "\"a\""));
        assertFalse(ifMatch("\"a\"", "\"*\""));
    }

    // FR-HTTP-039 AC-6
    @Test
    public void FR_HTTP_039_AC6_ifMatchHidesIfUnmodifiedSince() {
        String older = "Mon, 13 Nov 2023 00:00:00 GMT";
        String newer = "Wed, 15 Nov 2023 00:00:00 GMT";
        assertTrue(Preconditions.hold(lines("\"a\""), older, "\"a\"", MODIFIED));
        assertFalse(Preconditions.hold(lines("\"b\""), newer, "\"a\"", MODIFIED));
        assertFalse(Preconditions.hold(lines(""), newer, "\"a\"", MODIFIED));
    }

    // FR-HTTP-039 AC-7
    @Test
    public void FR_HTTP_039_AC7_ifUnmodifiedSinceComparesWholeSeconds() {
        assertTrue(unmodifiedSince(SAME_SECOND, MODIFIED));
        assertTrue(unmodifiedSince("Tue, 14 Nov 2023 22:13:21 GMT", MODIFIED));
        assertFalse(unmodifiedSince(SECOND_BEFORE, MODIFIED));
        assertTrue(Preconditions.hold(Collections.<String>emptyList(), null, "\"a\"", MODIFIED));
    }

    // FR-HTTP-039 AC-8
    @Test
    public void FR_HTTP_039_AC8_onlyAReadableDateAndAKnownTimeAreCompared() {
        for (String earlier : new String[] {SECOND_BEFORE, "Tuesday, 14-Nov-23 22:13:19 GMT",
            "Tue Nov 14 22:13:19 2023"}) {
            assertFalse(earlier, unmodifiedSince(earlier, MODIFIED));
            assertTrue(earlier, unmodifiedSince(earlier, -1));
        }
        assertTrue(unmodifiedSince(BEFORE_1970, -1));
        assertFalse(unmodifiedSince(BEFORE_1970, 0));
        for (String same : new String[] {"Tuesday, 14-Nov-23 22:13:20 GMT", "Tue Nov 14 22:13:20 2023"}) {
            assertTrue(same, unmodifiedSince(same, MODIFIED));
        }
        for (String invalid : new String[] {"", "garbage", "0", "2023-11-14T22:13:19Z", SECOND_BEFORE + " x"}) {
            assertTrue(invalid, unmodifiedSince(invalid, MODIFIED));
        }
    }

    // FR-HTTP-039 AC-8: only the three RFC 9110 forms, in GMT and in their exact case and width, are HTTP dates
    @Test
    public void FR_HTTP_039_AC8_aDateOutsideTheHttpGrammarIsIgnored() {
        List<String> compared = new ArrayList<>();
        for (String invalid : new String[] {"Tue, 14 Nov 2023 22:13:20 +0900", "Tue, 14 Nov 2023 22:13:19 UTC",
            "Tue, 14 Nov 2023 12:13:20 PST", "Tue, 14 Nov 2023 22:13:20 GMT+09:00", "tue, 14 nov 2023 22:13:19 gmt",
            "Tue, 14 November 2023 22:13:19 GMT", "Tuesday, 14-Nov-23 22:13:19 UTC", "Tue, 14-Nov-23 22:13:19 GMT",
            "tue nov 14 22:13:19 2023", "Mon, 14 Nov 2023 22:13:19 GMT"}) {
            if (!unmodifiedSince(invalid, MODIFIED)) {
                compared.add(invalid);
            }
        }
        assertEquals(Collections.<String>emptyList(), compared);
        assertFalse(unmodifiedSince("Sun, 05 Nov 2023 22:13:19 GMT", MODIFIED));
        assertFalse(unmodifiedSince("Sunday, 05-Nov-23 22:13:19 GMT", MODIFIED));
        assertFalse(unmodifiedSince("Sun Nov  5 22:13:19 2023", MODIFIED));
    }

    // FR-HTTP-039 AC-9
    @Test
    public void FR_HTTP_039_AC9_ifNoneMatchReadsTheSameListAndComparesWeakly() {
        assertTrue(Preconditions.matchesWeakly(lines("\"x\", W/\"a,b\""), "\"a,b\""));
        assertFalse(Preconditions.matchesWeakly(lines("\"a,b\""), "\"a\""));
        assertTrue(Preconditions.matchesWeakly(lines("\"a\""), "W/\"a\""));
        assertTrue(Preconditions.matchesWeakly(lines("W/\"a\""), "W/\"a\""));
        assertTrue(Preconditions.matchesWeakly(lines("\"x\"", "\"a\""), "\"a\""));
        assertTrue(Preconditions.matchesWeakly(lines("*"), null));
        assertFalse(Preconditions.matchesWeakly(lines("\"a\""), null));
        assertFalse(Preconditions.matchesWeakly(Collections.<String>emptyList(), "\"a\""));
    }

    // FR-HTTP-039 AC-9: the file answer reads If-None-Match through this parser
    @Test
    public void FR_HTTP_039_AC9_fileAnswerUsesTheQuoteAwareList() throws IOException {
        assertEquals(304, answerStatus("\"a,b\"", "\"x\", W/\"a,b\""));
        assertEquals(200, answerStatus("\"a\"", "\"a,b\""));
        assertEquals(304, answerStatus("\"a\"", "\"x, \"a\""));
    }

    /** The status of a GET with {@code ifNoneMatch} for a one-byte resource whose tag is {@code etag}. */
    private static int answerStatus(String etag, String ifNoneMatch) throws IOException {
        ResourceResolver tagged = new ResourceResolver() {
            @Override
            public InputStream open(String path) {
                return new ByteArrayInputStream(new byte[1]);
            }

            @Override
            public long length(String path) {
                return 1;
            }

            @Override
            public String etag(String path) {
                return etag;
            }

            @Override
            public long modified(String path) {
                return MODIFIED;
            }
        };
        RecordingExchange ex = new RecordingExchange("GET", "/r", "If-None-Match", ifNoneMatch);
        FileResponder.respond(new DefaultRequest(ex, Method.GET, Collections.<String, String>emptyMap()),
                new DefaultResponse(ex, false), tagged, "r", "text/plain", null);
        return ex.status;
    }
}
