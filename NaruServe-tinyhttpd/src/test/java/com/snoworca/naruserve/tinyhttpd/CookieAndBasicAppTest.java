package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.NoLeftoverThreads;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import com.snoworca.naruserve.tinyhttpd.TlsAdapterTest.Tls;
import com.snoworca.naruserve.utils.auth.Auth;
import com.snoworca.naruserve.utils.auth.TokenTransport;
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore;
import com.snoworca.naruserve.utils.auth.password.Pbkdf2PasswordHasher;
import com.snoworca.naruserve.utils.auth.rbac.RolePolicy;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.InMemoryUserStore;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import javax.net.ssl.SSLSocket;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;

/**
 * One app that serves web pages with auth cookies and {@code /dav} with Basic at the same time, over real sockets
 * (FR-FLOW-010). The browser is alice, who has no API key; the drive client is kim, who never logs in.
 */
public class CookieAndBasicAppTest {

    // I-015: no naruserve-* thread outlives the test
    @Rule
    public final NoLeftoverThreads noLeftoverThreads = new NoLeftoverThreads();

    private static final TokenTransport[] COOKIE_MODES = {TokenTransport.COOKIE, TokenTransport.BOTH};
    private static final String BASIC_CHALLENGE = "Basic realm=\"NaruServe\", charset=\"UTF-8\"";
    private static final int UPLOAD = (3 << 20) + 12_345;

    private RestApp app;
    private int port;
    private String basic;

