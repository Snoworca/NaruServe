package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Test;

/** Path-mounted middleware runs for every spelling of a path below its prefix; routes keep the raw comparison. */
// @req SEC-ROUTE-001
public class CoveringMiddlewareTest {

    private static final String KOREAN = "/files/비공개";
    private static final String KOREAN_NFC = "/files/%EB%B9%84%EA%B3%B5%EA%B0%9C";
    private static final String KOREAN_NFD = "/files/%E1%84%87%E1%85%B5%E1%84%80%E1%85%A9%E1%86%BC%E1%84%80%E1%85%A2";

    /** Spellings that a wildcard handler or a static mount below /files resolves inside /files/private. */
    private static final List<String> SPELLINGS = Arrays.asList("/files/private/x.txt", "/files/%70rivate/x.txt",
            "/files/priv%61te/x.txt", "/files/pr%69%76ate/x.txt", "/%66iles/private/x.txt", "/files/private%2Fx.txt",
            "/files/private%2fx.txt", "/files%2Fprivate/x.txt", "/files//private/x.txt", "//files/private/x.txt",
            "/files/./private/x.txt", "/files/%2e/private/x.txt", "/files/%2E/private/x.txt",
            "/files%5Cprivate%5cx.txt", "/files/%50RIVATE/x.txt", "/files/%70rivate");

    private static final Pattern REDIVIDED = Pattern.compile("(?i)%2f|%5c|/(\\.|%2e)(/|$)");

    private static final List<String> PARENT_SEGMENTS = Arrays.asList("/files/public/../private/x.txt",
            "/files/public/%2e%2E/private/x.txt", "/files/public%2F..%2Fprivate/x.txt", "/files/public%5C..%5Cprivate",
            "/files/../files/private/x.txt", "/files/../nas/x", "/files/..%2Fnas/x", "/files/a/..", "/a/..");

    private static ClientResponse get(RestApp app, String path) {
        ((DefaultRestApp) app).freeze();
        InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
        adapter.bind("127.0.0.1", 0, ((DefaultRestApp) app).dispatcher());
        return adapter.send(ClientRequest.of("GET", path));
    }

    private static Middleware deny() {
        return (req, res, next) -> res.status(401).end();
    }

    private static RestApp files() {
        return new DefaultRestApp();
    }

    private static void assertDenied(RestApp app, String path) {
        app.get("/*path", (req, res) -> res.send("reached"));
        assertEquals(path, 401, get(app, path).status());
    }

    private static void assertRefused(RestApp app, String path) {
        app.get("/*path", (req, res) -> res.send("reached"));
        assertEquals(path, 400, get(app, path).status());
    }

    /** The middleware ran, or the path is divided otherwise than its slashes say and was refused before it (AC-10). */
    private static void assertKeptOut(RestApp app, String path) {
        app.get("/*path", (req, res) -> res.send("reached"));
        assertEquals(path, REDIVIDED.matcher(path).find() ? 400 : 401, get(app, path).status());
    }

    private static void assertReached(RestApp app, String path) {
        app.get("/*path", (req, res) -> res.send("reached"));
        assertEquals(path, 200, get(app, path).status());
    }

    // SEC-ROUTE-001 AC-1
    @Test
    public void everySpellingRunsTheMountedMiddleware() {
        for (String path : SPELLINGS) {
            assertKeptOut(files().use("/files/private", deny()), path);
            assertKeptOut(files().useAsync("/files/private", (req, res, next) -> {
                res.status(401).end();
                return Deferred.resolved();
            }), path);
        }
        for (String path : Arrays.asList(KOREAN_NFC, KOREAN_NFC.toLowerCase(java.util.Locale.ROOT), KOREAN_NFD,
                KOREAN_NFC + "/k.txt")) {
            assertDenied(files().use(KOREAN, deny()), path);
        }
    }

    // SEC-ROUTE-001 AC-1
    @Test
    public void otherPathsDoNotRunIt() {
        for (String path : Arrays.asList("/files/public/x.txt", "/files/%70ublic/x.txt", "/files/privateer",
                "/files/%70rivateer", "/files/a%2Fprivate", "/files//public", "/files/%2570rivate/x")) {
            assertReached(files().use("/files/private", deny()), path);
        }
    }

    // SEC-ROUTE-001 AC-2 AC-13: letter case is folded like the retained router folds it, also outside ASCII, but
    // what is equal only after folding is refused, since a route may read another name there.
    @Test
    public void letterCaseOutsideAsciiIsFolded() {
        String upper = "\uD801\uDC00";
        for (String[] c : new String[][] {
                {"/" + upper + "/:userId", "/%F0%90%90%A8/Kim"}, {"/\u017Fecret/:userId", "/secret/Kim"},
                {"/secret/:userId", "/%C5%BFecret/Kim"}, {"/%C5%BFecret/:userId", "/SECRET/Kim"}}) {
            assertRefused(files().use(c[0].replace("/:userId", ""), deny()), c[1]);
            assertRefused(files().use(c[0], deny()), c[1]);
        }
    }

