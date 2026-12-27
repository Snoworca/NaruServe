package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.After;
import org.junit.Test;

/** The closes of a ContentSource and the end of its connection as a real client causes and sees them. */
public class ContentSourceCloseSocketTest {

    private static final List<String> READ_AND_CLOSED =
            Arrays.asList("open(0)", "read", "stream.close", "source.close");
    private static final long ENDLESS = 1L << 40;

    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    /** Serves {@code source} at {@code /now} inside the handler and at {@code /late} after it returned. */
    private int serve(ClosingSource now, ClosingSource late) {
        app.get("/now", (req, res) -> res.file(now, "text/plain"));
        app.get("/late", (req, res, next) -> new Thread(() -> {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
            res.file(late, "text/plain");
        }, "late-answer").start());
        return app.listen(0).port();
    }

    private static Socket request(int port, String method, String path, String... headerLines) throws IOException {
        Socket socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(10000);
        send(socket, method, path, headerLines);
        return socket;
    }

    private static void send(Socket socket, String method, String path, String... headerLines) throws IOException {
        String request = Http.get(path, headerLines).replace("GET ", method + " ").replace("Connection: close\r\n", "");
        socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test(timeout = 30000)
    public void REL_STATIC_001_AC1_AC4_answersCloseOnceOverASocket() throws Exception { // REL-STATIC-001 AC-1; REL-STATIC-001 AC-4
        String[][] requests = {{"GET", "200"}, {"GET", "206", "Range: bytes=0-9"}, {"HEAD", "200"},
            {"GET", "304", "If-None-Match: *"}, {"GET", "416", "Range: bytes=100000-"}};
        for (String[] q : requests) {
            for (String path : new String[] {"/now", "/late"}) {
                RestApp one = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
                ClosingSource source = new ClosingSource(100000);
                try {
                    one.get("/now", (req, res) -> res.file(source, "text/plain"));
                    one.get("/late", (req, res, next) -> new Thread(() -> res.file(source, "text/plain")).start());
                    String raw = Http.get(path, Arrays.copyOfRange(q, 2, q.length)).replace("GET ", q[0] + " ");
                    assertEquals(Integer.parseInt(q[1]), Http.status(Http.send(one.listen(0).port(), raw)));
                    source.eventsOnceClosed();
                } finally {
                    one.shutdown(2, TimeUnit.SECONDS);
                }
                boolean body = q[0].equals("GET") && q[1].startsWith("20");
                assertEquals(path + Arrays.toString(q), body ? READ_AND_CLOSED
                        : Collections.singletonList("source.close"), source.events());
            }
        }
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC2_aClientThatLeavesClosesOnce() throws Exception { // REL-STATIC-001 AC-2
        ClosingSource now = new ClosingSource(ENDLESS);
        ClosingSource late = new ClosingSource(ENDLESS);
        int port = serve(now, late);
        for (String path : new String[] {"/now", "/late"}) {
            try (Socket socket = request(port, "GET", path)) {
                assertTrue(RawResponseSocketTest.readHead(socket.getInputStream()).startsWith("HTTP/1.1 200"));
            }
        }
        now.eventsOnceClosed();
        late.eventsOnceClosed();
        app.shutdown(2, TimeUnit.SECONDS);
        assertEquals(READ_AND_CLOSED, now.events());
        assertEquals(READ_AND_CLOSED, late.events());
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC2_aForcedShutdownClosesOnce() throws Exception { // REL-STATIC-001 AC-2
        ClosingSource now = new ClosingSource(ENDLESS);
        ClosingSource late = new ClosingSource(ENDLESS);
        int port = serve(now, late);
        try (Socket a = request(port, "GET", "/now"); Socket b = request(port, "GET", "/late")) {
            RawResponseSocketTest.readHead(a.getInputStream());
            RawResponseSocketTest.readHead(b.getInputStream());
            app.shutdown(200, TimeUnit.MILLISECONDS);
            assertEquals(READ_AND_CLOSED, now.eventsOnceClosed());
            assertEquals(READ_AND_CLOSED, late.eventsOnceClosed());
        }
    }

    @Test(timeout = 30000)
    public void REL_STATIC_001_AC9_aShortStreamClosesTheConnection() throws Exception { // REL-STATIC-001 AC-9
        int port = serve(new ClosingSource(100000, 50000), new ClosingSource(100000, 50000));
        for (String path : new String[] {"/now", "/late"}) {
            for (String[] range : new String[][] {{}, {"Range: bytes=1-"}}) {
                try (Socket socket = request(port, "GET", path, range)) { // the request keeps the connection open
                    String answer = Http.readAll(socket.getInputStream()); // returns only when the server closes it
                    int whole = range.length == 0 ? 100000 : 99999;
                    if (!answer.isEmpty()) {
                        assertEquals(answer.substring(0, 200), String.valueOf(whole),
                                Http.header(answer, "Content-Length"));
                        assertTrue(path + " " + Http.body(answer).length(), Http.body(answer).length() < whole);
                    }
                }
            }
        }
    }

    @Test(timeout = 30000)
    public void REL_STATIC_001_AC10_surplusBytesDoNotReachTheNextAnswer() throws Exception { // REL-STATIC-001 AC-10
        int port = serve(new ClosingSource(1000, 5000), new ClosingSource(1000, 5000));
        try (Socket socket = request(port, "GET", "/now")) {
            for (String next : new String[] {"/late", "/now", ""}) {
                String head = RawResponseSocketTest.readHead(socket.getInputStream());
                assertEquals(head, 200, Http.status(head));
                assertEquals(head, "1000", Http.header(head, "Content-Length"));
                for (int i = 0; i < 1000; i++) {
                    assertEquals(i & 0xff, socket.getInputStream().read());
                }
                if (!next.isEmpty()) {
                    send(socket, "GET", next);
                }
            }
        }
    }
}
