package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.BodyTooLargeException;
import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestApp;
import com.snoworca.naruserve.utils.auth.spi.AuthResponses;
import com.snoworca.naruserve.utils.auth.user.AuthUser;
import com.snoworca.naruserve.utils.auth.user.DuplicateUserException;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The five items the user approved with guide changes after the twentieth junior study (OPS-AUTH-033). */
public class JuniorFinalItemsTest {

    @Rule
    public final TemporaryFolder files = new TemporaryFolder();
    private final List<W8> fixtures = new ArrayList<>();
    private final List<AdminFixture> admins = new ArrayList<>();

    @After
    public void stop() {
        for (W8 f : fixtures) {
            f.stop();
        }
        AdminFixture.stopAll(admins);
    }

    private W8 fixture() {
        W8 f = new W8();
        fixtures.add(f);
        return f;
    }

    private static String message(ClientResponse r) {
        return String.valueOf(((Map<?, ?>) W8.object(r).get("error")).get("message"));
    }

    private static String token(W8 f) throws Exception {
        f.user("bob", W8.PW, "reader");
        return String.valueOf(f.loginBody("bob", W8.PW).get("accessToken"));
    }

    private static void appRoutes(W8 w) {
        w.app.get("/boom", (req, res) -> {
            throw new IllegalStateException("db password=hunter2 failed");
        });
        w.app.get("/page", (req, res) -> res.send(String.valueOf(req.queryInt("page", 1))));
    }

    // OPS-AUTH-033 AC-1: in PROD auth's error layer answers any other exception as JSON without a stack trace
    @Test
    public void OPS_AUTH_033_AC1_prodAnswersAppExceptionsAsJson() {
        for (boolean appended : new boolean[] {false, true}) {
            W8 f = fixture();
            f.routes = JuniorFinalItemsTest::appRoutes;
            if (appended) {
                f.errors = null; // no app.onError: auth appends its error layer at start
            }
            f.start(b -> b.permit("/boom").permit("/page"));
            ClientResponse boom = f.get("/boom");
            assertEquals(boom.text(), 500, boom.status());
            assertTrue(boom.header("Content-Type"), boom.header("Content-Type").startsWith("application/json"));
            assertEquals("INTERNAL_ERROR", W8.code(boom));
            assertFalse(boom.text(), boom.text().contains("hunter2") || boom.text().contains("at com."));
            ClientResponse page = f.get("/page?page=abc");
            assertEquals(page.text(), 400, page.status());
            assertEquals("page must be a 32-bit integer", message(page));
        }
    }

    // FR-APP-027 AC-1 AC-3: in PROD auth's last error layer answers an unwrapped overrun 413 PAYLOAD_TOO_LARGE unlogged,
    // with the same message as HttpException(413) there, and a wrapped one stays a logged 500 INTERNAL_ERROR
    @Test
    public void FR_APP_027_AC1_AC3_prodAnswersAnUnwrappedOverrun413AndAWrappedOne500() {
        for (boolean appended : new boolean[] {false, true}) {
            W8 f = fixture();
            f.routes = w -> {
                w.app.get("/overrun", (req, res) -> {
                    throw new BodyTooLargeException(10);
                });
                w.app.get("/wrapped", (req, res) -> {
                    throw new RuntimeException(new BodyTooLargeException(10));
                });
                w.app.get("/http413", (req, res) -> {
                    throw new HttpException(413);
                });
            };
            if (appended) {
                f.errors = null; // no app.onError: auth appends its error layer at start
            }
            f.start(b -> b.permit("/overrun").permit("/wrapped").permit("/http413"));
            int before = f.logger.count("ERROR");
            ClientResponse overrun = f.get("/overrun");
            assertEquals(overrun.text(), 413, overrun.status());
            assertEquals("PAYLOAD_TOO_LARGE", W8.code(overrun));
            ClientResponse http413 = f.get("/http413");
            assertEquals(http413.text(), 413, http413.status());
            assertEquals(message(http413), message(overrun));
            assertEquals(before, f.logger.count("ERROR"));
            ClientResponse wrapped = f.get("/wrapped");
            assertEquals(wrapped.text(), 500, wrapped.status());
            assertEquals("INTERNAL_ERROR", W8.code(wrapped));
            assertEquals(before + 1, f.logger.count("ERROR"));
        }
    }

