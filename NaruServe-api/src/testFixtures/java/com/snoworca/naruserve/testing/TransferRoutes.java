package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.SseClient;
import com.snoworca.naruserve.internal.FakeTransferTime;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.Assert;

/**
 * One route per kind of response body and one for uploads, each answered inside the handler ({@code /now/}) and on
 * another thread after it returned ({@code /late/}), with {@code ?paced} at {@link #RATE} and a listener. An adapter
 * test calls {@link #define}, {@link #exercise} with its client and {@link #verify}. Every body has {@link #SIZE}
 * bytes, so on {@link FakeTransferTime} chunks of {@link #BURST} bytes pass at 0, 100, 200 and 300 ms.
 */
@NullMarked
public final class TransferRoutes {

    public static final int SIZE = 20000;
    public static final long RATE = 50000;
    public static final long BURST = RATE / 10;
    /** What {@link #SIZE} bytes at {@link #RATE} wait when the first {@link #BURST} is free. */
    public static final long WAIT_NANOS = 300000000L;

    private static final String TEXT = text();
    private static final BigInteger NUMBER = new BigInteger(TEXT);

    /** The kinds of response body, by the call that sends them. */
    private enum Kind {
        TEXT_BODY(true), BYTES(true), HTML(true), JSON(true), STREAM(false), RELAY(true), RELAY_UNKNOWN(false),
        FILE(true), DOWNLOAD(true), SOURCE_FILE(true), SOURCE_DOWNLOAD(true), SOURCE_UNKNOWN(false);

        final boolean known;

        Kind(boolean known) {
            this.known = known;
        }

        /** Whether the response owns something to close. */
        boolean closes() {
            return ordinal() >= STREAM.ordinal() && this != FILE && this != DOWNLOAD;
        }

        boolean source() {
            return ordinal() >= SOURCE_FILE.ordinal();
        }
    }

    /** One request as its handler set it up. */
    private static final class Transfer {
        final FakeTransferTime time = new FakeTransferTime();
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger closes = new AtomicInteger();

        void settings(Request req, Response res, boolean request) {
            time.installOn(req, res);
            if (req.query("paced") == null) {
                return;
            }
            if (request) {
                req.throttle(RATE).onProgress((transferred, total) -> calls.add(transferred + "/" + total));
            } else {
                res.throttle(RATE).onProgress((transferred, total) -> calls.add(transferred + "/" + total));
            }
        }
    }

    /** What {@link #verify} expects of one paced request; without calls it is one that passes no body. */
    private static final class Expected {
        final String name;
        final Transfer transfer;
        final List<String> calls;
        final long wait;

        Expected(String name, Transfer transfer, List<String> calls, long wait) {
            this.name = name;
            this.transfer = transfer;
            this.calls = calls;
            this.wait = wait;
        }
    }

    /** A received answer, its headers without the ones that change from one request to the next. */
    public static final class Answer {
        final int status;
        final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final byte[] body;

        public Answer(int status, List<Map.Entry<String, String>> headers, byte[] body) {
            this.status = status;
            this.body = body;
            for (Map.Entry<String, String> h : headers) {
                if (!h.getKey().equalsIgnoreCase("Date")) {
                    this.headers.computeIfAbsent(h.getKey(), k -> new ArrayList<>()).add(h.getValue());
                }
            }
        }
    }

    /** Sends one request; {@code body} null sends none, and {@code headers} are name, value, ... */
    public interface Client {
        Answer send(String method, String target, byte @Nullable [] body, boolean chunked, String... headers)
                throws IOException;
    }

    private final File file;
    private final List<Expected> expected = new ArrayList<>();
    private volatile Transfer last = new Transfer();

