package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.Middleware;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import javax.servlet.AsyncContext;
import javax.servlet.ServletException;
import javax.servlet.ServletOutputStream;
import javax.servlet.ServletResponse;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.handler.ContextHandlerCollection;
import org.eclipse.jetty.servlet.ServletContextHandler;
import org.eclipse.jetty.servlet.ServletHolder;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

/** FR-SVL-003: an aborted non-SSE exchange ends the connection abnormally, as the TinyHttpd adapter does. */
public class ServletAbortConnectionTest {

    @Rule
    public final ContainerRule container = new ContainerRule();

    private static final String LAST_CHUNK = "\r\n0\r\n\r\n";

    private RestApp app;

    /** Delivers {@code length} zero bytes; then, after a stall, it fails, or ends when {@code whole}. */
    private static InputStream bytes(int length, boolean whole, long stallMillis) {
        return new InputStream() {
            private int n;

            @Override
            public int read() throws IOException {
                throw new UnsupportedOperationException();
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (n >= length) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(stallMillis));
                    if (whole) {
                        return -1;
                    }
                    throw new IOException("source failed");
                }
                int k = Math.min(len, length - n);
                n += k;
                return k;
            }
        };
    }

    private static ContentSource source(int length, boolean whole) {
        return source(length, whole, 0);
    }

    private static ContentSource source(int length, boolean whole, long stallMillis) {
        return new ContentSource() {
            @Override
            public long length() {
                return -1;
            }

            @Override
            public long lastModified() {
                return -1;
            }

            @Override
            public @Nullable String etag() {
                return "\"whole\"";
            }

            @Override
            public InputStream open(long offset) {
                return bytes(length, whole, stallMillis);
            }
        };
    }

    /** Answers from another thread once the handler has returned. */
    private static Middleware later(Consumer<Response> answer) {
        return (req, res, next) -> {
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                answer.accept(res);
            }, "late-answer");
            t.setDaemon(true);
            t.start();
        };
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Before
    public void start() throws Exception {
        app = SharedApp.onJetty(container, "/*", app -> {
            app.get("/broken", (req, res) -> res.stream(bytes(100000, false, 0), "application/octet-stream"));
            app.get("/late-stream", later(res -> res.stream(bytes(100000, false, 0), "application/octet-stream")));
            for (int length : new int[] {1000, 150000}) {
                app.get("/source-" + length, (req, res) -> res.file(source(length, false), "text/plain"));
                app.get("/late-source-" + length, later(res -> res.file(source(length, false), "text/plain")));
                app.get("/late-whole-" + length, later(res -> res.file(source(length, true), "text/plain")));
            }
        });
    }

    /**
     * What the client reads until the terminating chunk or the end of the connection. The request keeps the connection
     * open: for {@code Connection: close} Jetty sends no chunks, and the end of the connection is the end of the body.
     */
    private String get(String path) throws IOException {
        return get(container.port(), path);
    }

    private static String get(int port, String path) throws IOException {
        return exchange(port, "GET", path);
    }

    private static String exchange(int port, String method, String path) throws IOException {
        String end = method.equals("HEAD") ? "\r\n\r\n" : LAST_CHUNK;
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            s.setSoTimeout(10000);
            s.getOutputStream().write((method + " " + path + " HTTP/1.1\r\nHost: x\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = s.getInputStream().read(buf)) >= 0) {
                    all.write(buf, 0, n);
                    if (new String(buf, 0, n, StandardCharsets.ISO_8859_1).endsWith(end)) {
                        break;
                    }
                }
            } catch (IOException reset) {
                // a reset ends the connection abnormally too
            }
        }
        return new String(all.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    private static boolean isComplete200(String response) {
        return response.startsWith("HTTP/1.1 200")
                && (response.endsWith(LAST_CHUNK) || response.contains("\r\nContent-Length:"));
    }

    @Test(timeout = 30000)
    public void FR_SVL_003_aFailedUnknownLengthBodyIsNotEndedWithTheTerminatingChunk() throws Exception {
        String text = get("/broken");
        assertTrue("the response started", text.startsWith("HTTP/1.1 200"));
        assertFalse("a well-formed chunked terminator was sent", text.endsWith(LAST_CHUNK));
    }

    // FR-STATIC-014 AC-10: inside the handler and after it returned, before and after the container sent its first bytes
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_aFailedSourceOfUnknownLengthIsNeverAComplete200() throws Exception {
        for (String path : new String[] {"/source-1000", "/source-150000", "/late-source-1000", "/late-source-150000",
            "/late-stream"}) {
            String text = get(path);
            assertFalse(path + ": " + text.substring(0, Math.min(400, text.length())), isComplete200(text));
        }
        for (String path : new String[] {"/late-whole-1000", "/late-whole-150000"}) {
            assertTrue(path, isComplete200(get(path)));
        }
    }

    // FR-STATIC-014 AC-10: whatever other servlets the application has, the failed request comes back to its own one
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_otherServletsOfTheApplicationNeverFinishTheCutBody() throws Exception {
        String[][] cases = {
            // prefix, mapping, another servlet's mapping, request path, forward target
            {"", "/*", "", "/late", null}, {"", "/", "", "/late", null}, {"/api", "/api/*", "/api/", "/api/late", null},
            {"/api", "/api/*", "/api/", "/api/a%20b/%ED%95%9C;v=1?q=%41", null},
            {"/api", "/api/*", "/api/", "/once", "/api/late"}, {"/api", "/api/*", "/api/", "/once", "/api/a%20b/x?q=1"},
        };
        for (String[] c : cases) {
            ContainerRule web = new ContainerRule();
            AtomicInteger others = new AtomicInteger();
            try {
                ServletAdapter adapter = new ServletAdapter();
                SharedApp.listen(adapter, app -> {
                    app.get("/late", later(res -> res.file(source(150000, false), "text/plain")));
                    app.get("/:n/:x", later(res -> res.file(source(150000, false), "text/plain")));
                });
                ServletContextHandler ctx = web.servlet(new NaruServeServlet(adapter, c[0]), c[1], "/ctx");
                ctx.addServlet(page(others, c[4]), c[4] != null ? "/once" : c[2]);
                if (c[4] != null) {
                    ctx.addServlet(page(others, null), c[2]);
                }
                String text = get(web.port(), "/ctx" + c[3]);
                assertTrue(Arrays.toString(c) + text.substring(0, Math.min(300, text.length())),
                        text.startsWith("HTTP/1.1 200"));
                assertFalse(Arrays.toString(c), isComplete200(text));
                assertEquals(Arrays.toString(c), c[4] != null ? 1 : 0, others.get());
            } finally {
                web.after();
            }
        }
    }

    // FR-STATIC-014 AC-10: the servlet in front lives in another context, which answers "/" itself, and started async
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_aFailedLateSourceOfACrossContextForwardIsCut() throws Exception {
        AtomicInteger others = new AtomicInteger();
        ServletAdapter adapter = new ServletAdapter();
        SharedApp.listen(adapter, app -> app.get("/late",
                later(res -> res.file(source(150000, false), "text/plain"))));
        ServletContextHandler own = new ServletContextHandler();
        own.setContextPath("/app");
        ServletHolder servlet = new ServletHolder(new NaruServeServlet(adapter, ""));
        servlet.setAsyncSupported(true);
        own.addServlet(servlet, "/*");
        ServletContextHandler front = new ServletContextHandler();
        front.setContextPath("/front");
        ServletHolder forwarding = new ServletHolder(new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void service(HttpServletRequest req, HttpServletResponse res)
                    throws ServletException, IOException {
                req.startAsync();
                req.getServletContext().getContext("/app").getRequestDispatcher("/late").forward(req, res);
            }
        });
        forwarding.setAsyncSupported(true);
        front.addServlet(forwarding, "/once");
        front.addServlet(page(others, null), "/");
        Server server = new Server(new InetSocketAddress("127.0.0.1", 0));
        server.setHandler(new ContextHandlerCollection(own, front));
        server.start();
        try {
            String text = get(((ServerConnector) server.getConnectors()[0]).getLocalPort(), "/front/once");
            assertTrue(text.substring(0, Math.min(300, text.length())), text.startsWith("HTTP/1.1 200"));
            assertFalse(isComplete200(text));
            assertEquals("runs of the other servlet", 0, others.get());
        } finally {
            server.stop();
        }
    }

    // FR-STATIC-014 AC-10, FR-SVL-009 AC-4: a late answer whose source cannot be opened, then the async timeout or a stop
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_aLateSourceThatCannotBeOpenedIsNeverAnEmpty200() throws Exception {
        for (boolean stop : new boolean[] {false, true}) {
            ContainerRule web = new ContainerRule();
            AtomicInteger aborts = new AtomicInteger();
            CountDownLatch failed = new CountDownLatch(1);
            try {
                if (!stop) {
                    web.filter((req, res, chain) -> {
                        chain.doFilter(req, res);
                        if (req.isAsyncStarted()) {
                            req.getAsyncContext().setTimeout(500);
                        }
                    });
                }
                ServletAdapter adapter = new ServletAdapter();
                RecordingLogger log = new RecordingLogger();
                RestApp late = SharedApp.onJetty(web, adapter, "/*", log, routes -> routes.get("/closed",
                        (req, res, next) -> {
                            res.onAbort(aborts::incrementAndGet);
                            later(r -> {
                                try {
                                    r.file(unreadable(), "text/plain");
                                } catch (RuntimeException expected) {
                                    // nobody answers after this
                                } finally {
                                    failed.countDown();
                                }
                            }).handle(req, res, next);
                        }));
                if (stop) {
                    Thread stopping = new Thread(() -> {
                        awaitQuietly(failed); // a stop before the request arrives would answer 503
                        late.shutdown(200, TimeUnit.MILLISECONDS);
                    });
                    stopping.start();
                }
                String text = get(web.port(), "/closed");
                assertTrue("stop=" + stop + ": " + text, text.startsWith("HTTP/1.1 500"));
                String out = " out=" + (text.length() - text.indexOf("\r\n\r\n") - 4) + " ";
                assertTrue("IR-HTTP-009 AC-8, stop=" + stop + ": " + log.lines, SharedApp.until(() -> log.info().stream()
                        .anyMatch(line -> line.contains("GET /closed 500 ") && (line + " ").contains(out)),
                        5, TimeUnit.SECONDS));
                assertEquals("abort notices", 1, aborts.get());
            } finally {
                web.after();
            }
        }
    }

    // IR-HTTP-009 AC-8: a HEAD answer has no body, so the 500 of the adapter counts no bytes
    @Test(timeout = 30000)
    public void IR_HTTP_009_AC8_theAdapters500OfAHeadRequestLogsNoBytes() throws Exception {
        for (boolean asyncSupported : new boolean[] {true, false}) {
            ContainerRule web = new ContainerRule();
            RecordingLogger log = new RecordingLogger();
            try {
                if (asyncSupported) {
                    web.filter((req, res, chain) -> {
                        chain.doFilter(req, res);
                        req.getAsyncContext().setTimeout(300);
                    });
                }
                ServletAdapter adapter = new ServletAdapter();
                SharedApp.listen(adapter, log, routes -> routes.get("/none", (req, res, next) -> { }));
                web.servlet(new NaruServeServlet(adapter, ""), "/*", "/", h -> h.setAsyncSupported(asyncSupported));
                String text = exchange(web.port(), "HEAD", "/none");
                assertTrue(text, text.startsWith("HTTP/1.1 500"));
                String line = accessLine(log, "HEAD /none ");
                assertTrue(line, line.contains(" 500 ") && (line + " ").contains(" out=0 "));
            } finally {
                web.after();
            }
        }
    }

    // IR-HTTP-009 AC-8: without async processing the container answers, so the adapter reports no answer of its own
    @Test(timeout = 30000)
    public void IR_HTTP_009_AC8_anAbortInTheHandlerReportsNoAnswerOfTheAdapter() throws Exception {
        for (boolean asyncSupported : new boolean[] {true, false}) {
            ContainerRule web = new ContainerRule();
            AtomicReference<String> reported = new AtomicReference<>();
            try {
                ServletAdapter adapter = new ServletAdapter();
                adapter.bind("127.0.0.1", 0, ex -> {
                    ex.abort();
                    reported.set(ex.responseStatus() + " " + ex.responseBytesWritten());
                });
                web.servlet(new NaruServeServlet(adapter, ""), "/*", "/", h -> h.setAsyncSupported(asyncSupported));
                String text = get(web.port(), "/aborted");
                assertTrue(text, text.startsWith("HTTP/1.1 500"));
                assertEquals("unknown status and bytes, asyncSupported=" + asyncSupported, "0 -1", reported.get());
            } finally {
                web.after();
            }
        }
    }

    // IR-HTTP-009 AC-8: an abort while the container starts async processing
    @Test(timeout = 30000)
    public void IR_HTTP_009_AC8_anAbortDuringTheAsyncStartLogsThe500() throws Exception {
        ContainerRule web = new ContainerRule();
        RecordingLogger log = new RecordingLogger();
        AtomicReference<Response> pending = new AtomicReference<>();
        try {
            web.filter((req, res, chain) -> chain.doFilter(new HttpServletRequestWrapper((HttpServletRequest) req) {
                @Override
                public AsyncContext startAsync() {
                    Thread aborter = new Thread(() -> pending.get().abort(null));
                    aborter.start();
                    try {
                        aborter.join(5000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return super.startAsync();
                }
            }, res));
            SharedApp.onJetty(web, new ServletAdapter(), "/*", log,
                    routes -> routes.get("/pending", (req, res, next) -> pending.set(res)));
            String text = get(web.port(), "/pending");
            assertTrue(text, text.startsWith("HTTP/1.1 500"));
            String line = accessLine(log, "GET /pending ");
            int sent = text.length() - text.indexOf("\r\n\r\n") - 4;
            assertTrue(line, line.contains(" 500 ") && (line + " ").contains(" out=" + sent + " "));
        } finally {
            web.after();
        }
    }

    // FR-STATIC-014 AC-10: a filter sent the head already, so no 500 can follow
    @Test(timeout = 30000)
    public void FR_STATIC_014_AC10_aFlushedHeadBeforeAnUnopenableLateSourceIsCut() throws Exception {
        ContainerRule web = new ContainerRule();
        try {
            web.filter((req, res, chain) -> {
                res.flushBuffer();
                chain.doFilter(req, res);
                req.getAsyncContext().setTimeout(500);
            });
            SharedApp.onJetty(web, "/*", routes -> routes.get("/closed", later(res -> {
                try {
                    res.file(unreadable(), "text/plain");
                } catch (RuntimeException expected) {
                    // nobody answers after this
                }
            })));
            String text = get(web.port(), "/closed");
            assertFalse(text, isComplete200(text));
        } finally {
            web.after();
        }
    }

    // FR-STATIC-014 AC-10: the container reports the filter's exception like an error, but the connection still works
    @Test(timeout = 30000)
    public void FR_STATIC_014_AC10_aFilterThatFailsDuringALateSourceNeverMakesItWhole() throws Exception {
        for (int length : new int[] {1000, 150000}) {
            ContainerRule web = new ContainerRule();
            try {
                web.filter((req, res, chain) -> {
                    chain.doFilter(req, res);
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(500));
                    throw new ServletException("filter");
                });
                SharedApp.onJetty(web, "/*", routes -> routes.get("/late", later(res -> res.file(
                        source(length, false, 1500), "text/plain"))));
                String text = get(web.port(), "/late");
                assertFalse(length + ": " + text.substring(0, Math.min(300, text.length())), isComplete200(text));
            } finally {
                web.after();
            }
        }
    }

    // FR-STATIC-014 AC-10: the head goes out between the decision for the 500 and its sending
    @Test(timeout = 30000)
    public void FR_STATIC_014_AC10_aHeadFlushedDuringTheAbortListenersIsCut() throws Exception {
        ContainerRule web = new ContainerRule();
        AtomicReference<ServletResponse> raw = new AtomicReference<>();
        try {
            web.filter((req, res, chain) -> {
                raw.set(res);
                chain.doFilter(req, res);
                req.getAsyncContext().setTimeout(300);
            });
            SharedApp.onJetty(web, "/*", routes -> routes.get("/none", (req, res, next) -> res.onAbort(() -> {
                try {
                    raw.get().flushBuffer();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            })));
            String text = get(web.port(), "/none");
            assertTrue(text, text.startsWith("HTTP/1.1 200"));
            assertFalse(text, isComplete200(text));
        } finally {
            web.after();
        }
    }

    // FR-SVL-003: a filter's stream refuses a late write while the connection works
    @Test(timeout = 30000)
    public void FR_SVL_003_aLateBodyThatAFilterRefusesIsNotEndedAsWhole() throws Exception {
        for (int limit : new int[] {1000, 100000}) {
            ContainerRule web = new ContainerRule();
            try {
                web.filter((req, res, chain) -> chain.doFilter(req, limited((HttpServletResponse) res, limit)));
                SharedApp.onJetty(web, "/*", routes -> routes.get("/late", later(res -> res.stream(
                        bytes(150000, true, 0), "text/plain"))));
                String text = get(web.port(), "/late");
                assertFalse(limit + ": " + text.substring(0, Math.min(300, text.length())), isComplete200(text));
            } finally {
                web.after();
            }
        }
    }

    // FR-SVL-003: as above, but the filter hands the body to the writer of the container
    @Test(timeout = 30000)
    public void FR_SVL_003_aLateBodyThatAFilterRefusesOnTheWriterIsNotEndedAsWhole() throws Exception {
        ContainerRule web = new ContainerRule();
        try {
            web.filter((req, res, chain) -> {
                PrintWriter writer = res.getWriter();
                chain.doFilter(req, new HttpServletResponseWrapper((HttpServletResponse) res) {
                    @Override
                    public ServletOutputStream getOutputStream() {
                        return sink((b, off, len) -> {
                            writer.print(new String(b, off, len, StandardCharsets.ISO_8859_1));
                            writer.flush();
                            throw new IOException("refused");
                        });
                    }
                });
            });
            SharedApp.onJetty(web, "/*", routes -> routes.get("/late", later(res -> res.stream(
                    bytes(1000, true, 0), "text/plain"))));
            String text = get(web.port(), "/late");
            assertFalse(text.substring(0, Math.min(300, text.length())), isComplete200(text));
        } finally {
            web.after();
        }
    }

    // FR-STATIC-014 AC-10: a filter that keeps status and body until the flush
    @Test(timeout = 30000)
    public void FR_STATIC_014_AC10_the500PassesABufferingFilter() throws Exception {
        ContainerRule web = new ContainerRule();
        try {
            web.filter((req, res, chain) -> {
                chain.doFilter(req, buffering((HttpServletResponse) res));
                req.getAsyncContext().setTimeout(300);
            });
            SharedApp.onJetty(web, "/*", routes -> routes.get("/none", (req, res, next) -> { }));
            String text = get(web.port(), "/none");
            assertTrue(text, text.startsWith("HTTP/1.1 500") && text.contains("\"error\""));
        } finally {
            web.after();
        }
    }

    // FR-STATIC-014 AC-10: the head is out before the handler runs, so an error of the core or adapter cannot follow it
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_anErrorBehindAFlushedHeadIsCut() throws Exception {
        for (boolean asyncSupported : new boolean[] {true, false}) {
            ContainerRule web = new ContainerRule();
            try {
                web.filter((req, res, chain) -> {
                    res.flushBuffer();
                    chain.doFilter(req, res);
                });
                ServletAdapter adapter = new ServletAdapter();
                SharedApp.listen(adapter, routes -> {
                    routes.get("/closed", (req, res) -> res.file(unreadable(), "text/plain"));
                    routes.get("/none", (req, res, next) -> { });
                    routes.get("/whole", (req, res) -> res.send("whole"));
                });
                web.servlet(new NaruServeServlet(adapter, ""), "/*", "/", h -> h.setAsyncSupported(asyncSupported));
                String closed = get(web.port(), "/closed");
                assertFalse(closed, isComplete200(closed));
                if (!asyncSupported) {
                    String none = get(web.port(), "/none");
                    assertFalse(none, isComplete200(none));
                }
                String whole = get(web.port(), "/whole");
                assertTrue(whole, isComplete200(whole) && whole.contains("whole"));
            } finally {
                web.after();
            }
        }
    }

    private interface Sink {
        void write(byte[] b, int off, int len) throws IOException;
    }

    private static ServletOutputStream sink(Sink sink) {
        return new ServletOutputStream() {
            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setWriteListener(WriteListener listener) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                sink.write(b, off, len);
            }
        };
    }

    /** A response that hands status and body to the container only when it is flushed. */
    private static HttpServletResponse buffering(HttpServletResponse res) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        AtomicInteger status = new AtomicInteger(200);
        return new HttpServletResponseWrapper(res) {
            @Override
            public void setStatus(int sc) {
                status.set(sc);
            }

            @Override
            public ServletOutputStream getOutputStream() {
                return sink(body::write);
            }

            @Override
            public void flushBuffer() throws IOException {
                super.setStatus(status.get());
                body.writeTo(super.getOutputStream());
                body.reset();
                super.flushBuffer();
            }
        };
    }

    /** A response whose output stream fails every write beyond {@code limit} bytes. */
    private static HttpServletResponse limited(HttpServletResponse res, int limit) {
        return new HttpServletResponseWrapper(res) {
            private int written;

            @Override
            public ServletOutputStream getOutputStream() throws IOException {
                ServletOutputStream out = super.getOutputStream();
                return sink((b, off, len) -> {
                    int allowed = Math.min(len, limit - written);
                    out.write(b, off, allowed);
                    written += allowed;
                    if (allowed < len) {
                        throw new IOException("limit");
                    }
                });
            }
        };
    }

    private static String accessLine(RecordingLogger log, String request) throws InterruptedException {
        assertTrue(log.lines.toString(), SharedApp.until(
                () -> log.info().stream().anyMatch(line -> line.contains(request)), 5, TimeUnit.SECONDS));
        return log.info().stream().filter(line -> line.contains(request)).findFirst().get();
    }

    private static ContentSource unreadable() {
        return new ContentSource() {
            @Override
            public long length() {
                return -1;
            }

            @Override
            public long lastModified() {
                return -1;
            }

            @Override
            public @Nullable String etag() {
                return null;
            }

            @Override
            public InputStream open(long offset) throws IOException {
                throw new IOException("the source cannot be opened");
            }
        };
    }

    /** A servlet that forwards its first request to {@code target}, if given, and answers every other with a page. */
    private static ServletHolder page(AtomicInteger runs, @Nullable String target) {
        ServletHolder holder = new ServletHolder(new HttpServlet() {
            private static final long serialVersionUID = 1L;

            @Override
            protected void service(HttpServletRequest req, HttpServletResponse res)
                    throws ServletException, IOException {
                if (runs.incrementAndGet() == 1 && target != null) {
                    req.getRequestDispatcher(target).forward(req, res);
                } else {
                    res.getOutputStream().print("another page");
                }
            }
        });
        holder.setAsyncSupported(true);
        return holder;
    }

    // FR-STATIC-014 AC-10: such a failure keeps no request open, so the server goes on answering and stops at once
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_theServerAnswersAfterFailedLateSources() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertFalse(isComplete200(get("/late-source-150000")));
        }
        assertTrue(isComplete200(get("/late-whole-1000")));
        long start = System.nanoTime();
        app.shutdown(20, TimeUnit.SECONDS);
        assertTrue("shutdown waited for an ended request", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10));
    }
}
