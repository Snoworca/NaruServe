package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.InMemoryWebSocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import org.junit.After;
import org.junit.Test;

/**
 * Where {@code Authorization: Basic} is a credential (SEC-APIKEY-012). Every test first shows that its credential works
 * on a named path, so a refusal elsewhere is about the path and not about the credential.
 */
public class BasicPathsTest {

    private static final String CHALLENGE = "Bearer, ApiKey";

    private W8 f = new W8();
    private Wave8ApiKeysTest.Counting keys;
    private final LinkedBlockingQueue<Boolean> opened = new LinkedBlockingQueue<>();
    private String owner;
    private String key;
    private String basic;

    @After
    public void stop() {
        f.stop();
    }

    /** An app whose every other GET answers the principal's id, with a valid Basic credential of {@code kim}. */
    private void start(UnaryOperator<Auth.Builder> config) throws Exception {
        f.stop();
        f = new W8();
        keys = new Wave8ApiKeysTest.Counting();
        owner = f.user("kim", W8.PW, "reader");
        f.routes = w -> {
            w.app.ws("/ws", (req, ws) -> opened.add(w.auth.userOrNull(req) == null));
            w.app.get("/*rest", (req, res) -> {
                AuthPrincipal p = w.auth.userOrNull(req);
                res.send(p == null ? "anon" : p.getId());
            });
        };
        f.start(b -> config.apply(b.apiKeys(keys)));
        key = f.auth.apiKeys().issue(owner, "drive", null, "posts:read").getPlainKey();
        basic = "Basic " + Base64.getEncoder().encodeToString(("kim:" + key).getBytes(StandardCharsets.UTF_8));
    }

    private ClientResponse withBasic(String path) {
        return f.get(path, "Authorization", basic);
    }

    private void assertOwner(String path) {
        ClientResponse r = withBasic(path);
        assertEquals(path + ": " + r.text(), 200, r.status());
        assertEquals(path, owner, r.text());
    }

