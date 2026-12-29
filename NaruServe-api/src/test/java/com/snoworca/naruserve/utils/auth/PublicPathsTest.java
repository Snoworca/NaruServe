package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.InMemoryWebSocketChannel;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestApp;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.InMemoryUserStore;
import java.util.ArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** Which requests the public rules open (SEC-AUTH-020, SEC-AUTH-021), through the real auth middleware. */
public class PublicPathsTest {

    private final AtomicInteger handled = new AtomicInteger();
    private InMemoryHttpAdapter adapter;
    private Auth auth;
    private String aliceId;

    private Auth.Builder builder() throws Exception {
        InMemoryUserStore users = new InMemoryUserStore();
        aliceId = users.create(AuthUser.builder().username("alice").passwordHash("x").build()).getId();
        return Auth.builder(AuthTestSupport.SECRET).hashIterations(1000).logger(new RecordingLogger()).users(users);
    }

    private TestApp app(Auth.Builder b) {
        adapter = new InMemoryHttpAdapter();
        TestApp t = TestApp.create(adapter);
        auth = b.build();
        auth.install(t.app());
        return t;
    }

    /** An app whose one route takes every path and counts its calls. */
    private void wildcard(Auth.Builder b) {
        TestApp t = app(b);
        t.app().get("/*rest", (req, res) -> {
            handled.incrementAndGet();
            res.send("handled");
        });
        t.start();
    }

    private ClientResponse get(String path, String... headers) {
        return send("GET", path, headers);
    }

    private ClientResponse send(String method, String path, String... headers) {
        ClientRequest r = ClientRequest.of(method, path);
        for (int i = 0; i < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        return adapter.send(r);
    }

    private void assertProtected(String... paths) {
        for (String p : paths) {
            int before = handled.get();
            assertEquals(p, 401, get(p).status());
            assertEquals(p, before, handled.get());
        }
    }

    private void assertPublic(String... paths) {
        for (String p : paths) {
            assertEquals(p, 200, get(p).status());
        }
    }

    // SEC-AUTH-020 AC-1: a dot segment below a permitPrefix path is protected, however it is written
    @Test
    public void SEC_AUTH_020_AC1_dotSegmentsAreNeverPublic() throws Exception {
        wildcard(builder().permitPrefix("/files/public"));
        assertPublic("/files/public", "/files/public/a.txt");
        assertProtected("/files/public/../x", "/files/public/..", "/files/public/./x", "/files/public/%2e%2e/x",
                "/files/public/%2E%2E/x", "/files/public/.%2e/x", "/files/public/..%2Fx", "/files/public/..%2fx",
                "/files/public/a%2F..%2F..%2Fx", "/files/public/a%2F%2e", "/files/public//../x");
    }

    // SEC-AUTH-020 AC-2: an escape that does not decode is protected
    @Test
    public void SEC_AUTH_020_AC2_undecodableEscapesAreNeverPublic() throws Exception {
        wildcard(builder().permitPrefix("/files/public"));
        assertProtected("/files/public/%zz", "/files/public/%4", "/files/public/%", "/files/public/%ff",
                "/files/public/%c0%ae%c0%ae/x");
    }

    // SEC-AUTH-020 AC-3: a backslash separates segments for the judgment; alone it closes nothing below a prefix
    @Test
    public void SEC_AUTH_020_AC3_backslashSeparatesSegments() throws Exception {
        wildcard(builder().permitPrefix("/files/public"));
        assertProtected("/files/public/..%5Cx", "/files/public/..%5cx", "/files/public/a%5C..%5C..%5Cx",
                "/files/public/..\\x", "/files/public/a\\..");
        assertPublic("/files/public/a%5Cb", "/files/public/a\\b");

        wildcard(builder().protectOnly("/api"));
        assertProtected("/api\\x", "/api%5Cx", "/x%5C..%5Capi", "/%5Capi/x");
        assertPublic("/x%5Cy");
    }

    // SEC-AUTH-020 AC-4: names with dots, valid escapes and repeated slashes stay public
    @Test
    public void SEC_AUTH_020_AC4_otherPathsBelowThePrefixStayPublic() throws Exception {
        wildcard(builder().permitPrefix("/files/public"));
        assertPublic("/files/public/a..b", "/files/public/...", "/files/public/.hidden", "/files/public/a%20b",
                "/files/public/%ED%95%9C", "/files/public/%252e%252e/x", "/files/public//x", "/files/public/a//b",
                "/files/public/");
    }

    // SEC-AUTH-020 AC-5: build() refuses a public rule that could never open its path
    @Test
    public void SEC_AUTH_020_AC5_buildRefusesRulesThatNeverMatch() throws Exception {
        for (String bad : new String[] {"/a/../b", "/a/./b", "/a/%2e%2e", "/a/..%2Fb", "/a/%zz", "/a/%ff",
            "/a/..%5Cb"}) {
            assertRefused(builder().permit(bad), ".permit ", bad);
            assertRefused(builder().permit(Method.POST, bad), ".permit ", bad);
            assertRefused(builder().permitPrefix(bad), ".permitPrefix ", bad);
        }
        builder().permit("/a%20b").permit("/%ED%95%9C").permitPrefix("/a..b").build();
    }

    private static void assertRefused(Auth.Builder b, String setter, String path) {
        try {
            b.build();
        } catch (RuntimeException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(setter) && e.getMessage().contains(path));
            return;
        }
        fail(setter + path + " was accepted");
    }