    // FR-APP-027 AC-1 AC-3: on an auth.routes() handler an unwrapped overrun is 413 PAYLOAD_TOO_LARGE unlogged, as on an
    // app route and as HttpException(413) on the auth router, not a 503 store failure; a plain IOException there stays the
    // logged 503 store failure and a wrapped overrun stays a logged 500 INTERNAL_ERROR
    @Test
    public void FR_APP_027_AC1_AC3_authRouterAnswersAnUnwrappedOverrun413() {
        W8 f = fixture();
        f.routes = w -> {
            w.auth.routes().get("/ops/overrun", (req, res) -> {
                throw new BodyTooLargeException(10);
            });
            w.auth.routes().get("/ops/http413", (req, res) -> {
                throw new HttpException(413);
            });
            w.auth.routes().get("/ops/io", (req, res) -> {
                throw new java.io.IOException("disk gone");
            });
            w.auth.routes().get("/ops/wrapped", (req, res) -> {
                throw new RuntimeException(new BodyTooLargeException(10));
            });
        };
        f.start(b -> b.permitPrefix("/auth/ops"));
        int before = f.logger.count("ERROR");
        ClientResponse overrun = f.get("/auth/ops/overrun");
        assertEquals(overrun.text(), 413, overrun.status());
        assertEquals("PAYLOAD_TOO_LARGE", W8.code(overrun));
        ClientResponse http413 = f.get("/auth/ops/http413");
        assertEquals(http413.text(), 413, http413.status());
        assertEquals(message(http413), message(overrun));
        assertEquals(f.logger.lines.toString(), before, f.logger.count("ERROR"));
        ClientResponse io = f.get("/auth/ops/io");
        assertEquals(io.text(), 503, io.status());
        assertEquals("SERVICE_UNAVAILABLE", W8.code(io));
        assertTrue(f.logger.lines.toString(), f.logger.lines.toString().contains("auth: a store failed in GET /ops/io"));
        int afterIo = f.logger.count("ERROR");
        ClientResponse wrapped = f.get("/auth/ops/wrapped");
        assertEquals(wrapped.text(), 500, wrapped.status());
        assertEquals("INTERNAL_ERROR", W8.code(wrapped));
        assertTrue(f.logger.lines.toString(), f.logger.count("ERROR") > afterIo);
        assertFalse(f.logger.lines.toString(), f.logger.lines.toString().contains("a store failed in GET /ops/wrapped"));
    }

    // OPS-AUTH-033 AC-1: DEV keeps Core's page, whose stack trace helps while developing
    @Test
    public void OPS_AUTH_033_AC1_devKeepsCorePage() {
        W8 f = fixture();
        f.routes = JuniorFinalItemsTest::appRoutes;
        f.start(b -> b.mode(AuthMode.DEV).permit("/boom"));
        ClientResponse boom = f.get("/boom");
        assertEquals(500, boom.status());
        assertTrue(boom.header("Content-Type"), boom.header("Content-Type").startsWith("text/html"));
    }

    // OPS-AUTH-033 AC-2: a wrong method on an auth endpoint with a token is JSON 405 with Allow
    @Test
    public void OPS_AUTH_033_AC2_wrongMethodIs405() throws Exception {
        W8 f = fixture();
        f.start(b -> b);
        String t = token(f);
        ClientResponse r = f.get("/auth/logout", "Authorization", "Bearer " + t);
        assertEquals(r.text(), 405, r.status());
        assertEquals("METHOD_NOT_ALLOWED", W8.code(r));
        assertEquals("POST", r.header("Allow"));
        assertEquals("this endpoint takes POST /auth/logout", message(r));
    }

