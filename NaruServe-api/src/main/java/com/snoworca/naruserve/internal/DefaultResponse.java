package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.CachePolicy;
import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.Cookie;
import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.ResourceResolver;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.SseClient;
import com.snoworca.naruserve.common.AbortListeners;
import com.snoworca.naruserve.common.SafeCallbacks;
import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.spi.JsonCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.AbstractMap.SimpleImmutableEntry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/**
 * {@link Response} over one exchange. Leaving NEW is decided under the lock, once, and the status and headers are
 * snapshotted there; every exchange call (commit, body write, finish, abort) runs outside the lock so abort never
 * waits on I/O. A copy may outlive the handler (D-103); the adapter keeps the exchange open until the core finishes
 * or aborts it, and a concurrent abort makes the copy's next write fail. An exchange failure ends the response ABORTED instead of throwing, as Express ignores a dead socket
 * on send (UncheckedIOException is also API 24+).
 */
// @req FR-HTTP-013
// @req FR-HTTP-014
// @req FR-HTTP-015
// @req FR-HTTP-016
// @req FR-HTTP-017
// @req FR-HTTP-018
// @req FR-JSON-002
// @req FR-COOKIE-001
// @req IR-SSE-001
// @req FR-SSE-001
// @req IR-HTTP-014
// @req IR-HTTP-016
// @req IR-HTTP-018
// @req FR-HTTP-040
public final class DefaultResponse implements Response {

    private static final int CHUNK = 8192;
    private static final byte[] EMPTY = new byte[0];

    private final HttpExchange ex;
    private final boolean headRequest;
    private final @Nullable JsonCodec codec;
    private final AtomicBoolean inputClosed = new AtomicBoolean();
    private final AtomicLong bytesWritten = new AtomicLong();

    // Guarded by this.
    private ResponseState state = ResponseState.NEW;
    private boolean committed;
    private int status = 200;
    private final List<Map.Entry<String, String>> headers = new ArrayList<>();
    private final List<Map.Entry<String, String>> corsHeaders = new ArrayList<>();
    private boolean corsApplied;
    private @Nullable InputStream pendingIn;
    private @Nullable OutputStream pendingOut;
    private boolean copying;
    private boolean handlerDone;
    private @Nullable Throwable handlerFailure;
    private @Nullable Runnable onDone;
    private boolean doneFired;
    private @Nullable DefaultMimeTypes mimeTypes;
    private FileResponder.@Nullable ResolverTap tap;
    private @Nullable DefaultRequest request;
    private @Nullable CachePolicy defaultCache;
    /** Bytes the pending copy must deliver; -1 copies to the end of the input. */
    private long pendingLimit = -1;
    private @Nullable SseRegistry sseRegistry;
    private @Nullable DefaultSseClient sseClient;
    private boolean upgraded101;
    /** Set by {@link #openSession}: the exchange's abort reports now belong to the session. */
    private boolean sessionOpen;
    private final AbortListeners abortListeners = new AbortListeners();
    private @Nullable SafeLogger listenerLogger;
    /** What throttle and onProgress set; null without a setting. */
    private @Nullable TransferSettings transfer;
    private TransferTime transferTime = TransferTime.SYSTEM;
    private @Nullable ThrottleWaits throttleWaits;
    /** Of the running copy; null without one and without a setting. */
    private @Nullable TransferMeter meter;

    /** Status 200, no headers, state NEW; {@code headRequest} makes every body bodyless. */
    // @req FR-HTTP-013
    public DefaultResponse(HttpExchange ex, boolean headRequest) {
        this(ex, headRequest, null);
    }

    /** As above, with the app codec {@link #json} uses; no codec refuses json. */
    // @req FR-JSON-002
    public DefaultResponse(HttpExchange ex, boolean headRequest, @Nullable JsonCodec codec) {
        this.ex = ex;
        this.headRequest = headRequest;
        this.codec = codec;
    }

    /** The app's MIME registry for {@link #file}; unset means the built-in table only. */
    void mimeTypes(DefaultMimeTypes mimeTypes) {
        this.mimeTypes = mimeTypes;
    }

    /** The app's test hook for the resolver {@link #file} and {@link #download} read through. */
    void resolverTap(FileResponder.@Nullable ResolverTap tap) {
        this.tap = tap;
    }

    /** The app's SSE registry for {@link #sse}; unset means a registry of the default options. */
    // @req IR-SSE-001
    void sseRegistry(SseRegistry registry) {
        this.sseRegistry = registry;
    }

    /** The app logger for a failing listener or ContentSource close; unset means a console logger. */
    // @req FR-HTTP-035
    synchronized void listenerLogger(SafeLogger logger) {
        this.listenerLogger = logger;
    }

    private synchronized SafeLogger listenerLogger() {
        return SafeLogger.orConsole(listenerLogger);
    }

    /** The app's waits, which its shutdown ends. */
    // @req REL-HTTP-001
    synchronized void throttleWaits(ThrottleWaits waits) {
        this.throttleWaits = waits;
    }

    /** The test hook for the clock and the waits of a body with settings. */
    // @req FR-HTTP-040
    synchronized void transferTime(TransferTime time) {
        this.transferTime = time;
    }