    // SEC-ROUTE-001 AC-2
    @Test
    public void thePrefixMayBeWrittenInAnyFormAndKind() {
        for (Object prefix : Arrays.<Object>asList("/files/%70rivate", "/files%2Fprivate", "/:dir/private",
                "/files{/v1}/private", "/*parts/private", Pattern.compile("^/files/private"),
                Arrays.asList("/other", "/files/private"), new String[] {"/other", "/files/private"})) {
            assertDenied(files().use(prefix, deny()), "/files/private/x");
            boolean captures = "/:dir/private".equals(prefix) || "/*parts/private".equals(prefix); // AC-15
            for (String path : Arrays.asList("/files/%70rivate/x", "/files//private/x")) {
                if (captures) {
                    assertRefused(files().use(prefix, deny()), path);
                } else {
                    assertDenied(files().use(prefix, deny()), path);
                }
            }
            assertRefused(files().use(prefix, deny()), "/files/./private/x"); // AC-9 or AC-10
        }
        assertDenied(files().use("/files/a%20b", deny()), "/files/%61%20b/x");
        assertDenied(files().use(KOREAN_NFC, deny()), KOREAN_NFC.replace("%EB", "%eb") + "/x");
        assertDenied(files().use("/files/a%3Ab", deny()), "/files/%61:b");
    }

    // SEC-ROUTE-001 AC-2
    @Test
    public void capturesAreDecodedOnce() {
        List<String> seen = new ArrayList<>();
        RestApp app = files().use("/%66iles/:dir", (req, res, next) -> {
            seen.add(req.param("dir"));
            next.run();
        });
        assertReached(app, "/files/a%252Fb");
        assertReached(files().use("/files/:dir/in", (req, res, next) -> {
            seen.add(req.param("dir"));
            next.run();
        }), "/files/%2561/in");
        assertEquals(Arrays.asList("a%2Fb", "%61"), seen);
    }

    // SEC-ROUTE-001 AC-3
    @Test
    public void aParentSegmentIsRefusedBeforePathMountedMiddleware() {
        for (String path : PARENT_SEGMENTS) {
            List<String> seen = new ArrayList<>();
            Middleware trace = (req, res, next) -> {
                seen.add(req.path());
                next.run();
            };
            Router child = Router.create();
            child.use(trace);
            for (RestApp app : Arrays.asList(files().use("/files", trace), files().use("/files/private", trace),
                    files().use("/guarded/:id", trace), files().use("/files", child),
                    files().useAsync("/guarded", (req, res, next) -> {
                        seen.add(req.path());
                        next.run();
                        return Deferred.resolved();
                    }))) {
                app.get("/*path", (req, res) -> res.send("reached"));
                assertEquals(path, 400, get(app, path).status());
            }
            assertEquals(path, Collections.emptyList(), seen);
        }
        for (String path : Arrays.asList("/files/..x/y", "/files/x../y", "/files/.../y")) {
            assertReached(files().use("/guarded", deny()), path);
        }
    }

    // SEC-ROUTE-001 AC-3: middleware that marks a request as public cannot open another path
    @Test
    public void aParentSegmentCannotBorrowAnotherMountsMark() {
        for (String path : Arrays.asList("/files/private/sub/../x.txt", "/files/../public/x", "/public/../files/x")) {
            RestApp app = files();
            app.use("/public", (req, res, next) -> {
                req.attribute("open", true);
                next.run();
            });
            app.use((req, res, next) -> {
                if (req.attributeAs("open", Boolean.class) == null) {
                    res.status(401).end();
                } else {
                    next.run();
                }
            });
            app.get("/*path", (req, res) -> res.send("reached"));
            assertEquals(path, 400, get(app, path).status());
        }
    }

    // SEC-ROUTE-001 AC-3: the refusal is an ordinary 400 error, and continuing after it reaches nothing
    @Test
    public void theRefusalReachesErrorMiddlewareAndStays() {
        List<Integer> seen = new ArrayList<>();
        RestApp app = files();
        app.use("/files/private", deny());
        app.use((Throwable error, Request req, Response res, Next next) -> {
            seen.add(((HttpException) error).status());
            next.run();
        });
        assertRefused(app, "/files/public/../private/x");
        assertEquals(Collections.singletonList(400), seen);
    }

    // SEC-ROUTE-001 AC-3: without path-mounted middleware in front the path is served as before
    @Test
    public void aParentSegmentWithoutPathMountedMiddlewareIsUnchanged() {
        for (String path : PARENT_SEGMENTS) {
            assertReached(files(), path);
            assertReached(files().use((req, res, next) -> next.run()), path);
            RestApp app = files();
            app.get("/*path", (req, res) -> res.send("reached"));
            app.use("/files", deny());
            assertEquals(path, 200, get(app, path).status());
        }
    }