    // OPS-AUTH-033 AC-2: an admin endpoint with a parameter names its pattern and methods
    @Test
    public void OPS_AUTH_033_AC2_adminWrongMethodNamesPattern() throws Exception {
        AdminFixture a = new AdminFixture();
        admins.add(a);
        a.start();
        String root = a.user("root", "admin");
        String bob = a.user("bob");
        ClientResponse r = a.call("PUT", "/auth/admin/users/" + bob, root, "{}");
        assertEquals(r.text(), 405, r.status());
        assertTrue(r.header("Allow"), r.header("Allow").contains("PATCH"));
        assertTrue(message(r), message(r).startsWith("this endpoint takes ") && message(r).endsWith(" /auth/admin/users/:id"));
        ClientResponse roles = a.call("PUT", "/auth/admin/groups/eng/roles", root, "{}");
        assertEquals(roles.text(), 404, roles.status());
        assertTrue(message(roles), message(roles).contains("grantRole"));
    }

    // OPS-AUTH-033 AC-2: an unknown path under the mount is JSON 404; key routes with keys off say so
    @Test
    public void OPS_AUTH_033_AC2_unknownPathIsJson404() throws Exception {
        W8 f = fixture();
        f.start(b -> b);
        String t = token(f);
        ClientResponse r = f.get("/auth/nothing", "Authorization", "Bearer " + t);
        assertEquals(r.text(), 404, r.status());
        assertEquals("NOT_FOUND", W8.code(r));
        assertEquals("no auth endpoint serves GET /auth/nothing", message(r));
        ClientResponse keys = f.adapter.send(ClientRequest.json("POST", "/auth/me/apikeys", "{}")
                .header("Authorization", "Bearer " + t));
        assertEquals(keys.text(), 404, keys.status());
        assertTrue(message(keys), message(keys).contains("API keys are off") && message(keys).contains(".apiKeys("));
    }

    // OPS-AUTH-033 AC-3: PATCH /auth/me refuses a field outside attributes
    @Test
    public void OPS_AUTH_033_AC3_patchMeRefusesUnknownFields() throws Exception {
        W8 f = fixture();
        f.start(b -> b.allowedAttributes("displayName"));
        String t = token(f);
        ClientResponse r = f.adapter.send(ClientRequest.json("PATCH", "/auth/me", "{\"displayName\":\"Al\"}")
                .header("Authorization", "Bearer " + t));
        assertEquals(r.text(), 400, r.status());
        assertTrue(message(r), message(r).startsWith("unknown field displayName; PATCH /auth/me reads only {\"attributes\":"));
        ClientResponse pw = f.adapter.send(ClientRequest.json("PATCH", "/auth/me", "{\"password\":\"new-password-99\"}")
                .header("Authorization", "Bearer " + t));
        assertEquals(400, pw.status());
        assertTrue(message(pw), message(pw).contains("POST /auth/password"));
        ClientResponse ok = f.adapter.send(ClientRequest.json("PATCH", "/auth/me", "{\"attributes\":{\"displayName\":\"Al\"}}")
                .header("Authorization", "Bearer " + t));
        assertEquals(ok.text(), 200, ok.status());
    }

    // OPS-AUTH-033 AC-4: app.use("/", auth) installs auth like app.use(auth); app.use("", auth) stays plain middleware
    @Test
    public void OPS_AUTH_033_AC4_slashUseInstalls() {
        RecordingLogger log = new RecordingLogger();
        Auth auth = Auth.builder(AuthTestSupport.SECRET).logger(log).build();
        TestApp t = TestApp.create();
        t.app().use("/", auth);
        t.app().get("/me", auth.authenticated(), (req, res) -> res.send("me"));
        t.start();
        assertEquals(401, t.send("GET", "/me").status());
        ClientResponse login = t.send("POST", "/auth/login");
        assertTrue(login.text(), login.status() == 415 || login.status() == 400);
        assertTrue(log.lines.toString(), RecordingLogger.matching(log.lines, "(?s)ERROR .*never installed.*").isEmpty());
    }

