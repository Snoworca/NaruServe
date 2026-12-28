package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.apikey.StoredApiKey;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.DuplicateUserException;
import com.snoworca.naruserve.utils.auth.user.ForwardingUserStore;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;

/** The headers of an exception, and those of the app, on the JSON error answers of auth. */
public class AuthErrorHeadersTest {
    private final W8 f = new W8();
    /** The user store of the app: a database whose unique key refuses the name bob. */
    private final AdminFixture admin = new AdminFixture(base -> new ForwardingUserStore(base) {
        private void unique(AuthUser user) {
            if (user.getUsername().equals("bob")) {
                throw (DuplicateUserException) new DuplicateUserException("bob").withHeader("X-Reason", "race");
            }
        }

        @Override
        public AuthUser update(AuthUser user) throws Exception {
            unique(user);
            return super.update(user);
        }

        @Override
        public AuthUser create(AuthUser user) throws Exception {
            unique(user);
            return super.create(user);
        }

        @Override
        public boolean setEnabled(String id, boolean enabled) {
            throw unreachable();
        }
    });

    @After
    public void stop() {
        f.stop();
        admin.stop();
    }

    // IR-AUTH-006 AC-3
    @Test
    public void IR_AUTH_006_AC3_createKeepsTheHeadersOfTheStoresDuplicate() throws Exception {
        admin.start();
        ClientResponse r = admin.call("POST", "/auth/admin/users", admin.user("root", "admin"),
                "{\"username\":\"bob\",\"password\":\"long-password-1\"}");
        assertEquals(r.text(), 409, r.status());
        assertEquals("duplicate_user", AuthTestSupport.code(r));
        assertEquals(r.text(), "race", r.header("X-Reason"));
    }

    // IR-AUTH-006 AC-3
    @Test
    public void IR_AUTH_006_AC3_renameKeepsTheHeadersOfTheStoresDuplicate() throws Exception {
        admin.start();
        String root = admin.user("root", "admin");
        ClientResponse r = admin.call("PATCH", "/auth/admin/users/" + admin.user("kim"), root,
                "{\"username\":\"bob\"}");
        assertEquals(r.text(), 409, r.status());
        assertEquals("duplicate_user", AuthTestSupport.code(r));
        assertEquals(r.text(), "race", r.header("X-Reason"));
    }

    // IR-AUTH-006 AC-1: one rule for every error answer of auth, whoever refuses and whatever set the headers before
    @Test
    public void IR_AUTH_006_AC1_everyErrorAnswerFollowsTheSameRule() throws Exception {
        f.attach = (a, app) -> {
            app.use((req, res, next) -> {
                res.header("Content-Language", "ko").header("Content-Encoding", "gzip").type("text/csv");
                next.run();
            });
            a.install(app);
        };
        f.start(b -> b.responses((req, res, status, code, text) -> res.json("로그인하세요")));
        f.user("kim", W8.PW, "reader");
        String token = "Bearer " + f.loginBody("kim", W8.PW).get("accessToken");
        Map<String, ClientResponse> answers = new LinkedHashMap<>();
        answers.put("no credential", f.get("/api/x"));
        answers.put("refused credential", f.get("/api/x", "Authorization", "Bearer broken"));
        answers.put("wrong login", f.post("/auth/login", W8.login("nobody", W8.PW)));
        answers.put("refresh without a token", f.post("/auth/refresh", "{}"));
        answers.put("refresh with a broken token", f.post("/auth/refresh", "{\"refreshToken\":\"broken\"}"));
        answers.put("wrong current password", f.post("/auth/password",
                "{\"currentPassword\":\"wrong-password-1\",\"newPassword\":\"long-password-2\"}",
                "Authorization", token));
        answers.put("bad body", f.post("/auth/login", "{"));
        for (Map.Entry<String, ClientResponse> answer : answers.entrySet()) {
            String name = answer.getKey();
            ClientResponse r = answer.getValue();
            assertEquals(name, name.equals("bad body") ? 400 : 401, r.status());
            assertEquals(name, "ko", r.header("Content-Language"));
            assertNull(name, r.header("Content-Encoding"));
            assertTrue(name + ": " + r.header("Content-Type"), r.header("Content-Type").startsWith("application/json"));
        }
    }

