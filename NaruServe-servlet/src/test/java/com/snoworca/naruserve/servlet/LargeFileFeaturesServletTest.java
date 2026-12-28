package com.snoworca.naruserve.servlet;

import static com.snoworca.naruserve.testing.TransferRoutes.RATE;
import static com.snoworca.naruserve.testing.TransferRoutes.SIZE;
import static com.snoworca.naruserve.testing.TransferRoutes.WAIT_NANOS;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.servlet.SharedApp.Reply;
import com.snoworca.naruserve.testing.ClosingSource;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

/** The features of 0.13.0 for large files on the servlet adapter, over Jetty and the real clock. */
public class LargeFileFeaturesServletTest {

    private static final long TIB = 1099511627776L;
    /** The wait of a throttled transfer without a margin for timers. */
    private static final long LEAST_NANOS = WAIT_NANOS * 2 / 3;
    private static final String CURRENT = "\"v1\"";

    @Rule
    public final ContainerRule web = new ContainerRule();

    private final List<String> progress = new CopyOnWriteArrayList<>();
    private RestApp app;
    private File file;

    @Before
    public void start() throws Exception {
        file = SharedApp.tempFile();
        app = SharedApp.onJetty(web, "/*", this::routes);
    }

    @After
    public void stop() throws Exception {
        app.shutdown(5, TimeUnit.SECONDS);
        assertTrue(file.delete());
    }

    private void routes(RestApp routes) {
        routes.get("/source", (req, res) -> res.file(new ClosingSource(SIZE), "application/octet-stream"));
        routes.get("/file", (req, res) -> res.file(file));
        routes.put("/resource", (req, res) -> {
            req.checkPreconditions(CURRENT, -1);
            res.send("changed");
        });
        routes.get("/slow", (req, res) -> {
            res.throttle(RATE).onProgress(this::report);
            res.file(new ClosingSource(SIZE), "application/octet-stream");
        });
        routes.post("/slow", (req, res) -> {
            req.throttle(RATE).onProgress(this::report);
            res.send(count(req.bodyStream()));
        });
        routes.post("/large", (req, res) -> res.send(count(req.bodyStream(TIB))));
    }

    private void report(long transferred, long total) {
        progress.add(transferred + " of " + total);
    }

    private static String count(InputStream in) throws IOException {
        byte[] buffer = new byte[1024];
        int bytes = 0;
        for (int n; (n = in.read(buffer)) > 0; ) {
            bytes += n;
        }
        return bytes + " bytes";
    }

    /** Sends a request to {@code /slow} and returns its answer once it took as long as the throttle asks for. */
    private Reply slow(String method, byte[] body) throws IOException {
        long start = System.nanoTime();
        Reply reply = SharedApp.http(web.port(), method, "/slow", body);
        long took = System.nanoTime() - start;
        assertEquals(200, reply.status);
        assertTrue(took + " ns", took >= LEAST_NANOS);
        return reply;
    }

    /** The last call names the whole transfer, and no call goes back. */
    private void assertProgress() throws InterruptedException {
        String last = SIZE + " of " + SIZE;
        assertTrue(progress.toString(), SharedApp.until(() -> progress.contains(last), 5, TimeUnit.SECONDS));
        assertEquals(progress.toString(), last, progress.get(progress.size() - 1));
        assertEquals(1, Collections.frequency(progress, last));
    }

    private static byte[] sourceBytes(int from, int to) {
        byte[] bytes = new byte[to - from];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (from + i);
        }
        return bytes;
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_aContentSourceAnswersARangeWith206() throws Exception {
        Reply part = SharedApp.http(web.port(), "GET", "/source", null, "Range", "bytes=300-309");
        assertEquals(206, part.status);
        assertEquals("bytes 300-309/" + SIZE, part.header("Content-Range"));
        assertArrayEquals(sourceBytes(300, 310), part.body);
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_aFileAnswersAFailedPreconditionWith412() throws Exception {
        assertEquals(412, SharedApp.http(web.port(), "GET", "/file", null, "If-Match", "\"other\"").status);
        Reply current = SharedApp.http(web.port(), "GET", "/file", null, "If-Match", "*");
        assertEquals(200, current.status);
        assertArrayEquals(SharedApp.FILE_BYTES, current.body);
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_checkPreconditionsRefusesALostUpdateWith412() throws Exception {
        assertEquals(412, SharedApp.http(web.port(), "PUT", "/resource", new byte[1], "If-Match", "\"v0\"").status);
        Reply changed = SharedApp.http(web.port(), "PUT", "/resource", new byte[1], "If-Match", CURRENT);
        assertEquals(200, changed.status);
        assertEquals("changed", changed.text());
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_aDownloadIsThrottledAndReported() throws Exception {
        assertArrayEquals(sourceBytes(0, SIZE), slow("GET", null).body);
        assertProgress();
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_aBodyStreamUploadIsThrottledAndReported() throws Exception {
        assertEquals(SIZE + " bytes", slow("POST", new byte[SIZE]).text());
        assertProgress();
    }

    // OPS-REL-018 AC-8
    @Test(timeout = 30000)
    public void OPS_REL_018_AC8_bodyStreamTakesALimitOfOneTebibyte() throws Exception {
        Reply reply = SharedApp.http(web.port(), "POST", "/large", Arrays.copyOf(SharedApp.FILE_BYTES, 3000));
        assertEquals(200, reply.status);
        assertEquals("3000 bytes", reply.text());
    }
}