    // OPS-AUTH-033 AC-1: the final layer comes after the app's error layers: an app handler answers first, and an error
    // middleware that passes the exception on still ends in the JSON answer
    @Test
    public void OPS_AUTH_033_AC1_appErrorLayersAnswerFirst() {
        W8 own = fixture();
        own.errors = null;
        own.routes = w -> {
            appRoutes(w);
            w.app.onError((err, req, res) -> res.status(418).send("mine"));
        };
        own.start(b -> b.permit("/boom"));
        ClientResponse mine = own.get("/boom");
        assertEquals(mine.text(), 418, mine.status());
        assertEquals("mine", mine.text());

        java.util.concurrent.atomic.AtomicInteger seen = new java.util.concurrent.atomic.AtomicInteger();
        W8 passing = fixture();
        passing.errors = null;
        passing.routes = w -> {
            appRoutes(w);
            w.app.use((com.snoworca.naruserve.ErrorMiddleware) (err, req, res, next) -> {
                seen.incrementAndGet();
                next.error(err);
            });
        };
        passing.start(b -> b.permit("/boom"));
        ClientResponse boom = passing.get("/boom");
        assertEquals(1, seen.get());
        assertEquals(boom.text(), 500, boom.status());
        assertEquals("INTERNAL_ERROR", W8.code(boom));
        assertFalse(boom.text(), boom.text().contains("IllegalStateException"));
    }

    // OPS-AUTH-033 AC-1: a Core HttpException keeps its status; below 500 its message, from 500 no message
    @Test
    public void OPS_AUTH_033_AC1_httpExceptionKeepsStatusAndHidesMessageFrom500() {
        W8 f = fixture();
        f.errors = null;
        f.routes = w -> {
            w.app.get("/teapot", (req, res) -> {
                throw new HttpException(418, "short and stout");
            });
            w.app.get("/down", (req, res) -> {
                throw new HttpException(503, "db password=hunter2 failed");
            });
        };
        f.start(b -> b.permit("/teapot").permit("/down"));
        ClientResponse teapot = f.get("/teapot");
        assertEquals(teapot.text(), 418, teapot.status());
        assertTrue(teapot.header("Content-Type"), teapot.header("Content-Type").startsWith("application/json"));
        assertEquals("short and stout", message(teapot));
        ClientResponse down = f.get("/down");
        assertEquals(down.text(), 503, down.status());
        assertTrue(down.header("Content-Type"), down.header("Content-Type").startsWith("application/json"));
        assertFalse(down.text(), down.text().contains("hunter2"));
    }

    // OPS-AUTH-033 AC-2: OPTIONS passes the final layer on: neither its 405 nor its 404 answers it
    @Test
    public void OPS_AUTH_033_AC2_optionsPassesOn() throws Exception {
        W8 f = fixture();
        f.start(b -> b);
        String t = token(f);
        for (String path : new String[] {"/auth/logout", "/auth/nothing"}) {
            ClientResponse r = f.adapter.send(ClientRequest.of("OPTIONS", path).header("Authorization", "Bearer " + t));
            assertFalse(r.text(), r.text().contains("this endpoint takes") || r.text().contains("no auth endpoint serves"));
        }
    }