    // SEC-AUTH-020 AC-6: a valid token reaches the handler, but not with a parent segment (SEC-ROUTE-001 AC-3)
    @Test
    public void SEC_AUTH_020_AC6_aValidTokenReachesTheHandlerExceptWithAParentSegment() throws Exception {
        wildcard(builder().permitPrefix("/files/public"));
        String bearer = "Bearer " + auth.accessToken(aliceId, 0, 900_000L);
        for (String p : new String[] {"/files/public/./x", "/files/public/%2e/x", "/files/public/.%5Cx"}) {
            assertEquals(p, 200, get(p, "Authorization", bearer).status());
        }
        assertEquals(3, handled.get());
        for (String p : new String[] {"/files/public/../x", "/files/public/%2e%2e/x", "/files/public/..%5Cx"}) {
            assertEquals(p, 400, get(p, "Authorization", bearer).status());
        }
        assertEquals(3, handled.get());
    }

    private TestApp webSocketAndHttp() throws Exception {
        TestApp t = app(builder().permitWebSocket("/w"));
        t.app().ws("/w", (req, ws) -> { });
        httpRoutes(t);
        return t;
    }

    private void httpRoutes(TestApp t) {
        t.app().get("/w", (req, res) -> count(res));
        t.app().post("/w", (req, res) -> count(res));
        t.app().delete("/w", (req, res) -> count(res));
        t.start();
    }

    private void count(com.snoworca.naruserve.Response res) {
        handled.incrementAndGet();
        res.send("handled");
    }

    // SEC-AUTH-021 AC-1: only the shape the dispatcher takes as a WebSocket upgrade is opened
    @Test
    public void SEC_AUTH_021_AC1_otherUpgradeShapesStayProtected() throws Exception {
        webSocketAndHttp();
        for (String method : new String[] {"GET", "POST", "DELETE"}) {
            assertEquals(method, 401, send(method, "/w").status());
            assertEquals(method, 401, send(method, "/w", "Upgrade", "websocket").status());
            assertEquals(method, 401, send(method, "/w", "Connection", "keep-alive", "Upgrade", "websocket").status());
            assertEquals(method, 401, send(method, "/w", "Connection", "Upgrade").status());
            assertEquals(method, 401, send(method, "/w", "Connection", "Upgrade", "Upgrade", "h2c").status());
        }
        for (String method : new String[] {"POST", "DELETE", "HEAD"}) {
            assertEquals(method, 401, send(method, "/w", "Connection", "Upgrade", "Upgrade", "websocket").status());
        }
        assertEquals(401, get("/w", "Connection", "Upgrade", "Upgrade", "websocket, h2c").status());
        assertEquals(401, get("/w", "Connection", "Upgrade", "Upgrade", "websocket", "Upgrade", "h2c").status());
        assertEquals(0, handled.get());
    }

    // SEC-AUTH-021 AC-2: the full upgrade opens, with Connection as a list, on several lines and in any letter case
    @Test(timeout = 20000)
    public void SEC_AUTH_021_AC2_theFullUpgradeOpens() throws Exception {
        webSocketAndHttp();
        String[][] shapes = {
            {"Connection", "Upgrade", "Upgrade", "websocket"},
            {"Connection", "keep-alive, UPGRADE", "Upgrade", "WebSocket"},
            {"Connection", "keep-alive", "Connection", "upgrade", "Upgrade", "websocket"}};
        for (String[] shape : shapes) {
            ClientRequest r = ClientRequest.of("GET", "/w");
            for (int i = 0; i < shape.length; i += 2) {
                r.header(shape[i], shape[i + 1]);
            }
            Future<ClientResponse> f = adapter.submit(r);
            InMemoryWebSocketChannel channel = adapter.nextChannel(5, TimeUnit.SECONDS);
            channel.clientClose(1000, "");
            assertEquals(101, f.get(5, TimeUnit.SECONDS).status());
        }
        assertEquals(0, handled.get());
    }