    /**
     * Commits 200 with the event-stream headers, replacing an app-set Content-Type and Cache-Control and dropping
     * Content-Length and Transfer-Encoding, and enters STREAMING. A HEAD request gets the headers with no body and an
     * ended client. A RuntimeException from the exchange (a 503 from a stream limit) leaves the response NEW and is
     * rethrown for the error path; an IOException aborts the response and returns an ended client. After the
     * registry's shutdown flag the client is ended at once with the closing notice queued.
     */
    // @req IR-SSE-001
    // @req FR-SSE-001
    // @req FR-APP-020
    @Override
    public SseClient sse() {
        SseRegistry reg;
        Commit head = null;
        List<Map.Entry<String, String>> hs;
        DefaultSseClient client = null;
        int oldStatus;
        List<Map.Entry<String, String>> oldHeaders;
        DefaultRequest req = request;
        String rid = req != null ? req.requestId() : "";
        synchronized (this) {
            requireNew();
            oldStatus = status;
            oldHeaders = new ArrayList<>(headers);
            status = 200;
            put("Content-Type", "text/event-stream; charset=UTF-8");
            put("Cache-Control", "no-cache, no-transform");
            remove("Content-Length");
            remove("Transfer-Encoding");
            hs = new ArrayList<>(headers);
            if (sseRegistry == null) {
                sseRegistry = new SseRegistry(new DefaultSseOptions(), null, new SafeLogger(new ConsoleLogger()));
            }
            reg = sseRegistry;
            if (headRequest) {
                head = begin(0, EMPTY, false);
            } else {
                committed = true;
                state = ResponseState.STREAMING;
                // Set under the same lock, so an abort from another thread from here on ends this client.
                client = new DefaultSseClient(this, reg, Thread.currentThread(), rid);
                sseClient = client;
            }
        }
        if (client == null) {
            deliver(Objects.requireNonNull(head));
            return DefaultSseClient.ended(rid, reg.log());
        }
        if (!reg.register(client)) {
            // Past the shutdown flag: the stream still starts, carrying only the closing notice, and then ends.
            client.closing();
        }
        try {
            ex.eventStream(200, hs, client);
        } catch (RuntimeException e) {
            reg.remove(client);
            boolean reopened = false;
            synchronized (this) {
                if (state == ResponseState.STREAMING && !handlerDone) {
                    sseClient = null;
                    state = ResponseState.NEW;
                    committed = false;
                    status = oldStatus; // an app that catches the refusal answers with its own status and headers
                    headers.clear();
                    headers.addAll(oldHeaders);
                    reopened = true;
                }
            }
            if (!reopened) {
                abort(e); // the Dispatcher already passed, so nothing else would end this response
            }
            throw e;
        } catch (IOException e) {
            reg.remove(client);
            client.endBy("client");
            abort(e);
            client.runListeners();
        } catch (Error e) {
            reg.remove(client);
            abort(e);
            throw e;
        }
        return client;
    }

    /**
     * The end of an SSE stream, called by its drain: STREAMING becomes COMPLETED through {@code ex.finish()}, or
     * ABORTED for a {@code failure}; either fires onDone.
     */
    // @req IR-SSE-001
    // @req FR-SSE-004
    void sseEnded(@Nullable Throwable failure) {
        if (failure != null) {
            abort(failure);
            return;
        }
        synchronized (this) {
            if (state != ResponseState.STREAMING) {
                return;
            }
        }
        try {
            ex.finish();
        } catch (IOException | RuntimeException e) {
            abort(e);
            return;
        }
        synchronized (this) {
            if (state == ResponseState.STREAMING) {
                state = ResponseState.COMPLETED;
            }
        }
        fireDone();
    }

    /** The stream of a non-HEAD {@link #sse}, or null. */
    // @req FR-SSE-004
    synchronized @Nullable DefaultSseClient sseClient() {
        return sseClient;
    }

    /** Adds SSE bytes written by the client to {@link #bytesWritten}. */
    // @req FR-SSE-002
    void addWritten(long n) {
        bytesWritten.addAndGet(n);
    }

    /** The request whose method and conditional headers {@link #file} and {@link #download} evaluate. */
    void request(DefaultRequest request) {
        this.request = request;
    }

    /** The app's {@code defaultCache}: at commit it becomes Cache-Control when the response holds none. */
    // @req FR-STATIC-008
    synchronized void applyDefaultCache(@Nullable CachePolicy policy) {
        this.defaultCache = policy;
    }

    /** Replaces Cache-Control; the last call before commit wins. */
    // @req FR-STATIC-008
    @Override
    public Response cache(CachePolicy policy) {
        return header("Cache-Control", Objects.requireNonNull(policy, "policy").getHeaderValue());
    }

    /**
     * Sends {@code file} like a static file, with no Content-Disposition; a symbolic link, directory or missing file
     * throws {@link HttpException} 404 for the error path.
     */
    // @req FR-STATIC-006
    // @req FR-STATIC-011
    @Override
    public void file(File file) {
        Objects.requireNonNull(file, "file");
        answerFile(() -> FileResourceResolver.forFile(file), file.getName(), null);
    }

    /** As {@link #file}, with {@code Content-Disposition: attachment} naming the sanitised {@code filename}. */
    // @req FR-STATIC-011
    @Override
    public void download(File file, String filename) {
        Objects.requireNonNull(filename, "filename");
        Objects.requireNonNull(file, "file");
        answerFile(() -> FileResourceResolver.forFile(file), file.getName(), ContentDisposition.attachment(filename));
    }

