package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.Router;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.After;
import org.junit.Test;

/**
 * The Basic challenge of a 401 on a path that accepts Basic, and nowhere else (IR-FLOW-004). Every test first shows the
 * challenge on a named path, so its absence elsewhere is about the request and not about the setting.
 */
public class BasicChallengeTest {

    private static final String BASIC = "Basic realm=\"NaruServe\", charset=\"UTF-8\", ";
    private static final String KEYS = "Bearer, ApiKey";
    private static final String UNKNOWN_KEY = "nk_AAAAAAAA_BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";

    private W8 f = new W8();
    private Wave9KeyAuthTest.Keys keys;
    private String kim;
    private String key;

    @After
    public void stop() {
        f.stop();
    }

    private void start(UnaryOperator<Auth.Builder> config) throws Exception {
        start("127.0.0.1", true, config);
    }

    private void start(String peer, boolean secure, UnaryOperator<Auth.Builder> config) throws Exception {
        f.stop();
        f = new W8();
        keys = new Wave9KeyAuthTest.Keys();
        kim = f.user("kim", W8.PW, "reader");
        f.routes = w -> {
            Router guarded = Router.create();
            guarded.get("/a", w.auth.authenticated(), (req, res, next) -> res.send("in"));
            w.app.use("/dav/public/router", guarded);
            w.app.ws("/dav/ws", (req, ws) -> { });
            w.app.get("/dav/public/*rest", w.auth.authenticated(), (req, res) -> res.send("in"));
            w.app.get("/dav/write", w.auth.require("posts:write"), (req, res) -> res.send("written"));
            w.app.get("/*rest", (req, res) -> res.send("ok"));
            w.app.put("/dav/a", (req, res) -> res.send("put"));
        };
        f.start(peer, secure, b -> config.apply(b.apiKeys(keys)));
        key = f.auth.apiKeys().issue(kim, "drive", null, "posts:read").getPlainKey();
    }

    private ClientResponse get(String path, String authorization) {
        return authorization == null ? f.get(path) : f.get(path, "Authorization", authorization);
    }