    // SEC-AUTH-021 AC-3: without a WebSocket route on the path the rule opens nothing
    @Test
    public void SEC_AUTH_021_AC3_noWebSocketRouteOpensNothing() throws Exception {
        TestApp t = app(builder().permitWebSocket("/w"));
        t.app().ws("/other", (req, ws) -> { });
        httpRoutes(t);
        assertEquals(401, adapter.send(ClientRequest.upgrade("/w")).status());
        assertEquals(0, handled.get());
    }

    /** The WebSocket route {@code route}, the permit {@code permit} and an HTTP route on {@code permit}. */
    private RecordingLogger permitBeside(String route, String permit, RouterPolicy policy) throws Exception {
        RecordingLogger log = new RecordingLogger();
        TestApp t = app(builder().logger(log).permitWebSocket(permit));
        t.app().routerPolicy(policy);
        t.app().ws(route, (req, ws) -> { });
        t.app().get(permit, (req, res) -> count(res));
        t.start();
        return log;
    }

    // SEC-AUTH-021 AC-5: a permit that differs from the WebSocket route in letter case or slashes opens nothing
    @Test
    public void SEC_AUTH_021_AC5_aPermitNeedsTheRouteAsWritten() throws Exception {
        for (String[] pair : new String[][] {{"/Chat", "/chat"}, {"/chat/", "/chat"}, {"/chat", "/chat/"}}) {
            permitBeside(pair[0], pair[1], RouterPolicy.strict());
            assertEquals(pair[0], 401, adapter.send(ClientRequest.upgrade(pair[1])).status());
        }
        assertEquals(0, handled.get());
    }

    // SEC-AUTH-021 AC-6: a permit that only a lenient policy matches stays protected and start names the route to write
    @Test
    public void SEC_AUTH_021_AC6_aLenientMatchIsReportedAtStart() throws Exception {
        RecordingLogger log = permitBeside("/Chat", "/chat",
                RouterPolicy.builder().caseInsensitive(true).build());
        assertEquals(401, adapter.send(ClientRequest.upgrade("/chat")).status());
        assertEquals(0, handled.get());
        assertTrue(log.lines.toString(), warns(log, ".permitWebSocket(\"/chat\")", ".permitWebSocket(\"/Chat\")") == 1);
        assertEquals(0, warns(permitBeside("/chat", "/chat", RouterPolicy.strict()), ".permitWebSocket("));
    }

    private static int warns(RecordingLogger log, String... parts) {
        int n = 0;
        for (String line : new ArrayList<>(log.lines)) {
            boolean all = line.startsWith("WARN");
            for (String part : parts) {
                all &= line.contains(part);
            }
            n += all ? 1 : 0;
        }
        return n;
    }

    // SEC-AUTH-022 AC-1: every spelling a file system may fold to the protected name is protected
    @Test
    public void SEC_AUTH_022_AC1_foldedSpellingsAreProtected() throws Exception {
        wildcard(builder().protectOnly("/secret", "/keys", "/strasse", "/file"));
        assertProtected("/secret/k.txt", "/SECRET/k.txt", "/%C5%BFecret/k.txt", "/%EF%BC%B3ecret/k.txt",
                "/sec%E2%80%8Bret/k.txt", "/sec%EF%B8%8Fret/k.txt", "/sec%C2%ADret", "/%E2%84%AAeys", "/%E2%84%AAEYS/a",
                "/stra%C3%9Fe/a", "/%EF%AC%81le/a");
    }

    // SEC-AUTH-022 AC-2: other names stay public
    @Test
    public void SEC_AUTH_022_AC2_otherNamesStayPublic() throws Exception {
        wildcard(builder().protectOnly("/secret"));
        assertPublic("/secrets", "/public/secret", "/%ED%95%9C%EA%B8%80/a.txt", "/s%C3%A9cret", "/a%C5%BF");
    }

    // SEC-AUTH-022 AC-3: a dot segment or a separator that appears under the normalization is judged
    @Test
    public void SEC_AUTH_022_AC3_separatorsAreJudgedAfterTheNormalization() throws Exception {
        wildcard(builder().protectOnly("/secret"));
        assertProtected("/a/%E2%80%A5/secret/k", "/a/.%E2%80%8B./k", "/%EF%BC%8Fsecret/k", "/secret%EF%BC%BCk");
    }
}