    // OPS-AUTH-033 AC-3: username points at A4 and auth.users().rename, and a refused body changes nothing
    @Test
    public void OPS_AUTH_033_AC3_patchMeNamesRenameAndChangesNothing() throws Exception {
        W8 f = fixture();
        f.start(b -> b.allowedAttributes("displayName"));
        String t = token(f);
        String id = f.store.findByUsername("bob").getId();
        ClientResponse name = f.adapter.send(ClientRequest.json("PATCH", "/auth/me", "{\"username\":\"robert\"}")
                .header("Authorization", "Bearer " + t));
        assertEquals(name.text(), 400, name.status());
        assertTrue(message(name), message(name).contains("admin A4") && message(name).contains("auth.users().rename"));
        ClientResponse mixed = f.adapter.send(ClientRequest.json("PATCH", "/auth/me",
                "{\"attributes\":{\"displayName\":\"Al\"},\"nick\":\"x\"}").header("Authorization", "Bearer " + t));
        assertEquals(mixed.text(), 400, mixed.status());
        assertEquals("bob", f.stored(id).getUsername());
        assertTrue(f.stored(id).getAttributes().toString(), f.stored(id).getAttributes().isEmpty());
    }

    // FR-STATIC-012 AC-5: the 412 of a file, a source and a static file carries the validators of the 200 in PROD too
    @Test
    public void FR_STATIC_012_AC5_theProd412CarriesTheValidatorsOfThe200() throws Exception {
        Files.write(files.newFile("a.txt").toPath(), new byte[10]);
        W8 f = fixture();
        f.errors = null;
        f.routes = w -> {
            w.app.get("/pub/file", (req, res) -> res.file(new File(files.getRoot(), "a.txt")));
            w.app.get("/pub/source", (req, res) -> res.file(new ClosingSource(9), "text/plain"));
            w.app.staticFiles("/pub/static", files.getRoot());
            w.auth.routes().get("/pub/file", (req, res) -> res.file(new File(files.getRoot(), "a.txt")));
        };
        f.start(b -> b.permitPrefix("/pub").permitPrefix("/auth/pub"));
        for (String path : new String[] {"/pub/file", "/pub/source", "/pub/static/a.txt", "/auth/pub/file"}) {
            ClientResponse ok = f.get(path);
            assertEquals(path, 200, ok.status());
            ClientResponse failed = f.get(path, "If-Match", "\"other\"");
            assertEquals(path, 412, failed.status());
            assertEquals("HTTP_412", W8.code(failed));
            assertJsonBody(failed);
            for (String name : new String[] {"ETag", "Last-Modified"}) {
                assertNotNull(path + " " + name, ok.header(name));
                assertEquals(path, values(ok, name), values(failed, name));
            }
        }
    }

    // IR-AUTH-006 AC-1, IR-AUTH-006 AC-2: the headers of an HttpException are sent as in Core's own answer: each replaces what the
    // response had under that name, repeated ones all stay, and the body keeps its own framing and type
    @Test
    public void IR_AUTH_006_AC1_httpExceptionKeepsItsHeaders() {
        for (AuthResponses custom : new AuthResponses[] {null,
            (req, res, status, code, text) -> res.json(Collections.singletonMap("err", code))}) {
            W8 f = fixture();
            f.errors = null;
            f.routes = w -> {
                w.app.get("/down", (req, res) -> {
                    res.header("Retry-After", "99").append("Retry-After", "98").header("X-App", "kept");
                    throw new HttpException(503, "db password=hunter2 failed").withHeader("retry-after", "7")
                            .withHeader("Link", "</a>").withHeader("Link", "</b>")
                            .withHeader("Content-Type", "text/html").withHeader("Content-Length", "1");
                });
                w.app.get("/odd", (req, res) -> {
                    throw new HttpException(400, "hunter2") {
                        @Override
                        public int status() {
                            return 200;
                        }
                    }.withHeader("Allow", "GET");
                });
                w.app.get("/secret", (req, res) -> {
                    throw new HttpException(401).withHeader("WWW-Authenticate", "Digest realm=\"x\"");
                });
            };
            f.start(b -> (custom == null ? b : b.responses(custom)).permit("/down").permit("/odd").permit("/secret"));
            ClientResponse down = f.get("/down");
            assertEquals(down.text(), 503, down.status());
            assertEquals(Collections.singletonList("7"), values(down, "Retry-After"));
            assertEquals(Arrays.asList("</a>", "</b>"), values(down, "Link"));
            assertEquals("kept", down.header("X-App"));
            assertJsonBody(down);
            ClientResponse odd = f.get("/odd");
            assertEquals(odd.text(), 500, odd.status());
            assertEquals("GET", odd.header("Allow"));
            assertJsonBody(odd);
            List<String> challenges = values(f.get("/secret"), "WWW-Authenticate"); // IR-FLOW-001: auth's own challenge
            assertEquals(Collections.singletonList("Bearer"), challenges);
        }
    }

