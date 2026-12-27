package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;

/** The cookie CSRF token and Origin check over every method token except GET, HEAD and OPTIONS (SEC-FLOW-018). */
public class CookieCsrfMethodsTest {

    private static final String[] EXTENSIONS = {"MOVE", "COPY", "MKCOL", "PROPFIND"};
    private static final String[] WRITES = {"POST", "PUT", "PATCH", "DELETE"};
    private static final String[] SAFE = {"GET", "HEAD", "OPTIONS"};
    private static final TokenTransport[] COOKIE_MODES = {TokenTransport.COOKIE, TokenTransport.BOTH};

    private W8 f = new W8();
    private final AtomicInteger ran = new AtomicInteger();
    private String at;
    private String csrf;

    @After
    public void stop() {
        f.stop();
    }

    /** An app with a route of every method on {@code /files} and {@code /pub/files}, and a logged-in cookie user. */
    private void start(TokenTransport transport) throws Exception {
        f.stop();
        f = new W8();
        ran.set(0);
        String id = f.user("kim", W8.PW, "reader");
        f.routes = w -> {
            for (String path : new String[] {"/files", "/pub/files"}) {
                for (String[] group : new String[][] {EXTENSIONS, WRITES, SAFE}) {
                    for (String method : group) {
                        w.app.method(method, path, (req, res, next) -> {
                            ran.incrementAndGet();
                            res.send(w.auth.userOrNull(req) == null ? "anon" : "user");
                        });
                    }
                }
            }
        };
        f.start(b -> b.transport(transport).permitPrefix("/pub"));
        at = f.auth.accessToken(id, f.stored(id).getTokenVersion(), 900_000L);
        csrf = f.auth.csrfTokens().issue(id, f.fam(at));
    }

    /** A request with the {@code naru_at} cookie; {@code token} and {@code origin} are left out when null. */
    private ClientResponse send(String method, String path, String token, String origin) {
        ClientRequest r = ClientRequest.of(method, path).header("Host", W8.HOST)
                .header("Cookie", "naru_at=" + at + "; naru_csrf=" + csrf);
        if (token != null) {
            r.header("X-CSRF-Token", token);
        }
        if (origin != null) {
            r.header("Origin", origin);
        }
        return f.adapter.send(r);
    }

    private static void assertCsrfFailed(String what, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 403, r.status());
        assertEquals(what, "csrf_failed", W8.code(r));
    }

    // SEC-FLOW-018 AC-1: a cookie MOVE, COPY, MKCOL or PROPFIND without X-CSRF-Token is 403 csrf_failed in COOKIE and
    // BOTH, and the route does not run
    @Test
    public void SEC_FLOW_018_AC1_missingTokenIsRefused() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String method : EXTENSIONS) {
                assertCsrfFailed(t + " " + method, send(method, "/files", null, W8.SAME));
            }
            assertEquals(0, ran.get());
        }
    }

    // SEC-FLOW-018 AC-2: with naru_csrf and X-CSRF-Token of the session the route runs, and only because they match
    @Test
    public void SEC_FLOW_018_AC2_matchingTokenRuns() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String method : EXTENSIONS) {
                ClientResponse r = send(method, "/files", csrf, W8.SAME);
                assertEquals(t + " " + method + ": " + r.text(), 200, r.status());
                assertEquals("user", r.text());
                assertCsrfFailed(t + " " + method, send(method, "/files", csrf + "x", W8.SAME));
            }
            assertEquals(EXTENSIONS.length, ran.get());
        }
    }

    // SEC-FLOW-018 AC-3: a foreign Origin, Origin: null and neither Origin nor Referer are 403 csrf_failed
    @Test
    public void SEC_FLOW_018_AC3_untrustedOriginIsRefused() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String method : EXTENSIONS) {
                for (String origin : new String[] {W8.EVIL, "null", null}) {
                    assertCsrfFailed(t + " " + method + " " + origin, send(method, "/files", csrf, origin));
                }
            }
            assertEquals(0, ran.get());
        }
    }

    // SEC-FLOW-018 AC-4: GET, HEAD and OPTIONS need neither token nor Origin, while PROPFIND is no safe method here
    @Test
    public void SEC_FLOW_018_AC4_onlyGetHeadAndOptionsAreExempt() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String origin : new String[] {W8.EVIL, "null", W8.SAME, null}) {
                for (String method : SAFE) {
                    assertEquals(t + " " + method + " " + origin, 200, send(method, "/files", null, origin).status());
                }
                assertCsrfFailed(t + " PROPFIND " + origin, send("PROPFIND", "/files", null, origin));
            }
        }
    }

    // SEC-FLOW-018 AC-5: POST, PUT, PATCH and DELETE keep their 0.12.0 status, code and message, and an extension
    // method gets the same ones
    @Test
    public void SEC_FLOW_018_AC5_writesKeepTheirAnswers() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            for (String method : new String[] {"POST", "PUT", "PATCH", "DELETE", "MOVE"}) {
                String what = t + " " + method;
                ClientResponse missing = send(method, "/files", null, W8.SAME);
                assertCsrfFailed(what, missing);
                assertMessage(missing, "no X-CSRF-Token header: a cookie request sends the csrfToken of the login or "
                        + "refresh answer as X-CSRF-Token");
                ClientResponse wrong = send(method, "/files", "wrong", W8.SAME);
                assertCsrfFailed(what, wrong);
                assertMessage(wrong, "the X-CSRF-Token does not match the naru_csrf cookie of this session; send the "
                        + "csrfToken of the latest login or refresh answer");
                ClientResponse foreign = send(method, "/files", csrf, W8.EVIL);
                assertCsrfFailed(what, foreign);
                assertMessage(foreign, "the Origin https://evil.example is not trusted; add it with "
                        + ".trustedOrigins(...)");
                assertEquals(what, 200, send(method, "/files", csrf, W8.SAME).status());
            }
        }
    }

    private static void assertMessage(ClientResponse r, String message) {
        assertTrue(r.text(), r.text().contains("\"" + message + "\""));
    }

    // SEC-FLOW-018 AC-6: on a public path a cookie MOVE without the token or from a foreign Origin runs anonymously
    @Test
    public void SEC_FLOW_018_AC6_publicPathStaysAnonymous() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(t);
            assertEquals("anon", send("MOVE", "/pub/files", null, W8.SAME).text());
            assertEquals("anon", send("MOVE", "/pub/files", "wrong", W8.SAME).text());
            assertEquals("anon", send("MOVE", "/pub/files", csrf, W8.EVIL).text());
            assertEquals("user", send("MOVE", "/pub/files", csrf, W8.SAME).text());
        }
    }
}
