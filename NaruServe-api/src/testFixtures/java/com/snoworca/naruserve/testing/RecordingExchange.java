package com.snoworca.naruserve.testing;

import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.spi.StreamDrain;
import com.snoworca.naruserve.spi.UpgradeHandler;
import com.snoworca.naruserve.spi.WebSocketEndpoint;
import com.snoworca.naruserve.spi.WebSocketSettings;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/**
 * Hand-written exchange that counts the calls the core makes (commit, finish, abort, sendFile) and keeps the
 * committed status, headers and body, so a test can tell the response's own abort from the in-memory adapter's
 * fallback abort of an unfinished exchange.
 */
@NullMarked
public final class RecordingExchange implements HttpExchange {
    public final String method;
    public final String path;
    public final List<Map.Entry<String, String>> requestHeaders = new ArrayList<>();
    // Atomic and volatile: the core may call these from the handler thread and an abort-caller thread at once.
    public final AtomicInteger commits = new AtomicInteger();
    public final AtomicInteger finishes = new AtomicInteger();
    public final AtomicInteger aborts = new AtomicInteger();
    public final AtomicInteger sendFiles = new AtomicInteger();
    /** The flush calls on the body stream. */
    public final AtomicInteger flushes = new AtomicInteger();
    public volatile int status;
    /** The length passed to commit; -2 before any commit. */
    public volatile long contentLength = -2;
    public long failWriteAfter = Long.MAX_VALUE;
    public Runnable onWrite = () -> { };
    public Runnable onCommit = () -> { };
    /** Runs in {@link #finish} after it is counted; may throw. */
    public Runnable onFinish = () -> { };
    /** Runs in {@link #abort} after it is counted; may throw. */
    public Runnable onAbort = () -> { };
    public volatile List<Map.Entry<String, String>> headers = Collections.emptyList();
    public final ByteArrayOutputStream body = new ByteArrayOutputStream();
    /** False only counts the response body in {@link #bodyBytes}, for a body too long to hold. */
    public volatile boolean keepBody = true;
    public final AtomicLong bodyBytes = new AtomicLong();
    /** Thrown by {@link #eventStream} when set (an IOException or a RuntimeException). */
    public volatile @Nullable Exception eventStreamFailure;
    /** Thrown by {@link #finish} after it is counted, when set. */
    public volatile @Nullable IOException finishFailure;
    /** Replaces {@link #webSocket} when set; without it {@code webSocket} is unsupported. */
    public volatile @Nullable WebSocketScript webSocketScript;
    /** The request body that the core reads; empty unless a test sets it. */
    public volatile InputStream requestBody = new ByteArrayInputStream(new byte[0]);
    private volatile @Nullable StreamDrain drain;

    /** What {@link #webSocket} does when a test scripts it. */
    public interface WebSocketScript {
        void run(WebSocketSettings settings, WebSocketEndpoint endpoint) throws IOException;
    }

    /** {@code headerPairs} are request header name, value, name, value, ... */
    public RecordingExchange(String method, String path, String... headerPairs) {
        this.method = method;
        this.path = path;
        for (int i = 0; i < headerPairs.length; i += 2) {
            requestHeaders.add(new SimpleImmutableEntry<>(headerPairs[i], headerPairs[i + 1]));
        }
    }

    /** Values of committed header {@code name}, case-insensitive. */
    public List<String> committed(String name) {
        List<String> values = new ArrayList<>();
        for (Map.Entry<String, String> h : headers) {
            if (h.getKey().equalsIgnoreCase(name)) {
                values.add(h.getValue());
            }
        }
        return values;
    }

    @Override
    public String methodToken() {
        return method;
    }

    @Override
    public String rawPath() {
        return path;
    }

    @Override
    public @Nullable String rawQuery() {
        return null;
    }

    @Override
    public String httpVersion() {
        return "HTTP/1.1";
    }

    @Override
    public List<Map.Entry<String, String>> headers() {
        return requestHeaders;
    }

    @Override
    public InputStream requestBody() {
        return requestBody;
    }

    @Override
    public String remoteAddress() {
        return "127.0.0.1";
    }

    @Override
    public boolean isSecure() {
        return false;
    }

    @Override
    public OutputStream commit(int status, List<Map.Entry<String, String>> headers, long contentLength) {
        commits.incrementAndGet();
        this.status = status;
        this.contentLength = contentLength;
        this.headers = headers;
        onCommit.run();
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                onWrite.run();
                if (body.size() >= failWriteAfter) {
                    throw new IOException("peer gone");
                }
                bodyBytes.addAndGet(len);
                if (keepBody) {
                    body.write(b, off, len);
                }
            }

            @Override
            public void flush() {
                flushes.incrementAndGet();
            }
        };
    }

    @Override
    public void finish() throws IOException {
        finishes.incrementAndGet();
        onFinish.run();
        IOException failure = finishFailure;
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void abort() {
        aborts.incrementAndGet();
        onAbort.run();
    }

    @Override
    public void sendFile(int status, List<Map.Entry<String, String>> headers, File file, long offset, long length) {
        sendFiles.incrementAndGet();
    }

    @Override
    public void upgrade(List<Map.Entry<String, String>> headers, UpgradeHandler handler) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void webSocket(WebSocketSettings settings, WebSocketEndpoint endpoint) throws IOException {
        WebSocketScript script = webSocketScript;
        if (script == null) {
            HttpExchange.super.webSocket(settings, endpoint);
            return;
        }
        script.run(settings, endpoint);
    }

    @Override
    public void eventStream(int status, List<Map.Entry<String, String>> headers, StreamDrain drain)
            throws IOException {
        Exception e = eventStreamFailure;
        if (e instanceof IOException) {
            throw (IOException) e;
        }
        if (e instanceof RuntimeException) {
            throw (RuntimeException) e;
        }
        commits.incrementAndGet();
        this.status = status;
        this.contentLength = -1;
        this.headers = headers;
        this.drain = drain; // never attached: the core falls back to its bounded queue
    }

    /** The drain stored by {@link #eventStream}, run by the test on its own thread; null before that. */
    // @req FR-SSE-002
    public @Nullable StreamDrain drain() {
        return drain;
    }
}