    // SEC-ROUTE-001 AC-9: a path that gives a captured value two readings is refused before the middleware runs
    @Test
    public void aPathWithTwoReadingsOfACapturedValueIsRefused() {
        for (String path : Arrays.asList("/files/private%2Fx.txt", "/files/private%5Cx.txt", "/files/./private/x.txt",
                "/files/private%2F", "/files/a%2Fb")) {
            for (Object prefix : Arrays.<Object>asList("/files/:folder", "/files/*parts",
                    Pattern.compile("^/files/(?<folder>[^/]*)"))) {
                List<String> seen = new ArrayList<>();
                Middleware trace = (req, res, next) -> {
                    seen.add(req.path());
                    next.run();
                };
                Router child = Router.create();
                child.use(trace);
                assertRefused(files().use(prefix, trace), path);
                assertRefused(files().use(prefix, child), path);
                assertRefused(files().useAsync(prefix, (req, res, next) -> {
                    seen.add(req.path());
                    next.run();
                    return Deferred.resolved();
                }), path);
                assertEquals(Collections.emptyList(), seen);
            }
        }
        // an optional capture that takes part in one reading only
        assertRefused(files().use("/files{/:folder}", (req, res, next) -> next.run()), "/files//private/x.txt");
    }

    // SEC-ROUTE-001 AC-9: a mark for one resource cannot be borrowed for another one
    @Test
    public void aCapturedValueCannotBorrowTheMarkOfAnotherOne() {
        for (String path : Arrays.asList("/orgs/a%2Fprojects%2Fmine/projects/victim/secret",
                "/orgs/a%5Cprojects%5Cmine/projects/victim/secret")) {
            RestApp app = files();
            app.use("/orgs/:org/projects/:project", (req, res, next) -> {
                if ("mine".equals(req.param("project"))) {
                    req.attribute("member", true);
                }
                next.run();
            });
            app.get("/orgs/:org/projects/:project/secret",
                    (req, res) -> res.send(String.valueOf(req.attributeAs("member", Boolean.class))));
            assertEquals("true", get(app, "/orgs/a/projects/mine/secret").text());
            assertEquals("null", get(app, "/orgs/a/projects/victim/secret").text());
            assertEquals(path, 400, get(app, path).status());
        }
    }

    // SEC-ROUTE-001 AC-10: the check may not see another resource than the route that answers
    @Test
    public void aMountReachedByTheCoveringFormOnlyCannotCheckAnotherResource() {
        for (String[] c : new String[][] {
                {"/v1/projects/:id", "/:version/projects/:id", "/v1%2Fprojects%2Fmine/projects/victim"},
                {"/v1/projects/:id", "/:version/projects/:id", "/v1%5Cprojects%5Cmine/projects/victim"},
                {"/projects/:id", "/:kind/:id", "/projects%2Fmine/victim"},
                {"/projects/:id", "/:kind/projects/:id", "/./projects/mine"},
                {"/조직/:id", "/%EC%A1%B0%EC%A7%81/:id", "/%EC%A1%B0%EC%A7%81/mine%2Fvictim"}}) {
            Middleware check = (req, res, next) -> {
                if ("mine".equals(req.param("id"))) {
                    next.run();
                } else {
                    res.status(403).end();
                }
            };
            Router child = Router.create(true);
            child.use(check);
            for (RestApp app : Arrays.asList(files().use(c[0], check), files().use(c[0], child))) {
                app.get(c[1], (req, res) -> res.send(req.param("id")));
                assertEquals(c[2], 400, get(app, c[2]).status());
            }
        }
    }

    // SEC-ROUTE-001 AC-9: error middleware that continues does not open the refused path
    @Test
    public void theRefusalOfACapturedValueStays() {
        RestApp app = files();
        app.use("/files/:folder", (req, res, next) -> next.run());
        app.use((Throwable error, Request req, Response res, Next next) -> next.run());
        assertRefused(app, "/files/nosuch%2Fprivate/x");
    }

    // SEC-ROUTE-001 AC-9: one reading, one run with the value the client sent
    @Test
    public void aPathWithOneReadingRunsTheMiddlewareOnce() {
        String nfd = "%E1%84%80%E1%85%A1"; // the decomposed spelling macOS clients send
        for (String[] c : new String[][] {{"/files/%61/b%2Fc", "a"}, {"/files/a%20b/c", "a b"},
                {"/files/a%252Fb", "a%2Fb"}, {"/files/" + nfd + "/x", "\u1100\u1161"}, {"/files/a/./b", "a"}}) {
            List<String> seen = new ArrayList<>();
            assertReached(files().use("/files/:folder", (req, res, next) -> {
                seen.add(req.param("folder"));
                next.run();
            }), c[0]);
            assertEquals(c[0], Collections.singletonList(c[1]), seen);
        }
    }

    // SEC-ROUTE-001 AC-6 AC-9: middleware that loads by an id with an encoded slash takes the raw reading
    @Test
    public void exactPathMiddlewareKeepsIdsWithAnEncodedSlash() {
        List<String> seen = new ArrayList<>();
        ExactPathMiddleware load = (req, res, next) -> {
            seen.add(req.param("id"));
            next.run();
        };
        assertReached(files().use("/projects/:id", load), "/projects/group%2Fapp/issues");
        assertEquals(Collections.singletonList("group/app"), seen);
    }