    // IR-AUTH-006 AC-2, FR-DX-010: as in Core's own answer, an exception cannot replace what app.cors decided
    @Test
    public void IR_AUTH_006_AC2_exceptionHeadersKeepTheCorsDecision() {
        W8 f = fixture();
        f.errors = null;
        f.attach = (a, app) -> {
            app.cors(c -> c.allowedOrigins(W8.SAME));
            a.install(app);
        };
        f.routes = w -> w.app.get("/cors", (req, res) -> {
            throw new HttpException(409).withHeader("Access-Control-Allow-Origin", "*").withHeader("Vary", "Accept")
                    .withHeader("X-Reason", "busy");
        });
        f.start(b -> b.permit("/cors"));
        ClientResponse r = f.get("/cors", "Origin", W8.SAME);
        assertEquals(r.text(), 409, r.status());
        assertEquals("busy", r.header("X-Reason"));
        assertEquals(Collections.singletonList(W8.SAME), values(r, "Access-Control-Allow-Origin"));
        assertEquals(Collections.singletonList("Origin"), values(r, "Vary"));
    }

    // IR-AUTH-006 AC-1, IR-AUTH-006 AC-2: with app.cors the app's own Vary and Access-Control-Expose-Headers stay too,
    // whether or not the exception has headers
    @Test
    public void IR_AUTH_006_AC2_theAppsOwnHeadersStayBesideCors() {
        W8 f = fixture();
        f.errors = null;
        f.attach = (a, app) -> {
            app.cors(c -> c.allowedOrigins(W8.SAME));
            app.use((req, res, next) -> {
                res.append("Vary", "Accept-Language").header("Access-Control-Expose-Headers", "Retry-After");
                next.run();
            });
            a.install(app);
        };
        f.routes = w -> {
            w.app.get("/plain", (req, res) -> {
                throw new HttpException(503);
            });
            w.app.get("/busy", (req, res) -> {
                throw new HttpException(503).withHeader("Retry-After", "7").withHeader("vary", "Accept")
                        .withHeader("access-control-expose-headers", "X-Other");
            });
        };
        f.start(b -> b.permit("/plain").permit("/busy"));
        ClientResponse plain = f.get("/plain", "Origin", W8.SAME);
        ClientResponse busy = f.get("/busy", "Origin", W8.SAME);
        assertEquals("7", busy.header("Retry-After"));
        assertEquals("Origin, Accept-Language", String.join(", ", values(plain, "Vary")));
        for (String name : new String[] {"Vary", "Access-Control-Expose-Headers", "Access-Control-Allow-Origin"}) {
            assertEquals(name, values(plain, name), values(busy, name));
        }
        assertEquals(Collections.singletonList("Retry-After"), values(busy, "Access-Control-Expose-Headers"));
    }

