package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.apikey.IssuedApiKey;
import com.snoworca.naruserve.utils.auth.password.PasswordHasher;
import com.snoworca.naruserve.utils.auth.password.Pbkdf2PasswordHasher;
import com.snoworca.naruserve.utils.auth.spi.ForwardingLoginThrottle;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.After;
import org.junit.Test;

/** The Basic credential on a named path: a user name and an API key of that user (SEC-APIKEY-013). */
public class BasicCredentialsTest {

    /** The key store of wave 9 that also reports each recorded use. */
    private static final class UsedKeys extends Wave9KeyAuthTest.Keys {
        final LinkedBlockingQueue<String> used = new LinkedBlockingQueue<>();

        @Override
        public void updateLastUsed(String keyId, long lastUsedAtMillis) {
            used.add(keyId);
        }
    }

    /** A throttle that remembers the counter of every recorded failure. */
    private static final class Failures extends ForwardingLoginThrottle {
        final List<String> counters = new CopyOnWriteArrayList<>();

        Failures() {
            super(InMemoryLoginThrottle.builder().build());
        }

        @Override
        public long recordFailure(String key, int max, long windowMillis) throws Exception {
            counters.add(key);
            return super.recordFailure(key, max, windowMillis);
        }

        @Override
        public long recordFailure(String key) throws Exception {
            counters.add(key);
            return super.recordFailure(key);
        }
    }

    /** A real hasher that counts every call. */
    private static final class CountingHasher implements PasswordHasher {
        final Pbkdf2PasswordHasher real = new Pbkdf2PasswordHasher(1000);
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public boolean accepts(String stored) {
            return real.accepts(stored);
        }

        @Override
        public String hash(char[] password) {
            calls.incrementAndGet();
            return real.hash(password);
        }

        @Override
        public boolean verify(char[] password, String stored) {
            calls.incrementAndGet();
            return real.verify(password, stored);
        }
    }

    private final W8 f = new W8();
    private final UsedKeys keys = new UsedKeys();
    private final Failures failures = new Failures();
    private final CountingHasher hasher = new CountingHasher();
    private String kim;

    @After
    public void stop() {
        f.stop();
    }

    private void start(UnaryOperator<Auth.Builder> config) throws Exception {
        kim = f.user("kim", W8.PW, "reader", "writer");
        f.proxied = true;
        f.routes = w -> {
            w.app.get("/dav/write", w.auth.require("posts:write"), (req, res) -> res.send("written"));
            w.app.get("/dav/*rest", (req, res) -> {
                AuthPrincipal p = w.auth.user(req);
                res.send(p.getId() + "|" + p.getUsername() + "|" + p.getApiKeyId() + "|" + p.hasScope("posts:read")
                        + "|" + p.hasScope("posts:write"));
            });
        };
        f.start(b -> config.apply(b.apiKeys(keys).basicAuth("/dav").loginThrottle(failures).passwordHasher(hasher)));
    }

    private IssuedApiKey issue(String owner) {
        return f.auth.apiKeys().issue(owner, "drive", null, "posts:read");
    }