    // SEC-ROUTE-001 AC-9: a Router that only answers has nothing to skip and keeps the raw reading of its routes
    @Test
    public void aRouterWithoutMiddlewareTakesTheRawReading() {
        Router answers = Router.create(true);
        answers.get("/issues", (req, res) -> res.send(req.param("id")));
        Router outer = Router.create(true);
        outer.use("/", answers);
        assertEquals("group/app", get(files().use("/projects/:id", outer), "/projects/group%2Fapp/issues").text());
        Router guarded = Router.create(true);
        guarded.use((req, res, next) -> next.run());
        outer.use("/", guarded);
        assertEquals(400, get(files().use("/projects/:id", outer), "/projects/group%2Fapp/issues").status());
    }

    // SEC-ROUTE-001 AC-11: a callback of the mount may not grant for another value than the later route reads
    @Test
    public void theParamCallbacksOfARouterWithoutMiddlewareSeeTheRawValueOnly() {
        for (String[] c : new String[][] {
                {"/projects/:project", "/:kind/:id/secret", "/projects%2Fmine/victim/secret"},
                {"/projects/:project", "/:kind/:id/secret", "/projects%5Cmine/victim/secret"},
                {"/조직/:org/p/:project", "/%EC%A1%B0%EC%A7%81/:org/p/:id/secret",
                        "/%EC%A1%B0%EC%A7%81/a%2Fp%2Fmine/p/victim/secret"}}) {
            for (boolean nested : new boolean[] {false, true}) {
                RestApp app = files();
                Router routes = Router.create();
                routes.get("/issues", (req, res) -> res.send("issues"));
                ParamHandler grant = (req, res, next, values, name) -> {
                    if ("mine".equals(values.get(0))) {
                        req.attribute("granted", true);
                    }
                    next.run();
                };
                if (nested) {
                    Router outer = Router.create();
                    outer.param("project", grant).use(c[0], routes);
                    app.use(outer);
                } else {
                    app.param("project", grant).use(c[0], routes);
                }
                app.use((req, res, next) -> {
                    if (req.attributeAs("granted", Boolean.class) == null) {
                        res.status(403).end();
                    } else {
                        next.run();
                    }
                });
                app.get(c[1], (req, res) -> res.send(req.param("id")));
                assertEquals(c[2] + " nested=" + nested, 403, get(app, c[2]).status());
            }
        }
    }

    // SEC-ROUTE-001 AC-9: a client cannot make many mounts overflow the stack, a small one included
    @Test(timeout = 60000)
    public void manyMountsAnswerARefusedPath() throws Exception {
        for (String[] c : new String[][] {{"/ok/x%2Fy", "400"}, {"/ok/../x", "400"}}) {
            RestApp app = files();
            for (int i = 0; i < 300; i++) {
                app.use("/ok/:x", (req, res, next) -> next.run());
            }
            app.get("/*path", (req, res) -> res.send("reached"));
            int[] status = new int[1];
            Thread small = new Thread(null, () -> status[0] = get(app, c[0]).status(), "small-stack", 256 * 1024);
            small.start();
            small.join();
            assertEquals(c[0], Integer.parseInt(c[1]), status[0]);
        }
    }

    // SEC-ROUTE-001 AC-4
    @Test
    public void routesAndRoutersReachedByAnotherSpellingStayUnreachable() {
        assertEquals(404, get(files().get("/files/private", (req, res) -> res.send("route")), "/files/%70rivate").status());
        List<String> trace = new ArrayList<>();
        Router inner = Router.create();
        inner.use((req, res, next) -> {
            trace.add("inner " + req.baseUrl() + " " + req.path());
            next.run();
        });
        inner.get("/*path", (req, res) -> res.send("inner route"));
        Router child = Router.create();
        child.use((req, res, next) -> {
            trace.add("child " + req.baseUrl() + " " + req.path());
            next.run();
        });
        child.get("/*path", (req, res) -> res.send("child route"));
        child.use("/in", inner);
        RestApp app = files();
        app.use((req, res, next) -> {
            if (req.path().startsWith("/admin")) {
                res.status(401).end();
            } else {
                next.run();
            }
        });
        app.use("/admin", child);
        assertEquals(404, get(app, "/%61dmin/in/x").status());
        assertEquals(Arrays.asList("child /%61dmin /in/x", "inner /%61dmin/in /x"), trace);
        assertEquals(401, get(app, "/admin/in/x").status());
        assertEquals(404, get(app, "//admin/in/x").status());
        assertEquals(400, get(app, "/./admin/in/x").status()); // AC-10
        assertEquals(400, get(app, "/x/../admin/in/x").status());
    }

    // SEC-ROUTE-001 AC-4
    @Test
    public void middlewareInsideARouterCoversTheSameSpellings() {
        for (String path : SPELLINGS) {
            Router child = Router.create();
            child.use("/private", deny());
            child.get("/*path", (req, res) -> res.send("child route"));
            assertKeptOut(files().use("/files", child), path);
            Router nested = Router.create();
            nested.use("/private", deny());
            Router outer = Router.create();
            outer.use("/", nested);
            assertKeptOut(files().use("/files", outer), path);
        }
        // the raw and the covering comparison leave different remainders
        for (String path : Arrays.asList("/files%2Fprivate/x", "/./files/private/x")) {
            Router child = Router.create();
            child.use("/private", deny());
            child.get("/*path", (req, res) -> res.send("child route"));
            assertRefused(files().use("/:root", child), path);
        }
    }

