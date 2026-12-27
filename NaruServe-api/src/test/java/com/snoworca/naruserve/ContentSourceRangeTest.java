package com.snoworca.naruserve;

import static com.snoworca.naruserve.ContentSourceApiTest.content;
import static com.snoworca.naruserve.StaticConditionalTest.LAST_MODIFIED;
import static com.snoworca.naruserve.StaticConditionalTest.MODIFIED;
import static com.snoworca.naruserve.StaticConditionalTest.bytes;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ContentSourceApiTest.RecordingSource;
import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingExchange;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;

/** Ranges and conditions of a ContentSource response, compared with the File response where both exist. */
public class ContentSourceRangeTest {

    private static final long FIVE_GIB = 5368709120L;
    private static final String FILE_TAG = StaticRangeTest.ETAG;
    private static final String TYPE = "application/octet-stream";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static RecordingSource v1() {
        return new RecordingSource(1000, MODIFIED, "\"v1\"");
    }

    /** A source above 4 GiB that refuses to be read from its start, so a wrong answer cannot fill the memory. */
    private static RecordingSource big(long length) {
        return new RecordingSource(length, MODIFIED, "\"big\"") {
            @Override
            public InputStream open(long offset) throws IOException {
                InputStream in = super.open(offset);
                if (offset < 4294967296L) {
                    throw new IOException("opened at " + offset);
                }
                return in;
            }
        };
    }

    private static ClientResponse send(ContentSource source, String method, String... headers) {
        TestApp t = TestApp.create();
        t.app().get("/s", (req, res) -> res.file(source, TYPE));
        return t.send(method, "/s", headers);
    }

    private static String withoutRequestId(ClientResponse r) {
        return new String(r.body(), StandardCharsets.ISO_8859_1).replaceAll("\"requestId\":\"[^\"]*\"", "");
    }

    @Test
    public void FR_STATIC_013_AC1_sourceAndFileGiveTheSameAnswers() throws IOException { // FR-STATIC-013 AC-1
        File file = bytes(new File(tmp.getRoot(), "k.bin"), 1000);
        TestApp t = TestApp.create();
        t.app().get("/file", (req, res) -> res.file(file));
        t.app().post("/file", (req, res) -> res.file(file));
        t.app().get("/source", (req, res) -> res.file(new RecordingSource(1000, MODIFIED, FILE_TAG), TYPE));
        t.app().post("/source", (req, res) -> res.file(new RecordingSource(1000, MODIFIED, FILE_TAG), TYPE));
        t.app().defaultCache(CachePolicy.noCache());
        String older = "Mon, 13 Nov 2023 00:00:00 GMT";
        String newer = "Wed, 15 Nov 2023 00:00:00 GMT";
        String part = "bytes=0-99";
        String[][] requests = {
            {"GET", "200"}, {"HEAD", "200"}, {"HEAD", "200", "Range", part},
            {"POST", "200", "Range", part, "If-None-Match", FILE_TAG, "If-Modified-Since", newer, "If-Range", FILE_TAG},
            // FR-STATIC-010 AC-1 to AC-3
            {"GET", "206", "Range", part}, {"GET", "206", "Range", "bytes=900-"}, {"GET", "206", "Range", "bytes=-50"},
            {"GET", "206", "Range", "bytes=990-5000"}, {"GET", "206", "Range", "bytes=-5000"},
            {"GET", "416", "Range", "bytes=1000-"}, {"GET", "416", "Range", "bytes=2000-2100"},
            {"GET", "416", "Range", "bytes=-0"}, {"GET", "200", "Range", "bytes=0-9,20-29"},
            {"GET", "200", "Range", "bytes=abc"}, {"GET", "200", "Range", "items=0-9"},
            {"GET", "200", "Range", "bytes=50-10"}, {"GET", "200", "Range", part, "Range", "bytes=5-6"},
            // FR-STATIC-010 AC-4
            {"GET", "206", "Range", part, "If-Range", FILE_TAG}, {"GET", "206", "Range", part, "If-Range", LAST_MODIFIED},
            {"GET", "200", "Range", part, "If-Range", "\"other\""}, {"GET", "200", "Range", part, "If-Range", older},
            {"GET", "200", "Range", part, "If-Range", "W/" + FILE_TAG}, {"GET", "200", "Range", part, "If-Range", newer},
            // FR-STATIC-009 AC-2 and AC-3
            {"GET", "304", "If-None-Match", FILE_TAG}, {"GET", "304", "If-None-Match", "\"zz\", " + FILE_TAG},
            {"GET", "304", "If-None-Match", "W/" + FILE_TAG}, {"GET", "304", "If-None-Match", "*"},
            {"HEAD", "304", "If-None-Match", FILE_TAG}, {"GET", "304", "If-None-Match", FILE_TAG, "Range", part},
            {"GET", "304", "If-None-Match", FILE_TAG, "If-Modified-Since", older},
            {"GET", "200", "If-None-Match", "\"zz\"", "If-Modified-Since", newer},
            {"GET", "304", "If-Modified-Since", LAST_MODIFIED}, {"GET", "304", "If-Modified-Since", newer},
            {"GET", "304", "If-Modified-Since", "Tuesday, 14-Nov-23 22:13:20 GMT"},
            {"GET", "304", "If-Modified-Since", "Tue Nov 14 22:13:20 2023"},
            {"GET", "200", "If-Modified-Since", "Tue, 14 Nov 2023 22:13:19 GMT"},
            {"GET", "200", "If-Modified-Since", "garbage"}, {"GET", "200", "If-Modified-Since", ""},
        };
        for (String[] q : requests) {
            String label = Arrays.toString(q);
            String[] headers = Arrays.copyOfRange(q, 2, q.length);
            ClientResponse f = t.send(q[0], "/file", headers);
            ClientResponse s = t.send(q[0], "/source", headers);
            assertEquals(label, q[1], String.valueOf(f.status()));
            assertEquals(label, f.status(), s.status());
            assertEquals(label, withoutRequestId(f), withoutRequestId(s));
            for (String h : new String[] {"Content-Type", "Content-Length", "Content-Range", "ETag", "Last-Modified",
                "Accept-Ranges", "Cache-Control", "X-Content-Type-Options"}) {
                assertEquals(label + " " + h, f.header(h), s.header(h));
            }
        }
    }

