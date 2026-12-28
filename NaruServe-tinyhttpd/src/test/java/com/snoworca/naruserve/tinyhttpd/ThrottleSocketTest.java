package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.ExchangeTap;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.testing.ThrottleCases;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;

/** The rate of a throttled transfer over a socket, taken at the server, and what does and does not end one. */
public class ThrottleSocketTest {

    private static final int MIB = 1048576;
    /** The read buffer of an upload route: larger than the one of the engine, as an app that stores files has it. */
    private static final int READ_BUFFER = 65536;
    private static final List<String> READ_AND_CLOSED =
            Arrays.asList("open(0)", "read", "stream.close", "source.close");

    private final ExchangeTap tap = new ExchangeTap(new TinyHttpdAdapter());
    private final RecordingLogger log = new RecordingLogger();
    private final RestApp app = RestApp.builder().httpAdapter(tap).jsonCodec(new StubJsonCodec()).logger(log).build();

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    private static Socket request(int port, String head) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(20000);
        socket.getOutputStream().write((head + "\r\nHost: 127.0.0.1\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
        return socket;
    }

    /** Reads the head and then {@code length} body bytes, or fewer when the server closes. */
    private static long download(Socket socket, long length) throws IOException {
        InputStream in = socket.getInputStream();
        String head = RawResponseSocketTest.readHead(in);
        assertEquals(head, 200, Http.status(head));
        byte[] b = new byte[65536];
        long received = 0;
        for (int n; received < length && (n = in.read(b, 0, (int) Math.min(b.length, length - received))) >= 0; ) {
            received += n;
        }
        return received;
    }

    private static long drain(Request req) throws IOException {
        return drain(req, 65536);
    }

    private static long drain(Request req, int buffer) throws IOException {
        InputStream in = req.bodyStream(1L << 30);
        byte[] b = new byte[buffer];
        long taken = 0;
        for (int n; (n = in.read(b)) >= 0; ) {
            taken += n;
        }
        return taken;
    }

    /** Sends {@code length} bytes without pause and returns the answer. */
    private static String upload(int port, String path, int length) throws IOException {
        try (Socket socket = request(port, "POST " + path + " HTTP/1.1\r\nContent-Length: " + length)) {
            OutputStream out = socket.getOutputStream();
            byte[] b = new byte[65536];
            for (int sent = 0; sent < length; sent += b.length) {
                out.write(b, 0, Math.min(b.length, length - sent));
            }
            String head = RawResponseSocketTest.readHead(socket.getInputStream());
            byte[] body = new byte[Integer.parseInt(Http.header(head, "Content-Length"))];
            new java.io.DataInputStream(socket.getInputStream()).readFully(body);
            return Http.status(head) + " " + new String(body, StandardCharsets.ISO_8859_1);
        }
    }

    private static void assertRate(double rate, ExchangeTap.Span span) {
        assertTrue(span.seconds() + " s", span.seconds() >= 4.5);
        assertTrue(span.rate() + " of " + rate, span.rate() >= 0.9 * rate && span.rate() <= 1.1 * rate);
    }

    @Test(timeout = 60000)
    public void PERF_HTTP_001_AC1_aDownloadKeepsItsRate() throws Exception { // PERF-HTTP-001 AC-1
        int length = 11 * MIB / 2;
        app.get("/x", (req, res) -> res.throttle(MIB).send(new byte[length]));
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            assertEquals(length, download(socket, length));
        }
        assertEquals(length, tap.written().bytes());
        assertRate(MIB, tap.written());
    }

    @Test(timeout = 60000)
    public void PERF_HTTP_001_AC2_anUploadKeepsItsRate() throws Exception { // PERF-HTTP-001 AC-2
        int length = 11 * MIB / 2;
        app.post("/x", (req, res) -> {
            req.throttle(MIB);
            res.send("" + drain(req, MIB)); // more than a tenth of a second at the rate, and than one engine read
        });
        assertEquals("200 " + length, upload(app.listen(0).port(), "/x", length));
        assertEquals(length, tap.read().bytes());
        assertRate(MIB, tap.read());
    }

