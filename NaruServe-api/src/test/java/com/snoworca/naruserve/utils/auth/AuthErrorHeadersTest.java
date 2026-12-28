package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.DuplicateUserException;
import com.snoworca.naruserve.utils.auth.user.ForwardingUserStore;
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

    // IR-AUTH-006 AC-3: auth itself refuses before a handler ran, so what an app middleware set for every answer stays
    @Test
    public void IR_AUTH_006_AC3_aRefusalOfAuthKeepsTheHeadersOfAMiddleware() {
        f.attach = (a, app) -> {
            app.use((req, res, next) -> {
                res.header("Content-Language", "ko").type("application/problem+json");
                next.run();
            });
            a.install(app);
        };
        f.start(b -> b.responses((req, res, status, code, text) -> res.json("로그인하세요")));
        ClientResponse none = f.get("/api/x");
        ClientResponse refused = f.get("/api/x", "Authorization", "Bearer broken");
        ClientResponse login = f.post("/auth/login", W8.login("nobody", W8.PW));
        for (ClientResponse r : new ClientResponse[] {none, refused, login}) {
            assertEquals(401, r.status());
            assertEquals("ko", r.header("Content-Language"));
            assertEquals("application/problem+json", r.header("Content-Type"));
        }
    }
}
