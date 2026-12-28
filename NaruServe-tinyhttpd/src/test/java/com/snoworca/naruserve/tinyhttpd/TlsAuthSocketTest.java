package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.naruserve.tinyhttpd.TlsAdapterTest.Tls;
import com.snoworca.naruserve.utils.auth.Auth;
import com.snoworca.naruserve.utils.auth.TokenTransport;
import com.snoworca.naruserve.utils.auth.password.Pbkdf2PasswordHasher;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.InMemoryUserStore;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/**
 * PROD auth over real TLS sockets (SEC-FLOW-017). Every request carries X-Forwarded-For: a loopback peer without a
 * proxy header counts as local and would pass without TLS as well.
 */
public class TlsAuthSocketTest {

    // I-015: no naruserve-* thread outlives the test
    @Rule
    public final NoLeftoverThreads noLeftoverThreads = new NoLeftoverThreads();

    private static final String REMOTE = "X-Forwarded-For: 203.0.113.9";
    private static final String LOGIN = AuthFailureFloorSocketTest.login("the right password");

    private final RecordingLogger log = new RecordingLogger();
    private RestApp app;
    private int port;

    @After
    public void stop() {
        if (app != null) {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    /** Starts a PROD app (the default mode) with the user alice on {@code adapter}; {@code hops} above 0 trusts proxies. */
    private void start(TinyHttpdAdapter adapter, TokenTransport transport, int hops) throws Exception {
        InMemoryUserStore users = new InMemoryUserStore();
        users.create(AuthUser.builder().username("alice")
                .passwordHash(new Pbkdf2PasswordHasher(1000).hash("the right password".toCharArray())).build());
        app = RestApp.builder().httpAdapter(adapter).jsonCodec(new AuthFailureFloorSocketTest.MiniCodec())
                .logger(log).build();
        if (hops > 0) {
            app.trustProxyHops(hops);
        }
        Auth auth = Auth.builder(AuthFailureFloorSocketTest.SECRET).users(users)
                .hashCost(AuthFailureFloorSocketTest.COST).transport(transport).build();
        auth.install(app);
        app.get("/private", (req, res) -> res.send("private"));
        app.onError(auth.errors());
        port = app.listen(0).port();
    }

    private String request(String method, String path, String json, String... headers) {
        StringBuilder sb = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\n"
                + "Connection: close\r\n");
        for (String h : headers) {
            sb.append(h).append("\r\n");
        }
        if (json != null) {
            sb.append("Content-Type: application/json\r\nContent-Length: ")
                    .append(json.getBytes(StandardCharsets.UTF_8).length).append("\r\n");
        }
        return sb.append("\r\n").append(json == null ? "" : json).toString();
    }

    private static String field(String response, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"([^\"]+)\"").matcher(response);
        assertTrue(name + " in " + response, m.find());
        return m.group(1);
    }

    // SEC-FLOW-017 AC-1
    @Test(timeout = 60000)
    public void SEC_FLOW_017_AC1_aRemoteHttpsLoginAndItsTokenWorkWithoutAnInsecureOptOut() throws Exception {
        start(new TinyHttpdAdapter(Tls.config()), TokenTransport.HEADER, 0);
        String login = Tls.send(port, request("POST", "/auth/login", LOGIN, REMOTE));
        assertEquals(login, 200, Http.status(login));
        String page = Tls.send(port, request("GET", "/private", null, REMOTE,
                "Authorization: Bearer " + field(login, "accessToken")));
        assertEquals(page, 200, Http.status(page));
        assertTrue(page, page.contains("private"));
        assertFalse((login + page).contains("insecure_transport"));
        assertFalse(log.lines.toString(), log.lines.toString().contains("insecure_transport"));
    }

    /** Asserts that {@code response} sets or clears exactly {@code names}, each with Secure. */
    private static void assertSecureCookies(String response, String... names) {
        Set<String> seen = new TreeSet<>();
        for (String cookie : Http.headers(response, "Set-Cookie")) {
            assertTrue(cookie, Arrays.asList(cookie.split("; ")).contains("Secure"));
            seen.add(cookie.substring(0, cookie.indexOf('=')));
        }
        assertEquals(new TreeSet<>(Arrays.asList(names)), seen);
    }

    private static String cookie(String response, String name) {
        for (String c : Http.headers(response, "Set-Cookie")) {
            if (c.startsWith(name + "=")) {
                return c.substring(0, c.indexOf(';'));
            }
        }
        throw new AssertionError("no " + name + " in " + response);
    }

    /** The headers of a same-origin cookie request that continues the session {@code response} set. */
    private String[] session(String response) {
        return new String[] {REMOTE, "Origin: https://127.0.0.1:" + port, "Cookie: " + cookie(response, "naru_at")
                + "; " + cookie(response, "naru_rt") + "; " + cookie(response, "naru_csrf"),
            "X-CSRF-Token: " + field(response, "csrfToken")};
    }

    // SEC-FLOW-017 AC-2: login, refresh and logout set or clear every auth cookie with Secure
    @Test(timeout = 60000)
    public void SEC_FLOW_017_AC2_everyAuthCookieOverHttpsIsSecure() throws Exception {
        for (TokenTransport transport : new TokenTransport[] {TokenTransport.COOKIE, TokenTransport.BOTH}) {
            start(new TinyHttpdAdapter(Tls.config()), transport, 0);
            String login = Tls.send(port, request("POST", "/auth/login", LOGIN, REMOTE,
                    "Origin: https://127.0.0.1:" + port));
            assertEquals(login, 200, Http.status(login));
            assertSecureCookies(login, "naru_at", "naru_rt", "naru_csrf", "naru_device");
            String refresh = Tls.send(port, request("POST", "/auth/refresh", null, session(login)));
            assertEquals(refresh, 200, Http.status(refresh));
            assertSecureCookies(refresh, "naru_at", "naru_rt", "naru_csrf");
            String logout = Tls.send(port, request("POST", "/auth/logout", null, session(refresh)));
            assertEquals(logout, 2, Http.status(logout) / 100);
            assertSecureCookies(logout, "naru_at", "naru_rt", "naru_csrf");
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    // SEC-FLOW-017 AC-3: a trusted proxy that received the request in plain text is refused although its own hop is TLS
    @Test(timeout = 60000)
    public void SEC_FLOW_017_AC3_aTrustedProxysPlainTextRequestIsRefused() throws Exception {
        start(new TinyHttpdAdapter(Tls.config()), TokenTransport.HEADER, 1);
        String plain = Tls.send(port, request("POST", "/auth/login", LOGIN, REMOTE, "X-Forwarded-Proto: http"));
        assertEquals(plain, 403, Http.status(plain));
        assertEquals("insecure_transport", field(plain, "code"));
        String https = Tls.send(port, request("POST", "/auth/login", LOGIN, REMOTE, "X-Forwarded-Proto: https"));
        assertEquals(https, 200, Http.status(https));
    }

    // SEC-FLOW-017 AC-4
    @Test(timeout = 60000)
    public void SEC_FLOW_017_AC4_aRemotePlainHttpLoginIsStillRefused() throws Exception {
        start(new TinyHttpdAdapter(), TokenTransport.HEADER, 0);
        String r = Http.send(port, request("POST", "/auth/login", LOGIN, REMOTE));
        assertEquals(r, 403, Http.status(r));
        assertEquals("insecure_transport", field(r, "code"));
    }
}