    /** Routes that serve a file made in {@code dir}. */
    public TransferRoutes(File dir) throws IOException {
        this.file = new File(dir, "transfer.txt");
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(bytes());
        }
    }

    private static String text() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < SIZE; i++) {
            b.append((char) ('1' + i % 9));
        }
        return b.toString();
    }

    private static byte[] bytes() {
        return TEXT.getBytes(StandardCharsets.US_ASCII);
    }

    public void define(RestApp app) {
        app.get("/now/:kind", (req, res) -> answer(transfer(req, res, false), req, res));
        app.get("/late/:kind", (req, res, next) -> {
            Transfer t = transfer(req, res, false);
            late(() -> answer(t, req, res));
        });
        app.post("/now/upload", (req, res) -> {
            transfer(req, res, true);
            echo(req, res);
        });
        app.post("/late/upload", (req, res, next) -> {
            transfer(req, res, true);
            late(() -> echo(req, res));
        });
        app.use("/static", (req, res, next) -> {
            transfer(req, res, false);
            next.run();
        });
        app.staticFiles("/static", file.getParentFile());
        app.get("/events", (req, res) -> {
            transfer(req, res, false);
            SseClient events = res.sse();
            events.send(TEXT);
            events.send("end", "x");
            events.close();
        });
    }

    private interface Task {
        void run() throws Exception;
    }

    private static void late(Task task) {
        Thread thread = new Thread(() -> {
            try {
                task.run();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }, "late-transfer");
        thread.setDaemon(true);
        thread.start();
    }

    private Transfer transfer(Request req, Response res, boolean request) {
        Transfer t = new Transfer();
        t.settings(req, res, request);
        last = t;
        return t;
    }

    private static void echo(Request req, Response res) throws IOException {
        InputStream in = req.bodyStream();
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) >= 0; ) {
            all.write(b, 0, n);
        }
        res.send(all.toByteArray());
    }

    private void answer(Transfer t, Request req, Response res) {
        Kind kind = Kind.valueOf(req.param("kind"));
        String status = req.query("status");
        if (status != null) {
            res.status(Integer.parseInt(status));
        }
        InputStream in = new ByteArrayInputStream(bytes()) {
            @Override
            public void close() {
                t.closes.incrementAndGet();
            }
        };
        ClosingSource source = new ClosingSource(kind.known ? SIZE : -1, SIZE) {
            @Override
            public void close() throws IOException {
                super.close();
                t.closes.incrementAndGet();
            }
        };
        switch (kind) {
            case TEXT_BODY:
                res.send(TEXT);
                break;
            case BYTES:
                res.send(bytes());
                break;
            case HTML:
                res.html(TEXT);
                break;
            case JSON:
                res.json(NUMBER);
                break;
            case STREAM:
                res.stream(in, "text/plain");
                break;
            case RELAY:
                res.relay(in, SIZE);
                break;
            case RELAY_UNKNOWN:
                res.relay(in, -1);
                break;
            case FILE:
                res.file(file);
                break;
            case DOWNLOAD:
                res.download(file, "a.txt");
                break;
            case SOURCE_DOWNLOAD:
                res.download(source, "a.txt");
                break;
            default:
                res.file(source, "text/plain");
        }
    }

    /** Sends every request of the matrix once without and once with settings and compares the answers. */
    public void exercise(Client client) throws Exception {
        List<String> whole = Arrays.asList("15000/" + SIZE, SIZE + "/" + SIZE);
        List<String> unknown = Arrays.asList("15000/-1", SIZE + "/-1");
        List<String> none = Collections.emptyList();
        for (Kind kind : Kind.values()) {
            for (String when : new String[] {"/now/", "/late/"}) {
                String target = when + kind;
                compare(client, "GET", target, null, false, 200, kind.known ? whole : unknown, WAIT_NANOS);
                awaitCloses(target, kind.closes() ? 1 : 0);
                compare(client, "HEAD", target, null, false, 200, none, 0);
                awaitCloses("HEAD " + target, kind.closes() ? 1 : 0);
                if (kind.source() || kind == Kind.FILE || kind == Kind.DOWNLOAD) {
                    compare(client, "GET", target, null, false, 304, none, 0, "If-None-Match", "*");
                } else {
                    compare(client, "GET", target + "?status=204", null, false, 204, none, 0);
                    compare(client, "GET", target + "?status=304", null, false, 304, none, 0);
                }
                awaitCloses("bodyless " + target, kind.closes() ? 1 : 0);
                if (kind.source() && kind.known) {
                    compare(client, "GET", target, null, false, 206, Collections.singletonList("1000/1000"), 0,
                            "Range", "bytes=100-1099");
                    awaitCloses("range of " + target, 1);
                }
            }
        }
        compare(client, "GET", "/static/transfer.txt", null, false, 200, whole, WAIT_NANOS);
        compare(client, "HEAD", "/static/transfer.txt", null, false, 200, none, 0);
        compare(client, "GET", "/events", null, false, 200, none, 0);
    }

    /** Sends an upload with a declared length and a chunked one, each read inside the handler and after it. */
    public void exerciseUploads(Client client) throws Exception {
        for (String target : new String[] {"/now/upload", "/late/upload"}) {
            for (boolean chunked : new boolean[] {false, true}) {
                Answer plain = client.send("POST", target, bytes(), chunked);
                Assert.assertFalse(target, last.time.used());
                Answer paced = client.send("POST", target + "?paced", bytes(), chunked);
                Assert.assertArrayEquals(target, bytes(), plain.body);
                Assert.assertArrayEquals(target, bytes(), paced.body);
                Assert.assertEquals(target, plain.headers, paced.headers);
                Transfer t = last;
                // a socket may give a read less than it may take, so only the bounds are fixed
                long waited = t.time.waited();
                Assert.assertTrue(target + " " + waited, waited >= WAIT_NANOS && waited <= WAIT_NANOS + 200000000L);
                Assert.assertEquals(target, SIZE + (chunked ? "/-1" : "/" + SIZE), t.calls.get(t.calls.size() - 1));
            }
        }
    }

    private void compare(Client client, String method, String target, byte @Nullable [] body, boolean chunked,
            int status, List<String> calls, long wait, String... headers) throws Exception {
        String name = method + " " + target + " " + Arrays.toString(headers);
        Answer plain = client.send(method, target, body, chunked, headers);
        Transfer unpaced = last;
        Assert.assertEquals(name, status, plain.status);
        Answer paced = client.send(method, target + (target.indexOf('?') < 0 ? "?" : "&") + "paced", body, chunked,
                headers);
        Assert.assertNotSame(name, unpaced, last);
        Assert.assertFalse(name, unpaced.time.used());
        Assert.assertEquals(name, plain.status, paced.status);
        Assert.assertEquals(name, plain.headers, paced.headers);
        Assert.assertArrayEquals(name, plain.body, paced.body);
        expected.add(new Expected(name, last, calls, wait));
    }

    /** Waits for the closes of the last request, which may follow the end of its answer. */
    private void awaitCloses(String name, int count) throws InterruptedException {
        Transfer t = last;
        await(() -> t.closes.get() >= count);
        Assert.assertEquals(name, count, t.closes.get());
    }

    private static void await(BooleanSupplier done) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    /** Checks the listener calls, waits and closes of every paced request; the last call may follow the answer. */
    public void verify() throws InterruptedException {
        Assert.assertFalse(expected.isEmpty());
        for (Expected e : expected) {
            await(() -> e.transfer.calls.size() >= e.calls.size());
            Assert.assertEquals(e.name, e.calls, new ArrayList<>(e.transfer.calls));
            Assert.assertEquals(e.name, e.wait, e.transfer.time.waited(), 100);
            Assert.assertTrue(e.name + " " + e.transfer.closes, e.transfer.closes.get() <= 1);
        }
    }

    /** A client of a real server at {@code port}. */
    public static Client http(int port) {
        return (method, target, body, chunked, headers) -> {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + target).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(10000);
            c.setReadTimeout(10000);
            c.setUseCaches(false);
            for (int i = 0; i < headers.length; i += 2) {
                c.setRequestProperty(headers[i], headers[i + 1]);
            }
            if (body != null) {
                c.setDoOutput(true);
                if (chunked) {
                    c.setChunkedStreamingMode(3000);
                } else {
                    c.setFixedLengthStreamingMode(body.length);
                }
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body);
                }
            }
            List<Map.Entry<String, String>> lines = new ArrayList<>();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                for (String value : h.getValue()) {
                    if (h.getKey() != null) {
                        lines.add(new SimpleImmutableEntry<>(h.getKey(), value));
                    }
                }
            }
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) >= 0; ) {
                    all.write(b, 0, n);
                }
            }
            return new Answer(c.getResponseCode(), lines, all.toByteArray());
        };
    }

    /** A client of {@code adapter}. */
    public static Client inMemory(InMemoryHttpAdapter adapter) {
        return (method, target, body, chunked, headers) -> {
            InMemoryHttpAdapter.ClientRequest request = InMemoryHttpAdapter.ClientRequest.of(method, target);
            for (int i = 0; i < headers.length; i += 2) {
                request.header(headers[i], headers[i + 1]);
            }
            if (body != null) {
                request.header(chunked ? "Transfer-Encoding" : "Content-Length",
                        chunked ? "chunked" : String.valueOf(body.length)).body(body);
            }
            InMemoryHttpAdapter.ClientResponse r = adapter.send(request);
            Assert.assertFalse(target, r.abnormallyClosed());
            return new Answer(r.status(), r.headers(), r.body());
        };
    }
}