    @After
    public void stop() {
        if (app != null) {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    /** Starts a PROD app (the default mode) whose routes answer the name of their user. */
    private void start(TinyHttpdAdapter adapter, TokenTransport transport) throws Exception {
        stop();
        InMemoryUserStore users = new InMemoryUserStore();
        users.create(AuthUser.builder().username("alice").roles("reader")
                .passwordHash(new Pbkdf2PasswordHasher(1000).hash("the right password".toCharArray())).build());
        String kim = users.create(AuthUser.builder().username("kim").roles("reader").build()).getId();
        app = RestApp.builder().httpAdapter(adapter).jsonCodec(new AuthFailureFloorSocketTest.MiniCodec())
                .logger(new RecordingLogger()).build();
        Auth auth = Auth.builder(AuthFailureFloorSocketTest.SECRET).users(users)
                .hashCost(AuthFailureFloorSocketTest.COST).transport(transport).apiKeys(new InMemoryApiKeyStore())
                .roles(RolePolicy.builder().role("reader", "files:read").build()).basicAuth("/dav").build();
        auth.install(app);
        app.get("/api/x", (req, res) -> res.send("read by " + auth.user(req).getUsername()));
        app.post("/api/x", (req, res) -> res.status(201).send("posted by " + auth.user(req).getUsername()));
        app.get("/dav/a", (req, res) -> res.send("got by " + auth.user(req).getUsername()));
        app.put("/dav/a", (req, res) -> {
            CRC32 crc = new CRC32();
            long length = 0;
            byte[] block = new byte[8192];
            InputStream in = req.bodyStream(8L << 20);
            for (int n; (n = in.read(block)) >= 0; length += n) {
                crc.update(block, 0, n);
            }
            res.status(201).send("put by " + auth.user(req).getUsername() + ", " + length + " bytes, crc "
                    + crc.getValue() + ", secure " + req.isSecure());
        });
        app.method("PROPFIND", "/dav/a",
                (req, res, next) -> res.status(207).send("listed by " + auth.user(req).getUsername()));
        app.onError(auth.errors());
        port = app.listen(0).port();
        basic = "Authorization: Basic " + Base64.getEncoder().encodeToString(("kim:"
                + auth.apiKeys().issue(kim, "drive", null, "files:read").getPlainKey())
                .getBytes(StandardCharsets.UTF_8));
    }

    private String send(String method, String path, String body, String... headers) throws Exception {
        StringBuilder sb = new StringBuilder(method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\nConnection: close\r\n");
        for (String h : headers) {
            sb.append(h).append("\r\n");
        }
        return Http.send(port, sb.append("Content-Length: ").append(body.length()).append("\r\n\r\n").append(body)
                .toString());
    }

    private String origin() {
        return "Origin: http://127.0.0.1:" + port;
    }

    private static void assertAnswer(String what, int status, String body, String response) {
        assertEquals(what + ": " + response, status, Http.status(response));
        assertTrue(what + ": " + response, response.contains(body));
    }

    /** A browser: it logs in as alice, keeps the cookies and sends them with every request. */
    private final class Browser {
        private final Map<String, String> cookies = new LinkedHashMap<>();

        Browser() throws Exception {
            String login = CookieAndBasicAppTest.this.send("POST", "/auth/login",
                    AuthFailureFloorSocketTest.login("the right password"), origin(),
                    "Content-Type: application/json");
            assertEquals(login, 200, Http.status(login));
            assertFalse("the tokens travel in cookies only: " + login, login.contains("accessToken"));
            for (String c : Http.headers(login, "Set-Cookie")) {
                cookies.put(c.substring(0, c.indexOf('=')), c.substring(c.indexOf('=') + 1, c.indexOf(';')));
            }
            assertTrue(cookies.keySet().toString(),
                    cookies.containsKey("naru_at") && cookies.containsKey("naru_rt") && csrf() != null);
        }

        String csrf() {
            return cookies.get("naru_csrf");
        }

        private String cookie() {
            StringBuilder sb = new StringBuilder("Cookie: ");
            for (Map.Entry<String, String> c : cookies.entrySet()) {
                sb.append(sb.length() > 8 ? "; " : "").append(c.getKey()).append('=').append(c.getValue());
            }
            return sb.toString();
        }

        String get(String path) throws Exception {
            return CookieAndBasicAppTest.this.send("GET", path, "", cookie());
        }

        /** A write as the page sends it: the CSRF token and a same-origin Origin. */
        String write(String method, String path) throws Exception {
            return CookieAndBasicAppTest.this.send(method, path, "x", cookie(), origin(), "X-CSRF-Token: " + csrf());
        }

        String writeWithout(String method, String path, String... headers) throws Exception {
            String[] all = new String[headers.length + 1];
            all[0] = cookie();
            System.arraycopy(headers, 0, all, 1, headers.length);
            return CookieAndBasicAppTest.this.send(method, path, "x", all);
        }
    }

    // FR-FLOW-010 AC-1: the browser logs in, reads and writes with its cookies while a drive client without cookies
    // reads, lists and writes with Basic between those requests; each request runs as its own user
    @Test(timeout = 60000)
    public void FR_FLOW_010_AC1_webPagesAndADriveClientShareOneApp() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(new TinyHttpdAdapter(), t);
            assertAnswer(t + " drive first", 201, "put by kim", send("PUT", "/dav/a", "one", basic));
            Browser browser = new Browser();
            assertAnswer(t + " PUT", 201, "put by kim, 3 bytes", send("PUT", "/dav/a", "two", basic));
            assertAnswer(t + " read", 200, "read by alice", browser.get("/api/x"));
            assertAnswer(t + " PROPFIND", 207, "listed by kim", send("PROPFIND", "/dav/a", "", basic));
            assertAnswer(t + " write", 201, "posted by alice", browser.write("POST", "/api/x"));
            assertAnswer(t + " GET", 200, "got by kim", send("GET", "/dav/a", "", basic));
            assertAnswer(t + " read again", 200, "read by alice", browser.get("/api/x"));
        }
    }

    // FR-FLOW-010 AC-2: the browser's cookies work on the Basic path too, and a write there needs its CSRF token
    @Test(timeout = 60000)
    public void FR_FLOW_010_AC2_theCookiesWorkOnTheBasicPathToo() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(new TinyHttpdAdapter(), t);
            Browser browser = new Browser();
            assertAnswer(t + " GET", 200, "got by alice", browser.get("/dav/a"));
            assertAnswer(t + " PUT", 201, "put by alice", browser.write("PUT", "/dav/a"));
            assertAnswer(t + " PUT without the token", 403, "csrf_failed",
                    browser.writeWithout("PUT", "/dav/a", origin()));
            assertAnswer(t + " PUT with another token", 403, "csrf_failed",
                    browser.writeWithout("PUT", "/dav/a", origin(), "X-CSRF-Token: x" + browser.csrf()));
            assertAnswer(t + " PUT from another site", 403, "csrf_failed", browser.writeWithout("PUT", "/dav/a",
                    "Origin: https://evil.example", "X-CSRF-Token: " + browser.csrf()));
            assertAnswer(t + " both credentials", 400, "invalid_request",
                    browser.writeWithout("PUT", "/dav/a", origin(), "X-CSRF-Token: " + browser.csrf(), basic));
        }
    }

    // FR-FLOW-010 AC-3: only a 401 of the named path carries the challenge that opens a password prompt
    @Test(timeout = 60000)
    public void FR_FLOW_010_AC3_onlyTheNamedPathAsksForAPassword() throws Exception {
        for (TokenTransport t : COOKIE_MODES) {
            start(new TinyHttpdAdapter(), t);
            String[][] refused = {{}, {basic + "x"}, {"Authorization: ApiKey nk_short"}, {"Cookie: naru_at=forged"}};
            for (String[] headers : refused) {
                String what = t + " " + String.join(",", headers);
                String api = send("GET", "/api/x", "", headers);
                assertEquals(what + ": " + api, 401, Http.status(api));
                assertEquals(what, 1, Http.headers(api, "WWW-Authenticate").size());
                assertFalse(what + ": " + api, Http.header(api, "WWW-Authenticate").toLowerCase().contains("basic"));
                String dav = send("GET", "/dav/a", "", headers);
                assertEquals(what + ": " + dav, 401, Http.status(dav));
                assertEquals(what, 1, Http.headers(dav, "WWW-Authenticate").size());
                assertTrue(what + ": " + dav, Http.header(dav, "WWW-Authenticate").startsWith(BASIC_CHALLENGE));
            }
        }
    }

    // FR-FLOW-010 AC-4: a Basic upload longer than the default raw body limit arrives whole over the adapter's own TLS;
    // X-Forwarded-For makes the client remote, so PROD accepts it for its TLS and not for its loopback address
    @Test(timeout = 60000)
    public void FR_FLOW_010_AC4_aBasicUploadStreamsOverTls() throws Exception {
        assertTrue("longer than the default limit", UPLOAD > 1 << 20);
        for (TokenTransport t : TokenTransport.values()) {
            start(new TinyHttpdAdapter(Tls.config()), t);
            CRC32 sent = new CRC32();
            String response;
            try (SSLSocket s = Tls.connect(port)) {
                s.getOutputStream().write(("PUT /dav/a HTTP/1.1\r\nHost: 127.0.0.1:" + port
                        + "\r\nConnection: close\r\nX-Forwarded-For: 203.0.113.9\r\n" + basic + "\r\nContent-Length: "
                        + UPLOAD + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                GeneratedBody.send(UPLOAD, 11, sent, (block, len) -> s.getOutputStream().write(block, 0, len));
                s.getOutputStream().flush();
                response = Http.readAll(s.getInputStream());
            }
            assertNotEquals("a body was sent", 0, sent.getValue());
            assertAnswer(String.valueOf(t), 201, "put by kim, " + UPLOAD + " bytes, crc " + sent.getValue()
                    + ", secure true", response);
        }
    }
}
