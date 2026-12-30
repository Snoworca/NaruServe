package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.AccessLogOptions;
import com.snoworca.naruserve.AsyncRouteHandler;
import com.snoworca.naruserve.Deferred;
import com.snoworca.naruserve.ErrorMiddleware;
import com.snoworca.naruserve.ParamHandler;
import com.snoworca.naruserve.Router;
import com.snoworca.naruserve.AppState;
import com.snoworca.naruserve.Configurer;
import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.ErrorHandler;
import com.snoworca.naruserve.LifecycleCallback;
import com.snoworca.naruserve.Logger;
import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.MethodSet;
import com.snoworca.naruserve.Middleware;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.RouteBuilder;
import com.snoworca.naruserve.RouteHandler;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.Test;

/** NEW-state guard. SDS-AC-n cites docs/sds/2026-10-19.naruserve.naruserve-v1-wave-4-3.sds.md. */
public class AppLifecycleGuardTest {

    private static final RouteHandler H = (req, res) -> { };
    private static final Middleware MW = (req, res, next) -> next.run();

    private static DefaultRestApp newApp() {
        return (DefaultRestApp) RestApp.builder().httpAdapter(new InMemoryHttpAdapter())
                .jsonCodec(new StubJsonCodec()).build();
    }

    /** Configuration/WS guards only (CON-APP-010 AC-3 AC-5), run against {@code app} and a RouteBuilder obtained in NEW. */
    private static Map<String, Consumer<DefaultRestApp>> guardedCalls(RouteBuilder early) {
        Map<String, Consumer<DefaultRestApp>> c = new LinkedHashMap<>();
        c.put("accessLog", a -> a.accessLog(o -> o.enabled(false)));
        c.put("logger", a -> a.logger(new ConsoleLogger()));
        c.put("onStart", a -> a.onStart(ctx -> { }));
        c.put("onStop", a -> a.onStop(ctx -> { }));
        c.put("onError", a -> a.onError((e, req, res) -> { }));
        c.put("routerPolicy", a -> a.routerPolicy(RouterPolicy.strict()));
        c.put("server", a -> a.server(o -> { }));
        c.put("ws", a -> a.ws("/ws", (req, ws) -> { }));
        c.put("webSocket", a -> a.webSocket(o -> { }));
        c.put("sse", a -> a.sse(o -> { }));
        c.put("jsonCodec", a -> a.jsonCodec(new StubJsonCodec()));
        c.put("multipart", a -> a.multipart(o -> { }));
        c.put("group", a -> a.group("/group", g -> { }));
        return c;
    }

