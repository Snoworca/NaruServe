package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The preconditions of file answers over a real TinyHttpd socket. */
public class PreconditionSocketTest {

    private static final String LAST_MODIFIED = ClosingSource.LAST_MODIFIED;
    private static final String OLDER = "Mon, 13 Nov 2023 00:00:00 GMT";

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
    private final AtomicReference<ClosingSource> source = new AtomicReference<>();
    private int port;

    @Before
    public void start() throws IOException {
        File file = tmp.newFile("k.bin");
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(new byte[1000]);
        }
        assertTrue(file.setLastModified(ClosingSource.MODIFIED));
        app.staticFiles("/static", tmp.getRoot());
        app.get("/file", (req, res) -> res.file(file));
        app.get("/download", (req, res) -> res.download(file, "k.bin"));
        app.get("/source", (req, res) -> {
            source.set(new ClosingSource(1000));
            res.file(source.get(), "text/plain");
        });
        app.get("/source-download", (req, res) -> res.download(new ClosingSource(1000), "k.bin"));
        port = app.listen(0).port();
    }

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    private String send(String method, String path, String... headers) throws IOException {
        return Http.send(port, Http.get(path, headers).replace("GET ", method + " "));
    }

    private void assertAnswer(int status, int body, String path, String... headers) throws IOException {
        String answer = send("GET", path, headers);
        assertEquals(answer, status, Http.status(answer));
        assertEquals(path, body, Http.body(answer).length());
    }

    @Test(timeout = 60000)
    public void FR_STATIC_012_AC10_theCasesPassOverASocket() throws Exception { // FR-STATIC-012 AC-10
        for (String path : new String[] {"/static/k.bin", "/file", "/download", "/source", "/source-download"}) {
            String whole = send("GET", path);
            String tag = Http.header(whole, "ETag");
            assertEquals(LAST_MODIFIED, Http.header(whole, "Last-Modified"));
            for (String[] failing : new String[][] {{"If-Match: \"other\""}, {"If-Unmodified-Since: " + OLDER},
                {"If-Match: \"other\"", "If-None-Match: " + tag}, {"If-Match: \"other\"", "Range: bytes=0-99"},
                {"If-Unmodified-Since: " + OLDER, "Range: bytes=1000-"}}) {
                String get = send("GET", path, failing);
                assertEquals(get, 412, Http.status(get));
                assertEquals(tag, Http.header(get, "ETag"));
                assertEquals(LAST_MODIFIED, Http.header(get, "Last-Modified"));
                assertTrue(get, Http.body(get).startsWith("<!DOCTYPE html>"));
                String head = send("HEAD", path, failing);
                assertEquals(head, 412, Http.status(head));
                assertEquals("", Http.body(head));
            }
            for (String holding : new String[] {"If-Match: \"x\", " + tag, "If-Unmodified-Since: " + LAST_MODIFIED}) {
                assertAnswer(200, 1000, path, holding);
                assertAnswer(304, 0, path, holding, "If-None-Match: " + tag);
                assertAnswer(304, 0, path, holding, "If-Modified-Since: " + LAST_MODIFIED);
                assertAnswer(206, 100, path, holding, "Range: bytes=0-99");
            }
        }
    }

    @Test(timeout = 30000)
    public void FR_STATIC_012_AC7_a412ClosesTheSourceOnceOverASocket() throws Exception { // FR-STATIC-012 AC-7
        assertEquals(412, Http.status(send("GET", "/source", "If-Match: \"other\"")));
        source.get().eventsOnceClosed();
        app.shutdown(2, TimeUnit.SECONDS);
        assertEquals(Collections.singletonList("source.close"), source.get().events());
    }
}
