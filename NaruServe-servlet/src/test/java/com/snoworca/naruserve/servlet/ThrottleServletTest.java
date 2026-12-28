package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ExchangeTap;
import com.snoworca.naruserve.testing.ThrottleCases;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;

/** What ends the wait of a throttled transfer on Jetty. */
public class ThrottleServletTest {

    @Rule
    public final ContainerRule web = new ContainerRule();
    @Rule
    public final ContainerRule plainWeb = new ContainerRule();

    private final ServletAdapter adapter = new ServletAdapter();
    private final ExchangeTap tap = new ExchangeTap(adapter);
    private final ThrottleCases cases = new ThrottleCases();

    private RestApp start() throws Exception {
        RestApp app = SharedApp.listen(tap, cases::define);
        web.servlet(new NaruServeServlet(adapter, InitParams.prefix("/*")), "/*");
        return app;
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC5_AC6_anAbortEndsTheWaitAtOnce() throws Exception { // REL-HTTP-001 AC-5, REL-HTTP-001 AC-6
        RestApp app = start();
        try {
            cases.exerciseAbort(web.port(), t -> t.response().abort(null));
            cases.exerciseAbort(web.port(), t -> tap.exchange().abort());
        } finally {
            app.shutdown(5, TimeUnit.SECONDS);
        }
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC9_aShutdownEndsEveryWait() throws Exception { // REL-HTTP-001 AC-9
        RestApp app = start();
        cases.exerciseShutdown(web.port(), app);
    }

    @Test(timeout = 60000)
    public void REL_HTTP_001_AC10_aShutdownTimeoutCutsAThrottledTransferLikeAnyOther() throws Exception { // REL-HTTP-001 AC-10
        long without = cutOff(plainWeb, false);
        long with = cutOff(web, true);
        assertTrue(with + " ns, without a throttle " + without, with <= without + TimeUnit.SECONDS.toNanos(1));
    }

    private static long cutOff(ContainerRule container, boolean throttled) throws Exception {
        ServletAdapter own = new ServletAdapter();
        RestApp app = RestApp.builder().httpAdapter(own).jsonCodec(SharedApp.CODEC).build();
        return ThrottleCases.cutOff(app, () -> {
            app.listen(0);
            container.servlet(new NaruServeServlet(own, InitParams.prefix("/*")), "/*");
            return container.port();
        }, throttled);
    }
}