    private static List<String> rejectAll(DefaultRestApp app, RouteBuilder early, AppState state) {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, Consumer<DefaultRestApp>> e : guardedCalls(early).entrySet()) {
            String method = e.getKey().trim();
            try {
                e.getValue().accept(app);
                problems.add(e.getKey() + " accepted in " + state);
            } catch (IllegalStateException ex) {
                String m = String.valueOf(ex.getMessage());
                if (!m.contains(method) || !m.contains(state.name())) {
                    problems.add(e.getKey() + " message lacks method or state: " + m);
                }
            }
        }
        return problems;
    }

    // SDS-AC-3; FR-APP-002 AC-3
    @Test
    public void configurationAndWebSocketMethodsRemainRefusedOutsideNewNamingMethodAndState() {
        DefaultRestApp app = newApp();
        RouteBuilder early = app.route("/b");
        Logger original = app.logger();
        app.get("/x", H);
        List<String> problems = new ArrayList<>();
        // A state is added only after its rejectAll returned: a callback that dies on a non-ISE exception (which
        // the lifecycle error logging would swallow in STOPPING) or never runs leaves it missing.
        List<AppState> completed = new ArrayList<>();
        app.onStart(ctx -> {
            problems.addAll(rejectAll(app, early, AppState.STARTING));
            completed.add(AppState.STARTING);
        });
        app.onStop(ctx -> {
            problems.addAll(rejectAll(app, early, AppState.STOPPING));
            completed.add(AppState.STOPPING);
        });
        app.listen(0);
        problems.addAll(rejectAll(app, early, AppState.RUNNING));
        app.shutdown(1, TimeUnit.SECONDS);
        problems.addAll(rejectAll(app, early, AppState.TERMINATED));
        assertEquals(new ArrayList<String>(), problems);
        assertEquals(java.util.Arrays.asList(AppState.STARTING, AppState.STOPPING), completed);
        // The refused calls changed nothing.
        assertEquals(1, app.registrations().size());
        assertSame(original, app.logger());
    }

    // SDS-AC-3; FR-APP-002 AC-3
    @Test
    public void sdsAc3_FR_APP_002_AC3_requireConfigurableNamesMethodAndStateAndPassesInNew() {
        AppLifecycle lifecycle = new AppLifecycle();
        assertEquals(AppState.NEW, lifecycle.state());
        lifecycle.requireConfigurable("get");
        lifecycle.beginStart();
        try {
            lifecycle.requireConfigurable("routerPolicy");
            fail("routerPolicy accepted in STARTING");
        } catch (IllegalStateException e) {
            assertEquals("routerPolicy not allowed in state STARTING", e.getMessage());
        }
    }

    private static Object argFor(Class<?> type) {
        if (type == String.class) {
            return "/r";
        }
        if (type == RouteHandler.class) {
            return H;
        }
        if (type == Middleware.class) { return MW; }
        if (type == Middleware[].class) { return new Middleware[]{MW}; }
        if (type == Object.class) { return "/r"; }
        if (type == Router.class) { return Router.create(); }
        if (type == ParamHandler.class) { return (ParamHandler) (q, s, n, value, name) -> n.run(); }
        if (type == ErrorMiddleware.class) { return (ErrorMiddleware) (e, q, s, n) -> n.error(e); }
        if (type == AsyncRouteHandler.class) {
            return (AsyncRouteHandler) (q, s, n) -> { n.run(); return Deferred.resolved(); };
        }
        if (type == Method.class) {
            return Method.GET;
        }
        if (type == MethodSet.class) {
            return MethodSet.of(Method.GET);
        }
        if (type == ErrorHandler.class) {
            return (ErrorHandler) (e, req, res) -> { };
        }
        if (type == LifecycleCallback.class) {
            return (LifecycleCallback) ctx -> { };
        }
        if (type == Logger.class) {
            return new ConsoleLogger();
        }
        if (type == Configurer.class) {
            return (Configurer<Object>) o -> { };
        }
        if (type == RouterPolicy.class) {
            return RouterPolicy.strict();
        }
        // wave 5: IR-JSON-002 AC-1, AC-2 put jsonCodec and jsonLimit under the same guard
        if (type == com.snoworca.naruserve.spi.JsonCodec.class) {
            return new StubJsonCodec();
        }
        if (type == long.class) {
            return 5L;
        }
        // wave 5: IR-ENGINE-001 AC-1 puts trustProxy under the same guard
        if (type == boolean.class) {
            return true;
        }
        // wave 6: IR-STATIC-001 AC-5 puts both staticFiles overloads and defaultCache under the same guard
        if (type == java.io.File.class) {
            return new java.io.File("public");
        }
        if (type == com.snoworca.naruserve.CachePolicy.class) {
            return com.snoworca.naruserve.CachePolicy.noCache();
        }
        // wave 7: IR-WS-001 AC-3 puts ws and webSocket under the same guard
        if (type == com.snoworca.naruserve.WebSocketHandler.class) {
            return (com.snoworca.naruserve.WebSocketHandler) (req, ws) -> { };
        }
        // 0.11.0: IR-APP-008 AC-2 and IR-ENGINE-003 AC-1 put onRegistration, trustProxyHops and trustProxyCidrs
        // under the same guard
        if (type == com.snoworca.naruserve.RegistrationListener.class) {
            return (com.snoworca.naruserve.RegistrationListener) r -> { };
        }
        if (type == int.class) {
            return 1;
        }
        if (type == String[].class) {
            return new String[] {"10.0.0.0/8"};
        }
        throw new AssertionError("no test argument for " + type);
    }

    private static Object[] argsFor(java.lang.reflect.Method m) {
        Class<?>[] types = m.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            if (i == 0 && (m.getName().equals("method") || m.getName().equals("methodAsync"))) args[i] = "GET";
            else args[i] = argFor(types[i]);
        }
        return args;
    }

    // SDS-AC-4; FR-APP-002 AC-4; CON-APP-002 AC-1; re-pointed to IR-STATIC-001 AC-5: multipart, formLimit, both staticFiles overloads,
    // defaultCache and mimeTypes().register are refused after listen(); IR-APP-009 AC-4 adds rawBodyLimit
    @Test
    public void reflectionPartitionsEveryMutationIntoLiveHttpAndGuardedConfiguration() throws Exception {
        // CON-APP-010 AC-3 AC-5; FR-APP-021 AC-3 AC-4: inspect inherited erased-generic registrations too.
        DefaultRestApp app = newApp();
        RouteBuilder early = app.route("/b");
        app.listen(0);
        assertEquals(AppState.RUNNING, app.state());
        java.util.Set<String> http = new java.util.TreeSet<>(java.util.Arrays.asList(
                "route", "get", "post", "put", "patch", "delete", "head", "options", "use", "param",
                "method", "methodAsync", "getAsync", "useAsync"));
        java.util.Set<String> configuration = new java.util.TreeSet<>(java.util.Arrays.asList(
                "group", "cors", "routerPolicy", "onError", "onStart", "onStop", "logger", "accessLog",
                "jsonCodec", "jsonLimit", "server", "trustProxy", "multipart", "formLimit", "staticFiles",
                "defaultCache", "ws", "webSocket", "sse",
                // 0.11.0: IR-APP-008 AC-2 (onRegistration) and IR-ENGINE-003 AC-1 (trustProxyHops, trustProxyCidrs)
                "onRegistration", "trustProxyHops", "trustProxyCidrs",
                // 0.12.0: IR-APP-009 AC-4 (rawBodyLimit)
                "rawBodyLimit",
                // 0.13.1: SEC-APP-031 AC-3 (errorDetails)
                "errorDetails",
                // 0.13.1: SEC-HTTP-011 AC-3 (parameterLimit)
                "parameterLimit"));
        java.util.Set<String> observedHttp = new java.util.TreeSet<>(), observedConfiguration = new java.util.TreeSet<>();
        int checked = 0;
        for (java.lang.reflect.Method m : RestApp.class.getMethods()) {
            if (Modifier.isStatic(m.getModifiers()) || m.isSynthetic()) continue;
            Class<?> returns = m.getReturnType();
            if (returns != RestApp.class && returns != RouteBuilder.class && m.getDeclaringClass() != com.snoworca.naruserve.HttpRoutes.class) continue;
            checked++;
            assertTrue("unclassified mutation " + m, http.contains(m.getName()) || configuration.contains(m.getName()));
            boolean live = http.contains(m.getName());
            (live ? observedHttp : observedConfiguration).add(m.getName());
            try {
                Object result = m.invoke(app, argsFor(m));
                if (!live) fail("configuration accepted in RUNNING: " + m);
                if (returns == RouteBuilder.class) assertTrue(result instanceof RouteBuilder);
                else assertSame(m.toString(), app, result);
            } catch (InvocationTargetException e) {
                if (live) throw new AssertionError("live HTTP mutation refused: " + m, e.getCause());
                assertTrue(m + " threw " + e.getCause(), e.getCause() instanceof IllegalStateException);
                assertTrue(e.getCause().getMessage(), e.getCause().getMessage().contains(m.getName()));
                assertTrue(e.getCause().getMessage(), e.getCause().getMessage().contains("RUNNING"));
            }
        }
        for (java.lang.reflect.Method m : RouteBuilder.class.getMethods()) {
            assertEquals(m.toString(), RouteBuilder.class, m.getReturnType());
            checked++;
            try { assertSame(m.toString(), early, m.invoke(early, argsFor(m))); }
            catch (InvocationTargetException e) { throw new AssertionError("live builder mutation refused: " + m, e.getCause()); }
        }
        assertEquals(http, observedHttp);
        assertEquals(configuration, observedConfiguration);
        // IR-APP-008 AC-2: the refused configuration calls (onRegistration among them) recorded nothing
        java.util.EnumSet<com.snoworca.naruserve.RegistrationKind> configurationKinds = java.util.EnumSet.of(
                com.snoworca.naruserve.RegistrationKind.CORS, com.snoworca.naruserve.RegistrationKind.STATIC,
                com.snoworca.naruserve.RegistrationKind.GROUP, com.snoworca.naruserve.RegistrationKind.WEBSOCKET);
        for (com.snoworca.naruserve.Registration r : app.registrations()) {
            assertFalse(r.getKind() + " " + r.getPath(), configurationKinds.contains(r.getKind()));
            assertFalse("onError recorded after listen", r.getTarget() instanceof com.snoworca.naruserve.ErrorHandler);
        }
        assertTrue("exhaustive mutations checked " + checked, checked >= 70);
        try { app.mimeTypes().register("webp", "image/webp"); fail("mimeTypes().register accepted in RUNNING"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("RUNNING")); }
        // An inherited async registration and the String-builder path are visible to real requests after listen.
        app.getAsync("/live-async", (q, s, n) -> { s.send("async"); return Deferred.resolved(); });
        app.route("/live-builder").get((q, s) -> s.send("builder"));
        InMemoryHttpAdapter transport = (InMemoryHttpAdapter) app.httpAdapter();
        assertEquals("async", transport.send(InMemoryHttpAdapter.ClientRequest.of("GET", "/live-async")).text());
        assertEquals("builder", transport.send(InMemoryHttpAdapter.ClientRequest.of("GET", "/live-builder")).text());
        app.shutdown(1, TimeUnit.SECONDS);
        assertEquals(AppState.TERMINATED, app.state());
    }
    // CON-APP-010 AC-3 AC-5; FR-APP-021 AC-4: advanced path builders retain application shutdown guards.
    @Test
    public void advancedAndStringBuildersRejectCallbacksAfterApplicationTermination() {
        DefaultRestApp app = newApp();
        RouteBuilder stringBuilder = app.route("/string");
        RouteBuilder advancedBuilder = app.route((Object) new String[]{"/advanced"});
        app.listen(0);
        app.shutdown(1, TimeUnit.SECONDS);
        assertEquals(AppState.TERMINATED, app.state());
        for (RouteBuilder builder : new RouteBuilder[]{stringBuilder, advancedBuilder}) {
            try {
                builder.get((req, res) -> res.send("late"));
                fail(builder.getClass().getName() + " accepted callback after TERMINATED");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("TERMINATED"));
            }
        }
    }

    // SEC-APP-002 AC-5: a watcher cannot shut the app down under the registration it is deciding on (app.shutdown
    // as well as ServerHandle.shutdown).
    @Test
    public void SEC_APP_002_AC5_watcherCannotShutDownTheAppMidRegistration() {
        DefaultRestApp app = newApp();
        List<String> outcome = new ArrayList<>();
        app.onRegistration(reg -> {
            try {
                app.shutdown(0, TimeUnit.SECONDS);
                outcome.add("shut down");
            } catch (IllegalStateException e) {
                outcome.add("refused");
            }
        });
        app.get("/w", H);
        assertEquals(java.util.Collections.singletonList("refused"), outcome);
        assertEquals(AppState.NEW, app.state());
        assertEquals(1, app.registrations().size());
        app.shutdown(1, TimeUnit.SECONDS);
    }

    // SEC-APP-002: a watcher on app A that calls into app B while another thread registers on B (it holds B's monitor
    // and waits for the registration lock the watcher's thread holds) fails fast with IllegalStateException instead of
    // deadlocking.
    @Test
    public void SEC_APP_002_watcherCallingAnotherAppFailsFastInsteadOfDeadlocking() throws Exception {
        DefaultRestApp a = newApp();
        DefaultRestApp b = newApp();
        java.util.concurrent.CountDownLatch inWatcher = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Thread> registrar = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> outcome = new java.util.concurrent.atomic.AtomicReference<>();
        a.onRegistration(reg -> {
            inWatcher.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            Thread t2;
            while ((t2 = registrar.get()) == null || t2.getState() != Thread.State.BLOCKED) {
                if (System.nanoTime() > deadline) {
                    outcome.set("registrar never blocked");
                    return;
                }
                Thread.yield();
            }
            try {
                b.trustProxyHops(1);
                outcome.set("called");
            } catch (IllegalStateException e) {
                outcome.set("refused");
            }
        });
        Thread t1 = new Thread(() -> a.get("/x", H), "watcher-thread");
        t1.setDaemon(true);
        t1.start();
        assertTrue(inWatcher.await(10, TimeUnit.SECONDS));
        Thread t2 = new Thread(() -> b.get("/y", H), "b-registrar");
        t2.setDaemon(true);
        registrar.set(t2);
        t2.start();
        t1.join(10_000);
        t2.join(10_000);
        assertFalse("watcher thread deadlocked", t1.isAlive());
        assertFalse("b registrar deadlocked", t2.isAlive());
        assertEquals("refused", outcome.get());
        assertEquals(1, b.registrations().size());
    }

    // SEC-APP-002: the apps mounting a Router are locked in one total order (creation order), never by identity hash
    // alone, so two Routers mounted in the same apps in opposite orders cannot invert the monitor order.
    @Test
    public void SEC_APP_002_routerOwnersAreLockedInCreationOrder() {
        List<DefaultRestApp> apps = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            apps.add(newApp());
        }
        DefaultRouter shared = (DefaultRouter) Router.create();
        for (int i = apps.size() - 1; i >= 0; i--) {
            apps.get(i).use("/r" + i, shared);
        }
        List<Object> owners;
        synchronized (RegistrationLog.LOCK) {
            owners = RegistrationLog.owners(shared);
        }
        assertEquals(new ArrayList<Object>(apps), owners);
    }

    // FR-APP-026 (M1-F04): a shared Router must not keep the apps it was mounted in reachable. Never-started apps that
    // the caller dropped, and shut-down ones, are collectable without any later registration on the Router.
    @Test
    public void FR_APP_026_sharedRouterDoesNotRetainDroppedApps() throws Exception {
        DefaultRouter shared = (DefaultRouter) Router.create();
        List<java.lang.ref.WeakReference<DefaultRestApp>> never = mountDropped(shared, 30, false);
        List<java.lang.ref.WeakReference<DefaultRestApp>> stopped = mountDropped(shared, 10, true);
        assertEquals("never-started apps still reachable through the shared Router", 0, reachableAfterGc(never));
        assertEquals("shut-down apps still reachable through the shared Router", 0, reachableAfterGc(stopped));
        shared.get("/later", H);
        DefaultRestApp live = newApp();
        live.use("/live", shared);
        shared.get("/after", H);
        synchronized (RegistrationLog.LOCK) {
            assertEquals(java.util.Collections.<Object>singletonList(live), RegistrationLog.owners(shared));
        }
    }

    private static List<java.lang.ref.WeakReference<DefaultRestApp>> mountDropped(DefaultRouter shared, int n,
            boolean startAndStop) throws Exception {
        List<java.lang.ref.WeakReference<DefaultRestApp>> refs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            DefaultRestApp app = newApp();
            app.use("/r", shared);
            if (startAndStop) {
                app.listen(0);
                app.shutdown(5, TimeUnit.SECONDS);
            }
            refs.add(new java.lang.ref.WeakReference<>(app));
        }
        return refs;
    }

    /** Polls System.gc() until every reference is cleared or a 10 s deadline passes; returns how many remain. */
    private static int reachableAfterGc(List<java.lang.ref.WeakReference<DefaultRestApp>> refs)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        int alive;
        do {
            System.gc();
            alive = 0;
            for (java.lang.ref.WeakReference<DefaultRestApp> r : refs) {
                if (r.get() != null) {
                    alive++;
                }
            }
            if (alive == 0) {
                return 0;
            }
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        return alive;
    }

}