    // SEC-ROUTE-001 AC-4: an error raised by covering middleware reaches the Router's error middleware
    @Test
    public void errorMiddlewareTakesPart() {
        Router child = Router.create();
        child.use((req, res, next) -> {
            throw new HttpException(403);
        });
        child.use((Throwable error, Request req, Response res, Next next) -> res.status(418).end());
        assertEquals(418, get(files().use("/files", child), "/%66iles/x").status());
    }

    // SEC-ROUTE-001 AC-12: middleware that clears an error may not do so for another value than the route reads
    @Test
    public void errorMiddlewareOnAPathTakesTheRawReading() {
        for (String[] c : new String[][] {{"/projects%2Fmine/victim/secret", "401"}, {"/projects%5Cmine/victim/secret", "401"},
                {"/%70rojects/mine/secret", "401"}, {"/projects/victim/secret", "401"}, {"/projects/mine/secret", "200"}}) {
            List<Object> values = new ArrayList<>();
            RestApp app = files();
            app.param("project", (req, res, next, value, name) -> {
                values.add(value.get(0));
                next.run();
            });
            app.use((req, res, next) -> next.error(new HttpException(401)));
            app.use("/projects/:project", (Throwable error, Request req, Response res, Next next) -> {
                if ("mine".equals(req.param("project"))) {
                    next.run();
                } else {
                    next.error(error);
                }
            });
            app.get("/:kind/:id/secret", (req, res) -> res.send(req.param("id")));
            assertEquals(c[0], Integer.parseInt(c[1]), get(app, c[0]).status());
            assertEquals(c[0], c[0].startsWith("/projects/") ? 1 : 0, values.size());
        }
    }

    // SEC-ROUTE-001 AC-13: a check may not grant for a value whose letters it did not get as the client sent them
    @Test
    public void aCapturedValueKeepsTheLettersOfTheClient() {
        Pattern docs = Pattern.compile("^/docs/(?<id>[^/]+)");
        Object[][] cases = {
            {docs, "/DOCS/MINE/%EA%B0%80", 403}, {docs, "/docs/MINE/%EA%B0%80", 403}, {docs, "/docs/mine/%EA%B0%80", 200},
            {Arrays.asList("/other/:id", docs), "/DOCS/MINE/%C3%A9", 403},
            {"/docs/:id", "/doc%C5%BF/MINE/x", 400}, {"/docs/:id", "/DOCS/MINE/x", 403}, {"/docs/:id", "/DOCS/mine/x", 200},
            {"/stra\u00dfe/:id", "/stra%E1%BA%9Ee/MINE/x", 400},
            {"/\u00e9/:id", "/%C3%A9/MINE/x", 403}, {"/\u00e9/:id", "/%C3%A9/mine/x", 200},
            {"/\u00e9/:id", "/%C3%89/MINE/x", 400}, {"/\u00e9/:id", "/%C3%89/mine/x", 400}, // AC-15
        };
        for (Object[] c : cases) {
            for (boolean mounted : new boolean[] {false, true}) {
                Middleware grant = (req, res, next) -> {
                    req.attribute("granted", "mine".equals(req.param("id")));
                    next.run();
                };
                RestApp app = files();
                if (mounted) {
                    Router child = Router.create();
                    child.use((req, res, next) -> next.run());
                    app.param("id", (req, res, next, value, name) -> {
                        req.attribute("granted", "mine".equals(value.get(0)));
                        next.run();
                    });
                    app.use(c[0], child);
                } else {
                    app.use(c[0], grant);
                }
                app.use((req, res, next) -> {
                    if (Boolean.TRUE.equals(req.attributeAs("granted", Boolean.class))) {
                        next.run();
                    } else {
                        next.error(new HttpException(403));
                    }
                });
                app.get("/:kind/:doc/:part", (req, res) -> res.send(req.param("doc")));
                assertEquals(c[1] + " " + mounted, c[2], get(app, (String) c[1]).status());
            }
        }
    }

    // SEC-ROUTE-001 AC-14: ids that differ in their Unicode composition alone stay apart
    @Test
    public void aCapturedValueKeepsTheCompositionOfTheClient() {
        String composed = "\u00e9";
        String decomposed = "e\u0301";
        String[][] cases = {
            {"/docs/:id", "/%64ocs/e%CC%81/x", "400", null}, {"/docs/:id", "/docs/%C3%A9/x", "200", composed},
            {"/docs/:id", "/docs/e%CC%81/x", "200", decomposed},
            {"/\u00fc/:id", "/%C3%BC/e%CC%81/x", "200", decomposed}, {"/\u00fc/:id", "/u%CC%88/plain/x", "400", null},
            {"/\u00fc/:id", "/u%CC%88/e%CC%81/x", "400", null}, {"/\u00fc/:id", "/u%CC%88/%C3%A9/x", "400", null},
            {"/token/:id", "/to%E2%84%AAen/%E2%84%AAim/x", "400", null},
            {"/token/:id", "/token/%E2%84%AAim/x", "200", "\u212Aim"},
        };
        for (String[] c : cases) {
            List<String> seen = new ArrayList<>();
            RestApp app = files();
            app.use(c[0], (req, res, next) -> {
                seen.add(req.param("id"));
                next.run();
            });
            app.get("/:kind/:id/:part", (req, res) -> {
                seen.add(req.param("id"));
                res.send("reached");
            });
            assertEquals(c[1], Integer.parseInt(c[2]), get(app, c[1]).status());
            assertEquals(c[1], c[3] == null ? Collections.<String>emptyList() : Arrays.asList(c[3], c[3]), seen);
        }
    }

