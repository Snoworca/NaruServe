package com.snoworca.naruserve;

import static com.snoworca.naruserve.internal.PreconditionsTest.BEFORE_1970;
import static com.snoworca.naruserve.internal.PreconditionsTest.MODIFIED;
import static com.snoworca.naruserve.internal.PreconditionsTest.SAME_SECOND;
import static com.snoworca.naruserve.internal.PreconditionsTest.SECOND_BEFORE;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingExchange;
import com.snoworca.naruserve.testing.TestApp;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** {@code req.checkPreconditions}: a handler answers 412 before it writes. */
public class CheckPreconditionsTest {

    private static final String TAG = "\"a\"";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private interface Check {
        void run(Request req);
    }

    /** What {@code check} threw in the handler of one {@code method} request, null when it returned. */
    private static @Nullable Throwable thrown(String method, Check check, String... headerPairs) {
        AtomicReference<Throwable> outcome = new AtomicReference<>();
        AtomicInteger calls = new AtomicInteger();
        TestApp t = TestApp.create();
        t.app().method(method, "/r", (req, res, next) -> {
            calls.incrementAndGet();
            try {
                check.run(req);
            } catch (Throwable e) {
                outcome.set(e);
            }
            res.sendStatus(204);
        });
        assertEquals(method, 204, t.send(method, "/r", headerPairs).status());
        assertEquals(method, 1, calls.get());
        return outcome.get();
    }

    private static boolean holds(String method, Check check, String... headerPairs) {
        Throwable e = thrown(method, check, headerPairs);
        if (e == null) {
            return true;
        }
        assertEquals(String.valueOf(e), HttpException.class, e.getClass());
        assertEquals(412, ((HttpException) e).status());
        return false;
    }

    private static boolean holds(String method, @Nullable String etag, long lastModified, String... headerPairs) {
        return holds(method, req -> req.checkPreconditions(etag, lastModified), headerPairs);
    }

    private static boolean holds(String method, File file, String... headerPairs) {
        return holds(method, req -> req.checkPreconditions(file), headerPairs);
    }

    private File file(String name, String content, long modified) throws IOException {
        File f = new File(tmp.getRoot(), name);
        Files.write(f.toPath(), content.getBytes(StandardCharsets.UTF_8));
        assertTrue(f.setLastModified(modified));
        return f;
    }

