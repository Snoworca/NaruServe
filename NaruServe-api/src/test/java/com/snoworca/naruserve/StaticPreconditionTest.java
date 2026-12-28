package com.snoworca.naruserve;

import static com.snoworca.naruserve.StaticConditionalTest.LAST_MODIFIED;
import static com.snoworca.naruserve.StaticConditionalTest.MODIFIED;
import static com.snoworca.naruserve.StaticConditionalTest.bytes;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeFalse;

import com.snoworca.naruserve.ContentSourceApiTest.RecordingSource;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;

/** If-Match and If-Unmodified-Since on every file answer: 412 first, then the conditions of FR-STATIC-009 and -010. */
public class StaticPreconditionTest {

    private static final String TAG = StaticRangeTest.ETAG;
    private static final String OLDER = "Mon, 13 Nov 2023 00:00:00 GMT";
    private static final String NEWER = "Wed, 15 Nov 2023 00:00:00 GMT";
    private static final String PART = "bytes=0-99";
    private static final String TYPE = "application/octet-stream";
    /** One path per kind of file answer, each of the same 1000 bytes, tag and time. */
    private static final String[] PATHS = {"/static/k.bin", "/file", "/download", "/source", "/source-download"};
    private static final String[][] FAILING = {{"If-Match", "\"other\""}, {"If-Match", "W/" + TAG},
        {"If-Match", "\"other\"", "If-Unmodified-Since", NEWER}, {"If-Unmodified-Since", OLDER}};
    private static final String[][] HOLDING = {{"If-Match", TAG}, {"If-Match", "\"other\", " + TAG},
        {"If-Match", "\"other\"", "If-Match", TAG}, {"If-Match", "*"}, {"If-Match", TAG, "If-Unmodified-Since", OLDER},
        {"If-Unmodified-Since", LAST_MODIFIED}, {"If-Unmodified-Since", NEWER}, {"If-Unmodified-Since", "garbage"}};

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private final TestApp t = TestApp.create();

    @Before
    public void routes() throws IOException {
        File file = bytes(new File(tmp.getRoot(), "k.bin"), 1000);
        t.app().staticFiles("/static", tmp.getRoot());
        for (Method method : new Method[] {Method.GET, Method.POST}) {
            t.app().method(method.name(), "/file", (req, res, next) -> res.file(file));
            t.app().method(method.name(), "/download", (req, res, next) -> res.download(file, "k.bin"));
            t.app().method(method.name(), "/source", (req, res, next) -> res.file(source(), TYPE));
            t.app().method(method.name(), "/source-download", (req, res, next) -> res.download(source(), "k.bin"));
        }
    }

    private static ContentSource source() {
        return new RecordingSource(1000, MODIFIED, TAG);
    }

    private static String[] join(String[] a, String... b) {
        String[] all = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        return all;
    }

    private void assertStatus(int status, String method, String path, String... headers) {
        ClientResponse r = t.send(method, path, headers);
        assertEquals(method + " " + path + " " + Arrays.toString(headers), status, r.status());
        if (method.equals("HEAD") || status == 304) {
            assertEquals(0, r.body().length);
        } else if (status < 300) {
            assertEquals(status == 206 ? 100 : 1000, r.body().length);
        }
    }

    @Test
    public void FR_STATIC_012_AC1_aFailingPreconditionIs412() { // FR-STATIC-012 AC-1
        for (String path : PATHS) {
            for (String method : new String[] {"GET", "HEAD"}) {
                for (String[] failing : FAILING) {
                    assertStatus(412, method, path, failing);
                }
            }
        }
    }