    private static List<String> challenges(ClientResponse r) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : r.headers()) {
            if (e.getKey().equalsIgnoreCase("WWW-Authenticate")) {
                out.add(e.getValue());
            }
        }
        return out;
    }

    private static void assertChallenge(String what, int status, String code, String value, ClientResponse r) {
        assertEquals(what + ": " + r.text(), status, r.status());
        assertEquals(what, code, W8.code(r));
        assertEquals(what, value == null ? Collections.<String>emptyList() : Collections.singletonList(value),
                challenges(r));
    }

    private void assertNamedPathChallenges() {
        assertChallenge("/dav/a", 401, "unauthenticated", BASIC + KEYS, f.get("/dav/a"));
    }

    // IR-FLOW-004 AC-1: no credential, a refused Basic credential and a refused key carry one header with Basic first
    @Test
    public void IR_FLOW_004_AC1_namedPath() throws Exception {
        start(b -> b.basicAuth("/dav"));
        assertNamedPathChallenges();
        for (String bad : new String[] {BasicCredentialsTest.basic("lee", key), "Basic", "ApiKey nk_short",
            "ApiKey " + UNKNOWN_KEY}) {
            assertChallenge(bad, 401, "invalid_api_key", BASIC + KEYS, get("/dav/a", bad));
        }
        assertChallenge("another spelling", 401, "unauthenticated", BASIC + KEYS, f.get("//DAV/%61"));
    }

    // IR-FLOW-004 AC-2: an expired Bearer token keeps its error, and the last challenge is the configured key scheme
    @Test
    public void IR_FLOW_004_AC2_expiredBearerAndSchemeName() throws Exception {
        start(b -> b.basicAuth("/dav"));
        assertChallenge("ApiKey", 401, "invalid_token", BASIC + "Bearer error=\"invalid_token\", ApiKey",
                get("/dav/a", "Bearer " + f.expiredAccess(kim)));
        start(b -> b.basicAuth("/dav").apiKeyScheme("ak"));
        assertChallenge("ak", 401, "invalid_token", BASIC + "Bearer error=\"invalid_token\", ak",
                get("/dav/a", "Bearer " + f.expiredAccess(kim)));
        assertChallenge("ak", 401, "unauthenticated", BASIC + "Bearer, ak", f.get("/dav/a"));
    }

    // IR-FLOW-004 AC-3: a guard that refuses an anonymous request on a public path below the prefix challenges too, also
    // from a mounted router, whose request path is relative
    @Test
    public void IR_FLOW_004_AC3_guardOnAPublicPath() throws Exception {
        start(b -> b.basicAuth("/dav").permitPrefix("/dav/public"));
        for (String path : new String[] {"/dav/public/a", "/dav/public/router/a"}) {
            assertChallenge(path, 401, "unauthenticated", BASIC + KEYS, f.get(path));
            assertEquals(path, 200, get(path, BasicCredentialsTest.basic("kim", key)).status());
        }
    }

    // IR-FLOW-004 AC-4: where Basic is not accepted, a missing, a malformed and a wrong key keep the old header
    @Test
    public void IR_FLOW_004_AC4_everywhereElse() throws Exception {
        start(b -> b.basicAuth("/dav"));
        assertNamedPathChallenges();
        assertOldChallenges("/api/y", "/davx/a", "/auth/me", "/dav/../dav/a", "/dav/%2e/a", "/dav/%zz");
        start(b -> b.basicAuth("/"));
        assertNamedPathChallenges();
        assertOldChallenges("/auth/me", "/auth/admin/users", "/dav/./a");
        ClientResponse login = f.post("/auth/login", W8.login("kim", W8.PW), "Authorization", "ApiKey " + UNKNOWN_KEY);
        assertChallenge("login", 401, "invalid_api_key", KEYS, login);
        assertChallenge("upgrade", 401, "unauthenticated", KEYS, f.adapter.send(ClientRequest.upgrade("/dav/ws")));
        assertChallenge("upgrade", 401, "invalid_api_key", KEYS,
                f.adapter.send(ClientRequest.upgrade("/dav/ws", "Authorization", "ApiKey " + UNKNOWN_KEY)));
        start(b -> b);
        assertOldChallenges("/dav/a", "/api/y");
    }

    // IR-FLOW-004 AC-4: a guard on a public path never asks a plain-text remote client in PROD for Basic, because the
    // key would travel in clear text and is not read there; TLS, a local client and the allowed exception still ask
    @Test
    public void IR_FLOW_004_AC4_plainTextGuardOnAPublicPath() throws Exception {
        UnaryOperator<Auth.Builder> prod =
                b -> b.mode(AuthMode.PROD).basicAuth("/dav").permitPrefix("/dav/public");
        String[] paths = {"/dav/public/a", "/dav/public/router/a"};
        start("203.0.113.7", false, prod);
        for (String path : paths) {
            for (String header : new String[] {null, "Basic", BasicCredentialsTest.basic("kim", key),
                "ApiKey nk_short", "ApiKey " + UNKNOWN_KEY}) {
                assertChallenge(path + " " + header, 401, "unauthenticated", KEYS, get(path, header));
            }
        }
        start("203.0.113.7", true, prod);
        assertChallenge("tls", 401, "unauthenticated", BASIC + KEYS, f.get(paths[0]));
        start("127.0.0.1", false, prod);
        assertChallenge("local", 401, "unauthenticated", BASIC + KEYS, f.get(paths[0]));
        start("203.0.113.7", false, b -> prod.apply(b).allowInsecureTransport("test"));
        assertChallenge("allowed", 401, "unauthenticated", BASIC + KEYS, f.get(paths[0]));
    }

    private void assertOldChallenges(String... paths) {
        for (String path : paths) {
            assertChallenge(path, 401, "unauthenticated", KEYS, f.get(path));
            for (String bad : new String[] {"ApiKey nk_short", "ApiKey " + UNKNOWN_KEY}) {
                assertChallenge(path + " " + bad, 401, "invalid_api_key", KEYS, get(path, bad));
            }
        }
    }

    // IR-FLOW-004 AC-5: an expired JWT where Basic is not accepted keeps the old header with either scheme name
    @Test
    public void IR_FLOW_004_AC5_expiredJwtElsewhere() throws Exception {
        for (String scheme : new String[] {"ApiKey", "ak"}) {
            start(b -> b.basicAuth("/dav").apiKeyScheme(scheme));
            String expired = "Bearer " + f.expiredAccess(kim);
            assertChallenge("named", 401, "invalid_token", BASIC + "Bearer error=\"invalid_token\", " + scheme,
                    get("/dav/a", expired));
            assertChallenge(scheme, 401, "invalid_token", "Bearer error=\"invalid_token\", " + scheme,
                    get("/api/y", expired));
        }
    }

    // IR-FLOW-004 AC-6: no other status on a named path carries a Basic challenge
    @Test
    public void IR_FLOW_004_AC6_onlyA401Challenges() throws Exception {
        start(b -> b.basicAuth("/dav").transport(TokenTransport.BOTH).apiKeyFailureLimit(1, 60_000L));
        assertNamedPathChallenges();
        String basic = BasicCredentialsTest.basic("kim", key);
        String token = f.auth.accessToken(kim, f.stored(kim).getTokenVersion(), 900_000L);
        assertChallenge("two headers", 400, "invalid_request", null,
                f.get("/dav/a", "Authorization", basic, "Authorization", "Bearer " + token));
        assertChallenge("key scope", 403, "insufficient_scope", null, get("/dav/write", basic));
        assertChallenge("token scope", 403, "insufficient_scope", "Bearer error=\"insufficient_scope\"",
                get("/dav/write", "Bearer " + token));
        assertChallenge("cookie write", 403, "csrf_failed", null, f.adapter.send(ClientRequest.of("PUT", "/dav/a")
                .header("Cookie", "naru_at=" + token)));
        keys.failLookup = true;
        assertChallenge("store down", 503, "SERVICE_UNAVAILABLE", null, get("/dav/a", basic));
        keys.failLookup = false;
        assertEquals(401, get("/dav/a", "Basic").status());
        assertChallenge("over the limit", 429, "too_many_attempts", null, get("/dav/a", "Basic"));
    }

    // IR-FLOW-004 AC-7: in PROD a plain-text remote request is refused before the challenge and the key check, while the
    // same request over TLS gets the challenge
    @Test
    public void IR_FLOW_004_AC7_transportFirst() throws Exception {
        for (boolean secure : new boolean[] {true, false}) {
            start("203.0.113.7", secure, b -> b.mode(AuthMode.PROD).basicAuth("/dav").apiKeyFailureLimit(1, 60_000L));
            if (secure) {
                assertNamedPathChallenges();
                continue;
            }
            int lookups = keys.lookups.get();
            for (String header : new String[] {null, "Basic", BasicCredentialsTest.basic("lee", key),
                BasicCredentialsTest.basic("kim", key)}) {
                assertChallenge(header, 403, "insecure_transport", null, get("/dav/a", header));
            }
            assertEquals(lookups, keys.lookups.get());
            assertTrue("no failure was counted", f.auth.loginThrottle().retryAfter(
                    com.snoworca.naruserve.utils.auth.internal.ThrottleKeys.apiKeyIp("203.0.113.7"), 1, 60_000L) <= 0);
        }
    }
}
