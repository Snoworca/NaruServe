package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;

import com.snoworca.naruserve.internal.DefaultRestApp;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Test;

/** A check that a value grants for never lets a route serve another value, whatever stands in front of its prefix. */
// @req SEC-ROUTE-002
public class NestedCoveringTest {

    private static final String GRANTED = "granted";

    /** Marks the request of the owner of "mine"; the route below serves marked requests only. */
    private static final Middleware CHECK = (req, res, next) -> {
        if ("mine".equals(req.param("id"))) {
            req.attribute(GRANTED, true);
        }
        next.run();
    };

    private static RestApp app() {
        return new DefaultRestApp();
    }

    private static Router router(boolean mergeParams, Object prefix, Object layer) {
        Router router = Router.create(mergeParams);
        if (layer instanceof Router) {
            router.use(prefix, (Router) layer);
        } else {
            router.use(prefix, (Middleware) layer);
        }
        return router;
    }

    private static int status(RestApp app, String route, String path) {
        app.get(route, (req, res) -> {
            if (req.attributeAs(GRANTED, Boolean.class) == null) {
                res.status(403).end();
            } else {
                res.send(req.param("id"));
            }
        });
        ((DefaultRestApp) app).freeze();
        InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
        adapter.bind("127.0.0.1", 0, ((DefaultRestApp) app).dispatcher());
        return adapter.send(ClientRequest.of("GET", path)).status();
    }

    private static RestApp merging() {
        return app().routerPolicy(RouterPolicy.builder().mergeSlashes(true).build());
    }

    // SEC-ROUTE-002 AC-1
    @Test
    public void aMergedPathIsCutAsTheRouteCutsIt() {
        String route = "/:k/:x{/:a}@:id";
        for (String[] prefix : new String[][] {{"/my docs", "/my%20docs"}, {"/R%26D", "/R&D"}, {"/\uBB38", "/%EB%AC%B8"}}) {
            assertEquals(400, status(merging().use(prefix[0] + "/:x{/:a}@:id", CHECK), route, // SEC-ROUTE-001 AC-9
                    prefix[1] + "/x@mine//v@victim%40"));
            assertEquals(403, status(merging().use(prefix[0] + "/:x{/:a}@:id", CHECK), route,
                    prefix[1] + "/x@mine//v@victim"));
            assertEquals(200, status(merging().use(prefix[0] + "/:x{/:a}@:id", CHECK), route,
                    prefix[1] + "//x//v@mine"));
        }
        assertEquals(400, status(app().use("/\uBB38/:id", CHECK), "/:k/:id", "/%EB%AC%B8//mine"));
    }

    // SEC-ROUTE-002 AC-1
    @Test
    public void aPatternStillReadsThePathAsSent() {
        Pattern pattern = Pattern.compile("^/files/(?<id>\\w+)(?=/|$)");
        assertEquals(200, status(merging().use(pattern, CHECK), "/files/:id", "/files/mine"));
        assertEquals(400, status(merging().use(pattern, CHECK), "/files/:id", "/files//mine"));
    }

    // SEC-ROUTE-002 AC-2
    @Test
    public void aPrefixBelowAMovableMountIsNotComparedInAnotherSpelling() {
        Router inner = router(false, "/%40me/:id", CHECK);
        String path = "/files/%40me/victim/@me/mine";
        List<Object> mounts = Arrays.asList("/files{/:x/:y}", "/files/*x", Arrays.asList("/files/:x/:y", "/files"),
                Pattern.compile("^/files(/[^/]+/[^/]+)?(?=/|$)"));
        for (Object mount : mounts) {
            String request = "/files/*x".equals(mount) ? "/files/a/%40me/victim/@me/mine" : path;
            String route = "/files/*x".equals(mount) ? "/files/:x/%40me/:id{/*r}" : "/files{/:x/:y}/%40me/:id{/*r}";
            int status = status(app().use(mount, inner), route, request);
            assertEquals(String.valueOf(mount), "/files/*x".equals(mount) ? 403 : 400, status);
        }
        // the enclosing mount counts through a Router in between, too
        assertEquals(400, status(app().use("/files{/:x/:y}", router(false, "/", inner)),
                "/files{/:x/:y}/%40me/:id{/*r}", path));
        assertEquals(200, status(app().use("/files{/:x/:y}", inner), "/files{/:x/:y}/%40me/:id", "/files/a/b/%40me/mine"));
    }

