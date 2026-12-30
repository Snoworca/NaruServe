package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Test;

/** A WebSocket upgrade passes through the middleware stack of the app like an HTTP GET to the same path. */
// @req SEC-WS-001
public class WebSocketMiddlewareTest {

    private final InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
    private final TestApp t = TestApp.create(adapter);
    private final List<String> log = Collections.synchronizedList(new ArrayList<String>());
    private final ExecutorService other = Executors.newSingleThreadExecutor();

    @After
    public void tearDown() {
        other.shutdownNow();
        t.app().shutdown(5, TimeUnit.SECONDS);
    }

    /** A step of a check that runs elsewhere. */
    private interface Step {
        void run() throws Exception;
    }

    /** Runs {@code step} on another thread and settles the Deferred with its outcome. */
    private Deferred elsewhere(Step step) {
        Deferred done = Deferred.pending();
        other.execute(() -> {
            try {
                step.run();
                done.resolve();
            } catch (Exception e) {
                done.reject(e);
            }
        });
        return done;
    }

    private static Middleware deny() {
        return (req, res, next) -> res.status(401).end();
    }

    private static Deferred denyAsync(Request req, Response res, Next next) {
        res.status(401).end();
        return Deferred.resolved();
    }

    private Middleware mark(String name) {
        return (req, res, next) -> {
            log.add(name);
            next.run();
        };
    }

    private Middleware view(String name) {
        return (req, res, next) -> {
            log.add(name + " " + req.baseUrl() + "|" + req.path() + "|" + new LinkedHashMap<>(req.pathParams()));
            next.run();
        };
    }

    private ClientResponse open(String path) throws Exception {
        t.start();
        return WebSocketDispatchTest.accepted(adapter, ClientRequest.upgrade(path));
    }

    private int refused(String path) {
        t.start();
        return adapter.send(ClientRequest.upgrade(path)).status();
    }

    /** What one registration form does to an app. */
    private interface Form {
        void register(RestApp app);
    }

    private static Router guarded(Middleware guard) {
        Router router = Router.create();
        router.use(guard);
        return router;
    }

    private static Map<String, Form> forms() {
        Map<String, Form> forms = new LinkedHashMap<>();
        forms.put("use(mw)", app -> app.use(deny()));
        forms.put("useAsync(mw)", app -> app.useAsync(WebSocketMiddlewareTest::denyAsync));
        forms.put("use(path)", app -> app.use("/ws/room", deny()));
        forms.put("useAsync(path)", app -> app.useAsync("/ws/room", WebSocketMiddlewareTest::denyAsync));
        forms.put("use(List)", app -> app.use(Arrays.asList("/no", "/ws/room"), deny()));
        forms.put("use(array)", app -> app.use(new String[] {"/no", "/ws/room"}, deny()));
        forms.put("use(Pattern)", app -> app.use(Pattern.compile("^/ws"), deny()));
        forms.put("use(:param)", app -> app.use("/ws/:room", deny()));
        forms.put("use(wildcard)", app -> app.use("/*any", deny()));
        forms.put("use(optional)", app -> app.use("/{v1/}ws", deny()));
        forms.put("use(other case)", app -> app.use("/WS/Room", deny()));
        forms.put("use(escaped)", app -> app.use("/%77s", deny()));
        forms.put("use(router)", app -> app.use(guarded(deny())));
        forms.put("use(path, router)", app -> app.use("/ws", guarded(deny())));
        forms.put("nested router", app -> app.use("/ws", Router.create().use("/room", guarded(deny()))));
        return forms;
    }

