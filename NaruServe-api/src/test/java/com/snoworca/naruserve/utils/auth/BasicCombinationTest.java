package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.internal.ThrottleKeys;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * Basic beside the other credentials, in every transport mode, on protected and on public paths (SEC-FLOW-016). Every
 * route answers the name of its user, or {@code anon}.
 */
@RunWith(Parameterized.class)
public class BasicCombinationTest {

    /** The rules hold in both modes; only the secure-transport check depends on it. */
    @Parameters(name = "{0}")
    public static AuthMode[] modes() {
        return AuthMode.values();
    }

    @Parameter
    public AuthMode mode;

    private static final TokenTransport[] COOKIE_MODES = {TokenTransport.COOKIE, TokenTransport.BOTH};
    private static final String[] METHODS = {"GET", "HEAD", "OPTIONS", "PUT", "POST", "DELETE", "PROPFIND"};
    private static final long WINDOW = 60_000L;

    private W8 f = new W8();
    private Wave9KeyAuthTest.Keys keys;
    private final AtomicInteger ran = new AtomicInteger();
    private String kim;
    private String key;
    private String basic;
    private String token;

    @After
    public void stop() {
        f.stop();
    }

    private void start(TokenTransport transport) throws Exception {
        start(transport, b -> b);
    }

    /** An app with {@code .basicAuth("/dav").permitPrefix("/dav/public")}, a key and an access token of {@code kim}. */
    private void start(TokenTransport transport, UnaryOperator<Auth.Builder> config) throws Exception {
        f.stop();
        f = new W8();
        keys = new Wave9KeyAuthTest.Keys();
        kim = f.user("kim", W8.PW, "reader");
        f.routes = w -> {
            for (String method : METHODS) {
                w.app.method(method, "/*rest", (req, res, next) -> {
                    ran.incrementAndGet();
                    AuthPrincipal p = w.auth.userOrNull(req);
                    res.send(p == null ? "anon" : p.getUsername());
                });
            }
        };
        f.start(b -> config.apply(b.mode(mode).transport(transport).apiKeys(keys).apiKeyFailureLimit(100, WINDOW)
                .basicAuth("/dav").permitPrefix("/dav/public")));
        key = f.auth.apiKeys().issue(kim, "drive", null, "posts:read").getPlainKey();
        basic = BasicCredentialsTest.basic("kim", key);
        token = f.auth.accessToken(kim, f.stored(kim).getTokenVersion(), 900_000L);
        ran.set(0);
    }

    private ClientResponse send(String method, String path, String... headers) {
        ClientRequest r = ClientRequest.of(method, path).header("Host", W8.HOST);
        for (int i = 0; i < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        return f.adapter.send(r);
    }

    private ClientResponse get(String path, String... headers) {
        return send("GET", path, headers);
    }

    /** 200, and the route saw {@code user}. */
    private void assertRuns(String what, String user, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 200, r.status());
        assertEquals(what, user, r.text());
        assertEquals(what + ": the route ran", 1, ran.getAndSet(0));
    }