    // IR-AUTH-006 AC-1: what a failed handler said about its own body does not describe the JSON error, as in Core's
    // answer; a Content-Range that the exception itself carries is sent
    @Test
    public void IR_AUTH_006_AC1_theBodyHeadersOfTheFailedHandlerAreDropped() {
        for (AuthResponses custom : new AuthResponses[] {null,
            (req, res, status, code, text) -> res.json(Collections.singletonMap("err", code))}) {
            for (Exception failure : new Exception[] {new HttpException(503).withHeader("Retry-After", "7"),
                new HttpException(416).withHeader("Content-Range", "bytes */9"), new IllegalStateException("broken"),
                new AuthRejection(422, "too_old"), new DuplicateUserException("bob"),
                new AuthUnavailableException("the store is down")}) {
                W8 f = fixture();
                f.errors = null;
                f.routes = w -> w.app.get("/report", (req, res) -> {
                    res.type("text/csv").header("Content-Encoding", "gzip").header("Content-Language", "ko")
                            .header("Content-Range", "bytes 0-1/2").header("X-App", "kept");
                    throw failure;
                });
                f.start(b -> (custom == null ? b : b.responses(custom)).permit("/report"));
                ClientResponse r = f.get("/report");
                String name = failure + " " + r.status();
                assertJsonBody(r);
                assertEquals(name, "kept", r.header("X-App"));
                assertEquals(name, Collections.emptyList(), values(r, "Content-Encoding"));
                assertEquals(name, Collections.emptyList(), values(r, "Content-Language"));
                assertEquals(name, r.status() == 416 ? Collections.singletonList("bytes */9") : Collections.emptyList(),
                        values(r, "Content-Range"));
            }
        }
    }

    // IR-AUTH-006 AC-3: the auth exceptions are HttpExceptions too and keep the headers the app gave them, in DEV as in PROD
    @Test
    public void IR_AUTH_006_AC3_authExceptionsKeepTheirHeaders() throws Exception {
        for (AuthMode mode : AuthMode.values()) {
            W8 f = fixture();
            f.routes = w -> {
                w.app.get("/rejected", (req, res) -> {
                    throw new AuthRejection(422, "too_old", null, 5L).withHeader("X-Reason", "age")
                            .withHeader("Retry-After", "9");
                });
                w.app.get("/taken", (req, res) -> {
                    throw new DuplicateUserException("bob").withHeader("X-Reason", "name");
                });
            };
            f.start(b -> b.mode(mode).permit("/rejected").permit("/taken").events(new AuthEvents() {
                @Override
                public void beforeLogin(AuthUser user, AuthEventContext context) {
                    throw (AuthRejection) new AuthRejection(403, "closed").withHeader("X-Reason", "night");
                }
            }));
            ClientResponse rejected = f.get("/rejected");
            assertEquals("too_old", W8.code(rejected));
            assertEquals("age", rejected.header("X-Reason"));
            assertEquals(Collections.singletonList("5"), values(rejected, "Retry-After"));
            ClientResponse taken = f.get("/taken");
            assertEquals(409, taken.status());
            assertEquals("name", taken.header("X-Reason"));
            f.user("bob", W8.PW, "reader");
            ClientResponse login = f.post("/auth/login", W8.login("bob", W8.PW));
            assertEquals(login.text(), "closed", W8.code(login));
            assertEquals("night", login.header("X-Reason"));
        }
    }

    private static List<String> values(ClientResponse r, String name) {
        List<String> values = new ArrayList<>();
        for (Map.Entry<String, String> h : r.headers()) {
            if (h.getKey().equalsIgnoreCase(name)) {
                values.add(h.getValue());
            }
        }
        return values;
    }

    /** One JSON Content-Type and the length of the body, and nothing the server hides. */
    private static void assertJsonBody(ClientResponse r) {
        assertEquals(1, values(r, "Content-Type").size());
        assertTrue(r.header("Content-Type"), r.header("Content-Type").startsWith("application/json"));
        assertEquals(Collections.singletonList(String.valueOf(r.body().length)), values(r, "Content-Length"));
        assertFalse(r.text(), W8.object(r).isEmpty() || r.text().contains("hunter2"));
    }

    static {
        HttpException.class.getName();
    }
}
