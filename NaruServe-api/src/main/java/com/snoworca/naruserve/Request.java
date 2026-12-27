package com.snoworca.naruserve;

import java.io.File;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.snoworca.naruserve.common.InputValues;
import org.jspecify.annotations.Nullable;

/**
 * Read-only view of one HTTP request plus a per-request attribute store, the app context, the JSON body reader and
 * the request cookies, and the form and multipart accessors.
 */
// @req IR-HTTP-001
// @req IR-JSON-002
// @req FR-COOKIE-002
// @req IR-MULTIPART-002
// @req IR-HTTP-013
// @req IR-HTTP-018
public interface Request {

    /** Legacy enum representation; extended wire tokens use methodToken() and throw here rather than inventing a Method. */
    Method method();

    /** Current raw pathname in common HTTP routing; legacy dispatcher views retain their historical contract. */
    String path();

    /** The request path as received, without the query string. */
    String rawPath();

    /** The value of path variable {@code name}; throws {@link IllegalArgumentException} for a name the pattern lacks. */
    String param(String name);

    /** Actual wire token, including methods outside the legacy Method enum. */
    // @req FR-HTTP-028 AC-1
    default String methodToken() { return method().name(); }

    /** Current raw pathname plus query; an empty query retains its trailing question mark. */
    // @req FR-HTTP-027 AC-3
    default String url() { return path(); }
    default String originalUrl() { return rawPath(); }
    default String baseUrl() { return ""; }

    /** First scalar/list value, null for absence. */
    // @req FR-HTTP-027 AC-1 AC-6
    default @Nullable String paramOrNull(String name) {
        try { return param(name); } catch(IllegalArgumentException absent) { return null; }
    }
    /** Immutable singleton scalar, wildcard segments, or empty list for absence. */
    default List<String> paramValues(String name) {
        String value=paramOrNull(name);
        return value==null?java.util.Collections.emptyList():java.util.Collections.singletonList(value);
    }
    /** Immutable present bindings: String scalars and immutable List&lt;String&gt; wildcards. */
    default java.util.Map<String,Object> pathParams() { return java.util.Collections.emptyMap(); }

    /** Replace a scalar binding for parameter preprocessing; null removes it. */
    // @req FR-ROUTE-021 AC-2 AC-5
    default void param(String name,@Nullable String value) { throw new UnsupportedOperationException("parameter mutation"); }
    /** Replace a wildcard binding with an immutable snapshot of these decoded segments. */
    default void paramValues(String name,List<String> values) { throw new UnsupportedOperationException("parameter mutation"); }

    /** The first value of query parameter {@code name}, or {@code null} when it is absent. */
    @Nullable String query(String name);

    /** Every value of query parameter {@code name} as an unmodifiable list, empty when absent. */
    List<String> queries(String name);

    /** The first value of header {@code name} (case-insensitive), or {@code null} when it is absent. */
    @Nullable String header(String name);

    /** Every value of header {@code name} (case-insensitive) as an unmodifiable list, empty when absent. */
    List<String> headers(String name);

    /** Required nonblank query value, otherwise HTTP 400. */
    // @req FR-DX-003
    default String requireQuery(String name) { return InputValues.required(query(name), name); }

    /** Required nonblank header value, otherwise HTTP 400. */
    default String requireHeader(String name) { return InputValues.required(header(name), name); }

    /** Required nonblank form value, otherwise HTTP 400. */
    default String requireForm(String name) { return InputValues.required(form(name), name); }

    /** Required nonempty uploaded file, otherwise HTTP 400. */
    default UploadFile requireFile(String name) {
        UploadFile value = file(name);
        if (value == null || value.size() == 0) throw new HttpException(400, name + " is required");
        return value;
    }

    /** Integer query value; default only when missing, HTTP 400 when malformed or overflowing. */
    default int queryInt(String name, int defaultValue) { return InputValues.integer(query(name), name, defaultValue); }

    /** Integer form value; default only when missing, HTTP 400 when malformed or overflowing. */
    default int formInt(String name, int defaultValue) { return InputValues.integer(form(name), name, defaultValue); }

    /** Integer path variable, otherwise HTTP 400; an undeclared variable name remains a programming error. */
    default int paramInt(String name) { return InputValues.integer(param(name), name, 0); }

    /** The client address the adapter reports. */
    String remoteAddress();

    /** Whether the adapter received the request over TLS. */
    boolean isSecure();

    /** The {@code Last-Event-ID} header value, or {@code null} when it is absent. */
    @Nullable String lastEventId();

    /**
     * Stores {@code value} under {@code key}; a {@code null} value removes the key.
     * A literal {@code null} removes the value without a cast.
     */
    void attribute(String key, @Nullable Object value);

    /**
     * The value stored under {@code key} cast to {@code type}, or {@code null} when nothing is stored. A primitive
     * class such as {@code int.class} (Kotlin's {@code Int::class.java}) reads the boxed value.
     */
    <T> @Nullable T attributeAs(String key, Class<T> type);