    /** {@code Authorization: Basic} of {@code name:password} in UTF-8. */
    static String basic(String name, String password) {
        return basicOf((name + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private static String basicOf(byte[] value) {
        return "Basic " + Base64.getEncoder().encodeToString(value);
    }

    private ClientResponse send(String authorization) {
        return f.get("/dav/a", "Authorization", authorization);
    }

    private void assertUser(String what, String id, String authorization) {
        ClientResponse r = send(authorization);
        assertEquals(what + ": " + r.text(), 200, r.status());
        assertTrue(what + ": " + r.text(), r.text().startsWith(id + "|"));
    }

    private static void assertRefused(String what, ClientResponse r) {
        assertEquals(what + ": " + r.text(), 401, r.status());
        assertEquals(what, "invalid_api_key", W8.code(r));
    }

    /** The JSON body without the value of {@code requestId}. */
    private static String body(ClientResponse r) {
        return r.text().replaceAll("\"requestId\":\"[^\"]*\"", "\"requestId\":\"\"");
    }

    /** A Basic value of a new user and a key of that user, which is shown to work; only its spelling can spoil it. */
    private String working(String name) throws Exception {
        String id = f.user(name, W8.PW, "reader");
        String value = basic(name, issue(id).getPlainKey());
        assertUser(name, id, value);
        return value;
    }

    /**
     * Every malformed value of AC-7, by name. A value a lax decoder could still read names a real user and a key of that
     * user, so it is refused for its form and not for its name.
     */
    private Map<String, String> malformed(String key) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        String good = basic("kim", key);
        out.put("no value", "Basic");
        out.put("not base64", "Basic %%%");
        String slash = working("kim?>?");
        assertTrue(slash, slash.contains("/"));
        out.put("a character of the URL alphabet", slash.replace('/', '_'));
        String plus = working("a~~");
        assertTrue(plus, plus.contains("+"));
        out.put("the other character of the URL alphabet", plus.replace('+', '-'));
        out.put("text after the value", good + " x");
        String padded = working("ki");
        assertTrue(padded, padded.endsWith("="));
        out.put("no padding", padded.replace("=", ""));
        out.put("too much padding", good + "====");
        out.put("only padding", "Basic ====");
        String replaced = f.auth.apiKeys().issue(f.user("k\ufffdm", W8.PW, "reader"), "drive", null, "posts:read")
                .getPlainKey(); // a lax decoder reads the byte as U+FFFD
        out.put("not UTF-8", basicOf(("k\u00efm:" + replaced).getBytes(StandardCharsets.ISO_8859_1)));
        out.put("no colon", basicOf(key.getBytes(StandardCharsets.UTF_8)));
        out.put("empty name", basic("", key));
        out.put("blank name", basic("  ", key));
        out.put("name too long", basic(new String(new char[191]).replace('\0', 'k'), key));
        out.put("empty password", basic("kim", ""));
        out.put("password of another form", basic("kim", "nk_short"));
        out.put("space before the key", basic("kim", " " + key));
        out.put("space after the key", basic("kim", key + " "));
        out.put("NUL after the key", basic("kim", key + "\0"));
        return out;
    }

    // SEC-APIKEY-013 AC-1: name and key authenticate as the owner, whatever the case of the scheme, also with a
    // non-ASCII name; the name is compared (another name with the same key is refused)
    @Test
    public void SEC_APIKEY_013_AC1_nameAndKeyAuthenticate() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        assertUser("kim", kim, basic("kim", key));
        assertUser("lower case", kim, basic("kim", key).replace("Basic", "basic"));
        assertUser("upper case", kim, basic("kim", key).replace("Basic", "BASIC"));
        String korean = f.user("\uae40\ucca0\uc218", W8.PW, "reader");
        String koreanKey = issue(korean).getPlainKey();
        assertUser("korean", korean, basic("\uae40\ucca0\uc218", koreanKey));
        assertRefused("another korean name", send(basic("\uae40\uc601\ud76c", koreanKey)));
        // every length of the padding
        for (String name : new String[] {"a", "ab", "abc"}) {
            String id = f.user(name, W8.PW, "reader");
            assertUser(name, id, basic(name, issue(id).getPlainKey()));
        }
    }

    // SEC-APIKEY-013 AC-2: the value splits at its first colon, and the name is normalised as at login
    @Test
    public void SEC_APIKEY_013_AC2_firstColonAndNormalisedName() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        for (String name : new String[] {"KIM", " kim ", "\uff2b\uff29\uff2d"}) {
            assertUser(name, kim, basic(name, key));
        }
        assertRefused("the second colon belongs to the password", send(basic("kim:x", key)));
        assertRefused("a name that only starts like the owner's", send(basic("kim x", key)));
    }

    // OPS-AUTH-035 AC-7: an owner whose name holds a colon cannot use Basic, and the API-key scheme still serves it
    @Test
    public void OPS_AUTH_035_AC7_ownerWithAColonInTheName() throws Exception {
        start(b -> b);
        String owner = f.user("kim:x", W8.PW, "reader");
        String key = issue(owner).getPlainKey();
        assertRefused("Basic splits at the first colon", send(basic("kim:x", key)));
        ClientResponse byKey = send("ApiKey " + key);
        assertEquals(byKey.text(), 200, byKey.status());
        assertTrue(byKey.text(), byKey.text().startsWith(owner + "|kim:x|"));
    }