    // FR-STATIC-012 AC-1, FR-STATIC-012 AC-5: -1 ms is a real time of a file, not the -1 of an unknown one
    @Test
    public void FR_STATIC_012_AC1_AC5_aFileFromAroundTheEpochHasATimeToo() throws IOException {
        File file = new File(tmp.getRoot(), "k.bin");
        for (long millis : new long[] {-86400000L, -1000L, -1L, 0L, 1L}) {
            Files.setLastModifiedTime(file.toPath(), FileTime.fromMillis(millis));
            for (String path : new String[] {"/static/k.bin", "/file", "/download"}) {
                ClientResponse whole = t.send("GET", path);
                String modified = whole.header("Last-Modified");
                assertNotNull(path + " " + millis, modified);
                assertStatus(200, "GET", path, "If-Unmodified-Since", modified);
                ClientResponse refused = t.send("GET", path, "If-Unmodified-Since", "Fri, 01 Jan 1960 00:00:00 GMT");
                assertEquals(path + " " + millis, 412, refused.status());
                assertEquals(modified, refused.header("Last-Modified"));
                assertEquals(whole.header("ETag"), refused.header("ETag"));
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC2_the412WinsOverEveryOtherCondition() { // FR-STATIC-012 AC-2
        String[][] others = {{"If-None-Match", TAG}, {"If-None-Match", "*"}, {"If-Modified-Since", LAST_MODIFIED},
            {"Range", PART}, {"Range", PART, "If-Range", TAG}, {"Range", "bytes=1000-"}};
        for (String path : PATHS) {
            for (String[] failing : FAILING) {
                for (String[] other : others) {
                    assertStatus(412, "GET", path, join(failing, other));
                    assertStatus(412, "HEAD", path, join(failing, other));
                }
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC3_aHoldingPreconditionLeavesTheOtherRules() { // FR-STATIC-012 AC-3
        for (String path : PATHS) {
            for (String[] holding : HOLDING) {
                assertStatus(200, "GET", path, holding);
                assertStatus(200, "HEAD", path, holding);
                assertStatus(304, "GET", path, join(holding, "If-None-Match", TAG));
                assertStatus(304, "GET", path, join(holding, "If-Modified-Since", LAST_MODIFIED));
                assertStatus(200, "GET", path, join(holding, "If-None-Match", "\"x\"", "If-Modified-Since", NEWER));
                assertStatus(206, "GET", path, join(holding, "Range", PART));
                assertStatus(206, "GET", path, join(holding, "Range", PART, "If-Range", TAG));
                assertStatus(200, "GET", path, join(holding, "Range", PART, "If-Range", "\"x\""));
                assertStatus(416, "GET", path, join(holding, "Range", "bytes=1000-"));
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC4_the412IsAnHttpExceptionForTheApp() { // FR-STATIC-012 AC-4
        t.app().get("/thrown", (req, res) -> {
            throw new HttpException(412);
        });
        String[] headers = {"Content-Type", "Content-Security-Policy", "X-Content-Type-Options", "Cache-Control",
            "Content-Disposition", "Accept-Ranges"};
        ClientResponse thrown = t.send("GET", "/thrown");
        String page = thrown.text().substring(0, thrown.text().indexOf("HttpException<br>")); // the stack trace differs
        for (String path : PATHS) {
            ClientResponse r = t.send("GET", path, FAILING[0]);
            for (String header : headers) {
                assertEquals(path + " " + header, thrown.header(header), r.header(header));
            }
            assertTrue(r.text(), r.text().startsWith(page + "HttpException<br>"));
            assertEquals(0, t.send("HEAD", path, FAILING[0]).body().length);
        }
    }

    @Test
    public void FR_STATIC_012_AC4_the412TakesNoCachePolicyOfItsMount() { // FR-STATIC-012 AC-4
        t.app().staticFiles("/cached", tmp.getRoot(), o -> o.cache("**", CachePolicy.publicFor(1, TimeUnit.DAYS)));
        for (String method : new String[] {"GET", "HEAD"}) {
            assertEquals("public, max-age=86400", t.send(method, "/cached/k.bin").header("Cache-Control"));
            for (String[] failing : FAILING) {
                ClientResponse r = t.send(method, "/cached/k.bin", failing);
                assertEquals(412, r.status());
                assertEquals("as for any other HttpException", t.send(method, "/cached/none").header("Cache-Control"),
                        r.header("Cache-Control"));
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC4_anOnErrorHandlerAnswersThe412() { // FR-STATIC-012 AC-4
        AtomicReference<Throwable> seen = new AtomicReference<>();
        t.app().onError((error, req, res) -> {
            seen.set(error);
            res.status(((HttpException) error).status()).send("changed");
        });
        for (String path : PATHS) {
            seen.set(null);
            ClientResponse r = t.send("GET", path, FAILING[3]);
            assertEquals(path, HttpException.class, seen.get().getClass());
            assertEquals(path, 412, r.status());
            assertNull(path, r.header("Content-Disposition"));
            assertNull(path, r.header("Accept-Ranges"));
            assertEquals(path, "changed", r.text());
        }
    }

    @Test
    public void FR_STATIC_012_AC5_the412CarriesTheValidatorsOfThe200() { // FR-STATIC-012 AC-5
        for (String path : PATHS) {
            for (String method : new String[] {"GET", "HEAD"}) {
                ClientResponse r = t.send(method, path, FAILING[0]);
                assertEquals(path, TAG, r.header("ETag"));
                assertEquals(path, LAST_MODIFIED, r.header("Last-Modified"));
                assertEquals(path, 1, r.headers().stream().filter(h -> h.getKey().equalsIgnoreCase("ETag")).count());
            }
        }
        t.app().get("/no-time", (req, res) -> res.file(new RecordingSource(1000, -1, TAG), TYPE));
        t.app().get("/no-tag", (req, res) -> res.file(new RecordingSource(1000, MODIFIED, null), TYPE));
        ClientResponse noTime = t.send("GET", "/no-time", FAILING[0]);
        assertEquals(412, noTime.status());
        assertEquals(TAG, noTime.header("ETag"));
        assertNull(noTime.header("Last-Modified"));
        assertStatus(200, "GET", "/no-time", "If-Unmodified-Since", OLDER); // no time, so no date condition
        ClientResponse noTag = t.send("GET", "/no-tag", "If-Match", TAG);
        assertEquals(412, noTag.status());
        assertNull(noTag.header("ETag"));
        assertEquals(LAST_MODIFIED, noTag.header("Last-Modified"));
        assertStatus(200, "GET", "/no-tag", "If-Match", "*");
    }

    /** The calls of every resolver the app reads files through from now on. */
    private List<String> recordResolverCalls() throws Exception {
        List<String> calls = Collections.synchronizedList(new ArrayList<>());
        t.start();
        Object dispatcher = t.app().getClass().getDeclaredMethod("dispatcher").invoke(t.app());
        Field field = dispatcher.getClass().getDeclaredField("statics");
        field.setAccessible(true);
        Object statics = field.get(dispatcher);
        Class<?> tap = Class.forName("com.snoworca.naruserve.internal.FileResponder$ResolverTap");
        java.lang.reflect.Method install = statics.getClass().getDeclaredMethod("resolverTap", tap);
        install.setAccessible(true);
        ClassLoader loader = tap.getClassLoader();
        install.invoke(statics, Proxy.newProxyInstance(loader, new Class<?>[] {tap}, (p, wrap, resolver) ->
                Proxy.newProxyInstance(loader, new Class<?>[] {ResourceResolver.class}, (q, method, args) -> {
                    calls.add(method.getName());
                    try {
                        return method.invoke(resolver[0], args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                })));
        return calls;
    }

    @Test
    public void FR_STATIC_012_AC6_a412OpensNoFile() throws Exception { // FR-STATIC-012 AC-6
        List<String> calls = recordResolverCalls();
        for (String path : new String[] {"/static/k.bin", "/file", "/download"}) {
            calls.clear();
            assertStatus(200, "GET", path);
            assertTrue(path + calls, calls.contains("open"));
            for (String[] failing : FAILING) {
                for (String[] range : new String[][] {{}, {"Range", PART}}) {
                    calls.clear();
                    ClientResponse r = t.send("GET", path, join(failing, range));
                    assertEquals(412, r.status());
                    assertTrue(path + calls, calls.contains("length") && !calls.contains("open"));
                    assertTrue(r.text(), r.text().startsWith("<!DOCTYPE html>"));
                }
            }
        }
    }

    // FR-STATIC-012 AC-6: the recording resolver above takes its own branch, so the resolver of an app is checked with a
    // file that cannot be opened
    @Test
    public void FR_STATIC_012_AC6_aFileThatCannotBeOpenedStillGives412() {
        File file = new File(tmp.getRoot(), "k.bin");
        assertTrue(file.setReadable(false, false));
        assumeFalse("this user reads every file", file.canRead());
        for (String path : new String[] {"/static/k.bin", "/file", "/download"}) {
            assertNotEquals(path, 200, t.send("GET", path).status());
            for (String[] failing : FAILING) {
                assertStatus(412, "GET", path, failing);
                assertStatus(412, "GET", path, join(failing, "Range", PART));
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC7_a412ClosesTheUnopenedSourceOnce() { // FR-STATIC-012 AC-7
        AtomicReference<@Nullable ClosingSource> used = new AtomicReference<>();
        t.app().get("/closing", (req, res) -> {
            used.set(new ClosingSource(1000));
            res.file(used.get(), TYPE);
        });
        for (String method : new String[] {"GET", "HEAD"}) {
            for (String[] failing : FAILING) {
                assertStatus(412, method, "/closing", failing);
                assertEquals(Collections.singletonList("source.close"), used.get().events());
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC8_otherMethodsIgnoreThePreconditions() { // FR-STATIC-012 AC-8
        for (String path : PATHS) {
            if (path.startsWith("/static")) {
                continue; // a static file answers GET and HEAD only
            }
            for (String[] failing : FAILING) {
                assertStatus(200, "POST", path, failing);
                assertStatus(200, "POST", path, join(failing, "If-None-Match", TAG, "Range", PART));
            }
        }
    }

    @Test
    public void FR_STATIC_012_AC4_aCallOnAStartedAnswerIsStillAnIllegalState() throws IOException { // FR-STATIC-012 AC-4
        File file = new File(tmp.getRoot(), "k.bin");
        List<Throwable> thrown = Collections.synchronizedList(new ArrayList<>());
        t.app().get("/twice", (req, res) -> {
            res.send("first");
            for (Runnable second : new Runnable[] {() -> res.file(file), () -> res.download(file, "k.bin"),
                () -> res.file(source(), TYPE), () -> res.download(source(), "k.bin")}) {
                try {
                    second.run();
                } catch (RuntimeException e) {
                    thrown.add(e);
                }
            }
        });
        ClientResponse r = t.send("GET", "/twice", FAILING[0]);
        assertEquals(200, r.status());
        assertEquals("first", r.text());
        assertEquals(4, thrown.size());
        for (Throwable e : thrown) {
            assertEquals(IllegalStateException.class, e.getClass());
        }
    }

    @Test
    public void FR_STATIC_012_AC9_withoutTheTwoHeadersNothingChanges() { // FR-STATIC-012 AC-9
        Result r = JUnitCore.runClasses(StaticConditionalTest.class, StaticRangeTest.class);
        assertTrue(r.getFailures().toString(), r.wasSuccessful());
        assertTrue(r.getRunCount() > 10);
        assertStatus(404, "GET", "/static/missing.bin", "If-Match", "*"); // a missing file stays 404
    }

    @Test
    public void FR_STATIC_012_AC10_theCasesPassInMemory() { // FR-STATIC-012 AC-10
        for (String path : PATHS) {
            assertStatus(412, "GET", path, "If-Match", "\"other\"");
            assertStatus(304, "GET", path, "If-Match", TAG, "If-None-Match", TAG);
            assertStatus(206, "GET", path, "If-Match", TAG, "Range", PART);
            ClientResponse whole = t.send("GET", path, "If-Unmodified-Since", LAST_MODIFIED);
            assertEquals(200, whole.status());
            assertArrayEquals(ContentSourceApiTest.content(0, 1000), whole.body());
        }
    }
}