    @Test(timeout = 60000)
    public void PERF_HTTP_001_AC3_aRateBelowOneBufferPerSecondIsKeptToo() throws Exception { // PERF-HTTP-001 AC-3
        app.get("/x", (req, res) -> res.throttle(1000).send(new byte[5000]));
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            assertEquals(5000, download(socket, 5000));
        }
        assertRate(1000, tap.written());
    }

    @Test(timeout = 60000)
    public void FR_HTTP_041_AC10_aFailingListenerLeavesTheConnectionUsable() throws Exception { // FR-HTTP-041 AC-10
        AtomicInteger calls = new AtomicInteger();
        ProgressListener failing = (transferred, total) -> {
            calls.incrementAndGet();
            throw new IOException("listener");
        };
        app.get("/x", (req, res) -> res.throttle(100000).onProgress(failing).send(new byte[60000]));
        app.post("/x", (req, res) -> {
            req.throttle(100000).onProgress(failing);
            res.send("" + drain(req));
        });
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            for (int i = 0; i < 2; i++) {
                assertEquals(60000, download(socket, 60000));
                socket.getOutputStream().write(("POST /x HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 40000\r\n\r\n"
                        + new String(new char[40000])).getBytes(StandardCharsets.ISO_8859_1));
                assertEquals(5, download(socket, 5));
                socket.getOutputStream().write("GET /x HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
                        .getBytes(StandardCharsets.ISO_8859_1));
            }
            assertEquals(60000, download(socket, 60000));
        }
        assertTrue("" + calls, calls.get() > 5);
        assertEquals("one entry per transfer", 5, log.errors.size());
    }

    // REL-HTTP-001 AC-2: 2.25 MiB in 8.6 seconds, a quarter of the rate that a client must keep
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC2_theBodyRateGuardDoesNotCountTheWaits() throws Exception {
        int length = 9 * MIB / 4;
        app.server(o -> o.minBodyRate(MIB));
        app.post("/x", (req, res) -> {
            req.throttle(MIB / 4);
            res.send("" + drain(req, READ_BUFFER));
        });
        assertEquals("200 " + length, upload(app.listen(0).port(), "/x", length));
        assertTrue(tap.read().seconds() + " s", tap.read().seconds() >= 8);
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC3_theWriteTimeoutDoesNotCountTheWaits() throws Exception { // REL-HTTP-001 AC-3
        app.server(o -> o.writeTimeout(1, TimeUnit.SECONDS));
        app.get("/x", (req, res) -> res.throttle(100000).send(new byte[530000]));
        app.get("/slow", (req, res) -> res.throttle(1).send("abc")); // each wait is as long as the timeout
        int port = app.listen(0).port();
        try (Socket socket = request(port, "GET /x HTTP/1.1"); Socket slow = request(port, "GET /slow HTTP/1.1")) {
            assertEquals(530000, download(socket, 530000));
            assertEquals(3, download(slow, 3));
        }
        assertEquals(log.lines.toString(), 0, log.count("ERROR"));
    }

    // REL-HTTP-001 AC-4: the default minBodyRate of 240 bytes per second
    @Test(timeout = 60000)
    public void REL_HTTP_001_AC4_aDripFedUploadIsStillAnswered408() throws Exception {
        app.post("/x", (req, res) -> {
            req.throttle(MIB);
            res.send("" + drain(req, READ_BUFFER));
        });
        try (Socket socket = request(app.listen(0).port(), "POST /x HTTP/1.1\r\nContent-Length: 100000")) {
            Thread drip = new Thread(() -> {
                try {
                    for (int i = 0; i < 1000; i++) {
                        socket.getOutputStream().write('x');
                        Thread.sleep(100);
                    }
                } catch (Exception closed) {
                    // the server closed the connection
                }
            }, "drip");
            drip.setDaemon(true);
            drip.start();
            assertEquals(408, Http.status(RawResponseSocketTest.readHead(socket.getInputStream())));
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC4_aClientThatStopsReadingIsStillCutOff() throws Exception { // REL-HTTP-001 AC-4
        app.server(o -> o.writeTimeout(1, TimeUnit.SECONDS));
        ClosingSource source = new ClosingSource(1L << 40);
        app.get("/x", (req, res) -> res.throttle(20L * MIB).file(source, "text/plain"));
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            assertEquals('H', socket.getInputStream().read());
            assertEquals(READ_AND_CLOSED, source.eventsOnceClosed());
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC6_anAbortEndsTheWaitAtOnce() throws Exception { // REL-HTTP-001 AC-5, REL-HTTP-001 AC-6
        ThrottleCases cases = new ThrottleCases();
        cases.define(app);
        int port = app.listen(0).port();
        cases.exerciseAbort(port, t -> t.response().abort(null));
        cases.exerciseAbort(port, t -> tap.exchange().abort());
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC8_aClientThatLeavesEndsTheTransfer() throws Exception { // REL-HTTP-001 AC-8
        ClosingSource source = new ClosingSource(1L << 40);
        app.get("/x", (req, res) -> res.throttle(200000).file(source, "text/plain"));
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            assertEquals('H', socket.getInputStream().read());
        }
        assertEquals(READ_AND_CLOSED, source.eventsOnceClosed());
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_aShutdownEndsEveryWait() throws Exception { // REL-HTTP-001 AC-9
        ThrottleCases cases = new ThrottleCases();
        cases.define(app);
        cases.exerciseShutdown(app.listen(0).port(), app);
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_aMinuteLongDownloadEndsWithinTheShutdown() throws Exception { // REL-HTTP-001 AC-9
        CountDownLatch started = new CountDownLatch(1);
        app.get("/x", (req, res) -> res.throttle(10).onProgress((transferred, total) -> started.countDown())
                .send(new byte[600]));
        try (Socket socket = request(app.listen(0).port(), "GET /x HTTP/1.1")) {
            assertTrue(started.await(10, TimeUnit.SECONDS));
            app.shutdown(10, TimeUnit.SECONDS);
            assertEquals(600, download(socket, 600));
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC10_aShutdownTimeoutCutsAThrottledTransferLikeAnyOther() throws Exception { // REL-HTTP-001 AC-10
        RestApp plain = Http.app(new TinyHttpdAdapter(), log);
        long without = ThrottleCases.cutOff(plain, () -> plain.listen(0).port(), false);
        long with = ThrottleCases.cutOff(app, () -> app.listen(0).port(), true);
        assertTrue(with + " ns, without a throttle " + without, with <= without + TimeUnit.SECONDS.toNanos(1));
    }
}