    // SEC-ROUTE-001 AC-15: a captured value is cut where the route cuts it, or the request is refused
    @Test
    public void aCapturedValueIsCutFromTheRawPath() {
        String[][] cases = {
            {"/repos/:id-:repo", "/:k/:id-:r/s", "/repos/my-x/s", "200"},
            {"/repos/:id-:repo", "/:k/:id-:r/s", "/%72epos/my-team%2Dx/s", "400"},
            {"/\uBB38/:id-:repo", "/:k/:id-:r/s", "/%EB%AC%B8/my-x/s", "200"},
            {"/\uBB38/:id-:repo", "/:k/:id-:r/s", "/%EB%AC%B8/my-team%2Dx/s", "400"},
            {"/files/:base.:id", "/:k/:base.:id", "/%66iles/x.y%2Emine", "400"},
            {"/docs{/draft}/:id", "/:k{/draft}/:id{/:t}", "/%64ocs/dr%61ft/mine", "400"},
            {"/\uBB38/:id", "/:k/:id", "/%EB%AC%B8/a%2Db%20c%25", "200"},
            {"/my docs/:id", "/:k/:id", "/my%20docs/7", "200"}, {"/%6Dy%20docs/:id", "/:k/:id", "/%6Dy%20docs/7", "200"}, {"/%6Dy%20docs/:id", "/:k/:id", "/my%20docs/7", "200"},
            {"/R%26D/:id", "/:k/:id", "/R&D/7", "200"}, {"/R%26D \uBB38/:id", "/:k/:id", "/R&D%20%EB%AC%B8/7", "200"},
            {"/R%26D/:team%40:id", "/:k/:team%40:id", "/R&D/x%40victim@mine", "400"},
            {"/R%26D/:team%40:id", "/:k/:team%40:id", "/R%26D/x%40mine", "200"},
            {"/my docs{/%40me}/:id", "/:k{/%40me}/:id{/*r}", "/my%20docs/@me/7", "400"},
            {"/R%26D \uBB38/:id", "/:k/:id", "/R%26D%20%EB%AC%B8/7", "200"}, {"/ticket#:id", "/ticket%23:id", "/ticket%237", "200"},
            {"/files/*dir/C#/:id", "/files/*dir/C%23/:id", "/files/a/C%23/7", "200"},
            {"/\uBB38 \\[x\\]{/:id}", "/:k{/:id}", "/%EB%AC%B8%20[x]/7", "200"},
            {"/:id/\uBB38", "/:id/:k", "/a%2Fb/%EB%AC%B8", "400"}, {"/:id/\uBB38", "/:id/:k", "/./%EB%AC%B8", "400"},
            {"/*id/\uBB38", "/:id/:k", "/a/../%EB%AC%B8", "400"}, {"/*id/\uBB38", "/*id/:k", "/a/././%EB%AC%B8", "400"},
            {"/50% \uBB38/:id", "/:k/:id", "/50%25%20%EB%AC%B8/7", "200"}, {"/100%:id", "/:k%25:id", "/100%25a%25b", "400"},
            {"/100%/:id", "/:k/:id", "/100%25/a%2525", "200"}, {"/50\\%25 \uBB38/:id", "/:k/:id", "/50%2525%20%EB%AC%B8/7", "200"},
            {"/50%25 \uBB38/:id", "/:k/:id", "/50%25%20%EB%AC%B8/7", "200"}, {"/100%/:id", "/:k/:id", "/10%30%25/7", "400"},
            {"/my docs{/cafe%CC%81}/:id", "/:k{/cafe%CC%81}/:id{/*r}", "/my%20docs/caf%C3%A9/mine", "400"},
            {"/my docs{/cafe%CC%81}/:id", "/:k{/cafe%CC%81}/:id{/*r}", "/my%20docs/cafe%CC%81/mine", "200"},
            {"/\uBB38{/\u00C9}/:id", "/:k{/%C3%89}/:id{/*r}", "/%EB%AC%B8/%C3%A9/mine", "400"},
            {"/\u1106\u116E\u11AB/:id", "/:k/:id", "/%E1%84%86%E1%85%AE%E1%86%AB/7", "200"},
            {"/cafe%CC%81 \uBB38/:id", "/:k/:id", "/cafe%CC%81%20%EB%AC%B8/7", "200"},
            {"/%EB%AC%B8%/:id", "/:k/:id", "/%EB%AC%B8%25/7", "200"}, {"/\uBB38/:\"id\"\\x", "/:k/:id\\x", "/%EB%AC%B8/7x", "200"},
            {"/\uBB38/:id\\x", "/:k/:id\\x", "/%eb%ac%b8/7x", "200"},
            {"/a|b \uBB38/:id", "/:k/:id", "/a|b%20%EB%AC%B8/7", "200"}, {"/a|b \uBB38/:id", "/:k/:id", "/a%7Cb%20%EB%AC%B8/7", "200"},
            {"/\\[x\\] y/:id", "/:k/:id", "/[x]%20y/7", "200"}, {"/x y{/a|b}/:id", "/:k{/a%7Cb}/:id{/*r}", "/x%20y/a|b/mine", "400"},
            {"/5\" disk/:id", "/:k/:id", "/5%22%20disk/7", "200"}, {"/my docs{/5\"%20d}/:id", "/:k{/5%22%20d}/:id{/*r}", "/my%20docs/5%22%20d/mine", "400"},
            {"/\uBB38/:\"id\"\"/x", "/:k/:id%22/x", "/%EB%AC%B8/7%22/x", "400"},
            {"/\uBB38/:id/:cafe\u0301", "/:k/:id/:n", "/%EB%AC%B8/7/8", "200"}, {"/files/:id/:cafe\u0301", "/:k/:id/:n", "/files/7/a%20b", "200"},
            {"/\uBB38/:id", "/*k/:id", "/%EB%AC%B8//x", "400"}, {"/files/:id", "/:k/:id", "/%66iles/x", "400"},
        };
        for (String[] c : cases) {
            List<String> seen = new ArrayList<>();
            RestApp app = files();
            app.use(c[0], (req, res, next) -> {
                seen.add(req.param("id"));
                next.run();
            });
            app.get(c[1], (req, res) -> {
                seen.add(req.param("id"));
                res.send("reached");
            });
            assertEquals(c[2], Integer.parseInt(c[3]), get(app, c[2]).status());
            assertEquals(c[2], c[3].equals("200") ? 2 : 0, seen.size());
            assertEquals(c[2], seen.isEmpty() ? 0 : 1, new java.util.HashSet<>(seen).size());
        }
    }

