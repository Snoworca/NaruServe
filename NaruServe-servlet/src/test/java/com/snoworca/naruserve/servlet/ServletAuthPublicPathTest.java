package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.utils.auth.Auth;
import com.snoworca.naruserve.utils.auth.user.InMemoryUserStore;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;

/** The public rules of auth on the Servlet adapter behind Jetty; the TinyHttpd half is AuthPublicPathSocketTest. */
public class ServletAuthPublicPathTest {

    @Rule
    public final ContainerRule container = new ContainerRule();

    private final AtomicInteger handled = new AtomicInteger();

    private int start() throws Exception {
        SharedApp.onJetty(container, new ServletAdapter(), "/*", new RecordingLogger(), this::define);
        return container.port();
    }

    private void define(RestApp app) {
        Auth.builder("a-test-secret-of-at-least-32-bytes-for-hs256").users(new InMemoryUserStore())
                .permitPrefix("/files/public").permitWebSocket("/w").build().install(app);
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
    }

    // SEC-AUTH-020 AC-7: behind Jetty a dot segment or a bad escape below a public prefix never reaches the handler;
    // the container may refuse such a target with its own 400 before the adapter sees it
    @Test(timeout = 60000)
    public void SEC_AUTH_020_AC7_dotSegmentsAreProtectedBehindJetty() throws Exception {
        int port = start();
        assertEquals(200, SharedApp.http(port, "GET", "/files/public/a.txt", null).status);
        assertEquals(1, handled.get());
        for (String path : new String[] {"/files/public/../x", "/files/public/%2e%2e/x", "/files/public/..%2Fx",
            "/files/public/..%5Cx", "/files/public/%ff"}) {
            int status = SharedApp.http(port, "GET", path, null).status;
            assertTrue(path + ": " + status, status == 401 || status == 400);
        }
        assertEquals(1, handled.get());
    }

    // SEC-AUTH-021 AC-4: behind Jetty every other upgrade shape that reaches the adapter is protected as on TinyHttpd
    @Test(timeout = 60000)
    public void SEC_AUTH_021_AC4_otherUpgradeShapesAreProtectedBehindJetty() throws Exception {
        int port = start();
        for (String method : new String[] {"GET", "DELETE"}) {
            assertEquals(method, 401, SharedApp.http(port, method, "/w", null).status);
            // Jetty refuses an Upgrade header without the Connection token itself, before the adapter
            assertEquals(method, 400, SharedApp.http(port, method, "/w", null, "Upgrade", "websocket").status);
            assertEquals(method, 401, SharedApp.http(port, method, "/w", null, "Connection", "Upgrade").status);
            assertEquals(method, 401, SharedApp.http(port, method, "/w", null, "Connection", "Upgrade",
                    "Upgrade", "h2c").status);
        }
        assertEquals(401, SharedApp.http(port, "DELETE", "/w", null, "Connection", "Upgrade",
                "Upgrade", "websocket").status);
        assertEquals(0, handled.get());
    }
}
