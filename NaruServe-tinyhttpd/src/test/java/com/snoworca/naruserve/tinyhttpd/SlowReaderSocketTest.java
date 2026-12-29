package com.snoworca.naruserve.tinyhttpd;

import static com.snoworca.naruserve.tinyhttpd.RawWebSocketClient.TEXT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;

/** One client may neither hold a worker by reading slowly nor take every WebSocket connection. */
// @req SEC-ENGINE-013
public class SlowReaderSocketTest {

    private static final int BODY = 32 << 20;

    private final RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
    private final CountDownLatch ended = new CountDownLatch(1);

    @After
    public void stop() {
        app.shutdown(2, TimeUnit.SECONDS);
    }

    private int serveLargeBody() {
        app.get("/large", (req, res) -> res.stream(new ByteArrayInputStream(new byte[BODY]) {
            @Override
            public void close() {
                ended.countDown();
            }
        }, "application/octet-stream"));
        return app.listen(0).port();
    }

    /** A connection with a small receive window that asked for the large body and has read nothing yet. */
    private static Socket request(int port) throws IOException {
        Socket s = new Socket();
        s.setReceiveBufferSize(65536);
        s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
        s.setSoTimeout(5000);
        s.getOutputStream().write(Http.get("/large").getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
        return s;
    }

    // SEC-ENGINE-013 AC-3
    @Test(timeout = 60000)
    public void SEC_ENGINE_013_AC3_aClientSlowerThanMinResponseRateLosesItsConnection() throws Exception {
        app.server(o -> o.minResponseRate(4 << 20)); // the client below takes 256 KiB per second
        int port = serveLargeBody();
        try (Socket s = request(port)) {
            long begin = System.nanoTime();
            long total = 0;
            InputStream in = s.getInputStream();
            byte[] block = new byte[65536];
            while (!ended.await(250, TimeUnit.MILLISECONDS)) {
                total += Math.max(0, in.read(block));
            }
            long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
            assertTrue("ended after " + tookMs + " ms", tookMs >= 5000 && tookMs < 25000);
            assertTrue("read " + total, total < BODY);
        }
    }

    // SEC-ENGINE-013 AC-3
    @Test(timeout = 60000)
    public void SEC_ENGINE_013_AC3_theSameClientReadsOnWithTheDefaultRate() throws Exception {
        int port = serveLargeBody();
        try (Socket s = request(port)) {
            InputStream in = s.getInputStream();
            byte[] block = new byte[65536];
            for (int i = 0; i < 32; i++) { // eight seconds, past the five blocked seconds of the test above
                assertTrue(in.read(block) > 0);
                assertTrue("the response ended early", !ended.await(250, TimeUnit.MILLISECONDS));
            }
            long rest = 0;
            for (int n = in.read(block); n >= 0; n = in.read(block)) {
                rest += n;
            }
            assertTrue("read " + rest, rest > BODY / 2);
        }
    }

    // SEC-ENGINE-013 AC-4
    @Test(timeout = 30000)
    public void SEC_ENGINE_013_AC4_oneAddressOpensAsManyWebSocketsAsItsConnectionLimit() throws Exception {
        app.server(o -> o.maxConnectionsPerAddress(70));
        app.ws("/ws", (req, ws) -> ws.sendText("hi"));
        int port = app.listen(0).port();
        RawWebSocketClient[] open = new RawWebSocketClient[70]; // more than half of the 128 for all;
        try {
            for (int i = 0; i < open.length; i++) {
                open[i] = RawWebSocketClient.open(port, "/ws");
                assertEquals(open[i].handshake, 101, open[i].status());
                assertEquals("hi", open[i].readFrame(TEXT).text());
            }
            assertEquals(503, status(port));
        } finally {
            for (RawWebSocketClient client : open) {
                if (client != null) {
                    client.close();
                }
            }
        }
    }

    private static int status(int port) throws Exception {
        try (RawWebSocketClient refused = RawWebSocketClient.open(port, "/ws")) {
            return refused.status();
        }
    }
}