    // SEC-ROUTE-001 AC-16: where one character with two spellings decides how the values are cut, nobody can tell the route
    @Test
    public void aPrefixThatCanBeCutInTwoWaysIsRefused() {
        String[][] cases = {
            {"/a|b \uBB38/:a|:id|:c", "/a|b%20%EB%AC%B8/x%7Cvictim%7C1|mine|2", "400"},
            {"/\\[x\\] y/:a^:id", "/[x]%20y/x%5E7", "400"},
            {"/\uBB38/*dir/c|d/:id", "/%EB%AC%B8/1/c|d/victim/c%7Cd/mine", "400"},
            {"/\uBB38{/a|b}/:x/:id", "/%EB%AC%B8/a%7Cb/victim/mine", "400"},
            {"/\uBB38{/\uAC00}/:x/:id", "/%EB%AC%B8/%EA%B0%80/victim/mine", "400"},
            {"/\uBB38{/50%}/:x/:id", "/%EB%AC%B8/50%25/victim/mine", "400"},
            {"/\uBB38{/\\ }/:x/:id", "/%EB%AC%B8/%20/victim/mine", "400"},
            {"/\uBB38{/%40me}/:x/:id", "/%EB%AC%B8/%40me/victim/mine", "400"}, {"/C#/:id", "/C%23/7", "200"},
            {"/R%26D/:a\":id", "/R&D/x\"victim%22mine", "400"}, {"/R%26D/:a<:id", "/R&D/x<victim%3Cmine", "400"},
            {"/\uBB38/*dir/a\"b/:id", "/%EB%AC%B8/q/a\"b/victim/a%22b/mine", "400"},
            {"/R%26D{/:x/:y}/%40me/:id", "/R&D/%40me/victim/@me/mine", "400"},
            {"/\uBB38{/:x/:y}/a|b/:id", "/%EB%AC%B8/a|b/victim/a%7Cb/mine", "400"},
            {"/\uBB38/%40me{/:x}/:id", "/%EB%AC%B8/@me/7", "200"},
            {"/\uBB38{/%EA%B0%80}/:x/:id", "/%EB%AC%B8/%EA%B0%80/7/mine", "200"},
            {"/\uBB38{/:\uAC00}/:x/:id", "/%EB%AC%B8/a/7/mine", "200"},
            {"/a|b \uBB38/:id/*dir", "/a|b%20%EB%AC%B8/7/x|y", "200"},
            {"/a|b \uBB38{/c}/:id", "/a%7Cb%20%EB%AC%B8/c/7", "200"},
        };
        for (String[] c : cases) {
            RestApp app = files().use(c[0], (req, res, next) -> next.run());
            app.get("/*path", (req, res) -> res.send("reached"));
            assertEquals(c[0] + " " + c[1], Integer.parseInt(c[2]), get(app, c[1]).status());
            RestApp list = files().use(Arrays.asList(c[0], "/other/:id"), (req, res, next) -> next.run());
            list.get("/*path", (req, res) -> res.send("reached"));
            assertEquals(c[0] + " in a list " + c[1], c[0].contains("|") || c[0].contains("%40") ? 400 : Integer.parseInt(c[2]), get(list, c[1]).status());
        }
        assertDenied(files().use("/\uBB38{/a|b}", deny()), "/%EB%AC%B8/a|b");
    }

