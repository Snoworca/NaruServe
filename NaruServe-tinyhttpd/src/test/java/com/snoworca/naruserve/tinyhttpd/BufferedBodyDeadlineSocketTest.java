package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.spi.JsonCodec;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** A JSON or form body has a time for all of it, not only a rate; a streamed body has none. */
public class BufferedBodyDeadlineSocketTest {

    private static final int STEPS = 40;
    private static final int BYTES_PER_STEP = 100;

    private RestApp app;
    private int port;

    /** Reads the whole text and gives its length. */
    private static final class TextCodec implements JsonCodec {
        @Override
        @SuppressWarnings("unchecked")
        public <T> @Nullable T decode(Reader reader, Type type) throws IOException {
            int n = 0;
            while (reader.read() >= 0) {
                n++;
            }
            return (T) String.valueOf(n);
        }

        @Override
        public void encode(@Nullable Object value, Writer writer) throws IOException {
            writer.write(String.valueOf(value));
        }
    }

    @Before
    public void start() {
        app = RestApp.builder().httpAdapter(new TinyHttpdAdapter()).jsonCodec(new TextCodec()).build();
        app.server(o -> o.bodyReadTimeout(1, TimeUnit.SECONDS));
        app.post("/json", (req, res) -> res.send("json " + req.body(String.class)));
        app.post("/form", (req, res) -> res.send("form " + req.form("a")));
        app.post("/raw", (req, res) -> {
            long total = 0;
            byte[] buf = new byte[1024];
            try (InputStream in = req.bodyStream()) {
                for (int n; (n = in.read(buf)) >= 0; ) {
                    total += n;
                }
            }
            res.send("raw " + total);
        });
        port = app.listen(0).port();
    }

    @After
    public void stop() {
        if (app.state() == AppState.RUNNING) {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    /** Sends a body of 4000 bytes over about four seconds, faster than minBodyRate; the status line of the answer. */
    private String drip(String path, String type, String framing) throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(15000);
            OutputStream out = s.getOutputStream();
            boolean chunked = framing.startsWith("Transfer");
            out.write(("POST " + path + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: " + type + "\r\n" + framing
                    + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            Thread writer = new Thread(() -> {
                byte[] step = new byte[BYTES_PER_STEP];
                java.util.Arrays.fill(step, (byte) '1');
                try {
                    for (int i = 0; i < STEPS; i++) {
                        if (chunked) {
                            out.write("64\r\n".getBytes(StandardCharsets.US_ASCII));
                        }
                        out.write(step);
                        out.write(chunked ? "\r\n".getBytes(StandardCharsets.US_ASCII) : new byte[0]);
                        out.flush();
                        Thread.sleep(100);
                    }
                    out.write(chunked ? "0\r\n\r\n".getBytes(StandardCharsets.US_ASCII) : new byte[0]);
                    out.flush();
                } catch (Exception closed) {
                    // the server answered and closed the connection
                }
            });
            writer.setDaemon(true);
            writer.start();
            StringBuilder line = new StringBuilder();
            for (int c; (c = s.getInputStream().read()) >= 0 && c != '\r'; ) {
                line.append((char) c);
            }
            return line.toString();
        }
    }

    private void assertCut(String path, String type, String framing) throws Exception {
        long start = System.nanoTime();
        String status = drip(path, type, framing);
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(path + " " + status, status.startsWith("HTTP/1.1 408"));
        assertTrue("took " + tookMs, tookMs >= 1000);
    }

    // SEC-ENGINE-011 AC-1
    @Test(timeout = 60000)
    public void SEC_ENGINE_011_AC1_aSlowJsonOrFormBodyIs408() throws Exception {
        assertCut("/json", "application/json", "Content-Length: 4000");
        assertCut("/form", "application/x-www-form-urlencoded", "Content-Length: 4000");
    }

    // SEC-ENGINE-011 AC-3
    @Test(timeout = 60000)
    public void SEC_ENGINE_011_AC3_aStreamedBodyOfTheSameRateIsReadToItsEnd() throws Exception {
        assertEquals("HTTP/1.1 200 OK", drip("/raw", "application/octet-stream", "Content-Length: 4000"));
        assertEquals("HTTP/1.1 200 OK", drip("/raw", "application/octet-stream", "Transfer-Encoding: chunked"));
    }
}