    // IR-AUTH-006 AC-1: the default body that replaces a failing AuthResponses is not labelled with its headers
    @Test
    public void IR_AUTH_006_AC1_theFallbackBodyDropsTheBodyHeadersOfTheFailedAuthResponses() {
        f.start(b -> b.responses((req, res, status, code, text) -> {
            res.type("application/xml").header("Content-Encoding", "gzip").header("X-App", "kept");
            throw new IOException("compressing failed");
        }));
        ClientResponse r = f.get("/api/x");
        assertEquals(401, r.status());
        assertEquals("unauthenticated", W8.code(r));
        assertNull(r.header("Content-Encoding"));
        assertEquals("application/json; charset=utf-8", r.header("Content-Type"));
        assertEquals("kept", r.header("X-App"));
        assertEquals("Bearer", r.header("WWW-Authenticate"));
    }

    // IR-AUTH-006 AC-1, AC-2: the default body after a failing AuthResponses still has the headers of the exception
    @Test
    public void IR_AUTH_006_AC1_theFallbackBodyKeepsTheHeadersOfTheException() {
        f.routes = w -> {
            w.app.get("/range", (req, res) -> {
                throw new HttpException(416).withHeader("Content-Range", "bytes */9").withHeader("X-Reason", "range");
            });
            w.app.get("/denied", (req, res) -> {
                throw new HttpException(401).withHeader("WWW-Authenticate", "Custom").withHeader("X-Reason", "denied");
            });
        };
        f.start(b -> b.permit("/range").permit("/denied").responses((req, res, status, code, text) -> {
            res.header("Content-Range", "bytes 0-1/2").header("X-Reason", "custom");
            throw new IOException("the template is missing");
        }));
        ClientResponse range = f.get("/range");
        assertEquals(416, range.status());
        assertEquals("bytes */9", range.header("Content-Range"));
        assertEquals("range", range.header("X-Reason"));
        ClientResponse denied = f.get("/denied");
        assertEquals(401, denied.status());
        assertEquals("Bearer", denied.header("WWW-Authenticate"));
        assertEquals("denied", denied.header("X-Reason"));
        assertNull(denied.header("Content-Range"));
    }

    // IR-AUTH-006 AC-6: a store failure hidden behind the 503 of auth shows neither its message nor its headers
    @Test
    public void IR_AUTH_006_AC6_aHiddenStoreFailureSendsNoHeaders() throws Exception {
        AtomicBoolean down = new AtomicBoolean();
        f.users = new ForwardingUserStore(f.store) {
            private void check() {
                if (down.get()) {
                    throw unreachable();
                }
            }

            @Override
            public AuthUser findById(String id) throws Exception {
                check();
                return super.findById(id);
            }

            @Override
            public AuthUser findByUsername(String name) throws Exception {
                check();
                return super.findByUsername(name);
            }
        };
        f.start(b -> b.userCacheTtl(0).apiKeys(new AdminFixture.ListKeys() {
            @Override
            public StoredApiKey findByPrefix(String prefix) {
                throw unreachable();
            }
        }));
        f.user("kim", W8.PW, "reader");
        String token = "Bearer " + f.loginBody("kim", W8.PW).get("accessToken");
        assertEquals(200, f.get("/api/x", "Authorization", token).status());
        down.set(true);
        assertHidden("middleware", f.get("/api/x", "Authorization", token));
        assertHidden("API key", f.get("/api/x", "Authorization", "ApiKey nk_abcdefgh_abcdefghijklmnopqrstuvwxyz012345"));
        assertHidden("login", f.post("/auth/login", W8.login("kim", W8.PW)));
    }

    // IR-AUTH-006 AC-6: the step after the password of PATCH fails, which auth answers with its own 503
    @Test
    public void IR_AUTH_006_AC6_aFailureAfterThePasswordStepSendsNoHeaders() throws Exception {
        admin.start();
        ClientResponse r = admin.call("PATCH", "/auth/admin/users/" + admin.user("kim"), admin.user("root", "admin"),
                "{\"password\":\"long-password-2\",\"enabled\":false}");
        assertHidden("PATCH", r);
        assertTrue(r.text(), r.text().contains("\"applied\":[\"password\"]"));
    }

    private static HttpException unreachable() {
        return new HttpException(502, "db-7.internal is down").withHeader("X-Backend", "db-7.internal");
    }

    private static void assertHidden(String name, ClientResponse r) {
        assertEquals(name + r.text(), 503, r.status());
        assertNull(name, r.header("X-Backend"));
        assertFalse(name + r.text(), r.text().contains("db-7"));
    }
}