    @Test
    public void FR_STATIC_013_AC1_oneImplementationEvaluatesBoth() throws IOException { // FR-STATIC-013 AC-1
        String code = new String(Files.readAllBytes(new File(
                "src/main/java/com/snoworca/naruserve/internal/FileResponder.java").toPath()), StandardCharsets.UTF_8);
        for (String header : new String[] {"If-None-Match", "If-Modified-Since", "If-Range", "Range"}) {
            assertEquals(header, 1, code.split("req\\.headers?\\(\"" + header + "\"\\)", -1).length - 1);
        }
    }

    @Test
    public void FR_STATIC_013_AC2_rangesOfASource() { // FR-STATIC-013 AC-2
        ClientResponse part = send(v1(), "GET", "Range", "bytes=0-99");
        assertEquals(206, part.status());
        assertEquals("bytes 0-99/1000", part.header("Content-Range"));
        assertEquals("100", part.header("Content-Length"));
        assertEquals("\"v1\"", part.header("ETag"));
        assertEquals("Tue, 14 Nov 2023 22:13:20 GMT", part.header("Last-Modified"));
        assertEquals("bytes", part.header("Accept-Ranges"));
        assertArrayEquals(content(0, 100), part.body());

        ClientResponse outside = send(v1(), "GET", "Range", "bytes=1000-");
        assertEquals(416, outside.status());
        assertEquals("bytes */1000", outside.header("Content-Range"));
        assertTrue(outside.text(), outside.text().startsWith("{\"error\":{\"code\":\"HTTP_416\""));

        ClientResponse several = send(v1(), "GET", "Range", "bytes=0-9,20-29");
        assertEquals(200, several.status());
        assertArrayEquals(content(0, 1000), several.body());
    }

    @Test
    public void FR_STATIC_013_AC3_matchingConditionsGive304() { // FR-STATIC-013 AC-3
        String[][] conditions = {{"If-None-Match", "\"v1\""},
            {"If-None-Match", "\"v1\"", "If-Modified-Since", "Mon, 13 Nov 2023 00:00:00 GMT"},
            {"If-Modified-Since", "Tue, 14 Nov 2023 22:13:20 GMT"}};
        for (String[] headers : conditions) {
            ClientResponse r = send(v1(), "GET", headers);
            assertEquals(Arrays.toString(headers), 304, r.status());
            assertEquals(Arrays.toString(headers), 0, r.body().length);
            assertEquals(Arrays.toString(headers), "\"v1\"", r.header("ETag"));
        }
        RecordingSource comma = new RecordingSource(1000, MODIFIED, "\"a,b\"");
        assertEquals(304, send(comma, "GET", "If-None-Match", "\"a,b\"").status());
    }

