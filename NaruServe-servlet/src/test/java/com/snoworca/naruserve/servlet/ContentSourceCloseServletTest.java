package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.ClosingSource;
import com.snoworca.naruserve.testing.HelperThreads;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;

/** The closes of a ContentSource on the Servlet adapter: inside the handler, late, timed out, stopped and cut. */
public class ContentSourceCloseServletTest {

    private static final List<String> READ_AND_CLOSED =
            Arrays.asList("open(0)", "read", "stream.close", "source.close");
    private static final List<String> OPENED_AND_CLOSED = Arrays.asList("open(0)", "stream.close", "source.close");

    @Rule
    public final HelperThreads threads = new HelperThreads();

    /** Serves {@code source} at {@code /now} inside the handler and at {@code /late} after it returned. */
    private void routes(RestApp app, ClosingSource source, CountDownLatch aborted) {
        app.get("/now", (req, res) -> {
            res.onAbort(aborted::countDown);
            res.file(source, "text/plain");
        });
        app.get("/late", (req, res, next) -> {
            res.onAbort(aborted::countDown);
            threads.create("late-answer", () -> {
                try {
                    res.file(source, "text/plain");
                } catch (IllegalStateException overtaken) {
                    // the container ended the response while the source was opened
                }
            }).start();
        });
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("not aborted", latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            throw new AssertionError("interrupted", e);
        }
    }

    /** Sends a GET that keeps the connection open and reads until the server ends it, or only the first byte. */
    private static void get(int port, String path, boolean leave) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(10000);
            s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            byte[] buf = new byte[8192];
            while (s.getInputStream().read(buf) >= 0 && !leave) {
                // a cut answer ends the connection
            }
        } catch (java.net.SocketException reset) {
            // a reset ends it too
        }
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC1_AC4_answersCloseOnceOnJetty() throws Exception { // REL-STATIC-001 AC-1; REL-STATIC-001 AC-4
        String[][] requests = {{"GET", "200"}, {"GET", "206", "Range", "bytes=0-9"}, {"HEAD", "200"},
            {"GET", "304", "If-None-Match", "*"}, {"GET", "416", "Range", "bytes=100000-"}};
        for (String[] q : requests) {
            for (String path : new String[] {"/now", "/late"}) {
                ContainerRule web = new ContainerRule();
                ClosingSource source = new ClosingSource(100000);
                try {
                    SharedApp.onJetty(web, "/*", app -> routes(app, source, new CountDownLatch(1)));
                    assertEquals(Integer.parseInt(q[1]), SharedApp.http(web.port(), q[0], path, null,
                            Arrays.copyOfRange(q, 2, q.length)).status);
                    source.eventsOnceClosed();
                } finally {
                    web.after();
                }
                boolean body = q[0].equals("GET") && q[1].startsWith("20");
                assertEquals(path + Arrays.toString(q), body ? READ_AND_CLOSED
                        : Collections.singletonList("source.close"), source.events());
            }
        }
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC2_aClientThatLeavesClosesOnceOnJetty() throws Exception { // REL-STATIC-001 AC-2
        for (String path : new String[] {"/now", "/late"}) {
            ContainerRule web = new ContainerRule();
            ClosingSource source = new ClosingSource(1L << 40);
            try {
                SharedApp.onJetty(web, "/*", app -> routes(app, source, new CountDownLatch(1)));
                get(web.port(), path, true);
                source.eventsOnceClosed();
            } finally {
                web.after();
            }
            assertEquals(path, READ_AND_CLOSED, source.events());
        }
    }

    // the container ends the late answer while its source is read, or while it is opened
    @Test(timeout = 60000)
    public void REL_STATIC_001_AC2_theAsyncTimeoutAndAStopCloseOnceOnJetty() throws Exception { // REL-STATIC-001 AC-2
        for (boolean stop : new boolean[] {false, true}) {
            for (boolean opening : new boolean[] {false, true}) {
                ContainerRule web = new ContainerRule();
                CountDownLatch busy = new CountDownLatch(1);
                CountDownLatch aborted = new CountDownLatch(1);
                ClosingSource source = new ClosingSource(1L << 40);
                Runnable block = () -> {
                    busy.countDown();
                    await(aborted);
                };
                if (opening) {
                    source.onOpen = block;
                } else {
                    source.onRead = block;
                }
                try {
                    if (!stop) {
                        web.filter((req, res, chain) -> {
                            chain.doFilter(req, res);
                            if (req.isAsyncStarted()) {
                                req.getAsyncContext().setTimeout(300);
                            }
                        });
                    }
                    RestApp app = SharedApp.onJetty(web, "/*", a -> routes(a, source, aborted));
                    if (stop) {
                        threads.create("stopping", () -> {
                            await(busy);
                            app.shutdown(100, TimeUnit.MILLISECONDS);
                        }).start();
                    }
                    get(web.port(), "/late", false);
                    source.eventsOnceClosed();
                } finally {
                    web.after();
                }
                assertEquals("stop=" + stop + " opening=" + opening, opening ? OPENED_AND_CLOSED : READ_AND_CLOSED,
                        source.events());
            }
        }
    }

    @Test(timeout = 60000)
    public void REL_STATIC_001_AC3_AC9_aBrokenStreamIsCutAndClosedOnceOnJetty() throws Exception { // REL-STATIC-001 AC-3; REL-STATIC-001 AC-9
        for (boolean shortStream : new boolean[] {false, true}) {
            for (String path : new String[] {"/now", "/late"}) {
                ContainerRule web = new ContainerRule();
                ClosingSource source = new ClosingSource(200000, shortStream ? 100000 : 200000);
                if (!shortStream) {
                    source.readFailure = new IOException("broken");
                    source.failAt = 100000;
                }
                try {
                    SharedApp.onJetty(web, "/*", app -> routes(app, source, new CountDownLatch(1)));
                    get(web.port(), path, false); // returns only when the server ends the connection
                    source.eventsOnceClosed();
                } finally {
                    web.after();
                }
                assertEquals(path, READ_AND_CLOSED, source.events());
            }
        }
    }

    @Test(timeout = 30000)
    public void FR_STATIC_012_AC7_a412ClosesTheUnopenedSourceOnceOnJetty() throws Exception { // FR-STATIC-012 AC-7
        for (String method : new String[] {"GET", "HEAD"}) {
            ContainerRule web = new ContainerRule();
            ClosingSource source = new ClosingSource(1000);
            try {
                SharedApp.onJetty(web, "/*", app -> routes(app, source, new CountDownLatch(1)));
                SharedApp.Reply reply = SharedApp.http(web.port(), method, "/now", null, "If-Match", "\"other\"");
                assertEquals(412, reply.status);
                assertEquals(ClosingSource.TAG, reply.header("ETag"));
                assertEquals(ClosingSource.LAST_MODIFIED, reply.header("Last-Modified"));
            } finally {
                web.after();
            }
            assertEquals(Collections.singletonList("source.close"), source.events());
        }
    }
}
