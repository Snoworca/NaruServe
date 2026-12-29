package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.naruserve.utils.auth.Auth;
import com.snoworca.naruserve.utils.auth.user.InMemoryUserStore;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

/** The public rules of auth over real TinyHttpd connections; the Servlet half is ServletAuthPublicPathTest. */
public class AuthPublicPathSocketTest {

    // I-015: no naruserve-* thread outlives the test
    @Rule
    public final NoLeftoverThreads noLeftoverThreads = new NoLeftoverThreads();

    private final AtomicInteger handled = new AtomicInteger();
    private RestApp app;
    private int port;

    @Before
    public void start() throws Exception {
        app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
        Auth auth = Auth.builder(AuthFailureFloorSocketTest.SECRET).users(new InMemoryUserStore())
                .hashCost(AuthFailureFloorSocketTest.COST).permitPrefix("/files/public").permitWebSocket("/w").build();
        auth.install(app);
        app.get("/files/*rest", (req, res) -> {
            handled.incrementAndGet();
            res.send("file");
        });
        app.ws("/w", (req, ws) -> { });
        app.get("/w", (req, res) -> {
            handled.incrementAndGet();
            res.send("http");
        });
        app.delete("/w", (req, res) -> {
            handled.incrementAndGet();
            res.send("http");
        });
        port = app.listen(0).port();
    }

    @After
    public void stop() {
        app.shutdown(5, TimeUnit.SECONDS);
    }

    // SEC-AUTH-020 AC-7: over TinyHttpd a dot segment or a bad escape below a public prefix is protected
    @Test(timeout = 60000)
    public void SEC_AUTH_020_AC7_dotSegmentsAreProtectedOverTinyHttpd() throws Exception {
        assertEquals(200, Http.status(Http.send(port, Http.get("/files/public/a.txt"))));
        assertEquals(1, handled.get());
        for (String path : new String[] {"/files/public/../x", "/files/public/%2e%2e/x", "/files/public/..%2Fx",
            "/files/public/..%5Cx", "/files/public/%ff"}) {
            assertEquals(path, 401, Http.status(Http.send(port, Http.get(path))));
        }
        assertEquals(1, handled.get());
    }

    // SEC-AUTH-021 AC-4: over TinyHttpd only the full WebSocket upgrade is opened
    @Test(timeout = 60000)
    public void SEC_AUTH_021_AC4_onlyTheFullUpgradeOpensOverTinyHttpd() throws Exception {
        for (String method : new String[] {"GET", "DELETE"}) {
            for (String headers : new String[] {"", "Upgrade: websocket\r\n", "Connection: Upgrade\r\n",
                "Connection: Upgrade\r\nUpgrade: h2c\r\n"}) {
                assertEquals(method + " " + headers, 401, Http.status(Http.send(port, method
                        + " /w HTTP/1.1\r\nHost: 127.0.0.1\r\n" + headers + "Connection: close\r\n\r\n")));
            }
        }
        assertEquals(401, Http.status(Http.send(port, "DELETE /w HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                + "Connection: Upgrade\r\nUpgrade: websocket\r\nConnection: close\r\n\r\n")));
        assertEquals(0, handled.get());
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10000);
            s.getOutputStream().write(("GET /w HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: Upgrade\r\n"
                    + "Upgrade: websocket\r\nSec-WebSocket-Version: 13\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String line = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII))
                    .readLine();
            assertTrue(line, line.startsWith("HTTP/1.1 101"));
        }
    }
}