    /** 401 unauthenticated without a Basic challenge. */
    private static void assertNoCredential(String what, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 401, r.status());
        assertEquals(what, "unauthenticated", W8.code(r));
        assertEquals(what, CHALLENGE, r.header("WWW-Authenticate"));
    }

    // SEC-APIKEY-012 AC-1: every spelling of a path at or below the prefix is authenticated as the key owner, and the
    // prefix /DAV/ names the same paths
    @Test
    public void SEC_APIKEY_012_AC1_namedPaths() throws Exception {
        for (String prefix : new String[] {"/dav", "/DAV/"}) {
            start(b -> b.basicAuth(prefix));
            for (String path : new String[] {"/dav", "/dav/", "/dav/a/b", "/DAV/a", "//dav//a", "/%64av/a"}) {
                assertOwner(path);
            }
        }
    }

    // SEC-APIKEY-012 AC-2: outside the prefix the credential is absent: 401 with the old challenge, no key lookup and no
    // counted key failure
    @Test
    public void SEC_APIKEY_012_AC2_otherPaths() throws Exception {
        start(b -> b.basicAuth("/dav").apiKeyFailureLimit(1, 60_000L));
        assertOwner("/dav/a");
        int before = keys.lookups.get();
        for (int i = 0; i < 3; i++) {
            for (String path : new String[] {"/davx/a", "/api/x"}) {
                assertNoCredential(path, withBasic(path));
                assertNoCredential(path, f.get(path, "Authorization", "Basic bm90OmEga2V5"));
            }
        }
        assertEquals(before, keys.lookups.get());
        assertOwner("/dav/a"); // a counted failure would answer 429 here
    }

    // SEC-APIKEY-012 AC-3: outside the prefix a naru_at cookie beside a Basic header authenticates the request
    @Test
    public void SEC_APIKEY_012_AC3_cookieBesideBasic() throws Exception {
        for (TokenTransport t : new TokenTransport[] {TokenTransport.COOKIE, TokenTransport.BOTH}) {
            start(b -> b.basicAuth("/dav").transport(t));
            assertOwner("/dav/a");
            String at = f.auth.accessToken(owner, f.stored(owner).getTokenVersion(), 900_000L);
            int before = keys.lookups.get();
            ClientResponse r = f.get("/api/x", "Authorization", basic, "Cookie", "naru_at=" + at);
            assertEquals(t + ": " + r.text(), 200, r.status());
            assertEquals("x:" + owner, r.text());
            assertEquals(before, keys.lookups.get());
        }
    }

    // SEC-APIKEY-012 AC-4: a dot segment or an undecodable escape never accepts Basic, also under the prefix /
    @Test
    public void SEC_APIKEY_012_AC4_unjudgeablePaths() throws Exception {
        for (String prefix : new String[] {"/dav", "/"}) {
            start(b -> b.basicAuth(prefix));
            assertOwner("/dav/a");
            int before = keys.lookups.get();
            for (String path : new String[] {"/dav/./a", "/dav/../dav/a", "/dav/%2e%2e/dav/a", "/dav/%zz"}) {
                assertNoCredential(path, withBasic(path));
            }
            assertEquals(before, keys.lookups.get());
        }
    }

    // SEC-APIKEY-012 AC-5: the account and admin endpoints ignore Basic under the prefix /, and login works beside it
    @Test
    public void SEC_APIKEY_012_AC5_authEndpoints() throws Exception {
        for (String mount : new String[] {"/auth", "/api/auth"}) {
            start(b -> b.basicAuth("/").mountPath(mount));
            assertOwner("/files");
            int before = keys.lookups.get();
            for (String path : new String[] {"/me", "/admin/users"}) {
                assertNoCredential(path, withBasic(mount + path));
            }
            assertNoCredential("password", f.post(mount + "/password",
                    "{\"currentPassword\":\"" + W8.PW + "\",\"newPassword\":\"another long passphrase\"}",
                    "Authorization", basic));
            ClientResponse login = f.post(mount + "/login", W8.login("kim", W8.PW), "Authorization", basic);
            assertEquals(login.text(), 200, login.status());
            assertEquals(before, keys.lookups.get());
        }
    }

    // SEC-APIKEY-012 AC-6: a WebSocket or h2c upgrade with only Basic gets 401 and no 101
    @Test(timeout = 20000)
    public void SEC_APIKEY_012_AC6_upgradesAreRefused() throws Exception {
        start(b -> b.basicAuth("/"));
        assertOwner("/ws/plain");
        int before = keys.lookups.get();
        ClientResponse ws = f.adapter.send(ClientRequest.upgrade("/ws", "Authorization", basic));
        assertNoCredential("websocket", ws);
        assertFalse(ws.upgradeHandedOver());
        assertNoCredential("h2c", f.get("/files", "Authorization", basic, "Connection", "Upgrade, HTTP2-Settings",
                "Upgrade", "h2c", "HTTP2-Settings", "AAMAAABkAARAAAAAAAIAAAAA"));
        assertNoCredential("second Connection line", f.get("/files", "Authorization", basic, "Connection",
                "keep-alive", "Connection", "Upgrade", "Upgrade", "websocket"));
        assertEquals(before, keys.lookups.get());
        assertNull(opened.poll());
    }

    // SEC-APIKEY-012 AC-6: on a .permitWebSocket path the socket opens without a principal
    @Test(timeout = 20000)
    public void SEC_APIKEY_012_AC6_permittedSocketIsAnonymous() throws Exception {
        start(b -> b.basicAuth("/").permitWebSocket("/ws"));
        assertOwner("/files");
        int before = keys.lookups.get();
        Future<ClientResponse> handshake = f.adapter.submit(ClientRequest.upgrade("/ws", "Authorization", basic));
        InMemoryWebSocketChannel channel = f.adapter.nextChannel(5, TimeUnit.SECONDS);
        assertEquals("the socket has no principal", Boolean.TRUE, opened.poll(5, TimeUnit.SECONDS));
        channel.clientClose(1000, "");
        assertEquals(101, handshake.get(5, TimeUnit.SECONDS).status());
        assertEquals(before, keys.lookups.get());
    }

    // SEC-APIKEY-012 AC-7: another scheme, and Basic where it is not accepted, is told to send Authorization: Bearer;
    // no header keeps the short message
    @Test
    public void SEC_APIKEY_012_AC7_messages() throws Exception {
        for (TokenTransport t : new TokenTransport[] {TokenTransport.HEADER, TokenTransport.BOTH}) {
            start(b -> b.basicAuth("/dav").transport(t));
            assertOwner("/dav/a");
            for (String header : new String[] {"Token abc", "Digest username=\"bank_user\"", basic}) {
                ClientResponse r = f.get("/api/x", "Authorization", header);
                assertNoCredential(t + " " + header, r);
                assertTrue(r.text(), message(r).contains("Authorization: Bearer"));
            }
            assertEquals(401, f.get("/dav/a", "Authorization", "Digest x").status());
            assertTrue(message(f.get("/dav/a", "Authorization", "Digest x")).contains("Authorization: Bearer"));
            assertEquals("authentication is required", message(f.get("/api/x")));
        }
    }

    private static String message(ClientResponse r) {
        return String.valueOf(((Map<?, ?>) W8.object(r).get("error")).get("message"));
    }

    // component evidence only, not a citation (the credential rules are SEC-APIKEY-013): a value that does not decode to
    // <name>:<key> is an invalid key and never authenticates
    @Test
    public void malformedValuesNeverAuthenticate() throws Exception {
        start(b -> b.basicAuth("/dav"));
        assertOwner("/dav/a");
        String keyAlone = Base64.getEncoder().encodeToString(key.getBytes(StandardCharsets.UTF_8));
        for (String value : new String[] {"Basic", "Basic %%%", "Basic " + keyAlone}) {
            ClientResponse r = f.get("/dav/a", "Authorization", value);
            assertEquals(value + ": " + r.text(), 401, r.status());
            assertEquals(value, "invalid_api_key", W8.code(r));
        }
    }
}
