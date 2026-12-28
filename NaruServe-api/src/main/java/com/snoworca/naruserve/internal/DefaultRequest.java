package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.common.AttributeValues;

import com.snoworca.naruserve.ApplicationContext;
import com.snoworca.naruserve.BodyAlreadyConsumedException;
import com.snoworca.naruserve.Cookie;
import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.Method;
import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.TypeRef;
import com.snoworca.naruserve.UploadFile;
import com.snoworca.naruserve.spi.HttpExchange;
import com.snoworca.naruserve.spi.JsonCodec;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/** {@link Request} over one exchange; built by the Dispatcher only for a matched HTTP route. */
// @req FR-HTTP-009
// @req FR-HTTP-025
// @req FR-HTTP-011
// @req FR-HTTP-012
// @req FR-JSON-001
// @req FR-COOKIE-002
// @req FR-MULTIPART-003
public final class DefaultRequest implements Request {

    private final HttpExchange ex;
    private volatile String requestId = "";
    private volatile long startNanos = System.nanoTime();
    private final @Nullable Method method;
    private volatile RequestView view;
    private final String originalUrl;
    private final ConcurrentHashMap<String, Object> attributes = new ConcurrentHashMap<>();
    private final BodyState body = new BodyState();
    private final Object inputLock = new Object();
    // The exclusive body reader acquires once. Terminal cleanup may race a deferred producer's acquisition.
    private @Nullable InputStream ownedInput;
    private boolean inputAcquiring, inputClosed;
    private final Object rawLock = new Object();
    // Guarded by rawLock: the one stream bodyStream handed out and the limit of the call that created it.
    private @Nullable RawBodyStream raw;
    private long rawLimit;
    // Guarded by rawLock: what throttle and onProgress set, fixed once bodyStream was called.
    private @Nullable TransferSettings transfer;
    private boolean rawCalled;
    private volatile TransferTime transferTime = TransferTime.SYSTEM;
    /** The meter of {@link #raw}; read without rawLock, so that an abort waits for nobody. */
    private volatile @Nullable TransferMeter transferMeter;
    private volatile boolean transferAborted;
    private volatile @Nullable ThrottleWaits throttleWaits;
    private volatile @Nullable SafeLogger listenerLogger;
    /** Set first by {@link #closeBody()}; a handed-out body stream reads no more after it. */
    private volatile boolean released;
    private final Object jsonLock = new Object();
    // Guarded by jsonLock; a non-null type distinguishes a cached JSON null from a failed parse.
    private @Nullable Type jsonType;
    private @Nullable Object jsonValue;
    private volatile @Nullable Map<String, List<String>> query;
    private final Object headerLock = new Object();
    // Built once under headerLock on the first headerNames() or rawHeaders() call.
    private volatile @Nullable HeaderEnumeration headerEnumeration;
    private volatile Cookie @Nullable [] cookies;
    private final @Nullable ApplicationContext context;
    private final @Nullable JsonCodec codec;
    private final long jsonLimit;
    /** The app's proxy trust setting; the Dispatcher sets it before any middleware runs. */
    private volatile ProxyTrustSetting proxyTrust;
    /** The app's raw body limit of {@link #bodyStream()}; the Dispatcher sets it before any middleware runs. */
    private volatile long rawBodyLimit = JsonBodyReader.DEFAULT_LIMIT;
    private final MultipartSettings multipart;
    private final long formLimit;
    private final SpoolRegistry spool;
    private final Object uploadLock = new Object();
    // Guarded by uploadLock.
    private @Nullable FormData parsed;
    private boolean uploadsReleased;

    /** {@code params} are the decoded variables of the RouteMatch; no application context. */
    // @req FR-HTTP-009
    public DefaultRequest(HttpExchange ex, Method method, Map<String, String> params) {
        this(ex, method, params, null);
    }

    /** As above, with the app's one context returned by {@link #application()}. */
    // @req FR-APP-007
    public DefaultRequest(HttpExchange ex, Method method, Map<String, String> params,
            @Nullable ApplicationContext context) {
        this(ex, method, params, context, null, JsonBodyReader.DEFAULT_LIMIT);
    }

    /** As above, with the app codec and JSON limit that {@link #body(Class)} uses; no codec refuses body reads. */
    // @req FR-JSON-001
    public DefaultRequest(HttpExchange ex, Method method, Map<String, String> params,
            @Nullable ApplicationContext context, @Nullable JsonCodec codec, long jsonLimit) {
        this(ex, method, params, context, codec, jsonLimit, false);
    }

