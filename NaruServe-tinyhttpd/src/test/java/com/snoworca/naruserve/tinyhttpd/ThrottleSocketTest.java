package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ExchangeTap;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;

/** The rate of a throttled transfer over a socket, taken at the server between its first and its last body byte. */
public class ThrottleSocketTest {

    private static final int MIB = 1048576;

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
        InputStream in = req.bodyStream(1L << 30);
        byte[] b = new byte[65536];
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
            res.send("" + drain(req));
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
}
