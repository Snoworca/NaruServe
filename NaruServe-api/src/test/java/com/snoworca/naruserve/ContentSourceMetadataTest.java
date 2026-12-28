package com.snoworca.naruserve;

import static com.snoworca.naruserve.ContentSourceApiTest.content;
import static com.snoworca.naruserve.ContentSourceApiTest.refusal;
import static com.snoworca.naruserve.StaticConditionalTest.LAST_MODIFIED;
import static com.snoworca.naruserve.StaticConditionalTest.MODIFIED;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ContentSourceApiTest.RecordingSource;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

/** How the length, time and tag of a ContentSource are read, and what an unknown or invalid value does. */
public class ContentSourceMetadataTest {

    private static final String TAG = "\"v1\"";
    private static final String EPOCH = "Thu, 01 Jan 1970 00:00:00 GMT";
    private static final String RANGE = "bytes=0-99";

    private static ClientResponse send(ContentSource source, String method, String... headers) {
        TestApp t = TestApp.create();
        t.app().get("/s", (req, res) -> res.file(source, "text/plain"));
        return t.send(method, "/s", headers);
    }

    private static RecordingSource source(long length, long modified, @Nullable String etag) {
        return new RecordingSource(length, modified, etag, 1000);
    }

    private static void assertFull(ClientResponse r) {
        assertEquals(200, r.status());
        assertArrayEquals(content(0, 1000), r.body());
        assertNull(r.header("Content-Range"));
    }

    /** Reports other metadata from its second reading on, and notes a reading after the commit. */
    private static final class ChangingSource extends RecordingSource {
        private final Response res;

        ChangingSource(Response res) {
            super(1000, MODIFIED, TAG);
            this.res = res;
        }

        private boolean first(String method) {
            if (res.isCommitted()) {
                calls.add(method + " after the commit");
            }
            return Collections.frequency(calls, method) == 1;
        }

        @Override
        public long length() {
            long value = super.length();
            return first("length") ? value : 5;
        }

        @Override
        public long lastModified() {
            long value = super.lastModified();
            return first("lastModified") ? value : 0;
        }

        @Override
        public @Nullable String etag() {
            String value = super.etag();
            return first("etag") ? value : "\"other\"";
        }
    }

    @Test
    public void FR_STATIC_014_AC1_eachValueIsReadOnceBeforeTheCommit() { // FR-STATIC-014 AC-1
        String[][] requests = {{"GET", "200"}, {"GET", "206", "Range", RANGE}, {"GET", "304", "If-None-Match", TAG},
            {"GET", "416", "Range", "bytes=1000-"}, {"HEAD", "200"}};
        for (String[] q : requests) {
            String label = Arrays.toString(q);
            ChangingSource[] used = new ChangingSource[1];
            TestApp t = TestApp.create();
            t.app().get("/s", (req, res) -> {
                used[0] = new ChangingSource(res);
                res.file(used[0], "text/plain");
            });
            ClientResponse r = t.send(q[0], "/s", Arrays.copyOfRange(q, 2, q.length));
            assertEquals(label, q[1], String.valueOf(r.status()));
            assertEquals(label, TAG, r.header("ETag"));
            assertEquals(label, LAST_MODIFIED, r.header("Last-Modified"));
            List<String> reads = used[0].calls.stream().filter(c -> !c.startsWith("open")).sorted()
                    .collect(Collectors.toList());
            assertEquals(label, Arrays.asList("etag", "lastModified", "length"), reads);
        }
    }

    @Test
    public void FR_STATIC_014_AC2_unknownTimeHasNoLastModifiedAndNoDateCondition() { // FR-STATIC-014 AC-2
        ClientResponse r = send(source(1000, -1, TAG), "GET");
        assertFull(r);
        assertNull(r.header("Last-Modified"));
        assertEquals(TAG, r.header("ETag"));
        for (String date : new String[] {EPOCH, LAST_MODIFIED}) {
            assertFull(send(source(1000, -1, TAG), "GET", "If-Modified-Since", date));
            assertFull(send(source(1000, -1, TAG), "GET", "Range", RANGE, "If-Range", date));
        }
        assertEquals(206, send(source(1000, -1, TAG), "GET", "Range", RANGE, "If-Range", TAG).status());
        assertEquals(206, send(source(1000, -1, TAG), "GET", "Range", RANGE).status());
    }

