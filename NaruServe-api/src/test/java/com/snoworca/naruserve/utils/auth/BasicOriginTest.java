package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameter;
import org.junit.runners.Parameterized.Parameters;

/**
 * The Origin check of writes authenticated by Basic, in every transport mode (SEC-FLOW-019). A test about a request that
 * passes also shows that a foreign Origin does not, so the pass is about the Origin and not about a missing check.
 */
@RunWith(Parameterized.class)
public class BasicOriginTest {

    /** The rules hold in both modes; only the secure-transport check depends on it. */
    @Parameters(name = "{0}")
    public static AuthMode[] modes() {
        return AuthMode.values();
    }

    @Parameter
    public AuthMode mode;

    private static final String[] WRITES = {"PUT", "POST", "PATCH", "DELETE", "PROPFIND", "MKCOL", "COPY", "MOVE"};
    private static final String[] SAFE = {"GET", "HEAD", "OPTIONS"};
    private static final String ADMIN = "https://admin.example.com";

    private W8 f = new W8();
    private final AtomicInteger ran = new AtomicInteger();
    private String kim;
    private String key;
    private String basic;

    @After
    public void stop() {
        f.stop();
    }

    /** An app with a route of every method on {@code /dav/a} and {@code /dav/public/a}, answering who runs it. */
    private void start(TokenTransport transport, UnaryOperator<Auth.Builder> config) throws Exception {
        f.stop();
        f = new W8();
        ran.set(0);
        kim = f.user("kim", W8.PW, "reader");
        f.routes = w -> {
            for (String path : new String[] {"/dav/a", "/dav/public/a"}) {
                for (String[] group : new String[][] {WRITES, SAFE}) {
                    for (String method : group) {
                        w.app.method(method, path, (req, res, next) -> {
                            ran.incrementAndGet();
                            res.send(w.auth.userOrNull(req) == null ? "anon" : "user");
                        });
                    }
                }
            }
        };
        f.start(b -> config.apply(b.mode(mode).transport(transport).apiKeys(new InMemoryApiKeyStore()).basicAuth("/dav")
                .permitPrefix("/dav/public")));
        key = f.auth.apiKeys().issue(kim, "drive", null, "posts:read").getPlainKey();
        basic = BasicCredentialsTest.basic("kim", key);
    }

    private ClientResponse send(String method, String path, String authorization, String... headers) {
        ClientRequest r = ClientRequest.of(method, path).header("Host", W8.HOST).header("Authorization", authorization);
        for (int i = 0; i < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        return f.adapter.send(r);
    }

    private ClientResponse put(String... headers) {
        return send("PUT", "/dav/a", basic, headers);
    }

    private void assertRefused(String what, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 403, r.status());
        assertEquals(what, "csrf_failed", W8.code(r));
        assertNull(what, r.header("WWW-Authenticate"));
        assertEquals(what + ": the route did not run", 0, ran.getAndSet(0));
    }

