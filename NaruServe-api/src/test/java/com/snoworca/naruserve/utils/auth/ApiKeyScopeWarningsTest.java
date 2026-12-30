package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestApp;
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore;
import java.util.ArrayList;
import org.junit.After;
import org.junit.Test;

/** The warnings for API key requests that no scope guard judged (OPS-APIKEY-002). */
public class ApiKeyScopeWarningsTest {

    private static final String START = "auth doctor WARN API key scopes";
    private static final String REQUEST = "no scope guard judged";

    private final W8 f = new W8();

    @After
    public void stop() {
        f.stop();
    }

    private static int warns(RecordingLogger log, String text) {
        int n = 0;
        for (String line : new ArrayList<>(log.lines)) {
            n += line.startsWith("WARN") && line.contains(text) ? 1 : 0;
        }
        return n;
    }

    private interface Setup {
        void routes(TestApp t, Auth auth);
    }

    private int startWarnings(boolean keys, Setup setup) {
        RecordingLogger log = new RecordingLogger();
        Auth.Builder b = Auth.builder(AuthTestSupport.SECRET).hashIterations(1000).logger(log).permit("/open");
        Auth auth = (keys ? b.apiKeys(new InMemoryApiKeyStore()) : b).build();
        TestApp t = TestApp.create(new InMemoryHttpAdapter());
        auth.install(t.app());
        setup.routes(t, auth);
        t.start();
        t.app().shutdown(5, java.util.concurrent.TimeUnit.SECONDS);
        return warns(log, START);
    }

    // OPS-APIKEY-002 AC-1: keys on, a protected route and no scope guard at all -> one WARN at start
    @Test
    public void OPS_APIKEY_002_AC1_startWarnsWithoutAnyScopeGuard() throws Exception {
        Setup open = (t, auth) -> t.app().get("/open", (req, res) -> res.send("x"));
        Setup bare = (t, auth) -> t.app().delete("/files", (req, res) -> res.send("x"));
        Setup loginOnly = (t, auth) -> t.app().get("/files", auth.authenticated(), (req, res) -> res.send("x"));
        Setup guarded = (t, auth) -> t.app().get("/files", auth.require("posts:read"), (req, res) -> res.send("x"));
        Setup ruled = (t, auth) -> t.app().get("/files", auth.check((p, req) -> true), (req, res) -> res.send("x"));
        assertEquals(1, startWarnings(true, bare));
        assertEquals(1, startWarnings(true, loginOnly));
        assertEquals(0, startWarnings(true, open));
        assertEquals(0, startWarnings(true, guarded));
        assertEquals(0, startWarnings(true, ruled));
        assertEquals(0, startWarnings(false, bare));
        assertEquals(0, startWarnings(true, (t, auth) -> { }));
    }

    // OPS-APIKEY-002 AC-2: a key request without a judging guard logs one WARN a minute; the others log none
    // OPS-APIKEY-002 AC-3: the answers stay the same
    @Test
    public void OPS_APIKEY_002_AC2_AC3_aRequestWithoutAGuardWarns() throws Exception {
        String bot = f.user("bot", W8.PW, "reader", "writer");
        f.routes = w -> {
            w.app.delete("/files/a", (req, res) -> res.send("deleted"));
            w.app.get("/rule", w.auth.check((p, req) -> true), (req, res) -> res.send("ruled"));
        };
        f.start(b -> b.apiKeys(new InMemoryApiKeyStore()));
        assertEquals("there are guards", 0, warns(f.logger, START));
        String key = f.auth.apiKeys().issue(bot, "ci", null, "posts:read").getPlainKey();
        String id = f.auth.apiKeys().list(bot).get(0).getId();
        String[] header = {"Authorization", "ApiKey " + key};
        assertEquals(200, f.get("/api/x", header).status());
        assertEquals(200, f.get("/rule", header).status());
        assertEquals(403, f.post("/auth/refresh", null, header).status());
        String user = "Bearer " + f.loginBody("bot", W8.PW).get("accessToken");
        assertEquals(200, delete(user));
        assertEquals(0, warns(f.logger, REQUEST));
        assertEquals(200, delete(header[1]));
        assertEquals(200, delete(header[1]));
        assertEquals(1, warns(f.logger, REQUEST));
        assertTrue(f.logger.lines.toString(), warns(f.logger, "DELETE /files/a") == 1 && warns(f.logger, id) == 1);
        f.clock.addAndGet(60_000L);
        assertEquals(200, delete(header[1]));
        assertEquals(2, warns(f.logger, REQUEST));
    }

    private int delete(String authorization) {
        return f.adapter.send(ClientRequest.of("DELETE", "/files/a").header("Authorization", authorization)).status();
    }

    // OPS-APIKEY-002 AC-3: both language documents say that only guards judge the scopes of a key
    @Test
    public void OPS_APIKEY_002_AC3_docsStateTheRule() throws Exception {
        assertTrue(Wave9KeyAuthTest.read("docs/api/auth.md").contains("키의 스코프는 가드만 검사합니다"));
        assertTrue(Wave9KeyAuthTest.read("docs/api/en/auth.md").contains("Only guards judge the scopes of a key"));
    }
}