    @Test
    public void FR_STATIC_014_AC3_nullTagHasNoEtagAndMatchesOnlyTheStar() { // FR-STATIC-014 AC-3
        ClientResponse r = send(source(1000, MODIFIED, null), "GET");
        assertFull(r);
        assertNull(r.header("ETag"));
        assertEquals(LAST_MODIFIED, r.header("Last-Modified"));
        assertFull(send(source(1000, MODIFIED, null), "GET", "If-None-Match", TAG + ", " + StaticRangeTest.ETAG,
                "If-Modified-Since", LAST_MODIFIED));
        assertEquals(304, send(source(1000, MODIFIED, null), "GET", "If-None-Match", "*").status());
        assertFull(send(source(1000, MODIFIED, null), "GET", "Range", RANGE, "If-Range", StaticRangeTest.ETAG));
        assertEquals(206, send(source(1000, MODIFIED, null), "GET", "Range", RANGE, "If-Range", LAST_MODIFIED)
                .status());
    }

    @Test
    public void FR_STATIC_014_AC4_unknownLengthSendsTheWholeBodyUnframed() { // FR-STATIC-014 AC-4
        RecordingSource s = source(-1, MODIFIED, TAG);
        ClientResponse get = send(s, "GET");
        assertFull(get);
        assertEquals(Collections.singletonList("open(0)"), s.bodyCalls());
        assertEquals("the framing is left to the adapter", -1, get.contentLength());
        ClientResponse head = send(source(-1, MODIFIED, TAG), "HEAD");
        assertEquals(200, head.status());
        for (ClientResponse r : new ClientResponse[] {get, head}) {
            assertNull(r.header("Content-Length"));
            assertNull(r.header("Accept-Ranges"));
            assertEquals(TAG, r.header("ETag"));
        }
    }

    @Test
    public void FR_STATIC_014_AC5_unknownLengthIgnoresRangesButNotConditions() { // FR-STATIC-014 AC-5
        for (String range : new String[] {RANGE, "bytes=-5", "bytes=5000-", "bytes=-0"}) {
            assertFull(send(source(-1, MODIFIED, TAG), "GET", "Range", range));
            assertFull(send(source(-1, MODIFIED, TAG), "GET", "Range", range, "If-Range", TAG));
        }
        assertEquals(304, send(source(-1, MODIFIED, TAG), "GET", "If-None-Match", TAG).status());
        assertEquals(304, send(source(-1, MODIFIED, TAG), "GET", "If-Modified-Since", LAST_MODIFIED).status());
    }

    @Test
    public void FR_STATIC_014_AC6_onlyACompleteEntityTagIsAccepted() { // FR-STATIC-014 AC-6
        for (String bad : new String[] {"", "abc", "\"a", "w/\"a\"", "\"a\"b\"", "\"a\r\nX: 1\"", "*", "W/", "\"a\" ",
            "\"a\",\"b\"", "*,\"a\"", "\"a\", *", "abc, *", "\"a b\"", "W/W/\"a\"", "\"\uD55C\""}) {
            RecordingSource s = source(1000, MODIFIED, bad);
            assertEquals(bad, IllegalArgumentException.class, refusal(res -> res.file(s, "text/plain")).getClass());
            assertEquals(bad, IllegalArgumentException.class, refusal(res -> res.download(s, "a.txt")).getClass());
            assertEquals(bad, Collections.emptyList(), s.bodyCalls());
        }
        for (String good : new String[] {"\"a\"", "\"\"", "W/\"a\"", "\"a,b\"", "\"*\"", "\"a,*,b\""}) {
            assertEquals(good, send(source(1000, MODIFIED, good), "GET").header("ETag"));
        }
    }