    // @req IR-STATIC-003
    @Override
    public void fileFrom(File root, String path) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(path, "path");
        answerFile(() -> FileResourceResolver.below(root, path), path, null);
    }

    // @req IR-STATIC-003
    @Override
    public void downloadFrom(File root, String path, String filename) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(filename, "filename");
        answerFile(() -> FileResourceResolver.below(root, path), path, ContentDisposition.attachment(filename));
    }

    /** As {@link #file(File)} for bytes that are not a file, with the given Content-Type. */
    // @req IR-HTTP-016
    // @req REL-STATIC-001
    @Override
    public void file(ContentSource source, String contentType) {
        try (FileResponder.OwnedSource owned = own(source)) {
            checkHeader("Content-Type", contentType);
            answerSource(owned, contentType, null);
        }
    }

    /** As {@link #download(File, String)}; the name is the only one a type can come from. */
    // @req IR-HTTP-016
    // @req REL-STATIC-001
    @Override
    public void download(ContentSource source, String filename) {
        try (FileResponder.OwnedSource owned = own(source)) {
            Objects.requireNonNull(filename, "filename");
            answerSource(owned, mimeType(filename), ContentDisposition.attachment(filename));
        }
    }

    // @req REL-STATIC-001
    private FileResponder.OwnedSource own(ContentSource source) {
        return new FileResponder.OwnedSource(Objects.requireNonNull(source, "source"), listenerLogger());
    }

    /** The resolver of one file answer; a {@link FileNotFoundException} is a 404. */
    private interface FileRoot {
        ResourceResolver resolver() throws IOException;
    }

    /** Sends the file {@code path} names in {@code root}, its type taken from the last name of the path. */
    // @req FR-STATIC-011
    private void answerFile(FileRoot root, String path, @Nullable String disposition) {
        String type = mimeType(path.substring(path.lastIndexOf('/') + 1));
        answer(disposition != null, req -> {
            ResourceResolver r = FileResponder.tapped(root.resolver(), tap);
            attach(disposition);
            FileResponder.respond(req, this, r, path, FileAnswer.of(type));
        });
    }

    // @req IR-HTTP-016
    // @req FR-STATIC-013
    private void answerSource(FileResponder.OwnedSource source, String type, @Nullable String disposition) {
        answer(true, req -> {
            attach(disposition);
            FileResponder.respond(req, this, source, type);
        });
    }

    private String mimeType(String filename) {
        DefaultMimeTypes m = mimeTypes != null ? mimeTypes : new DefaultMimeTypes(new AppLifecycle());
        return m.lookup(filename, Collections.<String, String>emptyMap());
    }

    private void attach(@Nullable String disposition) {
        if (disposition != null) {
            header("Content-Disposition", disposition);
        }
    }

    /** One {@link FileResponder} answer for the request of this response. */
    private interface Answer {
        void send(DefaultRequest req) throws IOException;
    }

    /**
     * Runs {@code answer}: missing content is a 404 and any other I/O failure a 500 for the error path. With
     * {@code dropDisposition} a failure also takes away Content-Disposition, whoever set it, so an onError answer is
     * not saved as the file.
     */
    // @req FR-STATIC-011
    // @req IR-HTTP-016
    // @req REL-STATIC-001
    private void answer(boolean dropDisposition, Answer answer) {
        boolean answered = false;
        try {
            synchronized (this) {
                requireNew(); // before the content is evaluated, read or opened for an answer that cannot be sent
            }
            answer.send(answeredRequest());
            answered = true;
        } catch (FileNotFoundException e) {
            throw new HttpException(404, null, e);
        } catch (IOException e) {
            throw new HttpException(500, null, e);
        } finally {
            if (!answered && dropDisposition) {
                dropDisposition();
            }
        }
    }

    private DefaultRequest answeredRequest() {
        if (request != null) {
            return request;
        }
        Method method;
        try {
            method = Method.valueOf(ex.methodToken());
        } catch (IllegalArgumentException e) {
            method = Method.GET;
        }
        return new DefaultRequest(ex, headRequest ? Method.HEAD : method, Collections.<String, String>emptyMap());
    }

    /**
     * A file body that failed before the commit keeps none of its validator, range and cache headers, so an onError
     * answer does not carry them; {@code cache} and {@code disposition} also drop the Cache-Control and the
     * Content-Disposition the file answer set.
     */
    // @req FR-STATIC-011
    synchronized void dropFileHeaders(boolean cache, boolean disposition) {
        if (state == ResponseState.NEW) {
            remove("ETag");
            remove("Last-Modified");
            remove("Accept-Ranges");
            remove("Content-Range");
            if (cache) {
                remove("Cache-Control");
            }
            if (disposition) {
                remove("Content-Disposition");
            }
        }
    }

    private synchronized void dropDisposition() {
        if (state == ResponseState.NEW) {
            remove("Content-Disposition");
        }
    }

    // @req FR-HTTP-013
    // @req FR-HTTP-016
    @Override
    public synchronized Response status(int code) {
        if (!com.snoworca.naruserve.common.ResponseValues.isStatus(code)) {
            throw new IllegalArgumentException("status " + code + " is outside 100..999");
        }
        requireNew();
        status = code;
        return this;
    }

    /**
     * Replaces a same-name header (case-insensitive), as Express res.set does. The name must be an RFC 9110 token
     * and the value may hold no control character but HTAB (so no CR or LF) and no char above U+00FF.
     */
    // @req FR-HTTP-013
    // @req FR-HTTP-015
    @Override
    public synchronized Response header(String name, String value) {
        requireNew();
        checkHeader(name, value);
        put(name, value);
        return this;
    }

    /** Adds a header line after the {@link #header} check, keeping every earlier same-name line. */
    // @req IR-HTTP-014
    @Override
    public synchronized Response append(String name, String value) {
        requireNew();
        checkHeader(name, value);
        headers.add(new SimpleImmutableEntry<>(name, value));
        return this;
    }

    /**
     * Runs {@code listener} once when this response ends ABORTED, at once on the calling thread when it already
     * did, even while the aborting thread is still cleaning up; a failure it throws is logged and the next listener
     * still runs. No response lock is held while a listener runs.
     */
    // @req IR-HTTP-014
    // @req FR-HTTP-035
    @Override
    public void onAbort(Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        Runnable logged = () -> {
            try {
                listener.run();
            } catch (Throwable failure) {
                listenerLogger().error("onAbort listener failed", failure);
            }
        };
        boolean ended;
        synchronized (this) {
            ended = state == ResponseState.ABORTED;
        }
        if (ended) {
            SafeCallbacks.run(logged); // every entry to ABORTED also runs abortListeners.abort(), so never twice
        } else {
            abortListeners.onAbort(logged);
        }
    }

    // @req IR-HTTP-018
    @Override
    public synchronized Response throttle(long bytesPerSecond) {
        TransferSettings.checkRate(bytesPerSecond);
        requireNew();
        transfer = TransferSettings.withRate(transfer, bytesPerSecond);
        return this;
    }

    // @req IR-HTTP-018
    @Override
    public synchronized Response onProgress(ProgressListener listener) {
        Objects.requireNonNull(listener, "listener");
        requireNew();
        transfer = TransferSettings.withListener(transfer, listener);
        return this;
    }

    /** Records only framework CORS grants, which the standard error response must keep. */
    // @req FR-DX-010
    synchronized void corsHeader(String name, String value) {
        corsApplied=true;
        header(name, value);
        for (Iterator<Map.Entry<String, String>> it = corsHeaders.iterator(); it.hasNext();) {
            if (it.next().getKey().equalsIgnoreCase(name)) it.remove();
        }
        corsHeaders.add(new SimpleImmutableEntry<>(name, value));
    }

    /** A framework cache dimension, also restored if normal error handling clears application headers. */
    // @req FR-DX-010
    synchronized void corsVary(String field) {
        corsApplied=true;
        vary(field);
        String dimensions = null;
        for (Map.Entry<String, String> header : corsHeaders) {
            if (header.getKey().equalsIgnoreCase("Vary")) dimensions = header.getValue();
        }
        // Only framework dimensions survive; unrelated application Vary fields are dropped on error.
        if (dimensions != null) {
            for (String token : dimensions.split(",")) {
                if (field.equalsIgnoreCase(token.trim())) return;
            }
        }
        String value = dimensions == null ? field : dimensions + ", " + field;
        for (Iterator<Map.Entry<String, String>> it = corsHeaders.iterator(); it.hasNext();) {
            if (it.next().getKey().equalsIgnoreCase("Vary")) it.remove();
        }
        corsHeaders.add(new SimpleImmutableEntry<>("Vary", value));
    }

    /**
     * Adds a Vary field without replacing existing cache dimensions or Vary: *; the dimensions of every Vary line,
     * including lines added by {@link #append}, are merged into one line.
     */
    // @req FR-DX-010
    // @req IR-HTTP-014
    synchronized void vary(String field) {
        requireNew();
        checkHeader(field, "");
        String existing = null;
        for (Map.Entry<String, String> header : headers) {
            if (!header.getKey().equalsIgnoreCase("Vary")) continue;
            String line = header.getValue();
            for (String token : line.split(",")) {
                if ("*".equals(token.trim()) || field.equalsIgnoreCase(token.trim())) return;
            }
            if (!line.trim().isEmpty()) {
                existing = existing == null ? line : existing + ", " + line;
            }
        }
        put("Vary", existing == null ? field : existing + ", " + field);
    }

    /**
     * The {@code res.header} check, shared with {@code HttpException.withHeader}: {@link NullPointerException} for a
     * null name or value, {@link IllegalArgumentException} for a non-token name or a bad value char. Not API.
     */
    // @req FR-HTTP-015
    // @req IR-HTTP-008
    public static void checkHeader(String name, String value) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(value, "value");
        if (!isToken(name) || !isFieldValue(value)) {
            throw badHeader();
        }
    }

    /** Appends one Set-Cookie line, never replacing an earlier one; nothing is added when validation throws. */
    // @req FR-COOKIE-001
    @Override
    public synchronized Response addCookie(Cookie cookie) {
        Objects.requireNonNull(cookie, "cookie");
        requireNew();
        String line = CookieSerializer.serialize(cookie);
        if (!isFieldValue(line)) {
            throw badHeader(); // a char above U+00FF in path or domain, same rule as res.header
        }
        headers.add(new SimpleImmutableEntry<>("Set-Cookie", line));
        return this;
    }

    // @req FR-HTTP-014
    @Override
    // @req FR-DX-002
    public void send(@Nullable Object body) {
        if (body == null) {
            end();
        } else if (body instanceof String) {
            write(((String) body).getBytes(StandardCharsets.UTF_8), "text/plain; charset=UTF-8");
        } else if (body instanceof byte[]) {
            write((byte[]) body, "application/octet-stream");
        } else {
            json(body);
        }
    }

    // @req FR-HTTP-014
    @Override
    public void html(String body) {
        write(body.getBytes(StandardCharsets.UTF_8), "text/html; charset=UTF-8");
    }

    /**
     * Refuses a response that left NEW before calling the codec, then encodes {@code value} into a buffer and sends it
     * in one commit: a codec failure throws with the response still NEW, so the error path answers 500 and no partial
     * output is sent.
     */
    // @req FR-JSON-002
    @Override
    public void json(@Nullable Object value) {
        JsonCodec c = codec;
        if (c == null) {
            throw new IllegalStateException("this response has no JsonCodec; build the app with RestApp.builder()");
        }
        synchronized (this) {
            requireNew();
        }
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try {
            Writer w = new OutputStreamWriter(buf, StandardCharsets.UTF_8);
            c.encode(value, w);
            w.flush();
        } catch (IOException e) {
            // A buffer write never fails, so this is the codec's own failure: a server error.
            throw new HttpException(500, "JSON encoding failed", e);
        }
        write(buf.toByteArray(), StandardErrors.JSON_TYPE);
    }

    // @req FR-HTTP-014
    @Override
    public void end() {
        write(EMPTY, null);
    }

    /**
     * Commits with unknown length and enters STREAMING without reading {@code in}; the Dispatcher calls
     * {@link #runTransfer} after the handler returns. A bodyless response closes {@code in} without copying. The
     * response owns {@code in} even when it refuses the call, so a refusal closes it too.
     */
    // @req FR-HTTP-014
    // @req FR-HTTP-016
    // @req FR-HTTP-017
    @Override
    public void stream(InputStream in, String contentType) {
        if (contentType == null) { // only the internal sendBody path passes no type
            closeQuietly(in);
            throw new NullPointerException("contentType");
        }
        startBody(in, 0, contentType, -1, false);
    }

    /**
     * The {@link #stream} copy with {@code contentLength} as the framing length: sends the headers the app set, drops
     * its Content-Length and Transfer-Encoding, adds no Content-Type and never takes the app's {@code defaultCache}.
     * A non-negative length sends exactly that many bytes (a shorter stream aborts, a longer one is cut there), -1
     * leaves the framing to the adapter, and a length below -1 closes {@code in} and throws
     * {@link IllegalArgumentException}. HEAD and 304 keep a non-negative length as Content-Length with no body; 204
     * sends neither.
     */
    // @req IR-HTTP-014
    // @req FR-HTTP-036
    // @req FR-HTTP-037
    @Override
    public void relay(InputStream in, long contentLength) {
        Objects.requireNonNull(in, "in");
        if (contentLength < -1) {
            closeQuietly(in);
            throw new IllegalArgumentException("contentLength " + contentLength + " is below -1");
        }
        startBody(in, 0, null, contentLength, true);
    }

    /**
     * A file body: skips {@code skip} bytes of {@code in} (looping over {@link InputStream#skip}, then reading),
     * commits {@code status} with Content-Length {@code length} and copies exactly {@code length} bytes in 8192-byte
     * reads like {@link #stream}; never {@link HttpExchange#sendFile}. Closes {@code in}. A skip that reaches the
     * end of {@code in} throws {@link IOException} before the commit; a stream whose skip passes its end, or that ends
     * inside the body, aborts the response after the commit.
     */
    // @req FR-STATIC-003
    // @req FR-STATIC-011
    public void sendBody(int status, InputStream in, long skip, long length) throws IOException {
        try {
            for (long left = skip; left > 0; ) {
                long k = in.skip(left);
                if (k <= 0) {
                    if (in.read() < 0) {
                        throw new IOException("the file ends before byte " + skip);
                    }
                    k = 1;
                }
                left -= k;
            }
        } catch (IOException | RuntimeException e) {
            closeQuietly(in);
            throw e;
        }
        startBody(in, status, null, length, false);
    }

    /**
     * Commits for a body copied from {@code in}: {@code length} -1 is unknown; status 0 keeps the current one;
     * {@code relay} commits without the app's {@code defaultCache}. A 204 never carries Content-Length and a 304 only
     * from {@code relay}.
     */
    // @req FR-HTTP-036
    // @req FR-HTTP-037
    private void startBody(InputStream in, int newStatus, @Nullable String contentType, long length, boolean relay) {
        RuntimeException refusal;
        Commit c = null;
        boolean bodyless = false;
        synchronized (this) {
            refusal = state != ResponseState.NEW ? notNew()
                    : contentType != null && !isFieldValue(contentType) ? badHeader() : null;
            if (refusal == null) {
                if (newStatus != 0) {
                    status = newStatus;
                }
                pendingIn = in;
                pendingLimit = length;
                if (contentType != null) {
                    put("Content-Type", contentType);
                }
                remove("Content-Length"); // an unknown length leaves the framing to the adapter
                remove("Transfer-Encoding");
                if (length >= 0 && status != 204 && (relay || status != 304)) {
                    put("Content-Length", String.valueOf(length));
                }
                bodyless = bodyless();
                c = begin(bodyless ? 0 : length, EMPTY, relay);
            }
        }
        if (refusal != null) {
            closeQuietly(in);
            throw refusal;
        }
        if (bodyless) {
            closeInput();
            deliver(c);
            return;
        }
        OutputStream out;
        try {
            out = ex.commit(c.status, c.headers, c.length);
        } catch (IOException | RuntimeException e) {
            abort(e);
            return;
        } catch (Error e) {
            abort(e);
            throw e;
        }
        synchronized (this) {
            if (!startStreaming(out) || !handlerDone) {
                return; // aborted, or the Dispatcher runs or aborts the copy when the handler finishes
            }
        }
        // Called from another thread after the handler finished: the Dispatcher already passed, so this call owns it.
        Throwable failure;
        synchronized (this) {
            failure = handlerFailure;
        }
        if (failure != null) {
            abort(failure);
        } else {
            runTransfer();
        }
    }

    /** COMMITTED to STREAMING into {@code out}; false when aborted meanwhile, which closed the input. */
    private synchronized boolean startStreaming(OutputStream out) {
        if (state != ResponseState.COMMITTED) {
            return false;
        }
        pendingOut = out;
        state = ResponseState.STREAMING;
        return true;
    }

    /**
     * Copies the pending stream to the exchange in 8192-byte reads; never throws to the adapter. With settings a
     * chunk is no larger than the rate allows at once and waits between its read and its write, outside every lock.
     */
    // @req FR-HTTP-014
    // @req FR-HTTP-016
    // @req FR-HTTP-040
    public void runTransfer() {
        InputStream in;
        OutputStream out;
        long left;
        TransferMeter pace;
        synchronized (this) {
            if (state != ResponseState.STREAMING || pendingIn == null || pendingOut == null) {
                return;
            }
            in = pendingIn;
            out = pendingOut;
            left = pendingLimit;
            pendingOut = null; // claims the copy: a second runTransfer finds nothing to run
            copying = true;
            pace = transfer == null ? null : transfer.meter(left, transferTime, listenerLogger(), throttleWaits);
            meter = pace;
        }
        try {
            byte[] buf = new byte[CHUNK];
            while (left != 0) {
                int wanted = left < 0 ? buf.length : (int) Math.min(buf.length, left);
                int n = in.read(buf, 0, pace == null ? wanted : (int) pace.chunk(wanted));
                if (n == -1) {
                    if (left > 0) {
                        throw new IOException("the source ended " + left + " bytes before the committed length");
                    }
                    break;
                }
                if (pace != null) {
                    pace.await(n);
                }
                if (state() != ResponseState.STREAMING) {
                    return; // aborted meanwhile
                }
                out.write(buf, 0, n);
                bytesWritten.addAndGet(n);
                if (left > 0) {
                    left -= n;
                }
                if (pace != null) {
                    pace.passed(n);
                }
            }
            ex.finish();
            boolean completed;
            synchronized (this) {
                completed = state == ResponseState.STREAMING;
                if (completed) {
                    state = ResponseState.COMPLETED;
                }
            }
            if (completed && pace != null) {
                pace.finish();
            }
        } catch (IOException | RuntimeException e) {
            abort(e);
        } catch (Error e) {
            abort(e);
            throw e;
        } finally {
            closeInput();
            synchronized (this) {
                copying = false;
                meter = null;
            }
            fireDone();
        }
    }

    /** Body bytes handed to the exchange OutputStream; 0 for HEAD and bodyless responses. */
    // @req FR-APP-019
    long bytesWritten() {
        return bytesWritten.get();
    }

    /** The committed status, or the current status when never committed. */
    // @req FR-APP-019
    synchronized int statusCode() {
        return status;
    }

    /**
     * Runs {@code callback} once, on the first entry to COMPLETED or ABORTED and only after a running copy ended;
     * at once when that already happened.
     */
    // @req FR-APP-019
    void onDone(Runnable callback) {
        synchronized (this) {
            onDone = callback;
        }
        fireDone();
    }

    private void fireDone() {
        Runnable cb;
        synchronized (this) {
            boolean ended = state == ResponseState.COMPLETED || state == ResponseState.ABORTED;
            if (!ended || copying || doneFired || onDone == null) {
                return;
            }
            doneFired = true;
            cb = onDone;
        }
        cb.run();
    }

    // @req FR-HTTP-015
    @Override
    public synchronized boolean isCommitted() {
        return committed;
    }

    /**
     * No-op once COMPLETED or ABORTED; otherwise ABORTED, the exchange aborted and a pending stream closed. Safe from
     * any thread: a running copy keeps the input and closes it itself once its read returns, so the input is never
     * closed under a read, and its throttle wait ends at once. An SSE stream ends with cause error, and runs its
     * listeners here when no drain started.
     * The onAbort listeners run once here, on the aborting thread, after the exchange abort and, unless a running
     * copy closes the input itself, the input close, also when that cleanup throws.
     */
    // @req FR-HTTP-015
    // @req FR-SSE-004
    // @req FR-HTTP-035
    @Override
    public void abort(@Nullable Throwable error) {
        abort(error, false);
    }

    /**
     * The exchange's onAbort hook: {@link #abort} with no error, a no-op once {@link #openSession} handed the
     * connection to the session, decided under the same lock. A handler that reads its upload after it answered
     * waits no more either.
     */
    // @req FR-HTTP-035
    // @req FR-APP-019
    // @req REL-HTTP-001
    void abortByExchange() {
        if (request != null) {
            request.abortTransfer();
        }
        abort(null, true);
    }

    private void abort(@Nullable Throwable error, boolean byExchange) {
        boolean copyRunning;
        DefaultSseClient sse;
        TransferMeter running;
        synchronized (this) {
            if (state == ResponseState.COMPLETED || state == ResponseState.ABORTED || (byExchange && sessionOpen)) {
                return;
            }
            state = ResponseState.ABORTED;
            copyRunning = copying;
            sse = sseClient;
            running = meter;
        }
        if (running != null) {
            running.abort();
        }
        if (request != null) {
            request.abortTransfer();
        }
        try {
            if (sse != null) {
                sse.endBy("error"); // wakes a waiting drain, which writes what is queued and ends
            }
            ex.abort();
        } finally {
            try {
                if (!copyRunning) {
                    closeInput();
                }
            } finally {
                abortListeners.abort(); // on this thread, also when the cleanup threw; no listener stops the rest
            }
        }
        fireDone(); // a running copy fires it when it ends
        if (sse != null && !sse.drainStarted()) {
            sse.runListeners(); // no drain will run them; a later drain call returns at once
        }
    }

    // @req FR-HTTP-016
    public synchronized ResponseState state() {
        return state;
    }

    /** True for status 204 or 304 and for a HEAD request: no body bytes are written. */
    // @req FR-HTTP-017
    public synchronized boolean bodyless() {
        return status == 204 || status == 304 || headRequest;
    }

    /** Configured CORS decisions remain an extension boundary across either finalhandler profile. */
    // @req FR-DX-010 AC-1 AC-2 AC-6
    synchronized void restoreCorsHeaders() {
        if(!corsApplied)return;
        for(java.util.Iterator<Map.Entry<String,String>> it=headers.iterator();it.hasNext();) {
            if(isAccessControl(it.next().getKey()))it.remove();
        }
        for(Map.Entry<String,String> header:corsHeaders)put(header.getKey(),header.getValue());
    }

    // @req FR-APP-024 AC-3; FR-DX-010 AC-6; CON-APP-010 AC-7
    synchronized void prepareFinalErrorHeaders(@Nullable Throwable error) {
        requireNew();
        if(corsApplied)headers.clear();
        removeEncodingHeaders();
        remove("Content-Language");
        applyErrorHeaders(error);
    }

    /** How an earlier body was encoded or cut does not describe the body of the error answer. */
    private void removeEncodingHeaders() {
        remove("Content-Encoding");
        remove("Content-Range");
    }

    /**
     * Prepares the headers for an error answer that a caller outside Core writes: the headers that describe the format
     * of an earlier body go, those of an {@link HttpException} come, and the others stay. The caller's body has its own
     * Content-Type, and app.cors, once it ran for the request, decides the CORS headers and Vary.
     */
    // @req IR-AUTH-006
    public synchronized void errorHeaders(@Nullable Throwable error) {
        requireNew();
        remove("Content-Type");
        removeEncodingHeaders();
        if (!(error instanceof HttpException)) {
            return;
        }
        List<Map.Entry<String, String>> extra = new ArrayList<>();
        for (Map.Entry<String, String> header : ((HttpException) error).headers()) {
            String name = header.getKey();
            boolean ofCors = corsApplied && (isAccessControl(name) || name.equalsIgnoreCase("Vary"));
            if (!ofCors && !name.equalsIgnoreCase("Content-Type")) {
                extra.add(header);
            }
        }
        replaceHeaders(extra);
    }

    private void replaceHeaders(List<Map.Entry<String, String>> replacements) {
        for (Map.Entry<String, String> header : replacements) {
            remove(header.getKey());
        }
        headers.addAll(replacements);
    }

    private static boolean isAccessControl(String name) {
        return name.regionMatches(true, 0, "Access-Control-", 0, 15);
    }

    /** One exception-header/CORS policy shared by retained JSON and common HTML final responses. */
    private void applyErrorHeaders(@Nullable Throwable error) {
        if(error instanceof HttpException) {
            replaceHeaders(((HttpException)error).headers());
        }
        restoreCorsHeaders();
    }

    /** A common HTTP callback returned; NEW remains pending, a queued stream may now run. */
    // @req FR-APP-023 AC-1
    void callbackReturned() {
        boolean transfer;
        synchronized(this) { handlerDone=true; transfer=state==ResponseState.STREAMING; }
        if(transfer)runTransfer();
    }

    /**
     * The Dispatcher's rule after the handler returned: NEW ends as {@link #end} does, STREAMING runs the copy.
     * Deciding and leaving NEW happen under one lock, so a late write from another thread cannot commit twice.
     */
    // @req FR-HTTP-016
    void afterHandler() {
        Commit c;
        synchronized (this) {
            handlerDone = true;
            if (state == ResponseState.STREAMING) {
                c = null;
            } else if (state == ResponseState.NEW) {
                c = prepare(EMPTY, null);
            } else {
                return;
            }
        }
        if (c == null) {
            runTransfer();
        } else {
            deliver(c);
        }
    }

    /**
     * End state of an upgraded exchange, after {@code HttpExchange.webSocket} returned: NEW becomes COMPLETED with
     * status 101 and the exchange is finished once, without a commit (the adapter wrote the 101). A finish that fails
     * because the connection is already gone aborts instead, which runs the onAbort listeners. No-op when the
     * response already left NEW.
     */
    // @req FR-WS-001
    void upgraded() {
        synchronized (this) {
            if (state != ResponseState.NEW) {
                return;
            }
            handlerDone = true;
            status = 101;
            committed = true;
            state = ResponseState.COMPLETED;
            upgraded101 = true;
        }
        try {
            ex.finish();
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                state = ResponseState.ABORTED;
            }
            try {
                ex.abort();
            } finally {
                abortListeners.abort();
            }
        }
        fireDone();
    }

    /**
     * The session's onOpen gate: false when the response already left NEW (an abort came first), so no 101 may be
     * reported; else true, and a later exchange-reported abort ends the session, not this response.
     */
    // @req FR-HTTP-035
    // @req FR-APP-019
    synchronized boolean openSession() {
        if (state != ResponseState.NEW) {
            return false;
        }
        sessionOpen = true;
        return true;
    }

    /** True once {@link #upgraded} ended this response: the session writes its own access lines. */
    // @req FR-APP-019
    synchronized boolean upgraded101() {
        return upgraded101;
    }

    /**
     * The error path's outcome, decided by the state read once under the lock after the onError chain: NEW drops the
     * status and headers set so far and sends {@code status} with the JSON {@code body} (bodyless for HEAD),
     * STREAMING and COMMITTED abort, COMPLETED and ABORTED stay unchanged.
     */
    // @req FR-HTTP-016
    // @req FR-APP-005
    // @req FR-HTTP-024
    // @req IR-HTTP-008
    void afterFailure(int status, byte[] body, Throwable error) {
        Commit c;
        synchronized (this) {
            handlerDone = true;
            handlerFailure = error;
            if (state == ResponseState.STREAMING || state == ResponseState.COMMITTED) {
                c = null;
            } else if (state == ResponseState.NEW) {
                this.status = status;
                headers.clear();
                put("Content-Type", StandardErrors.JSON_TYPE);
                if (status == 408) {
                    put("Connection", "close"); // FR-ENGINE-005 AC-2: the adapter closes after a 408
                }
                applyErrorHeaders(error);
                c = prepare(body, null);
            } else {
                return;
            }
        }
        if (c == null) {
            abort(error);
        } else {
            deliver(c);
        }
    }

    /** Commit, write unless bodyless, finish; a HEAD response keeps the Content-Length the body would have had. */
    // @req FR-HTTP-014
    // @req FR-HTTP-017
    private void write(byte[] body, @Nullable String defaultType) {
        Commit c;
        synchronized (this) {
            requireNew();
            c = prepare(body, defaultType);
        }
        deliver(c);
    }

    /** Sets the framing headers (none for 204 and 304) and leaves NEW; the caller holds the lock. */
    private Commit prepare(byte[] body, @Nullable String defaultType) {
        if (defaultType != null && !hasHeader("Content-Type")) {
            put("Content-Type", defaultType);
        }
        remove("Content-Length");
        remove("Transfer-Encoding");
        if (status != 204 && status != 304) {
            put("Content-Length", String.valueOf(body.length));
        }
        // HEAD: commit length 0 (no body bytes) while the header keeps the GET length, per HttpExchange.commit.
        return bodyless() ? begin(0, EMPTY, false) : begin(body.length, body, false);
    }

    /**
     * NEW to COMMITTED with a snapshot of status and headers; the caller holds the lock. The app's {@code defaultCache}
     * fills an absent Cache-Control, except when {@code relay} is true ({@link #relay}).
     */
    // @req FR-HTTP-036
    private Commit begin(long length, byte[] body, boolean relay) {
        CachePolicy fallback = defaultCache;
        if (fallback != null && !relay && !hasHeader("Cache-Control")) {
            put("Cache-Control", fallback.getHeaderValue()); // FR-HTTP-036 AC-6: whatever set it, a value stays
        }
        committed = true;
        state = ResponseState.COMMITTED;
        return new Commit(status, new ArrayList<>(headers), length, body);
    }

    /**
     * Runs the exchange calls of a prepared commit outside the lock; COMMITTED to COMPLETED, or ABORTED. The body
     * goes out in one write, or with settings through {@link #runTransfer}, which paces and reports it.
     */
    // @req FR-HTTP-040
    private void deliver(Commit c) {
        try {
            OutputStream out = ex.commit(c.status, c.headers, c.length);
            if (metered(c.body)) {
                if (startStreaming(out)) {
                    runTransfer();
                }
                return;
            }
            if (c.body.length > 0) {
                out.write(c.body);
                bytesWritten.addAndGet(c.body.length);
            }
            ex.finish();
        } catch (IOException | RuntimeException e) {
            abort(e);
            return;
        } catch (Error e) {
            abort(e);
            throw e;
        }
        synchronized (this) {
            if (state == ResponseState.COMMITTED) {
                state = ResponseState.COMPLETED;
            }
        }
        fireDone();
    }

    /** Whether settings apply to {@code body}, which then is the pending input; a bodyless answer has none. */
    private synchronized boolean metered(byte[] body) {
        if (transfer == null || bodyless()) {
            return false;
        }
        pendingIn = new ByteArrayInputStream(body);
        pendingLimit = body.length;
        return true;
    }

    /** Closes the stream's input at most once, whichever of success, failure or abort gets here first. */
    private void closeInput() {
        InputStream in;
        synchronized (this) {
            in = pendingIn;
        }
        if (in != null && inputClosed.compareAndSet(false, true)) {
            closeQuietly(in);
        }
    }

    private void requireNew() {
        if (state != ResponseState.NEW) {
            throw notNew();
        }
    }

    private IllegalStateException notNew() {
        return new IllegalStateException("response is " + state);
    }

    private static IllegalArgumentException badHeader() {
        return new IllegalArgumentException("bad header: name not a token, or CR, LF, a control char or a char above U+00FF in the value");
    }

    private void put(String name, String value) {
        remove(name);
        headers.add(new SimpleImmutableEntry<>(name, value));
    }

    private void remove(String name) {
        for (Iterator<Map.Entry<String, String>> it = headers.iterator(); it.hasNext();) {
            if (it.next().getKey().equalsIgnoreCase(name)) {
                it.remove();
            }
        }
    }

    private boolean hasHeader(String name) {
        for (Map.Entry<String, String> h : headers) {
            if (h.getKey().equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    /** RFC 9110 token: one or more tchar; the cookie parser and {@code Cookie} share it. Not API. */
    public static boolean isToken(String s) {
        return com.snoworca.naruserve.common.HttpHeaderValues.isToken(s);
    }

    /** The header value check; {@link com.snoworca.naruserve.common.HttpHeaderValues#isFieldValue} holds the rule. */
    // @req IR-HTTP-012
    static boolean isFieldValue(String s) {
        return com.snoworca.naruserve.common.HttpHeaderValues.isFieldValue(s);
    }

    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // nothing left to do with a source we were closing anyway
        }
    }

    /** Status, header snapshot, commit length and the body bytes to write, fixed when leaving NEW. */
    private static final class Commit {
        final int status;
        final List<Map.Entry<String, String>> headers;
        final long length;
        final byte[] body;

        Commit(int status, List<Map.Entry<String, String>> headers, long length, byte[] body) {
            this.status = status;
            this.headers = headers;
            this.length = length;
            this.body = body;
        }
    }
}