    @Test
    public void FR_STATIC_013_AC4_theSourceIsOpenedAtTheFirstRequestedByte() { // FR-STATIC-013 AC-4
        String[][] ranges = {{null, "0"}, {"bytes=0-9", "0"}, {"bytes=700-", "700"}, {"bytes=-1", "999"},
            {"bytes=0-9,20-29", "0"}};
        for (String[] r : ranges) {
            RecordingSource s = v1();
            ClientResponse answer = r[0] == null ? send(s, "GET") : send(s, "GET", "Range", r[0]);
            assertEquals(r[0], Collections.singletonList("open(" + r[1] + ")"), s.bodyCalls());
            assertEquals(r[0], (byte) Integer.parseInt(r[1]), answer.body()[0]);
        }
    }

    @Test
    public void FR_STATIC_013_AC5_openIsNeverCalledForABodylessAnswer() { // FR-STATIC-013 AC-5
        String[][] requests = {{"HEAD", "200"}, {"HEAD", "200", "Range", "bytes=5-"},
            {"GET", "304", "If-None-Match", "\"v1\""}, {"HEAD", "304", "If-None-Match", "*"},
            {"GET", "416", "Range", "bytes=1000-"}};
        for (String[] q : requests) {
            RecordingSource s = v1();
            ClientResponse r = send(s, q[0], Arrays.copyOfRange(q, 2, q.length));
            assertEquals(Arrays.toString(q), q[1], String.valueOf(r.status()));
            assertEquals(Arrays.toString(q), Collections.emptyList(), s.bodyCalls());
        }
    }

    // The boundary arithmetic of ContentSourceLongRunningTest without its bytes.
    @Test
    public void FR_STATIC_013_AC6_offsetsBeyondTwoGibAreExact() { // FR-STATIC-013 AC-6; CON-BUILD-023 AC-4
        RecordingSource s = big(FIVE_GIB);
        ClientResponse part = send(s, "GET", "Range", "bytes=4294967296-4294967395");
        assertEquals(206, part.status());
        assertEquals("bytes 4294967296-4294967395/5368709120", part.header("Content-Range"));
        assertEquals("100", part.header("Content-Length"));
        assertEquals(Collections.singletonList("open(4294967296)"), s.bodyCalls());
        assertArrayEquals(content(0, 100), part.body()); // 4294967296 is a multiple of 256

        ClientResponse tail = send(s, "GET", "Range", "bytes=-100");
        assertEquals("bytes 5368709020-5368709119/5368709120", tail.header("Content-Range"));
        assertEquals("5368709120", send(s, "HEAD").header("Content-Length"));

        assertEquals("bytes 5368709119-5368709119/5368709120",
                send(s, "GET", "Range", "bytes=5368709119-").header("Content-Range"));
        ClientResponse refused = send(s, "GET", "Range", "bytes=5368709120-");
        assertEquals(416, refused.status());
        assertEquals("bytes */5368709120", refused.header("Content-Range"));
        RecordingSource longRunning = big(4294967298L);
        assertEquals("4294967298", send(longRunning, "HEAD").header("Content-Length"));
        assertEquals("bytes 4294967297-4294967297/4294967298",
                send(longRunning, "GET", "Range", "bytes=4294967297-").header("Content-Range"));
    }

    // CON-BUILD-023 AC-4: 4294967295, -1 in its low 32 bits, is a known length and not the -1 of an unknown one
    @Test
    public void con_BUILD_023_AC4_oneByteBelowFourGibIsAKnownLength() {
        ClientResponse last = send(new RecordingSource(4294967295L, MODIFIED, "\"big\""), "GET",
                "Range", "bytes=4294967294-");
        assertEquals(206, last.status());
        assertEquals("bytes 4294967294-4294967294/4294967295", last.header("Content-Range"));
        assertEquals("bytes", last.header("Accept-Ranges"));
    }

    // CON-BUILD-023 AC-4: a source that ends with 3 or 4 GiB of its length missing aborts the response
    @Test
    public void con_BUILD_023_AC4_aSourceThatEndsGibibytesEarlyAborts() {
        for (long length : new long[] {3221225472L, 4294967296L}) {
            RecordingExchange ex = exchange(new RecordingSource(length, MODIFIED, "\"short\"", 0), new RecordingLogger());
            assertEquals(length + " finished", 0, ex.finishes.get());
            assertEquals(length + " aborted", 1, ex.aborts.get());
        }
    }

    /** {@code length} bytes that exist only as a position, so that gigabytes are copied without being made. */
    private static ContentSource virtual(long length) {
        return new RecordingSource(length, MODIFIED, "\"virtual\"") {
            @Override
            public InputStream open(long offset) {
                return new InputStream() {
                    private long left = length - offset;

                    @Override
                    public int read() {
                        return left == 0 ? -1 : (int) (left-- & 0);
                    }

                    @Override
                    public int read(byte[] b, int off, int len) {
                        assertTrue("asked for " + len + " bytes", len > 0);
                        int n = left == 0 ? -1 : (int) Math.min(len, left);
                        left -= Math.max(0, n);
                        return n;
                    }
                };
            }
        };
    }

