package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.utils.auth.apikey.InMemoryApiKeyStore;
import com.snoworca.naruserve.utils.auth.audit.AuditEvent;
import com.snoworca.naruserve.utils.auth.rbac.RolePolicy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;

/** Requests with a method outside the {@link Method} enum behind {@code app.use(auth)} (FR-AUTH-011). */
public class ExtensionMethodAuthTest {

    private static final String[] TOKENS = {"PROPFIND", "MKCOL", "MOVE"};

    private final W8 f = new W8();
    private final AtomicInteger ran = new AtomicInteger();

    @After
    public void stop() {
        f.stop();
    }

    /** Extension-method routes on {@code path}, answering the principal's name or {@code anon}. */
    private void routes(String... paths) {
        f.attach = (auth, app) -> app.use(auth);
        f.routes = w -> {
            for (String path : paths) {
                for (String token : TOKENS) {
                    w.app.method(token, path, (req, res, next) -> {
                        ran.incrementAndGet();
                        AuthPrincipal p = w.auth.userOrNull(req);
                        res.send(p == null ? "anon" : w.auth.user(req).getId());
                    });
                }
            }
        };
    }

    private ClientResponse send(String method, String path, String... headers) {
        ClientRequest r = ClientRequest.of(method, path);
        for (int i = 0; i < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        return f.adapter.send(r);
    }

    private String bearer(String id) throws Exception {
        return "Bearer " + f.auth.accessToken(id, f.stored(id).getTokenVersion(), 900_000L);
    }

    private static void assertError(String what, int status, String code, ClientResponse r) {
        assertEquals(what + ": " + r.text(), status, r.status());
        assertEquals(what, code, W8.code(r));
    }

    // FR-AUTH-011 AC-1: a protected PROPFIND, MKCOL or MOVE route without a credential answers 401 JSON and never runs
    @Test
    public void FR_AUTH_011_AC1_noCredentialIs401() {
        routes("/files");
        f.start(b -> b);
        for (String token : TOKENS) {
            ClientResponse r = send(token, "/files");
            assertError(token, 401, "unauthenticated", r);
            assertTrue(r.header("Content-Type").startsWith("application/json"));
        }
        assertEquals(0, ran.get());
    }

    // FR-AUTH-011 AC-2: a valid Bearer token or API key runs the route with its principal; an expired token is 401
    // invalid_token
    @Test
    public void FR_AUTH_011_AC2_validCredentialsRunTheRoute() throws Exception {
        String owner = f.user("bot", W8.PW, "reader");
        routes("/files");
        f.start(b -> b.apiKeys(new InMemoryApiKeyStore()));
        String key = f.auth.apiKeys().issue(owner, "ci", null, "posts:read").getPlainKey();
        for (String token : TOKENS) {
            for (String credential : new String[] {bearer(owner), "ApiKey " + key}) {
                ClientResponse r = send(token, "/files", "Authorization", credential);
                assertEquals(token + ": " + r.text(), 200, r.status());
                assertEquals(owner, r.text());
            }
            assertError(token, 401, "invalid_token",
                    send(token, "/files", "Authorization", "Bearer " + f.expiredAccess(owner)));
        }
        assertEquals(2 * TOKENS.length, ran.get());
    }

    // FR-AUTH-011 AC-3: auth.require on a PROPFIND route answers 403 insufficient_scope without the scope, runs with it
    @Test
    public void FR_AUTH_011_AC3_scopeGuard() throws Exception {
        String with = f.user("with", W8.PW, "files");
        String without = f.user("without", W8.PW, "reader");
        f.attach = (auth, app) -> app.use(auth);
        f.routes = w -> w.app.method("PROPFIND", "/files", w.auth.require("files:read"),
                (req, res, next) -> res.send("listed"));
        f.start(b -> b.roles(RolePolicy.builder().role("files", "files:read").role("reader", "posts:read").build()));
        assertError("without", 403, "insufficient_scope", send("PROPFIND", "/files", "Authorization", bearer(without)));
        assertEquals("listed", send("PROPFIND", "/files", "Authorization", bearer(with)).text());
    }

    // FR-AUTH-011 AC-4: .permitPrefix opens every token below it; .permit of a path or of one method opens no
    // extension method
    @Test
    public void FR_AUTH_011_AC4_permitRules() {
        routes("/pub/a", "/x", "/y");
        f.start(b -> b.permitPrefix("/pub").permit("/x").permit(Method.POST, "/x").permit("/y"));
        assertEquals("anon", send("PROPFIND", "/pub/a").text());
        assertError("/x", 401, "unauthenticated", send("PROPFIND", "/x"));
        assertError("/y", 401, "unauthenticated", send("PROPFIND", "/y"));
    }

    // FR-AUTH-011 AC-4: outside .protectOnly a PROPFIND runs without a credential, inside it does not
    @Test
    public void FR_AUTH_011_AC4_protectOnly() {
        routes("/files", "/api/files");
        f.start(b -> b.protectOnly("/api"));
        assertEquals("anon", send("PROPFIND", "/files").text());
        assertError("inside", 401, "unauthenticated", send("PROPFIND", "/api/files"));
    }

    // FR-AUTH-011 AC-5: PROPFIND on /auth/login is 401 without a credential and 405 with Allow: POST with one
    @Test
    public void FR_AUTH_011_AC5_authMount() throws Exception {
        String id = f.user("bot", W8.PW, "reader");
        routes();
        f.start(b -> b);
        assertError("anonymous", 401, "unauthenticated", send("PROPFIND", "/auth/login"));
        ClientResponse r = send("PROPFIND", "/auth/login", "Authorization", bearer(id));
        assertError("bearer", 405, "METHOD_NOT_ALLOWED", r);
        assertTrue(r.header("Allow"), r.header("Allow").contains("POST"));
        ClientResponse missing = send("PROPFIND", "/auth/nothing", "Authorization", bearer(id));
        assertError("no endpoint", 404, "NOT_FOUND", missing);
        assertTrue(missing.text(), missing.text().contains("PROPFIND /auth/nothing"));
    }

    // FR-AUTH-011 AC-6: the insecure_transport warnings name the token
    @Test
    public void FR_AUTH_011_AC6_transportWarningsNameTheToken() {
        routes("/files");
        f.start("203.0.113.9", false, b -> b);
        assertError("remote", 403, "insecure_transport",
                send("PROPFIND", "/files", "X-Forwarded-For", "198.51.100.7"));
        assertLogged("WARN .*PROPFIND /files came through a proxy.*");
        assertLogged("WARN .*PROPFIND /files was refused with 403 insecure_transport.*");
    }

    // FR-AUTH-011 AC-6: the errors of a route behind auth, of an auth route and the audit event name the token
    @Test
    public void FR_AUTH_011_AC6_errorsAndAuditNameTheToken() throws Exception {
        List<AuditEvent> audit = new CopyOnWriteArrayList<>();
        String id = f.user("bot", W8.PW, "reader");
        f.attach = (auth, app) -> app.use(auth);
        f.routes = w -> {
            w.app.method("PROPFIND", "/pub/state", (req, res, next) -> res.send(w.auth.user(req).getId()));
            w.app.method("PROPFIND", "/pub/down", (req, res, next) -> {
                throw new AuthUnavailableException("the store is down");
            });
            w.auth.routes().method("PROPFIND", "/conflict", (req, res, next) -> {
                throw new AuthUnavailableException("security_write_conflict", "not applied", null);
            });
            w.auth.routes().method("MKCOL", "/io", (req, res, next) -> {
                throw new java.io.IOException("disk");
            });
            w.auth.routes().method("MOVE", "/bug", (req, res, next) -> {
                throw new IllegalStateException("bug");
            });
        };
        f.start(b -> b.permitPrefix("/pub").audit(audit::add));
        String bearer = bearer(id);
        assertError("state", 500, "INTERNAL_ERROR", send("PROPFIND", "/pub/state"));
        assertLogged("ERROR .*found no principal for PROPFIND /pub/state.*");
        assertEquals(503, send("PROPFIND", "/pub/down").status());
        assertLogged("ERROR .*PROPFIND /pub/down is unavailable.*");
        assertEquals(503, send("PROPFIND", "/auth/conflict", "Authorization", bearer).status());
        AuditEvent conflict = null;
        for (AuditEvent e : audit) {
            conflict = AuditEvent.SECURITY_WRITE_CONFLICT.equals(e.getType()) ? e : conflict;
        }
        assertNotNull(audit.toString(), conflict);
        assertTrue(conflict.toString(), conflict.toString().contains("PROPFIND "));
        assertEquals(503, send("MKCOL", "/auth/io", "Authorization", bearer).status());
        assertLogged("ERROR .*a store failed in MKCOL .*");
        assertEquals(500, send("MOVE", "/auth/bug", "Authorization", bearer).status());
        assertLogged("ERROR .*MOVE /auth/bug failed; answering 500.*");
    }

    // FR-AUTH-011 AC-6: the 500 of an auth that was never installed names the token
    @Test
    public void FR_AUTH_011_AC6_notInstalledNamesTheToken() {
        f.attach = (auth, app) -> app.use("", auth);
        f.start(b -> b);
        assertError("not installed", 500, "INTERNAL_ERROR", send("PROPFIND", "/files"));
        assertLogged("ERROR .*PROPFIND /files reached auth, but auth was never installed.*");
    }

    // FR-AUTH-011 AC-6: enum methods keep their 0.12.0 answers beside an extension route: GET and HEAD of .permit run,
    // POST is told which methods the permit opens, and OPTIONS stays protected
    @Test
    public void FR_AUTH_011_AC6_enumMethodsAreUnchanged() {
        routes("/x");
        f.routes = f.routes.andThen(w -> w.app.get("/x", (req, res) -> res.send("got")));
        f.start(b -> b.permit("/x"));
        assertEquals("got", send("GET", "/x").text());
        assertEquals(200, send("HEAD", "/x").status());
        for (String m : new String[] {"POST", "PUT", "PATCH", "DELETE", "OPTIONS", "PROPFIND"}) {
            ClientResponse r = send(m, "/x");
            assertError(m, 401, "unauthenticated", r);
            assertTrue(m + ": " + r.text(), r.text().contains("makes only GET and HEAD of exactly /x public"));
        }
        assertFalse(f.logger.lines.toString(), f.logger.lines.toString().contains("extended HTTP method"));
    }

    private void assertLogged(String regex) {
        assertFalse(regex + " in " + f.logger.lines,
                RecordingLogger.matching(f.logger.lines, "(?s)" + regex).isEmpty());
    }
}
