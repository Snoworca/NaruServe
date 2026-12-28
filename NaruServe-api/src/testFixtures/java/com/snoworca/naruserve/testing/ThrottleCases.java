package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.internal.FakeTransferTime;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.Assert;

/**
 * What ends the throttle wait of a download and of an upload on a real adapter, each inside the handler and on a thread
 * of the app after it returned. At one byte per second on a time that stands still, the first byte passes and the
 * second waits until something wakes it, so a wait that nothing ends fails the test and no real time is measured.
 */
@NullMarked
public final class ThrottleCases {

    private static final int SIZE = 1000;
    private static final String[] TARGETS = {"GET /now/down", "GET /late/down", "POST /now/up", "POST /late/up"};

    /** One request in its handler. */
    public static final class Transfer {
        final FakeTransferTime time = new FakeTransferTime();
        final ClosingSource source = new ClosingSource(SIZE);
        final AtomicInteger aborts = new AtomicInteger();
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch ended = new CountDownLatch(1);
        final Response res;
        volatile int taken;
        volatile @Nullable Throwable failure;

        Transfer(Request req, Response res) {
            this.res = res;
            time.hold = true;
            time.installOn(req, res);
            res.onAbort(aborts::incrementAndGet);
        }

        public Response response() {
            return res;
        }

        void down() {
            res.throttle(1).onProgress((transferred, total) -> calls.add(transferred + "/" + total))
                    .file(source, "text/plain");
        }

        void up(Request req) {
            try {
                InputStream in = req.throttle(1).onProgress((transferred, total) -> calls.add(transferred + "/" + total))
                        .bodyStream();
                for (int n; (n = in.read(new byte[SIZE])) >= 0; ) {
                    taken += n;
                }
                res.send("" + taken);
            } catch (Throwable e) {
                failure = e;
            } finally {
                ended.countDown();
            }
        }
    }

    private final BlockingQueue<Transfer> transfers = new LinkedBlockingQueue<>();

    public void define(RestApp app) {
        app.get("/now/down", (req, res) -> begin(req, res).down());
        app.get("/late/down", (req, res, next) -> late(() -> begin(req, res).down()));
        app.post("/now/up", (req, res) -> begin(req, res).up(req));
        app.post("/late/up", (req, res, next) -> late(() -> begin(req, res).up(req)));
    }

    private Transfer begin(Request req, Response res) {
        Transfer t = new Transfer(req, res);
        transfers.add(t);
        return t;
    }

    private static void late(Runnable task) {
        Thread thread = new Thread(task, "late-throttle");
        thread.setDaemon(true);
        thread.start();
    }

    /** Aborts every kind of transfer in its wait by {@code abort}, which runs on the thread of the test. */
    public void exerciseAbort(int port, Consumer<Transfer> abort) throws Exception {
        ExecutorService clients = Executors.newCachedThreadPool();
        try {
            for (String target : TARGETS) {
                Future<String> answer = clients.submit(() -> send(port, target));
                Transfer t = held(target);
                abort.accept(t);
                if (target.endsWith("down")) {
                    Assert.assertEquals(target, Arrays.asList("open(0)", "read", "stream.close", "source.close"),
                            t.source.eventsOnceClosed());
                } else {
                    Assert.assertTrue(target, t.ended.await(10, TimeUnit.SECONDS));
                    Assert.assertTrue(target + " " + t.failure, t.failure instanceof IOException);
                    Assert.assertEquals("nothing after the abort", 1, t.taken);
                }
                Assert.assertEquals(target, 1, t.aborts.get());
                Assert.assertEquals(target, 1, t.time.waits().size());
                Assert.assertEquals(target, Collections.emptyList(), t.calls);
                String text = answer.get(20, TimeUnit.SECONDS);
                Assert.assertFalse(target + ": " + text, text.startsWith("HTTP/1.1 200") && whole(text));
            }
        } finally {
            clients.shutdownNow();
        }
    }

    /** Shuts {@code app} down while every kind of transfer waits: each then ends whole, without another wait. */
    public void exerciseShutdown(int port, RestApp app) throws Exception {
        ExecutorService clients = Executors.newCachedThreadPool();
        try {
            List<Future<String>> answers = new ArrayList<>();
            List<Transfer> running = new ArrayList<>();
            for (String target : TARGETS) {
                answers.add(clients.submit(() -> send(port, target)));
                running.add(held(target));
            }
            app.shutdown(10, TimeUnit.SECONDS);
            for (int i = 0; i < TARGETS.length; i++) {
                String text = answers.get(i).get(20, TimeUnit.SECONDS);
                Transfer t = running.get(i);
                Assert.assertTrue(TARGETS[i] + ": " + text, text.startsWith("HTTP/1.1 200") && whole(text));
                Assert.assertEquals(TARGETS[i], 1, t.time.waits().size());
                Assert.assertEquals(TARGETS[i], 0, t.aborts.get());
                Assert.assertEquals(TARGETS[i], Collections.singletonList(SIZE + "/" + SIZE), t.calls);
            }
        } finally {
            clients.shutdownNow();
        }
    }

    private Transfer held(String target) throws InterruptedException {
        Transfer t = transfers.poll(10, TimeUnit.SECONDS);
        if (t == null) {
            throw new AssertionError(target + " did not start");
        }
        t.time.awaitHeld();
        return t;
    }

    /** Whether {@code answer} has the body of a complete transfer: the file, or the count of the upload. */
    private static boolean whole(String answer) {
        String body = answer.substring(answer.indexOf("\r\n\r\n") + 4);
        return body.length() == SIZE || body.equals("" + SIZE);
    }

    /** Sends one request, with a body for a POST, and returns all that comes until the connection ends. */
    private static String send(int port, String target) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(20000);
            String head = target + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n";
            socket.getOutputStream().write((target.startsWith("POST")
                    ? head + "Content-Length: " + SIZE + "\r\n\r\n" + new String(new char[SIZE])
                    : head + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            try {
                byte[] b = new byte[8192];
                for (int n; (n = socket.getInputStream().read(b)) >= 0; ) {
                    all.write(b, 0, n);
                }
            } catch (java.net.SocketTimeoutException e) {
                throw e;
            } catch (IOException e) {
                // reset by the server: what came before it counts
            }
            return new String(all.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }

    /**
     * The nanoseconds that {@code app}, which gets a route of its own and then
     * listens at {@code port}, takes to shut down within 1 second while a client reads nothing of an endless answer.
     */
    public static long cutOff(RestApp app, IntSource port, boolean throttled) throws Exception {
        ClosingSource source = new ClosingSource(1L << 40);
        app.get("/endless", (req, res) -> {
            if (throttled) {
                res.throttle(50L << 20);
            }
            res.file(source, "text/plain");
        });
        int bound = port.get();
        long took;
        try (Socket socket = new Socket("127.0.0.1", bound)) {
            socket.getOutputStream().write("GET /endless HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n"
                    .getBytes(StandardCharsets.ISO_8859_1));
            Assert.assertEquals('H', socket.getInputStream().read());
            long start = System.nanoTime();
            app.shutdown(1, TimeUnit.SECONDS);
            took = System.nanoTime() - start;
        }
        // Jetty keeps a blocked write until its client leaves, with and without a throttle
        Assert.assertEquals(Arrays.asList("open(0)", "read", "stream.close", "source.close"),
                source.eventsOnceClosed());
        return took;
    }

    /** Starts the server and returns its port. */
    public interface IntSource {
        int get() throws Exception;
    }
}