    // FR-STATIC-013 AC-5 too: a response that was answered already refuses the call before the source is touched.
    @Test
    public void FR_STATIC_014_AC1_anAnsweredResponseLeavesTheSourceUntouched() { // FR-STATIC-014 AC-1; FR-STATIC-013 AC-5
        RecordingSource used = source(1000, MODIFIED, TAG);
        RecordingSource afterSource = source(1000, MODIFIED, TAG);
        RecordingSource afterSend = source(1000, MODIFIED, TAG);
        List<Class<?>> refused = new ArrayList<>();
        TestApp t = TestApp.create();
        t.app().get("/source", (req, res) -> {
            res.file(used, "text/plain");
            try {
                res.file(afterSource, "text/plain");
            } catch (IllegalStateException e) {
                refused.add(e.getClass());
            }
        });
        t.app().get("/send", (req, res) -> {
            res.send("done");
            for (Consumer<ContentSource> call : Arrays.<Consumer<ContentSource>>asList(
                    s -> res.file(s, "text/plain"), s -> res.download(s, "a.txt"))) {
                try {
                    call.accept(afterSend);
                } catch (IllegalStateException e) {
                    refused.add(e.getClass());
                }
            }
        });
        assertEquals(200, t.send("GET", "/source").status());
        assertEquals("done", new String(t.send("GET", "/send").body(), StandardCharsets.UTF_8));
        assertEquals(Collections.nCopies(3, IllegalStateException.class), refused);
        assertEquals(Collections.singletonList("open(0)"), used.bodyCalls());
        assertEquals(Collections.emptyList(), afterSource.calls);
        assertEquals(Collections.emptyList(), afterSend.calls);
    }

    // An adapter may write such a character as other bytes, so a client that returns the tag would never match it.
    @Test
    public void FR_STATIC_014_AC9_aTagOutsideAsciiIsRefused() { // FR-STATIC-014 AC-9
        for (String bad : new String[] {"\"\u00e9\"", "W/\"v\u00ff\"", "\"\u0080\""}) {
            RecordingSource s = source(1000, MODIFIED, bad);
            assertEquals(bad, IllegalArgumentException.class, refusal(res -> res.file(s, "text/plain")).getClass());
            assertEquals(bad, IllegalArgumentException.class, refusal(res -> res.download(s, "a.txt")).getClass());
            assertEquals(bad, Collections.emptyList(), s.bodyCalls());
        }
        assertEquals("\"!~\"", send(source(1000, MODIFIED, "\"!~\""), "GET").header("ETag"));
    }

    @Test
    public void FR_STATIC_014_AC7_valuesBelowMinusOneAreRefusedAndZeroIsValid() { // FR-STATIC-014 AC-7
        for (long bad : new long[] {-2, Long.MIN_VALUE}) {
            for (RecordingSource s : new RecordingSource[] {source(bad, MODIFIED, TAG), source(1000, bad, TAG)}) {
                Throwable file = refusal(res -> res.file(s, "text/plain"));
                Throwable download = refusal(res -> res.download(s, "a.txt"));
                assertEquals(IllegalArgumentException.class, file.getClass());
                assertEquals(IllegalArgumentException.class, download.getClass());
                assertTrue(file.getMessage(), file.getMessage().contains(String.valueOf(bad)));
                assertEquals(Collections.emptyList(), s.bodyCalls());
            }
        }
        ClientResponse r = send(new RecordingSource(0, 0, TAG), "GET");
        assertEquals(200, r.status());
        assertEquals("0", r.header("Content-Length"));
        assertEquals("bytes", r.header("Accept-Ranges"));
        assertEquals(EPOCH, r.header("Last-Modified"));
        assertEquals(0, r.body().length);
    }

    @Test
    public void FR_STATIC_014_AC8_aWeakTagSatisfiesIfNoneMatchOnly() { // FR-STATIC-014 AC-8
        for (String tag : new String[] {"W/\"a\"", "\"a\""}) {
            assertEquals(tag, 304, send(source(1000, MODIFIED, "W/\"a\""), "GET", "If-None-Match", tag).status());
            assertFull(send(source(1000, MODIFIED, "W/\"a\""), "GET", "Range", RANGE, "If-Range", tag));
        }
    }
}