    /** Removes an attribute; a missing key is harmless. */
    // @req FR-DX-001
    default void removeAttribute(String key) {
        attribute(key, (Object) null);
    }

    /**
     * The app's {@link ApplicationContext}. The default throws {@link UnsupportedOperationException} so request
     * fakes written for wave 3 still compile.
     */
    // @req IR-APP-004
    default ApplicationContext application() {
        throw new UnsupportedOperationException(getClass().getName() + " has no application context");
    }

    /**
     * The address of the connection peer as the adapter reports it, unaffected by every proxy trust setting and every
     * forwarding header, as Express {@code req.socket.remoteAddress}. {@link #remoteAddress()} follows the proxy trust
     * setting instead. The default throws {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-010
    // @req SEC-HTTP-001
    default String socketAddress() {
        throw new UnsupportedOperationException(getClass().getName() + " has no socket address");
    }

    /**
     * The id the dispatcher gave this request: the {@code requestId} of the standard error body and the {@code rid} of
     * the access log line; the same in every layer of the request. Express has no built-in request id. The default
     * throws {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-010
    // @req FR-HTTP-029
    default String requestId() {
        throw new UnsupportedOperationException(getClass().getName() + " has no request id");
    }

    /**
     * The raw request body as a stream under the app's raw body limit, like reading Express {@code req} as a
     * stream; an empty stream when the request has no body. The default throws
     * {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-013
    default InputStream bodyStream() {
        throw new UnsupportedOperationException(getClass().getName() + " has no body stream");
    }

    /**
     * As {@link #bodyStream()} with {@code maxBytes} as the limit for this call instead of the app's raw body limit,
     * {@code 1..1099511627776} (1 TiB); a value outside throws {@link IllegalArgumentException}. The default
     * throws {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-013
    // @req FR-HTTP-038
    default InputStream bodyStream(long maxBytes) {
        throw new UnsupportedOperationException(getClass().getName() + " has no body stream");
    }

    /**
     * Limits the reads of {@link #bodyStream()} and {@link #bodyStream(long)} to {@code bytesPerSecond}, 1 to
     * 1099511627776 (1 TiB); returns this request. Without a call there is no limit, and a repeated call replaces the
     * earlier rate. A {@code Proxy} mount reads its upload through {@code bodyStream}; the JSON, form and multipart
     * readers are never limited. A rate outside the range throws {@link IllegalArgumentException}, and a call after
     * {@code bodyStream} throws {@link IllegalStateException}. The default throws
     * {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-018
    default Request throttle(long bytesPerSecond) {
        throw new UnsupportedOperationException(getClass().getName() + " has no transfer throttle");
    }

    /**
     * Reports the bytes that {@link #bodyStream()} or {@link #bodyStream(long)} delivers to {@code listener}, and once
     * more when the body was read to its end; returns this request. It covers what {@link #throttle} covers, and a
     * repeated call replaces the earlier listener. A null listener throws {@link NullPointerException}, and a call
     * after {@code bodyStream} throws {@link IllegalStateException}. The default throws
     * {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-018
    default Request onProgress(ProgressListener listener) {
        throw new UnsupportedOperationException(getClass().getName() + " has no progress listener");
    }

    /**
     * The names of the request headers as an unmodifiable set, lowercased and in arrival order, like the keys of
     * Express {@code req.headers}. The default throws {@link UnsupportedOperationException} so request fakes still
     * compile.
     */
    // @req IR-HTTP-013
    default Set<String> headerNames() {
        throw new UnsupportedOperationException(getClass().getName() + " has no header enumeration");
    }

    /**
     * Every request header line as an unmodifiable list of name and value entries, as the adapter reported them, like
     * Express {@code req.rawHeaders} in pairs. The default throws {@link UnsupportedOperationException} so request
     * fakes still compile.
     */
    // @req IR-HTTP-013
    default List<Map.Entry<String, String>> rawHeaders() {
        throw new UnsupportedOperationException(getClass().getName() + " has no header enumeration");
    }

    /**
     * Whether the app's proxy trust setting trusts the connection peer, so {@link #remoteAddress()} and
     * {@link #isSecure()} follow the forwarding headers; Kotlin reads it as {@code req.isFromTrustedProxy}. The
     * default throws {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-013
    default boolean isFromTrustedProxy() {
        throw new UnsupportedOperationException(getClass().getName() + " has no proxy trust setting");
    }

    /**
     * Refuses a lost update: evaluates {@code If-Match}, or without it {@code If-Unmodified-Since}, and for a method
     * other than GET and HEAD then {@code If-None-Match}, against the current validators of the resource. Returns
     * normally when they hold or are absent and throws {@link HttpException} 412 when they fail; call it before the
     * body is read or anything is written. It checks this moment only, so the app holds its own lock around the call
     * and the write.
     *
     * <p>{@code etag} is the quoted entity tag ({@code "\"v1\""}, or {@code W/"..."}), null when unknown;
     * {@code lastModified} is in epoch milliseconds, -1 when unknown. {@code checkPreconditions(null, -1)} means that
     * the resource does not exist. Another {@code etag} or a smaller {@code lastModified} throws
     * {@link IllegalArgumentException}. The default throws {@link UnsupportedOperationException} so request fakes
     * still compile.
     */
    // @req IR-HTTP-017 AC-1
    default void checkPreconditions(@Nullable String etag, long lastModified) {
        throw new UnsupportedOperationException(getClass().getName() + " has no precondition check");
    }