    // SEC-ROUTE-002 AC-3
    @Test
    public void aValueInheritedFromAMovableMountIsNotCheckedForAnotherSpelling() {
        String mount = "/files{/:a/:b}/:id";
        for (String[] c : new String[][] {{"/%40me", "/%40me", "/@me"}, {"/me", "/me", "/%6De"}}) {
            Router inner = router(true, c[0], CHECK);
            assertEquals(400, status(app().use(mount, inner), "/files{/:a/:b}/:id" + c[1] + "{/*r}",
                    "/files/victim" + c[1] + "/mine" + c[2]));
            assertEquals(200, status(app().use(mount, inner), "/files{/:a/:b}/:id" + c[1] + "{/*r}",
                    "/files/mine" + c[1]));
        }
        assertEquals(200, status(app().use("/files/:id", router(true, "/me", CHECK)), "/files/:id/:k", "/files/mine/%6De"));
    }

    // SEC-ROUTE-002 AC-4
    @Test
    public void aRouterReachedInAnotherSpellingBelowAMovableMountIsRefused() {
        Router check = router(false, "/:id", CHECK);
        String route = "/files{/:x/:y}/%40me/:id{/*r}";
        assertEquals(400, status(app().use("/files{/:x/:y}", router(false, "/%40me", check)), route,
                "/files/%40me/victim/@me/mine"));
        assertEquals(400, status(app().use("/files{/%40me/v}/%40me", check), "/files{/%40me/v}/%40me/:id{/*r}",
                "/files/%40me/v/@me/mine"));
        assertEquals(200, status(app().use("/files", router(false, "/%40me", check)), "/files/:k/:id", "/files/@me/mine"));
        Middleware deny = (req, res, next) -> res.status(401).end();
        assertEquals(401, status(app().use("/files{/:lang}", router(false, "/private", deny)), "/*id", "/files/ko/%70rivate/x"));
    }

    // SEC-ROUTE-002 AC-7
    @Test
    public void aRouterReachedInAnotherSpellingCapturesNothingFromRepeatedSlashes() {
        Router inner = router(false, "{/:p}/:id", CHECK);
        assertEquals(400, status(app().use("/\uBB38", inner), "/%EB%AC%B8{/:p}/:id{/*r}", "/%EB%AC%B8/victim//mine"));
        assertEquals(400, status(app().use("/files", inner), "/:k{/:p}/:id{/*r}", "/%66iles/victim//mine"));
        assertEquals(400, status(app().use("/\uBB38", router(false, "/", inner)), "/%EB%AC%B8{/:p}/:id{/*r}",
                "/%EB%AC%B8/victim//mine"));
        assertEquals(200, status(app().use("/\uBB38", inner), "/%EB%AC%B8{/:p}/:id", "/%EB%AC%B8/a/mine"));
        String route = "/%EB%AC%B8{/:a/:b}/:id/edit{/*r}";
        for (Object edit : Arrays.asList(router(true, "/edit", CHECK), router(true, "/edit", router(true, "/", CHECK)))) {
            assertEquals(400, status(app().use("/\uBB38{/:a/:b}/:id", (Router) edit), route, "/%EB%AC%B8/victim/edit/mine//edit"));
            assertEquals(200, status(app().use("/\uBB38{/:a/:b}/:id", (Router) edit), route, "/%EB%AC%B8/mine/edit"));
        }
        Middleware deny = (req, res, next) -> res.status(401).end();
        assertEquals(401, status(app().use("/\uBB38", router(false, "/private", deny)), "/*id", "/%EB%AC%B8//private//x"));
    }