    // SEC-APIKEY-013 AC-3: the principal equals that of the key scheme, and a missing key scope is 403 without a
    // challenge; a name mismatch comes first, before any scope is judged
    @Test
    public void SEC_APIKEY_013_AC3_samePrincipalAsTheKeyScheme() throws Exception {
        for (boolean stateless : new boolean[] {false, true}) {
            f.stop();
            f.store.delete(kim == null ? "none" : kim);
            start(b -> b.statelessAccess(stateless));
            IssuedApiKey k = issue(kim);
            ClientResponse byKey = send("ApiKey " + k.getPlainKey());
            ClientResponse byBasic = send(basic("kim", k.getPlainKey()));
            assertEquals(byBasic.text(), 200, byBasic.status());
            assertEquals(byKey.text(), byBasic.text());
            assertTrue(byBasic.text(), byBasic.text().startsWith(kim + "|"));
            // a stateless principal carries no roles until a guard loads them, in the key scheme too
            assertTrue(byBasic.text(), byBasic.text().endsWith("|" + k.getKey().getId() + "|" + !stateless + "|false"));
            ClientResponse scope = f.get("/dav/write", "Authorization", basic("kim", k.getPlainKey()));
            assertEquals(403, scope.status());
            assertEquals("insufficient_scope", W8.code(scope));
            assertNull(scope.header("WWW-Authenticate"));
            assertRefused("wrong name", f.get("/dav/write", "Authorization", basic("lee", k.getPlainKey())));
        }
    }