    private void assertRuns(String what, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 200, r.status());
        assertEquals(what + ": the route ran", 1, ran.getAndSet(0));
    }

    // SEC-FLOW-019 AC-1: a Basic PUT from a foreign Origin is 403 csrf_failed in every mode, and the message names the
    // Origin and the setting
    @Test
    public void SEC_FLOW_019_AC1_foreignOriginIsRefused() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            ClientResponse r = put("Origin", W8.EVIL);
            assertRefused(String.valueOf(t), r);
            assertTrue(r.text(), r.text().contains(W8.EVIL) && r.text().contains(".trustedOrigins("));
            assertRuns(t + " without Origin", put());
        }
    }

    // SEC-FLOW-019 AC-2: null, an empty value and a value that is no http or https origin are foreign, also as one of
    // several Origin lines
    @Test
    public void SEC_FLOW_019_AC2_unreadableOriginIsRefused() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            for (String origin : new String[] {"null", "", "app.test", "chrome-extension://abc", "https://",
                "https://app.test@evil.example", W8.SAME + " " + W8.EVIL}) {
                assertRefused(t + " " + origin, put("Origin", origin));
            }
            assertRefused(t + " second line", put("Origin", W8.SAME, "Origin", W8.EVIL));
        }
    }

    // SEC-FLOW-019 AC-3: every method token but GET, HEAD and OPTIONS is checked
    @Test
    public void SEC_FLOW_019_AC3_everyWriteMethod() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            for (String method : WRITES) {
                assertRefused(t + " " + method, send(method, "/dav/a", basic, "Origin", W8.EVIL));
            }
            for (String method : SAFE) {
                assertRuns(t + " " + method, send(method, "/dav/a", basic, "Origin", W8.EVIL));
            }
        }
    }

    // SEC-FLOW-019 AC-4: the request's own origin and a trusted origin pass; the own host with another scheme or port
    // is foreign
    // SEC-FLOW-019 AC-6: trustedOrigins with basicAuth builds in every mode and is read in each of them
    @Test
    public void SEC_FLOW_019_AC4_AC6_ownAndTrustedOrigins() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b.trustedOrigins(ADMIN));
            for (String origin : new String[] {W8.SAME, W8.SAME + ":443", "HTTPS://APP.TEST", ADMIN}) {
                assertRuns(t + " " + origin, put("Origin", origin));
            }
            for (String origin : new String[] {"http://app.test", W8.SAME + ":8443", ADMIN + ".evil.example"}) {
                assertRefused(t + " " + origin, put("Origin", origin));
            }
        }
    }

    // SEC-FLOW-019 AC-5: without an Origin the PUT passes without a CSRF token, whatever its Referer; the Referer does
    // not excuse a foreign Origin either
    @Test
    public void SEC_FLOW_019_AC5_noOriginPasses() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            assertRuns(t + " bare", put());
            assertRuns(t + " Referer", put("Referer", W8.EVIL + "/page"));
            assertRefused(t + " own Referer", put("Referer", W8.SAME + "/page", "Origin", W8.EVIL));
        }
    }

    // SEC-FLOW-019 AC-7: a refused credential answers 401 before the Origin is judged
    @Test
    public void SEC_FLOW_019_AC7_credentialFirst() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            ClientResponse r = send("PUT", "/dav/a", BasicCredentialsTest.basic("lee", key), "Origin", W8.EVIL);
            assertEquals(r.text(), 401, r.status());
            assertEquals("invalid_api_key", W8.code(r));
            assertRefused(t + " valid credential", put("Origin", W8.EVIL));
        }
    }

    // SEC-FLOW-019 AC-8: Bearer and key-scheme writes pass on a named path with any Origin and no CSRF token, and a
    // Basic write needs no CSRF token
    @Test
    public void SEC_FLOW_019_AC8_otherSchemesAreExempt() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            for (String origin : new String[] {W8.EVIL, "null", W8.SAME}) {
                assertRuns(t + " ApiKey " + origin, send("PUT", "/dav/a", "ApiKey " + key, "Origin", origin));
                if (t != TokenTransport.COOKIE) {
                    String token = f.auth.accessToken(kim, f.stored(kim).getTokenVersion(), 900_000L);
                    assertRuns(t + " Bearer " + origin, send("PUT", "/dav/a", "Bearer " + token, "Origin", origin));
                }
            }
            assertRuns(t + " Basic", put("Origin", W8.SAME));
            assertRefused(t + " Basic", put("Origin", W8.EVIL));
        }
    }

    // component evidence only, not a citation (public paths are a later requirement): a Basic write from a foreign
    // Origin runs anonymously on a public path
    @Test
    public void foreignOriginOnAPublicPathIsAnonymous() throws Exception {
        for (TokenTransport t : TokenTransport.values()) {
            start(t, b -> b);
            assertEquals(String.valueOf(t), "user", send("PUT", "/dav/public/a", basic).text());
            assertEquals(String.valueOf(t), "anon", send("PUT", "/dav/public/a", basic, "Origin", W8.EVIL).text());
        }
    }
}