    // SEC-ROUTE-002 AC-7
    @Test
    public void aPatternMountAndAMergedRouteDoNotReadRepeatedSlashesApart() {
        for (String[] c : new String[][] {{"files", "/me", "me"}, {"%EB%AC%B8", "/\uBB38", "%EB%AC%B8"}}) {
            Pattern mount = Pattern.compile("^/" + c[0] + "(?:/(?<a>[^/]+)/(?<b>[^/]+))?/(?<id>[^/]+)(?=/|$)");
            String route = "/" + c[0] + "{/:a/:b}/:id/" + c[2] + "{/*r}";
            assertEquals(400, status(merging().use(mount, router(true, c[1], CHECK)), route,
                    "/" + c[0] + "/mine/" + c[2] + "//" + c[2] + "/" + c[2]));
            assertEquals(200, status(merging().use(mount, router(true, c[1], CHECK)), route, "/" + c[0] + "/mine/" + c[2]));
        }
    }

    // SEC-ROUTE-002 AC-8
    @Test
    public void aRouterReachedInAnotherSpellingRefusesAPrefixWithTwoSpellings() {
        Router inner = router(false, "{/a|b}/:id", CHECK);
        String route = "/%EB%AC%B8{/a%7Cb}/:id{/*r}";
        assertEquals(400, status(app().use("/\uBB38", inner), route, "/%EB%AC%B8/a|b/mine"));
        assertEquals(400, status(app().use("/\uBB38", router(false, "/", inner)), route, "/%EB%AC%B8/a|b/mine"));
        assertEquals(400, status(app().use("/\uBB38", router(false, "{/a|b/%40me}", router(false, "/:id", CHECK))),
                "/%EB%AC%B8{/a%7Cb/%40me}/:id{/*r}", "/%EB%AC%B8/a|b/%40me/mine"));
        assertEquals(200, status(app().use("/files", inner), "/files{/a|b}/:id", "/files/a|b/mine"));
        assertEquals(200, status(app().use("/\uBB38", router(false, "/a|b/:id", CHECK)), "/%EB%AC%B8/a%7Cb/:id",
                "/%EB%AC%B8/a%7Cb/mine"));
    }

    // SEC-ROUTE-002 AC-9
    @Test
    public void belowAMountWithTwoSpellingsOnlyTheRawPathCounts() {
        Router inner = router(false, "/\uBB38/:id", CHECK);
        String route = "{/:p/a%7Cb}/%EB%AC%B8/:id{/*r}";
        assertEquals(400, status(app().use("{/:p/a|b}", inner), route, "/%EB%AC%B8/a|b/%EB%AC%B8/mine"));
        assertEquals(400, status(app().use("{/:p/a|b}", router(false, "/", inner)), route, "/%EB%AC%B8/a|b/%EB%AC%B8/mine"));
        assertEquals(200, status(app().use("{/:p/a|b}", router(false, "/files/:id", CHECK)), "{/:p/a|b}/files/:id", "/x/a|b/files/mine"));
        assertEquals(200, status(app().use("/a|b", inner), "/a|b/%EB%AC%B8/:id", "/a|b/%EB%AC%B8/mine"));
        Router inheriting = router(true, "/\uBB38", CHECK);
        String cut = "/:p%7C:id/%EB%AC%B8{/*r}";
        assertEquals(400, status(app().use("/:p\\|:id", inheriting), cut, "/x%7Cvictim|mine/%EB%AC%B8"));
        assertEquals(400, status(app().use("/:p\\|:id", router(true, "/", inheriting)), cut, "/x%7Cvictim|mine/%EB%AC%B8"));
        assertEquals(200, status(app().use("/:p\\|:id", router(true, "/files", CHECK)), "/:p\\|:id/files", "/x|mine/files"));
    }

    // SEC-ROUTE-002 AC-6: the documented example, and the check on the route itself
    @Test
    public void aCheckOnTheRouteReadsTheValueOfTheHandler() {
        String route = "/w/*dir/:id{/:tab}";
        assertEquals(200, status(app().use("/w/*dir/:id", CHECK), route, "/w/a/b/mine"));
        assertEquals(403, status(app().get(route, CHECK, (req, res, next) -> next.run()), route, "/w/a/b/mine"));
    }
}