    /** As above; {@code trustProxy} makes X-Forwarded-For and X-Forwarded-Proto count (app.trustProxy). */
    // @req FR-ENGINE-008
    public DefaultRequest(HttpExchange ex, Method method, Map<String, String> params,
            @Nullable ApplicationContext context, @Nullable JsonCodec codec, long jsonLimit, boolean trustProxy) {
        this(ex, method, params, context, codec, jsonLimit, trustProxy, new MultipartSettings(), 1048576L,
                new SpoolRegistry());
    }

    /** As above, with the app's multipart settings, urlencoded form limit and spool for the form accessors. */
    // @req FR-MULTIPART-003
    public DefaultRequest(HttpExchange ex, Method method, Map<String, String> params,
            @Nullable ApplicationContext context, @Nullable JsonCodec codec, long jsonLimit, boolean trustProxy,
            MultipartSettings multipart, long formLimit, SpoolRegistry spool) {
        this(ex,method,params,context,codec,jsonLimit,trustProxy,multipart,formLimit,spool,false);
    }

    // @req FR-HTTP-027 AC-1 AC-2 AC-3 AC-5
    DefaultRequest(HttpExchange ex, @Nullable Method method, Map<String,String> params,
            @Nullable ApplicationContext context, @Nullable JsonCodec codec,long jsonLimit,boolean trustProxy,
            MultipartSettings multipart,long formLimit,SpoolRegistry spool,boolean commonHttp) {
        this.multipart = Objects.requireNonNull(multipart, "multipart");
        this.formLimit = formLimit;
        this.spool = Objects.requireNonNull(spool, "spool");
        this.proxyTrust = ProxyTrustSetting.legacy(trustProxy);
        this.codec = codec;
        this.jsonLimit = jsonLimit;
        this.context = context;
        this.ex = ex;
        this.method = method;
        this.view = new RequestView(commonHttp?ex.rawPath():decodePath(ex.rawPath()),"",params);
        this.originalUrl = ex.rawPath()+(ex.rawQuery()==null?"":"?"+ex.rawQuery());
    }

    /** One UTF-8 percent-decoding pass; '+' stays '+' and no slash, trailing-slash or case policy applies. */
    // @req FR-HTTP-009
    static String decodePath(String rawPath) {
        return decode(rawPath, false);
    }

    /**
     * Parses the raw query once; a new {@code HttpException(400)} without message on every call for bad %XX or
     * invalid UTF-8, which the error path answers.
     */
    // @req FR-HTTP-025
    void decodeQuery() {
        if (query == null) {
            try {
                query = parseQuery(ex.rawQuery());
            } catch (IllegalArgumentException e) {
                throw new HttpException(400);
            }
        }
    }

