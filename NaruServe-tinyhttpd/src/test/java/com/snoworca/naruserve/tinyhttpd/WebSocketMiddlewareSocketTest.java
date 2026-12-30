package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.Deferred;
import com.snoworca.naruserve.Middleware;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.Router;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Test;

/** Middleware of every registration form in front of a real upgrade: the answer on the wire is 401, never 101. */
// @req SEC-WS-001
public class WebSocketMiddlewareSocketTest {

    private final RestApp app = RestApp.builder().httpAdapter(new TinyHttpdAdapter()).jsonCodec(new StubJsonCodec()).build();
    private final ExecutorService other = Executors.newSingleThreadExecutor();
    private final AtomicInteger handled = new AtomicInteger();

    @After
    public void tearDown() {
        app.shutdown(5, TimeUnit.SECONDS);
        other.shutdownNow();
    }

    /** A step of a check that runs elsewhere. */
    private interface Step {
        void run() throws Exception;
    }

    /** Runs {@code step} on another thread and settles the Deferred with its outcome. */
    private Deferred elsewhere(Step step) {
        Deferred done = Deferred.pending();
        other.execute(() -> {
            try {
                step.run();
                done.resolve();
            } catch (Exception e) {
                done.reject(e);
            }
        });
        return done;
    }

    private int port;

    private String handshake(String path) throws Exception {
        try (RawWebSocketClient client = RawWebSocketClient.open(port, path)) {
            return client.handshake;
        }
    }

    // SEC-WS-001 AC-1 AC-2 AC-3
    @Test(timeout = 30000)
    public void everyFormAnswers401OnTheWire() throws Exception {
        Middleware deny = (req, res, next) -> res.status(401).end();
        app.useAsync("/async", (req, res, next) -> elsewhere(() -> res.status(401).end()));
        app.use(Arrays.asList("/list"), deny);
        app.use(new String[] {"/array"}, deny);
        app.use(Pattern.compile("^/pattern"), deny);
        app.use("/param/:id", deny);
        app.use("/{v1/}optional", deny);
        app.use("/WS-Case", deny);
        Router router = Router.create();
        router.use(deny);
        app.use("/router", router);
        app.use("/nested", Router.create().use("/inner", router));
        String[] paths = {"/async", "/list", "/array", "/pattern", "/param/1", "/optional", "/ws-case", "/router",
            "/nested/inner", "/%6Cist"};
        for (String path : new String[] {"/async", "/list", "/array", "/pattern", "/param/:id", "/optional", "/ws-case",
            "/router", "/nested/inner", "/open"}) {
            app.ws(path, (req, ws) -> handled.incrementAndGet());
        }
        port = app.listen(0).port();
        for (String path : paths) {
            String answer = handshake(path);
            assertTrue(path + ": " + answer, answer.startsWith("HTTP/1.1 401 "));
            assertFalse(path, answer.contains("Sec-WebSocket-Accept"));
        }
        assertEquals(0, handled.get());
        assertTrue(handshake("/open").startsWith("HTTP/1.1 101 "));
    }

    // SEC-WS-001 AC-4: the session works after a chain that continued on another thread.
    @Test(timeout = 30000)
    public void theSessionOpensAfterAnAsyncChain() throws Exception {
        app.useAsync("/ws", (req, res, next) -> elsewhere(() -> {
            Thread.sleep(100);
            next.run();
        }));
        app.ws("/ws", (req, ws) -> {
            handled.incrementAndGet();
            ws.onText(message -> ws.sendText("echo " + message));
        });
        port = app.listen(0).port();
        try (RawWebSocketClient client = RawWebSocketClient.open(port, "/ws")) {
            assertTrue(client.handshake, client.handshake.startsWith("HTTP/1.1 101 "));
            client.text("hello");
            assertEquals("echo hello", new String(client.readFrame(1).payload, StandardCharsets.UTF_8));
        }
        assertEquals(1, handled.get());
    }
}