    // SEC-WS-001 AC-1 AC-2: 401, no channel and no handler, for every form.
    @Test(timeout = 60000)
    public void everyRegistrationFormGuardsTheUpgrade() {
        for (Map.Entry<String, Form> form : forms().entrySet()) {
            for (String path : new String[] {"/ws/room", "/ws/r%6Fom", "/%77s/room"}) {
                InMemoryHttpAdapter own = new InMemoryHttpAdapter();
                TestApp app = TestApp.create(own);
                form.getValue().register(app.app());
                app.app().ws("/ws/:name", (req, ws) -> {
                    log.add("handler");
                    ws.close(1000, "");
                });
                app.app().get("/ws/:name", (req, res) -> res.send("reached"));
                app.start();
                // SEC-ROUTE-001 AC-15: a needless escape in front of a captured value is refused instead
                int status = form.getKey().equals("use(:param)") && path.startsWith("/%77s") ? 400 : 401;
                assertEquals(form.getKey() + " GET " + path, status, own.send(ClientRequest.of("GET", path)).status());
                assertEquals(form.getKey() + " upgrade " + path, status, own.send(ClientRequest.upgrade(path)).status());
                app.app().shutdown(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-3: one order for all forms, also after listen; routes, static mounts and error layers are left out.
    @Test(timeout = 20000)
    public void allFormsRunInRegistrationOrder() throws Exception {
        RestApp app = t.app();
        app.use(mark("1"));
        app.useAsync("/ws", (req, res, next) -> {
            log.add("2");
            next.run();
            return Deferred.resolved();
        });
        app.get("/ws/:name", (req, res) -> log.add("route"));
        Router router = Router.create();
        router.use(mark("3"));
        router.get("/room", (req, res) -> log.add("router route"));
        router.use(Arrays.asList("/room"), mark("4"));
        app.use("/ws", router);
        app.use("/other", mark("other"));
        app.use((error, req, res, next) -> log.add("error"));
        app.use("/WS", mark("5"));
        app.ws("/ws/:name", (req, ws) -> log.add("handler " + req.param("name")));
        t.start();
        app.use(Pattern.compile("^/ws"), mark("6"));

        assertEquals(101, open("/ws/room").status());
        assertEquals(Arrays.asList("1", "2", "3", "4", "5", "6", "handler room"), log);
    }

    // SEC-WS-001 AC-2 AC-6
    @Test(timeout = 20000)
    public void viewsAndCaptures() throws Exception {
        RestApp app = t.app();
        app.use("/ws", view("app"));
        app.use("/ws/:first", view("captured"));
        Router inner = Router.create();
        inner.use(view("inner"));
        inner.use((req, res, next) -> next.router());
        inner.use(mark("skipped"));
        Router outer = Router.create();
        outer.use("/:part", inner);
        outer.use(view("outer"));
        app.use("/ws", outer);
        app.use((req, res, next) -> {
            req.param("room", req.param("room") + "!");
            next.run();
        });
        app.use(view("last"));
        app.ws("/ws/:room/:who", (req, ws) -> log.add("handler " + req.path() + " " + req.pathParams()));

        assertEquals(101, open("/ws/a%20b/kim").status());
        assertEquals(Arrays.asList("app |/ws/a b/kim|{room=a b, who=kim}",
                "captured |/ws/a b/kim|{room=a b, who=kim, first=a b}",
                "inner /ws/a%20b|/kim|{room=a b, who=kim}",
                "outer /ws|/a b/kim|{room=a b, who=kim}",
                "last |/ws/a b/kim|{room=a b!, who=kim}",
                "handler /ws/a b/kim {room=a b!, who=kim}"), log);
    }

    // SEC-WS-001 AC-2: leaving the app's own stack reaches no route, over HTTP and for an upgrade.
    @Test(timeout = 20000)
    public void leavingTheAppStackIs404() {
        t.app().use((req, res, next) -> next.router());
        t.app().ws("/ws", (req, ws) -> log.add("handler"));
        assertEquals(404, refused("/ws"));
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-4
    @Test(timeout = 20000)
    public void asyncMiddlewareContinuesFromAnotherThread() throws Exception {
        AtomicReference<Thread> handler = new AtomicReference<>();
        AtomicReference<Thread> before = new AtomicReference<>();
        t.app().use((req, res, next) -> {
            before.set(Thread.currentThread());
            next.run();
        });
        t.app().useAsync("/ws", (req, res, next) -> elsewhere(() -> {
            Thread.sleep(150);
            log.add("async");
            next.run();
            log.add("async returned");
        }));
        t.app().use("/ws", mark("after"));
        t.app().ws("/ws", (req, ws) -> {
            handler.set(Thread.currentThread());
            log.add("handler");
        });
        assertEquals(101, open("/ws").status());
        assertEquals(Arrays.asList("async", "after", "async returned", "handler"), log);
        assertEquals(before.get(), handler.get());
    }

    // SEC-WS-001 AC-4
    @Test(timeout = 20000)
    public void asyncMiddlewareAnswersOrFailsFromAnotherThread() {
        t.app().useAsync("/deny", (req, res, next) -> elsewhere(() -> {
            Thread.sleep(100);
            res.status(403).end();
        }));
        t.app().useAsync("/reject", (req, res, next) -> elsewhere(() -> {
            throw new HttpException(429);
        }));
        t.app().useAsync("/rejected", (req, res, next) -> Deferred.rejected(new HttpException(409)));
        for (String path : new String[] {"/deny", "/reject", "/rejected"}) {
            t.app().ws(path, (req, ws) -> log.add("handler"));
        }
        assertEquals(403, refused("/deny"));
        assertEquals(429, refused("/reject"));
        assertEquals(409, refused("/rejected"));
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-4: a middleware that neither continues nor answers opens nothing and holds no thread.
    @Test(timeout = 20000)
    public void middlewareThatDoesNothingOpensNoSession() {
        t.app().use("/plain", (req, res, next) -> { });
        t.app().useAsync("/async", (req, res, next) -> Deferred.resolved());
        t.app().ws("/plain", (req, ws) -> log.add("handler"));
        t.app().ws("/async", (req, ws) -> log.add("handler"));
        assertEquals(200, refused("/plain"));
        assertEquals(200, refused("/async"));
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-4: a disconnect ends the wait for a Deferred that never settles.
    @Test(timeout = 20000)
    public void shutdownEndsTheWaitForAPendingDeferred() throws Exception {
        t.app().useAsync((req, res, next) -> Deferred.pending());
        t.app().ws("/ws", (req, ws) -> log.add("handler"));
        t.start();
        java.util.concurrent.Future<ClientResponse> request = adapter.submit(ClientRequest.upgrade("/ws"));
        Thread.sleep(200);
        t.app().shutdown(1, TimeUnit.SECONDS);
        try {
            assertTrue(request.get(10, TimeUnit.SECONDS).status() != 101);
        } catch (java.util.concurrent.ExecutionException aborted) {
            assertTrue(String.valueOf(aborted.getCause()), true);
        }
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-5
    @Test(timeout = 20000)
    public void paramCallbacksRun() throws Exception {
        t.app().param("room", (req, res, next, value, name) -> {
            log.add("app.param " + name + "=" + value);
            if (value.contains("closed")) {
                res.status(403).end();
            } else {
                next.run();
            }
        });
        Router router = Router.create();
        router.param("part", (req, res, next, value, name) -> {
            log.add("router.param " + name + "=" + value);
            next.run();
        });
        router.use("/:part", mark("guard"));
        t.app().use("/ws", router);
        t.app().ws("/ws/:room", (req, ws) -> log.add("handler"));

        assertEquals(101, open("/ws/a").status());
        assertEquals(Arrays.asList("router.param part=[a]", "guard", "app.param room=[a]", "handler"), log);
        log.clear();
        assertEquals(403, refused("/ws/closed"));
        assertTrue(!log.contains("handler"));
    }

    // SEC-WS-001 AC-5: a callback that skips the route skips the upgrade.
    @Test(timeout = 20000)
    public void aParamCallbackThatSkipsTheRouteIs404() {
        t.app().param("room", (req, res, next, value, name) -> next.route());
        t.app().ws("/ws/:room", (req, ws) -> log.add("handler"));
        assertEquals(404, refused("/ws/a"));
        assertEquals(Collections.emptyList(), log);
    }

    // SEC-WS-001 AC-1: an error keeps the JSON error path and runs onError.
    @Test(timeout = 20000)
    public void errorsTakeTheErrorPath() {
        t.app().onError((error, req, res) -> log.add("onError"));
        Router router = Router.create();
        router.use((req, res, next) -> {
            throw new HttpException(418);
        });
        t.app().use("/ws", router);
        t.app().ws("/ws", (req, ws) -> log.add("handler"));
        t.start();
        ClientResponse answer = adapter.send(ClientRequest.upgrade("/ws"));
        assertEquals(418, answer.status());
        assertEquals("application/json; charset=UTF-8", answer.header("Content-Type"));
        assertNull(answer.header("Upgrade"));
        assertEquals(Collections.singletonList("onError"), log);
    }

    // SEC-ROUTE-001 AC-13: a ws route folds the letter case alike, so only a value with folded letters is refused
    @Test
    public void aFoldedPrefixRunsUnlessItCapturesAValue() throws Exception {
        t.app().use("/\u017Fecret", mark("prefix"));
        t.app().ws("/secret/:name", (req, ws) -> { });
        t.app().use("/\u017Fecret/closed/:name", mark("capture"));
        t.app().ws("/secret/closed/:name", (req, ws) -> { });
        t.start();
        assertEquals(101, open("/secret/Kim").status());
        assertEquals(Collections.singletonList("prefix"), log);
        assertEquals(400, refused("/secret/closed/Kim"));
        assertEquals(Arrays.asList("prefix", "prefix"), log);
    }
}