    // SEC-APIKEY-013 AC-4: a valid key with the name of another user or of no user is refused
    @Test
    public void SEC_APIKEY_013_AC4_theNameMustBeTheOwners() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        String lee = f.user("lee", W8.PW, "reader");
        issue(lee);
        assertUser("the owner", kim, basic("kim", key));
        assertRefused("another user", send(basic("lee", key)));
        assertRefused("nobody", send(basic("nobody", key)));
        assertRefused("the user id is no name", send(basic(kim, key)));
    }

    // SEC-APIKEY-013 AC-5: the account password is refused without a password hash and without a login failure
    @Test
    public void SEC_APIKEY_013_AC5_theAccountPasswordIsNoCredential() throws Exception {
        start(b -> b);
        int hashes = hasher.calls.get();
        ClientResponse r = send(basic("kim", W8.PW));
        assertRefused("account password", r);
        assertEquals(body(send(basic("nobody", issue(kim).getPlainKey()))), body(r));
        assertEquals(hashes, hasher.calls.get());
        assertEquals(failures.counters.toString(), 2, failures.counters.size());
        for (String counter : failures.counters) {
            assertTrue(counter, counter.startsWith("apikey:"));
        }
        assertEquals("login still works", 200, f.post("/auth/login", W8.login("kim", W8.PW)).status());
    }

    // SEC-APIKEY-013 AC-6: expired, revoked and stale keys and a key of a disabled owner are refused, with the same
    // body as a wrong name although their secret matches
    @Test
    public void SEC_APIKEY_013_AC6_deadKeysAreRefused() throws Exception {
        start(b -> b.userCacheTtl(0));
        String wrongName = body(send(basic("lee", issue(kim).getPlainKey())));
        String expiring = f.auth.apiKeys().issue(kim, "soon", f.clock.get() + 1000L, "posts:read").getPlainKey();
        assertUser("not yet expired", kim, basic("kim", expiring));
        f.clock.addAndGet(2000L);
        IssuedApiKey revoked = issue(kim);
        assertUser("not yet revoked", kim, basic("kim", revoked.getPlainKey()));
        keys.deleteById(revoked.getKey().getId());
        String stale = issue(kim).getPlainKey();
        assertUser("not yet stale", kim, basic("kim", stale));
        f.store.bumpTokenVersion(kim);
        String disabled = issue(kim).getPlainKey();
        assertUser("not yet disabled", kim, basic("kim", disabled));
        Map<String, String> dead = new LinkedHashMap<>();
        dead.put("expired", expiring);
        dead.put("revoked", revoked.getPlainKey());
        dead.put("stale", stale);
        for (Map.Entry<String, String> k : dead.entrySet()) {
            ClientResponse r = send(basic("kim", k.getValue()));
            assertRefused(k.getKey(), r);
            assertEquals(k.getKey(), wrongName, body(r));
        }
        f.store.setEnabled(kim, false);
        ClientResponse r = send(basic("kim", disabled));
        assertRefused("disabled owner", r);
        assertEquals(wrongName, body(r));
    }

    // SEC-APIKEY-013 AC-7: every malformed value is refused with the body of a wrong name
    @Test
    public void SEC_APIKEY_013_AC7_malformedValuesAreRefusedAlike() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        assertUser("the key itself works", kim, basic("kim", key));
        String wrongName = body(send(basic("lee", key)));
        assertEquals("a wrong secret", wrongName, body(send(basic("kim", Wave9KeyAuthTest.wrongSecret(key)))));
        for (Map.Entry<String, String> m : malformed(key).entrySet()) {
            ClientResponse r = send(m.getValue());
            assertRefused(m.getKey(), r);
            assertEquals(m.getKey(), wrongName, body(r));
        }
        for (String line : f.logger.lines) {
            assertFalse("no decoded value in the log", line.contains(key));
        }
    }

    // SEC-APIKEY-013 AC-8: each refusal counts once in the counter of the key scheme; over the limit 429 with
    // Retry-After and no lookup, and a success resets nothing
    @Test
    public void SEC_APIKEY_013_AC8_oneCountedFailureEach() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        Map<String, String> bad = malformed(key);
        bad.put("another name", basic("lee", key));
        bad.put("account password", basic("kim", W8.PW));
        bad.put("wrong secret", basic("kim", Wave9KeyAuthTest.wrongSecret(key)));
        for (Map.Entry<String, String> b : bad.entrySet()) {
            failures.counters.clear();
            assertRefused(b.getKey(), send(b.getValue()));
            assertEquals(b.getKey() + " " + failures.counters, 1, failures.counters.size());
            assertTrue(failures.counters.get(0).startsWith("apikey:"));
        }
    }

    // SEC-APIKEY-013 AC-8: the limit is shared with the key scheme and precedes the decoding
    @Test
    public void SEC_APIKEY_013_AC8_theLimitIsSharedWithTheKeyScheme() throws Exception {
        start(b -> b.apiKeyFailureLimit(3, 60_000L));
        String key = issue(kim).getPlainKey();
        assertRefused("1", send(basic("lee", key)));
        assertRefused("2", send("ApiKey " + Wave9KeyAuthTest.wrongSecret(key)));
        assertUser("a success", kim, basic("kim", key));
        assertRefused("3", send("Basic"));
        int lookups = keys.lookups.get();
        for (String header : new String[] {"Basic %%%", "ApiKey abc", basic("lee", key),
            "ApiKey " + Wave9KeyAuthTest.wrongSecret(key)}) {
            ClientResponse r = send(header);
            assertEquals(r.text(), 429, r.status());
            assertEquals("too_many_attempts", W8.code(r));
            assertNotNull(r.header("Retry-After"));
        }
        assertEquals("a malformed value is not looked up", lookups + 2, keys.lookups.get());
        assertUser("a valid pair over the limit", kim, basic("kim", key));
        assertEquals(200, f.get("/dav/a", "Authorization", basic("kim", key), "X-Forwarded-For", "198.51.100.9")
                .status());
    }

    // SEC-APIKEY-013 AC-9: a success records the use of its key, and a refused name records none
    @Test(timeout = 20000)
    public void SEC_APIKEY_013_AC9_useIsRecorded() throws Exception {
        start(b -> b);
        IssuedApiKey refused = issue(kim);
        IssuedApiKey used = issue(kim);
        assertRefused("wrong name", send(basic("lee", refused.getPlainKey())));
        assertUser("used", kim, basic("kim", used.getPlainKey()));
        assertEquals(used.getKey().getId(), keys.used.poll(10, TimeUnit.SECONDS));
    }

    // SEC-APIKEY-013 AC-9: login throttling and lockout of the owner's name do not stop Basic
    @Test
    public void SEC_APIKEY_013_AC9_lockoutDoesNotStopBasic() throws Exception {
        start(b -> b.lockout(Lockout.after(3).forMinutes(15)));
        String key = issue(kim).getPlainKey();
        for (int i = 0; i < 12; i++) {
            f.post("/auth/login", W8.login("kim", "guessing " + i));
        }
        assertEquals(429, f.post("/auth/login", W8.login("kim", W8.PW)).status());
        assertUser("locked out", kim, basic("kim", key));
        assertRefused("still needs the name", send(basic("lee", key)));
    }

    // SEC-APIKEY-013 AC-9: a failing key store is 503 on a protected path, and counts no key failure
    @Test
    public void SEC_APIKEY_013_AC9_storeFailureIs503() throws Exception {
        start(b -> b);
        String key = issue(kim).getPlainKey();
        keys.failLookup = true;
        ClientResponse r = send(basic("kim", key));
        assertEquals(r.text(), 503, r.status());
        assertEquals("SERVICE_UNAVAILABLE", W8.code(r));
        assertTrue(failures.counters.toString(), failures.counters.isEmpty());
        assertRefused("a malformed value needs no store", send("Basic"));
    }

    // SEC-APIKEY-013 AC-10: the decoder names neither java.util.Base64 nor java.nio.file (the animal-sniffer check of
    // the build judges the whole module)
    @Test
    public void SEC_APIKEY_013_AC10_decoderIsApi21() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = BasicPaths.class.getResourceAsStream("BasicCredentials.class")) {
            assertNotNull("the decoder class", in);
            byte[] buffer = new byte[4096];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                out.write(buffer, 0, n);
            }
        }
        String constants = new String(out.toByteArray(), Charset.forName("ISO-8859-1"));
        for (String absent : Arrays.asList("java/util/Base64", "java/nio/file")) {
            assertFalse(absent, constants.contains(absent));
        }
    }

    // SEC-APIKEY-013 AC-11: the key scheme keeps its own message for a malformed, an expired and a stale key, also on a
    // path that accepts Basic, where the Basic answer names none of them
    @Test
    public void SEC_APIKEY_013_AC11_keySchemeKeepsItsMessages() throws Exception {
        start(b -> b.userCacheTtl(0));
        String expiring = f.auth.apiKeys().issue(kim, "soon", f.clock.get() + 1000L, "posts:read").getPlainKey();
        String stale = issue(kim).getPlainKey();
        f.clock.addAndGet(2000L);
        assertMessages("nk_short", "nk_<8-character prefix>_<32-character secret>");
        assertMessages(expiring, "expired");
        f.store.bumpTokenVersion(kim);
        assertMessages(stale, "stale", "issue a new key");
        String token = String.valueOf(f.loginBody("kim", W8.PW).get("accessToken"));
        assertEquals("no API key with id AAAAAAAAAAAAAAAAAAAAAA among your keys",
                deleted("AAAAAAAAAAAAAAAAAAAAAA", token));
        assertEquals("no API key with id aBcd1234; use the id field of the key, not its prefix",
                deleted("aBcd1234", token));
    }

    private void assertMessages(String key, String... named) {
        String own = message(send("ApiKey " + key));
        ClientResponse r = send(basic("kim", key));
        assertRefused(key, r);
        for (String part : named) {
            assertTrue(own, own.contains(part));
            assertFalse(message(r), message(r).contains(part));
        }
    }

    private String deleted(String id, String token) {
        ClientResponse r = f.adapter.send(ClientRequest.of("DELETE", "/auth/me/apikeys/" + id)
                .header("Authorization", "Bearer " + token));
        assertEquals(404, r.status());
        return message(r);
    }

    static String message(ClientResponse r) {
        return String.valueOf(((Map<?, ?>) W8.object(r).get("error")).get("message"));
    }
}