    // IR-HTTP-017 AC-2
    @Test
    public void IR_HTTP_017_AC2_everyMethodEvaluatesIfMatchElseIfUnmodifiedSince() {
        for (String m : new String[] {"GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"}) {
            assertTrue(m, holds(m, TAG, MODIFIED));
            assertTrue(m, holds(m, TAG, MODIFIED, "If-Match", "\"x\", \"a\""));
            assertTrue(m, holds(m, TAG, MODIFIED, "If-Match", "\"x\"", "If-Match", "\"a\""));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Match", "\"b\""));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Match", "W/\"a\""));
            assertTrue(m, holds(m, TAG, MODIFIED, "If-Unmodified-Since", SAME_SECOND));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Unmodified-Since", SECOND_BEFORE));
            assertTrue(m, holds(m, TAG, MODIFIED, "If-Match", "\"a\"", "If-Unmodified-Since", SECOND_BEFORE));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Match", "\"b\"", "If-Unmodified-Since", SAME_SECOND));
        }
    }

    // IR-HTTP-017 AC-2: the exception that leaves the handler answers 412
    @Test
    public void IR_HTTP_017_AC2_theClientReceives412() {
        AtomicInteger writes = new AtomicInteger();
        TestApp t = TestApp.create();
        t.app().put("/r", (req, res) -> {
            req.checkPreconditions(TAG, MODIFIED);
            writes.incrementAndGet();
            res.send("written");
        });
        assertEquals(412, t.send("PUT", "/r", "If-Match", "\"b\"").status());
        assertEquals(0, writes.get());
        assertEquals(200, t.send("PUT", "/r", "If-Match", TAG).status());
        assertEquals(1, writes.get());
    }

    // IR-HTTP-017 AC-3
    @Test
    public void IR_HTTP_017_AC3_nullTagAndMinusOneMeanNoResource() {
        for (String m : new String[] {"GET", "PUT"}) {
            assertFalse(m, holds(m, null, -1, "If-Match", "*"));
            assertFalse(m, holds(m, null, -1, "If-Match", "\"a\""));
            assertTrue(m, holds(m, null, -1, "If-Unmodified-Since", BEFORE_1970));
            assertTrue(m, holds(m, null, -1));
        }
    }

    // IR-HTTP-017 AC-4
    @Test
    public void IR_HTTP_017_AC4_oneMissingValidatorStillMeansAnExistingResource() {
        assertTrue(holds("PUT", null, MODIFIED, "If-Match", "*"));
        assertTrue(holds("PUT", null, 0, "If-Match", "*"));
        assertTrue(holds("PUT", TAG, -1, "If-Match", "*"));
        assertFalse(holds("PUT", null, MODIFIED, "If-Match", "\"a\""));
        assertTrue(holds("PUT", TAG, -1, "If-Match", "\"a\""));
        assertTrue(holds("PUT", TAG, -1, "If-Unmodified-Since", BEFORE_1970));
        assertFalse(holds("PUT", null, MODIFIED, "If-Unmodified-Since", SECOND_BEFORE));
    }

    // FR-HTTP-039 AC-8 — a repeated field is a list of dates, which is no HTTP date, in one line or in several
    @Test
    public void FR_HTTP_039_AC8_repeatedIfUnmodifiedSinceIsIgnored() {
        assertTrue(holds("PUT", TAG, MODIFIED, "If-Unmodified-Since", SECOND_BEFORE + ", " + SECOND_BEFORE));
        String[][] lines = {{SECOND_BEFORE, SECOND_BEFORE}, {"", SECOND_BEFORE}, {SECOND_BEFORE, ""}};
        for (String[] two : lines) {
            assertTrue(String.join("|", two), holds("PUT", TAG, MODIFIED, "If-Unmodified-Since", two[0],
                    "If-Unmodified-Since", two[1]));
        }
    }

    // IR-HTTP-017 AC-5
    @Test
    public void IR_HTTP_017_AC5_writesAlsoFailOnAMatchingIfNoneMatch() {
        for (String m : new String[] {"POST", "PUT", "PATCH", "DELETE", "OPTIONS"}) {
            assertFalse(m, holds(m, TAG, MODIFIED, "If-None-Match", "*"));
            assertFalse(m, holds(m, null, MODIFIED, "If-None-Match", "*"));
            assertFalse(m, holds(m, TAG, -1, "If-None-Match", "*"));
            assertTrue(m, holds(m, null, -1, "If-None-Match", "*"));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-None-Match", "\"x\", W/\"a\""));
            assertFalse(m, holds(m, "W/\"a\"", MODIFIED, "If-None-Match", "\"a\""));
            assertTrue(m, holds(m, TAG, MODIFIED, "If-None-Match", "\"x\""));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Match", TAG, "If-None-Match", TAG));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Unmodified-Since", SAME_SECOND, "If-None-Match", TAG));
            assertFalse(m, holds(m, TAG, MODIFIED, "If-Match", "\"b\"", "If-None-Match", "\"x\""));
        }
    }

    // IR-HTTP-017 AC-6
    @Test
    public void IR_HTTP_017_AC6_getAndHeadIgnoreIfNoneMatch() {
        for (String inm : new String[] {"*", TAG}) {
            assertTrue(inm, holds("GET", TAG, MODIFIED, "If-None-Match", inm));
            assertTrue(inm, holds("HEAD", TAG, MODIFIED, "If-None-Match", inm));
            assertFalse(inm, holds("POST", TAG, MODIFIED, "If-None-Match", inm));
        }
    }

    // IR-HTTP-017 AC-6: the file response after the call still answers 304
    @Test
    public void IR_HTTP_017_AC6_theFileResponseEvaluatesIfNoneMatch() throws IOException {
        File f = file("a.txt", "one", MODIFIED);
        TestApp t = TestApp.create();
        t.app().get("/f", (req, res) -> {
            req.checkPreconditions(f);
            res.file(f);
        });
        String etag = t.send("GET", "/f").header("ETag");
        assertNotNull(etag);
        assertEquals(304, t.send("GET", "/f", "If-None-Match", etag).status());
        assertEquals(304, t.send("HEAD", "/f", "If-None-Match", etag).status());
        assertEquals(412, t.send("GET", "/f", "If-Match", "\"x\"", "If-None-Match", etag).status());
    }

    // IR-HTTP-017 AC-7
    @Test
    public void IR_HTTP_017_AC7_fileValidatorsAreThoseOfTheFileResponse() throws IOException {
        File f = file("a.txt", "one", MODIFIED);
        TestApp t = TestApp.create();
        t.app().get("/f", (req, res) -> res.file(f));
        ClientResponse got = t.send("GET", "/f");
        String etag = String.valueOf(got.header("ETag"));
        String date = String.valueOf(got.header("Last-Modified"));
        assertTrue(holds("PUT", f, "If-Match", etag));
        assertTrue(holds("PUT", f, "If-Unmodified-Since", date));
        assertFalse(holds("PUT", f, "If-Unmodified-Since", SECOND_BEFORE));

        file("a.txt", "longer", MODIFIED);
        assertFalse("another length", holds("PUT", f, "If-Match", etag));
        file("a.txt", "two", MODIFIED + 5000);
        assertFalse("another time", holds("PUT", f, "If-Match", etag));
        assertFalse("another time", holds("PUT", f, "If-Unmodified-Since", date));
        assertTrue(holds("PUT", f, "If-Match", String.valueOf(t.send("GET", "/f").header("ETag"))));
    }

    // IR-HTTP-017 AC-7: -1 ms is a real time of a file, not the -1 of an unknown one
    @Test
    public void IR_HTTP_017_AC7_fileTimeOfMinusOneIsAKnownTime() throws IOException {
        File f = file("a.txt", "one", MODIFIED);
        File dir = tmp.newFolder("dir");
        for (File each : new File[] {f, dir}) {
            Files.setLastModifiedTime(each.toPath(), FileTime.fromMillis(-1)); // File.setLastModified refuses it
            assertEquals(-1, each.lastModified());
        }
        TestApp t = TestApp.create();
        t.app().get("/f", (req, res) -> res.file(f));
        t.app().put("/f", (req, res) -> {
            req.checkPreconditions(f);
            res.sendStatus(204);
        });
        assertEquals(412, t.send("GET", "/f", "If-Unmodified-Since", BEFORE_1970).status());
        assertEquals(412, t.send("PUT", "/f", "If-Unmodified-Since", BEFORE_1970).status());

        String date = String.valueOf(t.send("GET", "/f").header("Last-Modified"));
        assertEquals(200, t.send("GET", "/f", "If-Unmodified-Since", date).status());
        assertEquals(204, t.send("PUT", "/f", "If-Unmodified-Since", date).status());
        assertFalse("existing but unserved", holds("PUT", dir, "If-Unmodified-Since", BEFORE_1970));
    }

    // IR-HTTP-017 AC-8
    @Test
    public void IR_HTTP_017_AC8_missingFileIsNoResource() {
        File missing = new File(tmp.getRoot(), "none.txt");
        for (File f : new File[] {missing, new File(missing, "child.txt")}) {
            assertFalse(holds("PUT", f, "If-Match", "*"));
            assertFalse(holds("PUT", f, "If-Match", "\"a\""));
            assertTrue(holds("PUT", f, "If-Unmodified-Since", BEFORE_1970));
            assertTrue(holds("PUT", f, "If-None-Match", "*"));
            assertTrue(holds("PUT", f));
        }
    }

    // IR-HTTP-017 AC-8: a name that the file system cannot hold comes from the client and names no file
    @Test
    public void IR_HTTP_017_AC8_impossibleFileNameIsNoResource() {
        String tooLong = new String(new char[5000]).replace('\0', 'n');
        for (String name : new String[] {tooLong, "a\0b"}) {
            File f = new File(tmp.getRoot(), name);
            assertFalse(holds("PUT", f, "If-Match", "*"));
            assertTrue(holds("PUT", f, "If-None-Match", "*"));
            assertTrue(holds("PUT", f));
        }
    }

    // IR-HTTP-017 AC-8: a directory and a symbolic link are not missing although res.file refuses them, so
    // If-None-Match: * cannot overwrite them; res.file sends no tag for them, so a listed tag fails (AC-4)
    @Test
    public void IR_HTTP_017_AC8_existingButUnservedPathIsNotMissing() throws IOException {
        File target = file("target.txt", "one", MODIFIED);
        File link = new File(tmp.getRoot(), "link.txt");
        Files.createSymbolicLink(link.toPath(), target.toPath());
        for (File f : new File[] {tmp.newFolder("dir"), link}) {
            assertFalse(f.getName(), holds("PUT", f, "If-None-Match", "*"));
            assertTrue(f.getName(), holds("PUT", f, "If-Match", "*"));
            assertFalse(f.getName(), holds("PUT", f, "If-Match", "\"a\""));
        }
    }

    /** A request input that counts the reads that reach it. */
    private static final class CountingInput extends ByteArrayInputStream {
        final AtomicInteger reads = new AtomicInteger();

        CountingInput(byte[] bytes) {
            super(bytes);
        }

        @Override
        public synchronized int read() {
            reads.incrementAndGet();
            return super.read();
        }

        @Override
        public synchronized int read(byte[] b, int off, int len) {
            reads.incrementAndGet();
            return super.read(b, off, len);
        }

        @Override
        public synchronized long skip(long n) {
            reads.incrementAndGet();
            return super.skip(n);
        }
    }

    /** Dispatches {@code ex} with {@code input} as its request body. */
    private static void dispatch(DefaultRestApp app, RecordingExchange ex, InputStream input) {
        app.dispatcher().handle((HttpExchange) Proxy.newProxyInstance(HttpExchange.class.getClassLoader(),
                new Class<?>[] {HttpExchange.class}, (proxy, method, args) -> {
                    if (method.getName().equals("requestBody")) {
                        return input;
                    }
                    try {
                        return method.invoke(ex, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }));
    }

    // IR-HTTP-017 AC-9
    @Test
    public void IR_HTTP_017_AC9_failingPutAndDeleteLeaveTheFileAndTheBodyUntouched() throws IOException {
        File f = file("a.txt", "one", MODIFIED);
        long modified = f.lastModified();
        DefaultRestApp app = new DefaultRestApp();
        app.put("/f", (req, res) -> {
            req.checkPreconditions(f);
            try (InputStream in = req.bodyStream()) {
                Files.copy(in, f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            res.sendStatus(204);
        });
        app.delete("/f", (req, res) -> {
            req.checkPreconditions(f);
            assertTrue(f.delete());
            res.sendStatus(204);
        });
        app.freeze();
        byte[] body = "new content".getBytes(StandardCharsets.UTF_8);
        String[][] failing = {{"If-Match", "\"x\""}, {"If-Unmodified-Since", SECOND_BEFORE}, {"If-None-Match", "*"}};
        for (String method : new String[] {"PUT", "DELETE"}) {
            for (String[] header : failing) {
                String what = method + " " + header[0];
                CountingInput input = new CountingInput(body);
                RecordingExchange ex = new RecordingExchange(method, "/f", header[0], header[1],
                        "Content-Length", String.valueOf(body.length));
                dispatch(app, ex, input);
                assertEquals(what, 412, ex.status);
                assertEquals(what, 0, input.reads.get());
                assertArrayEquals(what, "one".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(f.toPath()));
                assertEquals(what, modified, f.lastModified());
            }
        }

        CountingInput input = new CountingInput(body);
        RecordingExchange put = new RecordingExchange("PUT", "/f", "If-Match", "*");
        dispatch(app, put, input);
        assertEquals(204, put.status);
        assertNotEquals("the counter sees a read", 0, input.reads.get());
        assertArrayEquals(body, Files.readAllBytes(f.toPath()));
        RecordingExchange delete = new RecordingExchange("DELETE", "/f", "If-Match", "*");
        dispatch(app, delete, new CountingInput(new byte[0]));
        assertEquals(204, delete.status);
        assertFalse(f.exists());
    }

    // IR-HTTP-017 AC-10
    @Test
    public void IR_HTTP_017_AC10_extendedMethodTokenIsAWrite() throws IOException {
        File f = file("a.txt", "one", MODIFIED);
        assertTrue(holds("MOVE", TAG, MODIFIED));
        assertTrue(holds("MOVE", TAG, MODIFIED, "If-Match", TAG));
        assertFalse(holds("MOVE", TAG, MODIFIED, "If-Match", "\"b\""));
        assertFalse(holds("MOVE", TAG, MODIFIED, "If-None-Match", "*"));
        assertTrue(holds("MOVE", null, -1, "If-None-Match", "*"));
        assertTrue(holds("MOVE", f, "If-Match", "*"));
        assertFalse(holds("MOVE", f, "If-None-Match", "*"));
    }

    // IR-HTTP-017 AC-12
    @Test
    public void IR_HTTP_017_AC12_invalidArgumentsThrowBeforeAnyHeaderIsEvaluated() {
        String[] invalidTags = {"", "a", "\"", "\"a", "a\"", "\"a\"b", " \"a\"", "\"a\" ", "\"a b\"", "\"a\"\"",
            "\"a\", \"b\"", "*", "W/", "W/a", "w/\"a\"", "W/ \"a\"", "\"\u0001\"", "\"\u007f\"", "\"\u0100\""};
        String[][] headers = {{}, {"If-Match", "\"x\""}, {"If-Match", "*"}};
        for (String[] h : headers) {
            for (String tag : invalidTags) {
                assertIllegal(tag, thrown("PUT", req -> req.checkPreconditions(tag, MODIFIED), h));
                assertIllegal(tag, thrown("PUT", req -> req.checkPreconditions(tag, -1), h));
            }
            for (long time : new long[] {-2, Long.MIN_VALUE}) {
                assertIllegal("" + time, thrown("PUT", req -> req.checkPreconditions(TAG, time), h));
                assertIllegal("" + time, thrown("PUT", req -> req.checkPreconditions(null, time), h));
            }
        }
        for (String tag : new String[] {"\"\"", "W/\"\"", "\"a,b\"", "\"!#~\u0080\u00ff\"", "W/\"a\""}) {
            assertNull(tag, thrown("PUT", req -> req.checkPreconditions(tag, -1)));
        }
    }

    private static void assertIllegal(String argument, @Nullable Throwable e) {
        assertNotNull(argument + " was accepted", e);
        assertEquals(argument, IllegalArgumentException.class, e.getClass());
    }
}