    /**
     * As {@link #checkPreconditions(String, long)} with the {@code ETag} and modification time that
     * {@code res.file(file)} sends; a missing file is a resource that does not exist. Something that exists but that
     * {@code res.file} refuses, such as a directory or a symbolic link to an existing file, is a resource without a
     * known entity tag. The default throws {@link UnsupportedOperationException} so request fakes still compile.
     */
    // @req IR-HTTP-017 AC-1
    default void checkPreconditions(File file) {
        throw new UnsupportedOperationException(getClass().getName() + " has no precondition check");
    }

    /** The service registered under {@code type}: {@code application().get(type)}. */
    // @req IR-APP-004
    default <T> T service(Class<T> type) {
        return application().get(type);
    }

    /**
     * The JSON body decoded into {@code type} by the app codec; null for a JSON {@code null} body. Answers 415 for a
     * body that is not {@code application/json} or {@code application/*+json} in UTF-8, 413 over the JSON limit and
     * 400 for an empty or malformed body. The stream is read once; a successful result is cached for the same type, including null.
     * Different types, mixed form/JSON readers and retries after failed parsing throw {@link BodyAlreadyConsumedException}. The default throws {@link UnsupportedOperationException}.
     */
    // @req IR-JSON-002
    // @req FR-JSON-001
    default <T> @Nullable T body(Class<T> type) {
        throw new UnsupportedOperationException(getClass().getName() + " has no JSON body reader");
    }

    /** As {@link #body(Class)} for a generic type: {@code req.body(new TypeRef<List<User>>() {})}. */
    // @req IR-JSON-002
    // @req FR-JSON-001
    default <T> @Nullable T body(TypeRef<T> type) {
        throw new UnsupportedOperationException(getClass().getName() + " has no JSON body reader");
    }

    /**
     * The first request cookie named {@code name}, or {@code null}; the value is exactly as the client sent it (no
     * decoding), like Express {@code req.cookies[name]} with cookie-parser. The default throws
     * {@link UnsupportedOperationException}.
     */
    // @req FR-COOKIE-002
    default @Nullable Cookie cookie(String name) {
        throw new UnsupportedOperationException(getClass().getName() + " has no cookie reader");
    }

    /**
     * Every request cookie in header order, duplicates kept, as a new array on each call (length 0 without a
     * {@code Cookie} header). Pairs without '=' or with a non-token name are skipped. The default throws
     * {@link UnsupportedOperationException}.
     */
    // @req FR-COOKIE-002
    default Cookie[] getCookies() {
        throw new UnsupportedOperationException(getClass().getName() + " has no cookie reader");
    }

    /**
     * The first text field {@code name} of an {@code application/x-www-form-urlencoded} or
     * {@code multipart/form-data} body, or {@code null}; like Express {@code req.body[name]}. A non-form body is not
     * read and gives {@code null}. The four form accessors share one parse; after {@code body(...)} they throw
     * {@link BodyAlreadyConsumedException}. The default throws {@link UnsupportedOperationException}.
     */
    // @req IR-MULTIPART-002
    // @req FR-MULTIPART-003
    default @Nullable String form(String name) {
        throw new UnsupportedOperationException(getClass().getName() + " has no form reader");
    }

    /** The first file part {@code name} (a part with a {@code filename}), or {@code null}; see {@link #form}. */
    // @req IR-MULTIPART-002
    // @req FR-MULTIPART-003
    default @Nullable UploadFile file(String name) {
        throw new UnsupportedOperationException(getClass().getName() + " has no form reader");
    }

    /** Every file part {@code name} in body order as an unmodifiable list, empty when none; see {@link #form}. */
    // @req IR-MULTIPART-002
    // @req FR-MULTIPART-003
    default List<UploadFile> files(String name) {
        throw new UnsupportedOperationException(getClass().getName() + " has no form reader");
    }

    /**
     * Every multipart part in body order, text fields included, as an unmodifiable list; empty for an urlencoded or
     * non-form body. See {@link #form}.
     */
    // @req IR-MULTIPART-002
    // @req FR-MULTIPART-003
    default List<UploadFile> parts() {
        throw new UnsupportedOperationException(getClass().getName() + " has no form reader");
    }
}