    /** 400 {@code invalid_request} for several credentials; {@code head}: the answer has no body to read. */
    private void assertMultiple(String what, boolean head, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 400, r.status());
        if (!head) {
            assertEquals(what, "invalid_request", W8.code(r));
        }
        assertNull(what, r.header("WWW-Authenticate"));
        assertEquals(what + ": the route did not run", 0, ran.getAndSet(0));
    }

    /** No key was looked up since {@code lookups}, and the client has no counted key failure at all. */
    private void assertUntouched(String what, int lookups) throws Exception {
        assertEquals(what + ": key lookups", lookups, keys.lookups.get());
        assertTrue(what + ": no key failure is counted", !hasKeyFailure());
    }

    private boolean hasKeyFailure() throws Exception {
        return f.auth.loginThrottle().retryAfter(ThrottleKeys.apiKeyIp("127.0.0.1"), 1, WINDOW) > 0;
    }

    /** Basic headers by name; only {@code valid} authenticates. */
    private Map<String, String> basics() {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("valid", basic);
        all.put("lower-case scheme", "basic" + basic.substring("Basic".length()));
        all.put("wrong name", BasicCredentialsTest.basic("lee", key));
        all.put("wrong key", BasicCredentialsTest.basic("kim", Wave9KeyAuthTest.wrongSecret(key)));
        all.put("malformed", "Basic %%%");
        all.put("empty", "Basic");
        return all;
    }

    /** Cookie headers with a {@code naru_at} by name; only {@code valid} authenticates. */
    private Map<String, String> accessCookies() throws Exception {
        Map<String, String> all = new LinkedHashMap<>();
        all.put("valid", "naru_at=" + token);
        all.put("expired", "naru_at=" + f.expiredAccess(kim));
        all.put("forged", "naru_at=forged");
        all.put("empty", "naru_at=");
        all.put("twice", "naru_at=" + token + "; naru_at=" + token);
        all.put("with the session cookies", "naru_rt=r; naru_csrf=c; naru_at=" + token);
        return all;
    }

    // SEC-FLOW-016 AC-1: exactly one valid credential of a kind the mode reads is 200, and Basic is one in every mode;
    // the same credential spoiled is 401, and one the mode does not read is absent
    @Test
    public void SEC_FLOW_016_AC1_oneCredentialAtATime() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t);
            assertRuns(t + " ApiKey", "kim", get("/dav/a", "Authorization", "ApiKey " + key));
            assertRuns(t + " Basic", "kim", get("/dav/a", "Authorization", basic));
            ClientResponse bearer = get("/dav/a", "Authorization", "Bearer " + token);
            ClientResponse cookie = get("/dav/a", "Cookie", "naru_at=" + token);
            assertEquals(t + " Bearer", t == TokenTransport.COOKIE ? 401 : 200, bearer.status());
            assertEquals(t + " naru_at", t == TokenTransport.HEADER ? 401 : 200, cookie.status());
            if (t == TokenTransport.BOTH) {
                assertEquals("kim", bearer.text());
                assertEquals("kim", cookie.text());
            }
            ran.set(0);
            for (String spoiled : new String[] {"Bearer forged", "ApiKey " + Wave9KeyAuthTest.wrongSecret(key),
                BasicCredentialsTest.basic("lee", key)}) {
                assertEquals(t + " " + spoiled, 401, get("/dav/a", "Authorization", spoiled).status());
            }
            assertEquals(t + " forged cookie", 401, get("/dav/a", "Cookie", "naru_at=forged").status());
            assertEquals(t + " none", 401, get("/dav/a").status());
            assertEquals(t + ": no refused request ran", 0, ran.get());
        }
    }

    // SEC-FLOW-016 AC-2: a Basic header beside a naru_at cookie the mode reads is 400, whatever the two are worth and
    // whatever the method, before the key store and the failure counter
    @Test
    public void SEC_FLOW_016_AC2_basicBesideAnAccessCookieIs400() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            int lookups = keys.lookups.get();
            for (Map.Entry<String, String> b : basics().entrySet()) {
                for (Map.Entry<String, String> c : accessCookies().entrySet()) {
                    for (String method : METHODS) {
                        String what = t + " " + method + ", Basic " + b.getKey() + ", cookie " + c.getKey();
                        assertMultiple(what, method.equals("HEAD"),
                                send(method, "/dav/a", "Authorization", b.getValue(), "Cookie", c.getValue()));
                    }
                }
            }
            assertUntouched(String.valueOf(t), lookups);
            assertEquals("the counter does count a refused key", 401,
                    get("/dav/a", "Authorization", basics().get("wrong name")).status());
            assertTrue(hasKeyFailure());
        }
    }

    // SEC-FLOW-016 AC-2: several credentials are refused before the key failure limit is judged
    @Test
    public void SEC_FLOW_016_AC2_severalCredentialsPrecedeTheLimit() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t, b -> b.apiKeyFailureLimit(1, WINDOW));
            assertEquals(401, get("/dav/a", "Authorization", "Basic").status());
            assertEquals(429, get("/dav/a", "Authorization", "Basic").status());
            assertMultiple(String.valueOf(t), false,
                    get("/dav/a", "Authorization", basic, "Cookie", "naru_at=" + token));
        }
    }

    // SEC-FLOW-016 AC-2: the rule holds on the prefix itself and in every spelling of a path below it; on a path
    // outside it Basic is no credential, so the cookie authenticates alone
    @Test
    public void SEC_FLOW_016_AC2_theRuleEndsAtThePrefix() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            String[] both = {"Authorization", basic, "Cookie", "naru_at=" + token};
            for (String path : new String[] {"/dav", "/dav/", "/dav/a/b", "/DAV/a", "//dav//a", "/%64av/a",
                "/dav/publicx"}) {
                assertMultiple(t + " " + path, false, get(path, both));
            }
            int lookups = keys.lookups.get();
            for (String path : new String[] {"/davx/a", "/da", "/api/dav/a"}) {
                assertRuns(t + " " + path, "kim", get(path, both));
                assertEquals(t + " " + path + ": Basic alone", 401, get(path, "Authorization", basic).status());
            }
            assertUntouched(String.valueOf(t), lookups);
        }
    }

    // SEC-FLOW-016 AC-3: HEADER mode does not read the cookie, so Basic decides alone: a valid one is 200 whatever the
    // cookie is, and a valid cookie does not rescue a refused one
    @Test
    public void SEC_FLOW_016_AC3_headerModeDoesNotReadTheCookie() throws Exception {
        start(TokenTransport.HEADER);
        for (Map.Entry<String, String> c : accessCookies().entrySet()) {
            for (String method : METHODS) {
                ClientResponse r = send(method, "/dav/a", "Authorization", basic, "Cookie", c.getValue());
                assertEquals(method + " " + c.getKey() + ": " + r.text(), 200, r.status());
            }
            assertEquals(METHODS.length, ran.getAndSet(0));
            assertRuns(c.getKey(), "kim", get("/dav/a", "Authorization", basic, "Cookie", c.getValue()));
        }
        assertEquals("the unread cookie does not lift the Origin rule", 403, send("PUT", "/dav/a", "Authorization",
                basic, "Cookie", "naru_at=" + token, "Origin", W8.EVIL).status());
        ClientResponse refused = get("/dav/a", "Authorization", basics().get("wrong name"), "Cookie",
                "naru_at=" + token);
        assertEquals(refused.text(), 401, refused.status());
        assertEquals("invalid_api_key", W8.code(refused));
    }

    // SEC-FLOW-016 AC-4: two Authorization headers with a Basic one among them are 400 in every mode, in either order,
    // valid or not, without a look at the key store
    @Test
    public void SEC_FLOW_016_AC4_twoAuthorizationHeaders() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t);
            int lookups = keys.lookups.get();
            for (Map.Entry<String, String> b : basics().entrySet()) {
                for (String other : new String[] {"Bearer " + token, "Bearer forged", "ApiKey " + key, "ApiKey x",
                    basic, "Digest x", ""}) {
                    for (String method : METHODS) {
                        String what = t + " " + method + ", Basic " + b.getKey() + ", " + other;
                        boolean head = method.equals("HEAD");
                        assertMultiple(what, head, send(method, "/dav/a", "Authorization", b.getValue(),
                                "Authorization", other));
                        assertMultiple(what + " first", head, send(method, "/dav/a", "Authorization", other,
                                "Authorization", b.getValue()));
                    }
                }
            }
            assertMultiple(t + " with a cookie", false, get("/dav/a", "Authorization", basic, "Authorization", basic,
                    "Cookie", "naru_at=" + token));
            assertUntouched(String.valueOf(t), lookups);
        }
    }

    // SEC-FLOW-016 AC-5: the refresh and the CSRF cookie are no access credentials, so Basic beside them is 200, for a
    // write without an X-CSRF-Token too
    @Test
    public void SEC_FLOW_016_AC5_otherAuthCookiesAreNoCredential() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String cookies : new String[] {"naru_rt=" + token, "naru_csrf=c", "naru_rt=r; naru_csrf=c",
                "naru_atx=" + token + "; NARU_AT=" + token}) {
                assertRuns(t + " " + cookies, "kim", get("/dav/a", "Authorization", basic, "Cookie", cookies));
                assertRuns(t + " PUT " + cookies, "kim",
                        send("PUT", "/dav/a", "Authorization", basic, "Cookie", cookies));
                assertEquals(t + " without Basic", 401, get("/dav/a", "Cookie", cookies).status());
            }
        }
    }

    // SEC-FLOW-016 AC-6: on a public path a valid Basic credential attaches its owner, and one that does not pass
    // leaves the request anonymous with 200
    @Test
    public void SEC_FLOW_016_AC6_publicPathAttachesOnlyAValidCredential() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t);
            String expiring = BasicCredentialsTest.basic("kim", f.auth.apiKeys()
                    .issue(kim, "soon", f.clock.get() + 1000L, "posts:read").getPlainKey());
            assertRuns(t + " not yet expired", "kim", get("/dav/public/a", "Authorization", expiring));
            f.clock.addAndGet(2000L);
            assertRuns(t + " expired", "anon", get("/dav/public/a", "Authorization", expiring));
            for (Map.Entry<String, String> b : basics().entrySet()) {
                boolean passes = b.getKey().equals("valid") || b.getKey().equals("lower-case scheme");
                assertRuns(t + " " + b.getKey(), passes ? "kim" : "anon",
                        get("/dav/public/a", "Authorization", b.getValue()));
                assertEquals(t + " protected, " + b.getKey(), passes ? 200 : 401,
                        get("/dav/a", "Authorization", b.getValue()).status());
                ran.set(0);
            }
            assertRuns(t + " none", "anon", get("/dav/public/a"));
        }
    }

    // SEC-FLOW-016 AC-6: over the key failure limit a credential that is not valid leaves a public path anonymous, and a
    // malformed one is not looked up; a valid one still authenticates (SEC-APIKEY-014)
    @Test
    public void SEC_FLOW_016_AC6_overTheLimitIsAnonymous() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b.apiKeyFailureLimit(2, WINDOW));
            for (int i = 0; i < 2; i++) {
                assertRuns(t + " below the limit", "kim", get("/dav/public/a", "Authorization", basic));
                assertRuns(t + " failure " + i, "anon", get("/dav/public/a", "Authorization", "Basic"));
            }
            int lookups = keys.lookups.get();
            assertRuns(t + " over the limit", "anon", get("/dav/public/a", "Authorization", "Basic"));
            assertEquals(429, get("/dav/a", "Authorization", "Basic").status());
            assertEquals(lookups, keys.lookups.get());
            String wrong = basics().get("wrong key");
            assertRuns(t + " wrong key over the limit", "anon", get("/dav/public/a", "Authorization", wrong));
            assertEquals(429, get("/dav/a", "Authorization", wrong).status());
            assertRuns(t + " valid over the limit", "kim", get("/dav/public/a", "Authorization", basic));
        }
    }

    // SEC-FLOW-016 AC-7: several credentials never answer 400 on a public path; they leave it anonymous, without a key
    // lookup or a counted failure, while HEADER mode does not read the cookie
    @Test
    public void SEC_FLOW_016_AC7_severalCredentialsOnAPublicPath() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t);
            int lookups = keys.lookups.get();
            for (String method : new String[] {"GET", "PUT"}) {
                assertRuns(t + " two headers", "anon", send(method, "/dav/public/a", "Authorization", basic,
                        "Authorization", "Bearer " + token));
                if (t != TokenTransport.HEADER) {
                    for (Map.Entry<String, String> c : accessCookies().entrySet()) {
                        for (String b : basics().values()) {
                            assertRuns(t + " " + method + " cookie " + c.getKey() + ", " + b, "anon",
                                    send(method, "/dav/public/a", "Authorization", b, "Cookie", c.getValue()));
                        }
                    }
                }
            }
            assertUntouched(String.valueOf(t), lookups);
            if (t == TokenTransport.HEADER) {
                assertRuns("HEADER", "kim", get("/dav/public/a", "Authorization", basic, "Cookie", "naru_at=x"));
            }
        }
    }

    // SEC-FLOW-016 AC-7: a Basic write from a foreign Origin runs anonymously on a public path instead of 403, in
    // every mode; from the app's own Origin or without one it runs as the owner
    @Test
    public void SEC_FLOW_016_AC7_foreignOriginOnAPublicPath() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t);
            for (String method : new String[] {"PUT", "POST", "DELETE", "PROPFIND"}) {
                assertRuns(t + " " + method, "anon",
                        send(method, "/dav/public/a", "Authorization", basic, "Origin", W8.EVIL));
                assertRuns(t + " " + method + " own", "kim",
                        send(method, "/dav/public/a", "Authorization", basic, "Origin", W8.SAME));
                assertRuns(t + " " + method + " none", "kim", send(method, "/dav/public/a", "Authorization", basic));
                assertEquals(t + " " + method + " protected", 403,
                        send(method, "/dav/a", "Authorization", basic, "Origin", W8.EVIL).status());
            }
            assertRuns(t + " GET", "kim", get("/dav/public/a", "Authorization", basic, "Origin", W8.EVIL));
        }
    }
}