    // SEC-ROUTE-001 AC-15 AC-16: the comparison of a Pattern and of a strict route tells '|' from %7C and %ea from %EA
    @Test
    public void aCaptureIsNotCutAtASpellingThatTheRouteTellsApart() {
        List<String> ids = new ArrayList<>();
        RestApp app = files().use(Pattern.compile("^/files/(?<a>.+)%7C(?<id>\\w+)(?=/|$)"), (req, res, next) -> {
            ids.add(req.param("id"));
            next.run();
        });
        app.get("/files/:a%7C:id", (req, res) -> res.send(req.param("id")));
        assertEquals(200, get(app, "/files/x%7Cmine").status());
        assertEquals(200, get(app, "/files/x%7Cvictim|mine").status());
        assertEquals(Collections.singletonList("mine"), ids);

        RestApp strict = files().routerPolicy(RouterPolicy.strict());
        strict.use("/\uBB38/:a%ea%b0%80:id", (req, res, next) -> next.run());
        strict.get("/:k/:a%ea%b0%80:id", (req, res) -> res.send(req.param("id")));
        assertEquals(400, get(strict, "/%EB%AC%B8/x%ea%b0%80victim%EA%B0%80mine").status());
    }

    // SEC-ROUTE-001 AC-1 AC-2: an escaped combining mark belongs to the letter before it
    @Test
    public void aPrefixWrittenWithACombiningMarkCoversEveryForm() {
        for (String prefix : Arrays.asList("/cafe%CC%81", "/caf%65%CC%81", "/caf%C3%A9", "/caf\u00E9", "/cafe\u0301")) {
            for (String path : Arrays.asList("/cafe%CC%81/x", "/caf%65%CC%81/x", "//cafe%CC%81/x", "/caf%C3%A9/x")) {
                assertDenied(files().use(prefix, deny()), path);
            }
        }
        assertDenied(files().use("/:id%CC%81x", deny()), "/a%CC%81x");
    }

    // SEC-ROUTE-001 AC-5
    @Test
    public void theViewIsTheNormalisedPathInTheClientsSpelling() {
        String[][] cases = {
            {"/files/%70rivate/a%20b/c", "/files/%70rivate", "/a%20b/c"},
            {"/files//private/x%2520", "/files/private", "/x%2520"},
            {"/files//private//x/", "/files/private", "/x/"},
            {"/files//private", "/files/private", "/"},
            {"/files/private/x/%2e/y", "/files/private", "/x/%2e/y"},
            {"/files/private/a//b", "/files/private", "/a//b"},
        };
        for (String[] c : cases) {
            List<String> seen = new ArrayList<>();
            RestApp app = files();
            app.use("/files/private", (req, res, next) -> {
                seen.add(req.baseUrl());
                seen.add(req.path());
                seen.add(req.originalUrl());
                seen.add(req.rawPath());
                next.run();
            });
            app.use((req, res, next) -> {
                seen.add(req.baseUrl());
                seen.add(req.path());
                next.run();
            });
            assertReached(app, c[0]);
            assertEquals(Arrays.asList(c[1], c[2], c[0], c[0], "", c[0]), seen);
        }
    }

    // SEC-ROUTE-001 AC-6
    @Test
    public void exactPathMiddlewareRunsForTheRawPathOnly() {
        ExactPathMiddleware answer = (req, res, next) -> res.send("answered");
        assertEquals("answered", get(files().use("/api", answer), "/api/x").text());
        assertEquals("answered", get(files().use("/a%70i", answer), "/a%70i/x").text());
        for (String path : Arrays.asList("/%61pi/x", "//api/x", "/api%2Fx", "/x/../api/y")) {
            assertEquals(404, get(files().use("/api", answer), path).status());
        }
        Router child = Router.create();
        child.use(answer);
        assertEquals(404, get(files().use("/api", child), "/%61pi/x").status());
        assertEquals(200, get(files().use("/api", child), "/api/x").status());
    }

    // SEC-ROUTE-001 AC-7: doubling a long path must not quadruple the work; the bound is generous
    @Test(timeout = 60000)
    public void theWorkGrowsLinearlyWithThePath() {
        RestApp app = files();
        for (int i = 0; i < 50; i++) {
            app.use("/files/:a/private" + i, deny());
        }
        app.get("/*path", (req, res) -> res.send("reached"));
        for (String unit : Arrays.asList("/%61", "//", "/a/..", "/%2e", "%2F")) {
            time(app, unit, 500);
            long small = time(app, unit, 500);
            long large = time(app, unit, 8000);
            assertTrue(unit + " " + small + " ns -> " + large + " ns", large < 16 * 6 * Math.max(small, 200000));
        }
    }

    private static long time(RestApp app, String unit, int count) {
        StringBuilder path = new StringBuilder("/x");
        for (int i = 0; i < count; i++) {
            path.append(unit);
        }
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            get(app, path.toString());
            best = Math.min(best, System.nanoTime() - start);
        }
        return best;
    }
}