    /**
     * {@code application/x-www-form-urlencoded} pairs split on '&', name and value split on the first '='; a pair
     * without '=' has an empty value, empty names are kept and empty pairs skipped. '+' is a space.
     */
    // @req FR-HTTP-025
    static Map<String, List<String>> parseQuery(@Nullable String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&", -1)) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String name = decode(eq < 0 ? pair : pair.substring(0, eq), true);
            String value = eq < 0 ? "" : decode(pair.substring(eq + 1), true);
            List<String> values = map.get(name);
            if (values == null) {
                values = new ArrayList<>(1);
                map.put(name, values);
            }
            values.add(value);
        }
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            e.setValue(Collections.unmodifiableList(e.getValue()));
        }
        return Collections.unmodifiableMap(map);
    }

    /** Package-visible owner of the body for the readers later waves add. */
    // @req FR-HTTP-019
    BodyState body() {
        return body;
    }

    private final java.util.Set<Throwable> loggedFailures=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable,Boolean>());
    // @req FR-APP-005 AC-8; FR-APP-024 AC-4
    void logFailure(Throwable error,SafeLogger logger) {
        if(StandardErrors.statusOf(error)!=500)return;
        synchronized(loggedFailures) { if(!loggedFailures.add(error))return; }
        logger.error("request "+requestId()+" failed",error);
    }

    /** Called once by the common HTTP ownership gate after callbacks and work leases release. */
    // @req FR-APP-023 AC-3
    // @req FR-HTTP-030
    void closeBody() throws java.io.IOException {
        released = true; // closes a bodyStream the handler left open; the input below is the one close of the source
        abortTransfer();
        body.close();
        InputStream input;
        boolean acquire;
        synchronized (inputLock) {
            if (inputClosed) return;
            inputClosed = true;
            input = ownedInput;
            ownedInput = null;
            acquire = input == null && !inputAcquiring;
        }
        // An unread normal request still releases its input. An in-progress acquisition closes on return.
        if (acquire) input = ex.requestBody();
        if (input != null) input.close();
    }

    /**
     * The exchange body counted by {@link #body()}. The JSON, form, multipart and raw readers call this after taking
     * the body.
     */
    // @req FR-JSON-001
    // @req IR-HTTP-013
    InputStream exchangeInput() {
        synchronized (inputLock) {
            if (inputClosed) throw new BodyAlreadyConsumedException("request body is closed");
            if (ownedInput != null) return body.stream(ownedInput);
            inputAcquiring = true;
        }
        InputStream input;
        try {
            input = Objects.requireNonNull(ex.requestBody(), "request input");
        } catch (RuntimeException | Error failure) {
            synchronized (inputLock) { inputAcquiring = false; }
            throw failure;
        }
        boolean closed;
        synchronized (inputLock) {
            inputAcquiring = false;
            closed = inputClosed;
            if (!closed) ownedInput = input;
        }
        if (closed) {
            BodyAlreadyConsumedException failure = new BodyAlreadyConsumedException("request body closed during input acquisition");
            try { input.close(); }
            catch (java.io.IOException | RuntimeException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
        return body.stream(input);
    }

    /**
     * The exchange body under the app's raw body limit: a read past it throws
     * {@link com.snoworca.naruserve.BodyTooLargeException}. Counts as {@code bodyStream(rawBodyLimit)} for the
     * repeat rule of {@link #rawStream}.
     */
    // @req IR-HTTP-013
    // @req IR-APP-009
    // @req FR-HTTP-030
    // @req FR-HTTP-031
    @Override
    public InputStream bodyStream() {
        return rawStream(rawBodyLimit);
    }

    /**
     * As {@link #bodyStream()} with {@code maxBytes} as the limit of this call only. {@code maxBytes} outside
     * {@code 1..1099511627776} throws {@link IllegalArgumentException} before the body is taken.
     */
    // @req IR-HTTP-013
    // @req FR-HTTP-030
    // @req FR-HTTP-031
    // @req FR-HTTP-038
    @Override
    public InputStream bodyStream(long maxBytes) {
        return rawStream(maxBytes);
    }

    // @req IR-HTTP-018
    @Override
    public Request throttle(long bytesPerSecond) {
        TransferSettings.checkRate(bytesPerSecond);
        synchronized (rawLock) {
            requireRawUncalled();
            transfer = TransferSettings.withRate(transfer, bytesPerSecond);
        }
        return this;
    }

    // @req IR-HTTP-018
    @Override
    public Request onProgress(ProgressListener listener) {
        Objects.requireNonNull(listener, "listener");
        synchronized (rawLock) {
            requireRawUncalled();
            transfer = TransferSettings.withListener(transfer, listener);
        }
        return this;
    }

    private void requireRawUncalled() {
        if (rawCalled) {
            throw new IllegalStateException("bodyStream was already called");
        }
    }

    /** The app logger for a failing progress listener; unset means a console logger. */
    // @req FR-HTTP-040
    void listenerLogger(SafeLogger logger) {
        this.listenerLogger = logger;
    }

    /** The app's waits, which its shutdown ends; the Dispatcher sets them before any middleware runs. */
    // @req REL-HTTP-001
    void throttleWaits(ThrottleWaits waits) {
        this.throttleWaits = waits;
    }

    /** The exchange was aborted or ended, on any thread: {@code bodyStream} reports and waits no more. */
    // @req FR-HTTP-041
    // @req REL-HTTP-001
    void abortTransfer() {
        transferAborted = true; // before the read below, as rawStream writes the meter before it reads this
        TransferMeter meter = transferMeter;
        if (meter != null) {
            meter.abort();
        }
    }

    /** The meter of the body stream that {@link #rawStream} makes, null without a setting; the caller holds rawLock. */
    private @Nullable TransferMeter newTransferMeter(long declared) {
        TransferSettings settings = transfer;
        if (settings == null) {
            return null;
        }
        TransferMeter meter = settings.meter(declared, transferTime, SafeLogger.orConsole(listenerLogger),
                throttleWaits);
        transferMeter = meter;
        if (transferAborted) {
            meter.abort();
        }
        return meter;
    }

    /** The test hook for the clock and the waits of a body with settings. */
    // @req FR-HTTP-040
    void transferTime(TransferTime time) {
        this.transferTime = time;
    }

    /**
     * Takes the body for the RAW reader on the first call and returns one {@link RawBodyStream} over the counted
     * exchange input, limited to {@code maxBytes} by a {@link LimitedInputStream}. A declared Content-Length over
     * {@code maxBytes} throws {@link HttpException} 413 from this call, before the exchange input is touched, and leaves
     * the body consumed as the JSON reader does. A repeated call returns that same stream while none of its bytes was
     * consumed and {@code maxBytes} is equal; after consumption it throws {@link BodyAlreadyConsumedException}, with
     * another limit {@link IllegalStateException}.
     */
    // @req FR-HTTP-030
    // @req FR-HTTP-031
    private InputStream rawStream(long maxBytes) {
        synchronized (rawLock) {
            rawCalled = true; // also when the call fails below (IR-HTTP-018 AC-8)
            long limit = LimitedInputStream.streamedByteLimit("maxBytes", maxBytes);
            RawBodyStream s = raw;
            if (s != null) {
                if (s.consumed || released) {
                    throw new BodyAlreadyConsumedException("request body stream already read, skipped or closed");
                }
                if (limit != rawLimit) {
                    throw new IllegalStateException("bodyStream was already called with limit " + rawLimit
                            + "; a repeated call must use the same limit, not " + limit);
                }
                return s;
            }
            body.begin(BodyState.Kind.RAW);
            long declared = contentLength();
            if (declared > limit) {
                body.complete();
                throw new HttpException(413);
            }
            InputStream limited = new LimitedInputStream(exchangeInput(), limit, declared);
            s = new RawBodyStream(limited, newTransferMeter(declared));
            raw = s;
            rawLimit = limit;
            return s;
        }
    }

    /** One read or skip of at most {@code allowed} bytes. */
    private interface Taking {
        long take(long allowed) throws java.io.IOException;
    }

    /**
     * The stream {@code bodyStream} hands out. A read that returns a byte, a skip that advances and close mark it
     * consumed; available does not. Its close and the request cleanup only close this view: the exchange input is
     * closed once, by {@link #closeBody()}. With a meter each read and skip first waits for the rate and takes no
     * more than it allows, and the listener hears what was taken.
     */
    // @req FR-HTTP-030
    // @req FR-HTTP-040
    private final class RawBodyStream extends java.io.FilterInputStream {
        volatile boolean consumed;
        private volatile boolean closed;
        private final @Nullable TransferMeter meter;

        RawBodyStream(InputStream source, @Nullable TransferMeter meter) {
            super(source);
            this.meter = meter;
        }

        /** How many of {@code wanted} bytes may be taken now, after the wait for them. */
        // @req FR-HTTP-040
        private long pace(TransferMeter m, long wanted) throws java.io.IOException {
            if (wanted <= 0) {
                return wanted;
            }
            long allowed = m.awaitSome(wanted);
            ensureOpen(); // the request may have ended during the wait
            if (allowed == 0) {
                throw new java.io.IOException("request aborted");
            }
            return allowed;
        }

        /** Notes what a read or skip did: it took {@code n} bytes, or met the end when that is negative. */
        // @req FR-HTTP-030
        // @req FR-HTTP-040
        private void took(long n) {
            TransferMeter m = meter;
            if (n > 0) {
                consumed = true;
                if (m != null) {
                    m.passed(n);
                    if (m.complete()) {
                        m.finish();
                    }
                }
            } else if (n < 0 && m != null) {
                m.sourceEnded();
            }
        }

        /**
         * Takes some of {@code wanted} bytes, as many as pass now; after a failure the listener hears no more. With a
         * meter, threads that read this stream together take turns, as they share its rate and its listener.
         */
        // @req FR-HTTP-041
        // @req PERF-HTTP-001
        private long take(long wanted, Taking taking) throws java.io.IOException {
            TransferMeter m = meter;
            if (m == null) {
                ensureOpen();
                return taking.take(wanted);
            }
            synchronized (m) { // only readers take this lock: an abort, a close and the shutdown wait for no read
                ensureOpen();
                long allowed = pace(m, wanted);
                try {
                    return taking.take(allowed);
                } catch (java.io.IOException | RuntimeException | Error e) {
                    m.broke();
                    throw e;
                }
            }
        }

        // @req FR-HTTP-030
        private void ensureOpen() throws java.io.IOException {
            if (closed || released) {
                throw new java.io.IOException("request body stream closed");
            }
        }

        // @req FR-HTTP-030
        @Override
        public int read() throws java.io.IOException {
            return (int) take(1, allowed -> {
                int b = in.read();
                took(b < 0 ? -1 : 1);
                return b;
            });
        }

        // @req FR-HTTP-030
        @Override
        public int read(byte[] b, int off, int len) throws java.io.IOException {
            return (int) take(len, allowed -> {
                int n = in.read(b, off, (int) allowed);
                took(n);
                return n;
            });
        }

        // @req FR-HTTP-030
        @Override
        public long skip(long n) throws java.io.IOException {
            return take(n, allowed -> {
                long s = in.skip(allowed);
                took(Math.max(0, s));
                return s;
            });
        }

        // @req FR-HTTP-030
        @Override
        public int available() throws java.io.IOException {
            ensureOpen();
            return in.available();
        }

        @Override
        public void close() {
            consumed = true;
            closed = true;
            TransferMeter m = meter;
            if (m != null) {
                m.abort(); // nothing after a normal end
            }
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public synchronized void mark(int readlimit) {
            // Unsupported: a reset would hand out consumed bytes again.
        }

        @Override
        public synchronized void reset() throws java.io.IOException {
            throw new java.io.IOException("mark/reset not supported");
        }
    }

    /**
     * One name per group of header names that match by {@link String#equalsIgnoreCase}, in first-seen order, each the
     * per-character {@link Character#toLowerCase(char)} of the group's first raw name; built once per request.
     */
    // @req IR-HTTP-013
    // @req FR-HTTP-032
    @Override
    public Set<String> headerNames() {
        return headerEnumeration().names;
    }

    /** The adapter's header lines as immutable entries in its order, case and multiplicity; built once per request. */
    // @req IR-HTTP-013
    // @req FR-HTTP-032
    @Override
    public List<Map.Entry<String, String>> rawHeaders() {
        return headerEnumeration().raw;
    }

    /**
     * The name {@link #headerNames()} lists for a group whose first raw name is {@code name}: each character mapped by
     * {@link Character#toLowerCase(char)}, so the result keeps the raw length and uses no locale (unlike
     * {@link String#toLowerCase}, which turns U+0130 into i + U+0307 and a word-final U+03A3 into U+03C2). Every
     * character matches its own lowercase by {@link String#equalsIgnoreCase}, so the listed name matches its group.
     */
    // @req FR-HTTP-032
    private static String headerKey(String name) {
        char[] c = name.toCharArray();
        for (int i = 0; i < c.length; i++) {
            c[i] = Character.toLowerCase(c[i]);
        }
        return new String(c);
    }

    /**
     * The one header-name matching rule of {@link #headerNames()}, {@link #header(String)} and {@link #headers(String)}:
     * two names are the same exactly when {@link String#equalsIgnoreCase} holds. That relation is transitive for names
     * made of BMP characters and well-formed surrogate pairs, which covers every name TinyHttpd (ASCII token characters
     * only) or a Servlet container (octet-decoded) can deliver, so the groups are well defined and
     * {@code headers(listedName)} returns exactly its group's values. On JDK 16+ names holding lone surrogates can match
     * non-transitively, so a value may then be reached through two listed names; this is a declared limit with no real
     * adapter path.
     */
    // @req FR-HTTP-011
    // @req FR-HTTP-032
    private static boolean sameHeaderName(String a, String b) {
        return a.equalsIgnoreCase(b);
    }

    // @req FR-HTTP-032
    private HeaderEnumeration headerEnumeration() {
        HeaderEnumeration h = headerEnumeration;
        if (h == null) {
            synchronized (headerLock) {
                h = headerEnumeration;
                if (h == null) {
                    h = new HeaderEnumeration(ex.headers());
                    headerEnumeration = h;
                }
            }
        }
        return h;
    }

    /** {@link #headerNames()} and {@link #rawHeaders()} built together from one pass over the adapter's list. */
    // @req FR-HTTP-032
    private static final class HeaderEnumeration {
        final Set<String> names;
        final List<Map.Entry<String, String>> raw;

        // @req FR-HTTP-032
        HeaderEnumeration(List<Map.Entry<String, String>> headers) {
            Set<String> n = new LinkedHashSet<>();
            // The first raw name of each listed name, in the order of n.
            List<String> firstRaw = new ArrayList<>();
            List<Map.Entry<String, String>> r = new ArrayList<>(headers.size());
            for (Map.Entry<String, String> e : headers) {
                String name = e.getKey();
                if (!matchesAny(firstRaw, name)) {
                    n.add(headerKey(name));
                    firstRaw.add(name);
                }
                r.add(new AbstractMap.SimpleImmutableEntry<>(name, e.getValue()));
            }
            names = Collections.unmodifiableSet(n);
            raw = Collections.unmodifiableList(r);
        }

        // @req FR-HTTP-032
        private static boolean matchesAny(List<String> firstRaw, String name) {
            for (String l : firstRaw) {
                if (sameHeaderName(name, l)) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Whether the app's proxy trust setting trusts the socket peer: the same {@link ProxyTrustSetting#trustsPeer}
     * decision that {@link #remoteAddress()} and {@link #isSecure()} make before they use a forwarding header.
     */
    // @req IR-HTTP-013
    // @req FR-HTTP-034
    @Override
    public boolean isFromTrustedProxy() {
        return proxyTrust.trustsPeer(ex.remoteAddress());
    }

    // @req IR-HTTP-017 AC-1 AC-2
    @Override
    public void checkPreconditions(@Nullable String etag, long lastModified) {
        Preconditions.check(this, etag, lastModified);
    }

    // @req IR-HTTP-017 AC-1 AC-7
    @Override
    public void checkPreconditions(File file) {
        Preconditions.check(this, Objects.requireNonNull(file, "file"));
    }

    // @req FR-JSON-001
    @Override
    public <T> @Nullable T body(Class<T> type) {
        return readJson(Objects.requireNonNull(type, "type"));
    }

    // @req FR-JSON-001
    @Override
    public <T> @Nullable T body(TypeRef<T> type) {
        return readJson(Objects.requireNonNull(type, "type").getType());
    }

    /** One successful decode per request; equal types share the cached value, including JSON null. */
    // @req FR-DX-007
    @SuppressWarnings("unchecked")
    private <T> @Nullable T readJson(Type type) {
        synchronized (jsonLock) {
            if (type.equals(jsonType) && body.state() == BodyState.State.CONSUMED) {
                return (T) jsonValue;
            }
            JsonCodec c = codec;
            if (c == null) {
                throw new IllegalStateException("this request has no JsonCodec; build the app with RestApp.builder()");
            }
            body.begin(BodyState.Kind.JSON);
            try {
                T value = JsonBodyReader.read(this, type, c, jsonLimit);
                jsonValue = value;
                jsonType = type;
                return value;
            } finally {
                body.complete();
            }
        }
    }

    /**
     * The one shared parse of a form body. A body whose media type (before ';', trimmed, case-insensitive) is neither
     * urlencoded nor multipart/form-data gives EMPTY while UNREAD, without reading it; once taken, sharedParse throws
     * BodyAlreadyConsumedException. A failed parse leaves later calls with that exception too.
     */
    // @req FR-MULTIPART-003
    FormData formData() {
        String type = header("Content-Type");
        String media = type == null ? "" : MultipartParser.mediaType(type);
        boolean urlencoded = media.equals("application/x-www-form-urlencoded");
        boolean multipartBody = media.equals("multipart/form-data");
        if (!urlencoded && !multipartBody && body.state() == BodyState.State.UNREAD) {
            return FormData.EMPTY;
        }
        try {
            FormData d = body.sharedParse(() -> {
                if (urlencoded) {
                    return FormData.urlencoded(FormBodyReader.read(exchangeInput(), contentLength(), formLimit));
                }
                if (!multipartBody) {
                    return FormData.EMPTY; // unreachable: sharedParse refuses a body that is not UNREAD
                }
                String boundary = MultipartParser.boundary(type);
                if (boundary == null) {
                    throw new HttpException(400, "multipart/form-data without a valid boundary");
                }
                return FormData.multipart(MultipartParser.parse(exchangeInput(), contentLength(), boundary, multipart,
                        formLimit, spool));
            });
            boolean late;
            synchronized (uploadLock) {
                parsed = d;
                late = uploadsReleased;
            }
            if (late) {
                releaseUploads(); // a parse that finished after the request ended keeps no file
            }
            return d;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new HttpException(400, null, e); // an IOException reading the body, as for a JSON body
        }
    }

    /** The request ended: release() on every part of the cached parse, and on one that finishes later; idempotent. */
    // @req FR-MULTIPART-006
    void releaseUploads() {
        FormData d;
        synchronized (uploadLock) {
            uploadsReleased = true;
            d = parsed;
        }
        if (d != null) {
            for (UploadFile p : d.parts()) {
                ((DefaultUploadFile) p).release();
            }
        }
    }

    /**
     * The Content-Length header as {@link DeclaredLength} reads it: one number or a list of one agreed number, else -1
     * (the adapter frames the body).
     */
    // @req FR-HTTP-031
    private long contentLength() {
        return DeclaredLength.of(header("Content-Length"));
    }

    // @req FR-MULTIPART-003
    @Override
    public @Nullable String form(String name) {
        Objects.requireNonNull(name, "name");
        return formData().firstText(name);
    }

    // @req FR-MULTIPART-003
    @Override
    public @Nullable UploadFile file(String name) {
        Objects.requireNonNull(name, "name");
        return formData().firstFile(name);
    }

    // @req FR-MULTIPART-003
    @Override
    public List<UploadFile> files(String name) {
        Objects.requireNonNull(name, "name");
        return formData().files(name);
    }

    // @req FR-MULTIPART-003
    @Override
    public List<UploadFile> parts() {
        return formData().parts();
    }

    @Override
    public Method method() {
        if(method==null)throw new IllegalStateException("use methodToken() for extended HTTP method "+ex.methodToken());
        return method;
    }

    @Override
    public String path() {
        return view.path;
    }

    @Override
    public String rawPath() {
        return ex.rawPath();
    }

    /** The raw query after '?', or null; the static 301 Location keeps it as sent. */
    @Nullable String rawQuery() {
        return ex.rawQuery();
    }

    /**
     * The id the dispatcher gave this request: the requestId of automatic error bodies and the rid of the access log
     * line. The Dispatcher sets it before any middleware runs.
     */
    // @req FR-HTTP-029
    // @req IR-HTTP-010
    @Override
    public String requestId() {
        return requestId;
    }

    /** The app's hop, CIDR or legacy proxy trust setting, set by the Dispatcher at request construction. */
    // @req SEC-ENGINE-003
    void proxyTrust(ProxyTrustSetting setting) {
        this.proxyTrust = Objects.requireNonNull(setting, "setting");
    }

    /** The app's raw body limit of {@link #bodyStream()}, set by the Dispatcher at request construction. */
    // @req IR-APP-009
    void rawBodyLimit(long bytes) {
        this.rawBodyLimit = bytes;
    }

    /** The adapter's peer address, whatever the proxy trust setting and the forwarding headers say. */
    // @req SEC-HTTP-001
    // @req IR-HTTP-010
    @Override
    public String socketAddress() {
        return ex.remoteAddress();
    }

    void requestId(String id) {
        this.requestId = id;
    }

    /** The System.nanoTime() the Dispatcher took when the request arrived; the WebSocket handshake line reads it. */
    // @req FR-APP-019
    void startNanos(long nanos) {
        this.startNanos = nanos;
    }

    long startNanos() {
        return startNanos;
    }

    // @req FR-HTTP-027 AC-1 AC-3 AC-4
    void applyView(RequestView view) { this.view=Objects.requireNonNull(view,"view"); }
    RequestView view() { return view; }
    @Override public String methodToken() { return ex.methodToken(); }
    @Override public String url() { return view.path+(ex.rawQuery()==null?"":"?"+ex.rawQuery()); }
    @Override public String originalUrl() { return originalUrl; }
    @Override public String baseUrl() { return view.baseUrl; }
    @Override public Map<String,Object> pathParams() { return view.params; }
    @Override public @Nullable String paramOrNull(String name) {
        Object value=view.params.get(Objects.requireNonNull(name,"name"));
        if(value instanceof String)return (String)value;
        if(value instanceof List<?> && !((List<?>)value).isEmpty())return (String)((List<?>)value).get(0);
        return null;
    }
    @SuppressWarnings("unchecked") @Override public List<String> paramValues(String name) {
        Object value=view.params.get(Objects.requireNonNull(name,"name"));
        if(value instanceof String)return Collections.singletonList((String)value);
        return value==null?Collections.emptyList():(List<String>)value;
    }
    @Override public void param(String name,@Nullable String value) {
        Objects.requireNonNull(name,"name");
        Map<String,Object> copy=new LinkedHashMap<>(view.params);
        if(value==null)copy.remove(name);else copy.put(name,value);
        applyView(new RequestView(view.path,view.baseUrl,copy));
    }
    @Override public void paramValues(String name,List<String> values) {
        Objects.requireNonNull(name,"name");Objects.requireNonNull(values,"values");
        List<String> checked=new ArrayList<>(values);
        for(String value:checked)Objects.requireNonNull(value,"parameter value");
        Map<String,Object> copy=new LinkedHashMap<>(view.params);copy.put(name,checked);
        applyView(new RequestView(view.path,view.baseUrl,copy));
    }
    @Override public String param(String name) {
        String value=paramOrNull(name);
        if(value==null)throw new IllegalArgumentException("no path parameter '"+name+"' in the matched pattern");
        return value;
    }

    // @req FR-HTTP-025
    @Override
    public @Nullable String query(String name) {
        List<String> values = queries(name);
        return values.isEmpty() ? null : values.get(0);
    }

    // @req FR-HTTP-025
    @Override
    public List<String> queries(String name) {
        decodeQuery();
        Map<String, List<String>> q = query;
        List<String> values = q == null ? null : q.get(name);
        return values == null ? Collections.<String>emptyList() : values;
    }

    // @req FR-HTTP-011
    // @req FR-HTTP-032
    @Override
    public @Nullable String header(String name) {
        for (Map.Entry<String, String> h : ex.headers()) {
            if (sameHeaderName(name, h.getKey())) {
                return h.getValue();
            }
        }
        return null;
    }

    // @req FR-HTTP-011
    // @req FR-HTTP-032
    @Override
    public List<String> headers(String name) {
        List<String> values = null;
        for (Map.Entry<String, String> h : ex.headers()) {
            if (sameHeaderName(name, h.getKey())) {
                if (values == null) {
                    values = new ArrayList<>(2);
                }
                values.add(h.getValue());
            }
        }
        return values == null ? Collections.<String>emptyList() : Collections.unmodifiableList(values);
    }

    /**
     * The adapter's value, or the client address the proxy trust setting resolves from X-Forwarded-For (legacy: the
     * left-most of the first line; hop and CIDR mode: counted from the right); Forwarded never.
     */
    // @req FR-ENGINE-008
    // @req SEC-ENGINE-001
    // @req SEC-ENGINE-002
    @Override
    public String remoteAddress() {
        ProxyTrustSetting t = proxyTrust;
        return t == ProxyTrustSetting.NONE ? ex.remoteAddress()
                : t.remoteAddress(ex.remoteAddress(), headers("X-Forwarded-For"));
    }

    // @req FR-ENGINE-008
    // @req SEC-ENGINE-003
    @Override
    public boolean isSecure() {
        ProxyTrustSetting t = proxyTrust;
        return t == ProxyTrustSetting.NONE ? ex.isSecure()
                : t.isSecure(ex.remoteAddress(), ex.isSecure(), headers("X-Forwarded-For"), headers("X-Forwarded-Proto"));
    }

    @Override
    public @Nullable String lastEventId() {
        return header("Last-Event-ID");
    }

    // @req FR-HTTP-012
    @Override
    public void attribute(String key, @Nullable Object value) {
        AttributeValues.put(attributes, key, value);
    }

    // @req FR-HTTP-012
    @Override
    @SuppressWarnings("unchecked") // a wrapper class stands for its primitive T, which is the boxed type at runtime
    public <T> @Nullable T attributeAs(String key, Class<T> type) {
        return AttributeValues.get(attributes, key, type);
    }

    static Class<?> wrapper(Class<?> type) {
        return AttributeValues.wrapper(type);
    }

    /** {@link PercentDecoder#decode}; IllegalArgumentException for bad %XX or invalid UTF-8. */
    private static String decode(String s, boolean plusAsSpace) {
        String decoded = PercentDecoder.decode(s, plusAsSpace);
        if (decoded == null) {
            throw new IllegalArgumentException("malformed percent-encoding or invalid UTF-8");
        }
        return decoded;
    }

    /** The Cookie header lines parsed once; a race parses twice to equal results, which is harmless. */
    // @req FR-COOKIE-002
    private Cookie[] parsedCookies() {
        Cookie[] c = cookies;
        if (c == null) {
            c = CookieParser.parse(headers("Cookie"));
            cookies = c;
        }
        return c;
    }

    // @req FR-COOKIE-002
    @Override
    public @Nullable Cookie cookie(String name) {
        Objects.requireNonNull(name, "name");
        for (Cookie c : parsedCookies()) {
            if (c.getName().equals(name)) {
                return copy(c);
            }
        }
        return null;
    }

    // @req FR-COOKIE-002
    @Override
    public Cookie[] getCookies() {
        Cookie[] parsed = parsedCookies();
        Cookie[] out = new Cookie[parsed.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = copy(parsed[i]);
        }
        return out;
    }

    /** Cookie is mutable, so a reader never hands out the parsed instance: changing one leaves later reads intact. */
    private static Cookie copy(Cookie c) {
        return CookieFactoryHook.create(c.getName(), c.getValue());
    }

    /** The app's one context, identical for every request of the app. */
    // @req FR-APP-007
    @Override
    public ApplicationContext application() {
        ApplicationContext c = context;
        if (c == null) {
            throw new UnsupportedOperationException("this request was built without an application context");
        }
        return c;
    }

    // @req FR-APP-007
    @Override
    public <T> T service(Class<T> type) {
        return application().get(type);
    }
}
