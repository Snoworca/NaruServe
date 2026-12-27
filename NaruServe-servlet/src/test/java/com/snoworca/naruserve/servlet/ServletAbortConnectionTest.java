package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.Middleware;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.RestApp;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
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

    /** Delivers {@code length} zero bytes; then it fails, or ends when {@code whole}. */
    private static InputStream bytes(int length, boolean whole) {
        return new InputStream() {
            private int n;

            @Override
            public int read() throws IOException {
                throw new UnsupportedOperationException();
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (n >= length) {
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
                return bytes(length, whole);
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

    @Before
    public void start() throws Exception {
        app = SharedApp.onJetty(container, "/*", app -> {
            app.get("/broken", (req, res) -> res.stream(bytes(100000, false), "application/octet-stream"));
            app.get("/late-stream", later(res -> res.stream(bytes(100000, false), "application/octet-stream")));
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
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            s.setSoTimeout(10000);
            s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            s.getOutputStream().flush();
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = s.getInputStream().read(buf)) >= 0) {
                    all.write(buf, 0, n);
                    if (new String(buf, 0, n, StandardCharsets.ISO_8859_1).endsWith(LAST_CHUNK)) {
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

    // FR-STATIC-014 AC-10: a servlet in front that forwards only once must not be run again and finish the cut body
    @Test(timeout = 60000)
    public void FR_STATIC_014_AC10_aFailedLateSourceOfAForwardedRequestIsCut() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        ContainerRule front = new ContainerRule();
        try {
            ServletAdapter adapter = new ServletAdapter();
            SharedApp.listen(adapter, app -> app.get("/late",
                    later(res -> res.file(source(150000, false), "text/plain"))));
            ServletHolder once = new ServletHolder(new HttpServlet() {
                private static final long serialVersionUID = 1L;

                @Override
                protected void service(HttpServletRequest req, HttpServletResponse res)
                        throws ServletException, IOException {
                    if (runs.incrementAndGet() == 1) {
                        req.getRequestDispatcher("/api/late").forward(req, res);
                    } else {
                        res.getOutputStream().print("link already used");
                    }
                }
            });
            once.setAsyncSupported(true);
            front.servlet(new NaruServeServlet(adapter, "/api"), "/api/*").addServlet(once, "/once");
            String text = get(front.port(), "/once");
            assertTrue(text.startsWith("HTTP/1.1 200"));
            assertFalse(isComplete200(text));
            assertEquals("runs of the servlet in front", 1, runs.get());
        } finally {
            front.after();
        }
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