    /** The exchange of one GET answered with {@code source}, whose body is only counted. */
    private static RecordingExchange exchange(ContentSource source, RecordingLogger log, String... headers) {
        DefaultRestApp app = (DefaultRestApp) RestApp.builder().httpAdapter(new InMemoryHttpAdapter())
                .jsonCodec(new StubJsonCodec()).logger(log).build();
        app.get("/s", (req, res) -> res.file(source, TYPE));
        app.freeze();
        RecordingExchange ex = new RecordingExchange("GET", "/s", headers);
        ex.keepBody = false;
        app.dispatcher().handle(ex);
        return ex;
    }

    private static void assertCopied(long expected, int status, long sourceLength, String... headers) {
        RecordingLogger log = new RecordingLogger();
        RecordingExchange ex = exchange(virtual(sourceLength), log, headers);
        assertEquals(status, ex.status);
        assertEquals(Collections.singletonList(String.valueOf(expected)), ex.committed("Content-Length"));
        assertEquals("the length given to the engine", expected, ex.contentLength);
        assertEquals("the bytes written", expected, ex.bodyBytes.get());
        assertEquals("completed", 1, ex.finishes.get());
        assertTrue(log.lines + " has no out=" + expected,
                (String.join(" ", log.info()) + " ").contains(" out=" + expected + " "));
    }

    // CON-BUILD-023 AC-4, FR-STATIC-013 AC-7: the whole copy of ContentSourceLongRunningTest without its bytes, a
    // length whose low 32 bits are negative as an int, and one whose copy passes exactly 4 GiB left
    @Test(timeout = 60000)
    public void con_BUILD_023_AC4_bodiesAndRangesBeyondIntAreCopiedInFull() {
        assertCopied(4294967298L, 200, 4294967298L);
        assertCopied(4294967297L, 206, 4294967298L, "Range", "bytes=1-");
        assertCopied(3221225472L, 200, 3221225472L);
        assertCopied(FIVE_GIB, 200, FIVE_GIB);
    }

    @Test
    public void FR_STATIC_013_AC8_theFileAndStaticAssertionsStillPass() { // FR-STATIC-013 AC-8
        Result r = JUnitCore.runClasses(FileResponseTest.class, StaticRangeTest.class, StaticConditionalTest.class,
                StaticReplaceRaceTest.class);
        assertTrue(r.getFailures().toString(), r.wasSuccessful());
        assertTrue(r.getRunCount() > 20);
    }

    // -1 means an unknown time for a source only: a file may really have been modified then.
    @Test
    public void FR_STATIC_013_AC8_aFileModifiedAtMinusOneKeepsItsDate() throws IOException { // FR-STATIC-013 AC-8
        File file = bytes(new File(tmp.getRoot(), "old.bin"), 1000);
        Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(-1));
        Assume.assumeTrue("the file system keeps the time", file.lastModified() == -1);
        TestApp t = TestApp.create();
        t.app().get("/file", (req, res) -> res.file(file));
        String epoch = "Thu, 01 Jan 1970 00:00:00 GMT";
        assertEquals(epoch, t.send("GET", "/file").header("Last-Modified"));
        assertEquals(304, t.send("GET", "/file", "If-Modified-Since", epoch).status());
        assertEquals(206, t.send("GET", "/file", "Range", "bytes=0-99", "If-Range", epoch).status());
    }

    @Test
    public void FR_STATIC_013_AC9_staticFilesAndResolversTakeNoSource() { // FR-STATIC-013 AC-9
        for (Class<?> type : new Class<?>[] {RestApp.class, StaticOptions.class}) {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    boolean exposed = Modifier.isPublic(m.getModifiers()) || Modifier.isProtected(m.getModifiers());
                    assertFalse(m.toString(),
                            exposed && Arrays.asList(m.getParameterTypes()).contains(ContentSource.class));
                }
            }
        }
        Set<String> declared = new TreeSet<>();
        for (java.lang.reflect.Method m : ResourceResolver.class.getDeclaredMethods()) {
            if (!m.isSynthetic()) {
                declared.add(m.getName() + Arrays.toString(m.getParameterTypes()));
            }
        }
        String text = "[class java.lang.String]";
        List<String> expected = Arrays.asList("open" + text, "length" + text, "etag" + text, "modified" + text);
        assertEquals(new TreeSet<>(expected), declared);
    }
}
