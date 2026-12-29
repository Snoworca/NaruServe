# Defaults and security

[한국어](../defaults.md) | [API index](README.md)

> **Version scope:** This page describes NaruServe 0.13.1, which is not released yet; the latest release on Maven Central is 0.13.0 (see [installation](README.md)).

NaruServe starts with bounded inputs to control memory and thread use, including on low-memory Android 5.0 devices. No numeric limit accepts an unlimited value. Each setting has an upper bound; invalid values throw `IllegalArgumentException` with the setting name and allowed range. Increase limits explicitly within those bounds.

## Size and count limits

These are design defaults checked by JVM automated tests. They have not been validated or tuned on low-memory Android devices. Bare setting names such as `maxHeaderSize` belong to `ServerOptions`, for example `app.server(options -> options.maxHeaderSize(32768))`. See [RestApp](app.md).

| Item | Default | Maximum | When exceeded | Setting |
|---|---:|---:|---|---|
| JSON request body | 1 MiB | 1 GiB | `413` | `app.jsonLimit(bytes)` |
| JSON nesting depth | 64 | 255 | `400` | `new GsonJsonCodec(gson, maxDepth)` |
| JSON structural tokens | 262144 | A quarter of `jsonLimit` | `413` | No setting of its own. Counts `{`, `[` and `,` outside strings; grows with `app.jsonLimit(bytes)` above 1 MiB, one per four bytes |
| Form body | 1 MiB | 1 GiB | `413` | `app.formLimit(bytes)`; applies to the urlencoded body and the total multipart text-field contents per request |
| Form and query pairs | 1000 | 1000000 | Form `413`, query `400` | `app.parameterLimit(count)`; the query string and the urlencoded body are counted separately |
| Raw body (`req.bodyStream()`) | 1 MiB | 1 TiB | `413` | `app.rawBodyLimit(bytes)`; in a route that takes large bodies, raise the limit of that call only with `req.bodyStream(maxBytes)` |
| One uploaded file | 32 MiB | 1 TiB | `413` | `app.multipart(c -> c.maxFileSize(...))` |
| Entire upload request | 64 MiB | 1 TiB | `413` | `c.maxRequestSize(...)` |
| Upload parts | 20 | 10000 | `413` | `c.maxParts(...)` |
| Upload memory threshold | 64 KiB | 16 MiB | Spill to disk | `c.memoryThreshold(...)` |
| One part-header line | 8192 B | Fixed | `413` | Not configurable |
| All headers of one part | 16 KiB | Fixed | `413` | Not configurable |
| `UploadFile.bytes()` | 8 MiB | Fixed | `IllegalStateException` | Use `inputStream()`, `transferTo` or `save` for larger parts |
| Total HTTP headers | 16 KiB | 1 MiB | `431` | `maxHeaderSize` |
| One HTTP header line | 8190 B | Buffer-dependent | `431` | TinyHttpd input buffer minus two bytes; the adapter sets the buffer to `max(8192, maxRequestLineLength + 2)`, so only increasing `maxRequestLineLength` above 8190 increases this limit. `maxHeaderSize` does not change it |
| Header count | 100 | 10000 | `431` | `maxHeaderCount` |
| Request line | 8190 B | 65534 B | `414` | `maxRequestLineLength` |
| WebSocket message | 1 MiB | 16 MiB | Close `1009` | `app.webSocket(o -> o.maxMessageSize(bytes))`; applies to each frame and the assembled fragmented message |
| WebSocket send queue per connection | 1 MiB | 64 MiB | Close `1008` | `app.webSocket(o -> o.sendQueueSize(bytes))`; drops the overflowing message and queued messages, closes with reason `send queue overflow`, and returns normally |
| SSE send queue per connection | 256 KiB | 16 MiB | End stream | `app.sse(o -> o.sendQueueSize(bytes))` |
| Shutdown wait | Call argument, e.g. 10 seconds | — | Force termination | `app.shutdown(timeout, unit)` |

Uploads use `java.io.tmpdir` by default (the application's cache directory on Android). Override it with `c.tempDirectory(dir)`. Upload limits must be at least one and no greater than their maxima. See [uploads](multipart.md).

Request-line length counts the entire `GET /path?query HTTP/1.1` line in bytes, rather than only the URL. TinyHttpd reads and checks that line as a unit.

## Time and connection limits

Set socket timeouts through `headerTimeout`, `bodyReadTimeout` and `writeTimeout`. Set header count with `maxHeaderCount`, and concurrency with `maxWorkers`, `maxSseStreams`, `maxConnections`, `maxUpgradedConnections` and `maxConnectionsPerAddress`. The queue size is derived rather than configured separately. All belong to `app.server(options -> ...)`.

| Item | Default | Maximum | When exceeded | Setting |
|---|---:|---:|---|---|
| Header receive timeout | 10 seconds | 1 hour | `408` | `headerTimeout(timeout, unit)` |
| Body read timeout | 30 seconds | 1 hour | `408` | `bodyReadTimeout(timeout, unit)` |
| Total time of a JSON or form body | 30 seconds + 1 second per 8192 bytes | — | `408` | Derived from `bodyReadTimeout`. The size is the `Content-Length`, or the byte limit without one: 158 seconds for 1 MiB. Does not apply to `req.bodyStream()` or multipart |
| Time without an answer | 5 minutes | 24 hours | `WARN` log and `503` | `responseTimeout(timeout, unit)`, counted from the return of the handler. A request whose handler returned a `Deferred` that is still open is only logged and keeps waiting |
| Write timeout | 30 seconds | 1 hour | Close connection | `writeTimeout(timeout, unit)` |
| Minimum body rate | 240 B/s | 104857600 B/s | `408` | `minBodyRate(bytesPerSecond)` |
| Minimum response rate | 240 B/s | 104857600 B/s | Close connection | `minResponseRate(bytesPerSecond)`. Only the time in which writes wait for the client counts, and the rate is judged after 5 seconds of it in total. Time in which the app produces data or a throttle pauses does not count |
| HTTP worker allocation | 64 | 1024 | Wait in queue | `maxWorkers(workers)`; engine pool size is `maxWorkers + maxSseStreams` (192 by default). SSE uses at most its reserved `maxSseStreams`, leaving at least `maxWorkers` for ordinary requests. Without open SSE streams, HTTP can use the whole pool: this is a guaranteed allocation, not an upper bound on ordinary request threads |
| Concurrent SSE streams | 128 | 1024 | `503` | `maxSseStreams(streams)` |
| Open connections | 512 | 65536 | Socket-level `503` | `maxConnections(connections)`; must be at least `maxWorkers + maxSseStreams`, otherwise `listen()` throws `IllegalStateException` |
| Waiting queue | 320 | Derived | Socket-level `503` | `maxConnections - maxWorkers - maxSseStreams` |
| Upgraded connections | 128 | 65536 | `503` | `maxUpgradedConnections(connections)` for WebSocket |
| Connections per address | 64 | 65536 | Socket-level `503` | `maxConnectionsPerAddress(connections)` |

The default `maxConnectionsPerAddress` of 64 is below the 192 default workers, so one address that holds its full allowance still leaves workers for requests from other addresses. The limit counts socket peer addresses, not users. Clients behind one reverse proxy or NAT all appear as one address, and the `trustProxy` settings do not change this count, so such an app must raise the value, for example `app.server(options -> options.maxConnectionsPerAddress(512))`, and limit individual clients at the proxy. The same value limits the WebSocket connections of one address. Connections spread over many addresses are not covered by this limit; only `maxConnections` bounds them.

Socket timeout values must be at least 1 ms; the other numeric values above must be at least one.

A TLS port closes the connection instead of sending the socket-level `503` ([Transport-level rejection](#transport-level-rejection)).

WebSocket time settings belong to `app.webSocket(o -> ...)`, and the SSE heartbeat belongs to `app.sse(o -> ...)`, rather than `ServerOptions`. See [WebSocket](websocket.md#configuration) and [SSE](sse.md#configuration).

| Item | Default | Maximum | Behavior | Setting |
|---|---:|---:|---|---|
| WebSocket ping interval | 30 seconds | 1 hour | Send Ping after an interval without received frames; close `1001` after another interval without a frame | `pingInterval(time, unit)`; minimum 1 second |
| WebSocket idle timeout | 5 minutes | 24 hours | Close `1001` | `idleTimeout(time, unit)`; minimum 1 second. Only text and binary message activity counts |
| SSE heartbeat interval | 15 seconds | 1 hour | Send a `: ping` comment after an interval with no writes | `heartbeatInterval(time, unit)`; minimum 1 second |

Pong timeout follows the ping interval. TinyHttpd's `WebSocketListener` has no Pong callback, so there is no independently configurable Pong timeout. WebSocket handshake time is bounded only by `headerTimeout` and `bodyReadTimeout`, with no dedicated upgrade deadline.

### Thread counts and stacks

The default bounds allow these thread counts per application:

| Item | Default | Explanation |
|---|---:|---|
| Total application threads | 452 | Engine pool 192 + upgrade readers 128 + WebSocket senders 128 + one WebSocket idle scheduler + TinyHttpd acceptor/watchdog 2 + non-daemon `naruserve-keeper` 1. The keeper runs from `listen()` until shutdown; it adds one to the design's original total of 451 |
| Requested stack per request-path thread | 256 KiB | The 449 request-path threads exclude acceptor, watchdog and keeper: pool 192 + upgrade readers 128 + senders 128 + idle scheduler 1. If all start, their requested stacks total 112.25 MiB on API 21 |

## Tuning low-memory Android devices

The defaults were checked with JVM load tests (T26: 60 WebSockets and 60 SSE streams together). Device-specific tuning of `maxSseStreams`, `maxUpgradedConnections` and WebSocket/SSE `sendQueueSize` is a post-v1 task. Device verification is outside v1 scope, so it is not a pending manual v1 release gate. Lower these values explicitly for devices with limited memory; do not treat JVM test results as device tuning evidence.

## Common HTTP defaults (0.13.1)

- String routes match case-insensitively and accept one trailing slash; repeated separators stay significant. Java `Pattern` keeps Java regex semantics. See [routing](routing.md).
- Routes, middleware, static services and error layers run at their registration positions. An unmatched method/path ends in `404`, rather than a global `405`. A real static resource and the separate WS namespace retain their own method responses.
- `HEAD` falls back to `GET` inside each Route in stack order. Ordinary `OPTIONS` collects matching route methods, includes `HEAD` for `GET`, sorts/deduplicates them and sends a plain-text `200` with `Allow`; a later middleware can answer instead. `OPTIONS *` is a separate case: the core/embedded adapter can answer `204`; Servlet mapping rejects it earlier with JSON `404`.
- A returned callback with no end/continuation remains pending. A pending `Deferred` retains request input even after the response ends. Normal completion waits for work leases; terminal abort/timeout/forced shutdown revokes them without reopening input. See [application](app.md) and [Servlet](servlet.md).

## Default security policies

| Item | Default | To change |
|---|---|---|
| Bind address | `127.0.0.1` (IPv4 loopback), including `RestApp.start(...)` | `app.server(options -> options.bindAddress("0.0.0.0"))`. A non-loopback address always logs a security warning, whether or not you added authentication. Implement authentication in middleware; the framework cannot inspect it and does not suppress the warning |
| Static directory listing | Off | `options.directoryListing(true)` |
| Directory index | `index.html` | `options.index(name)` |
| SPA fallback | Off | `options.spaFallback(true)`; `/api/` and `/ws/` remain excluded |
| Hidden files (`.env`, `.git`) | Blocked | — |
| Symbolic links | Blocked | `options.allowSymlinks(true)`; targets outside the mount root still return `404` |
| `Cache-Control` | Absent | `app.defaultCache(policy)` fills responses without it; values from `res.cache`, `res.header` or `options.cache` stay intact; a response written by `res.relay` never receives the `defaultCache` policy |
| `X-Content-Type-Options` | `nosniff` on file responses, common finalhandler HTML and automatic common OPTIONS | Ordinary `send`/JSON responses do not add it automatically |
| Default common HTTP errors | HTML with only the reason phrase of the status, such as `Internal Server Error` | `app.errorDetails(true)` shows the exception class, message and stack, for development only. For another body, send it from an error handler |
| Sensitive access-log values | Omitted | Keep this policy |
| Proxy headers (`X-Forwarded-*`) | Untrusted | `app.trustProxy(true)` uses the leftmost value of the first `X-Forwarded-For` and the first `X-Forwarded-Proto` for `req.remoteAddress()` and `req.isSecure()`. Values are not validated. Enable only behind a reverse proxy that overwrites them. The `Forwarded` header is not read |
| `Host` | Bind address, `localhost` and IP literals accepted | `app.server(options -> options.allowedHosts("myphone.local"))`; other hosts receive `421` with the standard error body (DNS rebinding defense) |
| `TRACE`, `CONNECT` | Common HTTP can explicitly register them with `app.method(...)`; transport restrictions still apply | `routerPolicy` extension guards apply to the retained strict/WS profile, not these common method registrations |
| Automatic JSON polymorphic binding | Off | — |

## HTTP protocol defenses

- Reject conflicting `Content-Length` and `Transfer-Encoding` (request smuggling).
- Reject CR/LF injection and response splitting, including in `res.header`, `res.addCookie` and download filenames.
- Stop very slow header/body senders (slowloris) through timeouts.

### Transport-level rejection

TinyHttpd may reject a request before an application `Request` exists. These responses are short plain text and bypass `onError`, standard JSON errors and access logging: malformed request `400`, header receive timeout `408`, long request line `414`, unsupported `Expect` `417`, large headers `431`, unsupported `Transfer-Encoding` `501`, unsupported HTTP version `505`, and socket-level capacity `503`. On a TLS port a connection over the connection limits is closed without this plain-text `503`.

The 0.13.1 TinyHttpd adapter uses the RAW request-target policy from TinyHttpd 3.2.0. Common HTTP matches the original pathname before decoding participating captures exactly once with strict UTF-8. The core does not globally reject encoded slash/NUL/dot segments before matching. Malformed captures enter error handling with `400`; strict static/WS path checks and transport syntax/Host/framing checks remain. See the [Servlet path matrix](servlet.md#path-handling) for container restrictions.

Recoverable body-read `400`, `408` and `413` can still produce their declared HTTP response while output is writable. Unhandled common HTTP errors use the HTML below; mapping a recoverable error does not itself eagerly abort the transport. Actual terminal I/O/reset, async lifetime timeout or failure writing the error response notifies abort. Adapter-generated errors such as Host allowlist `421` retain the configured standard JSON renderer.

### Default error body and exposed details

Common HTTP final handling sends `text/html; charset=utf-8`, `Content-Security-Policy: default-src 'none'`, `X-Content-Type-Options: nosniff` and the exact byte `Content-Length`. A route miss uses `Cannot METHOD /path` with the original pathname and no query. An unhandled exception gives the reason phrase of its status (`Internal Server Error`, `Not Found`; `Error` for a status without one). Its class, message, stack and file paths are not sent to the client.

An exception answered `500`, and a `java.lang.Error` that left a handler and closed the connection, are written to the app logger at `ERROR` with the stack. An `HttpException` with another status is not logged; to tell the client its message or to record it, handle it in `app.onError`.

During development `app.errorDetails(true)` shows the exception on the page.

```java
app.errorDetails(true);   // development only: every client sees stack traces
```

Kotlin:

```kotlin
app.errorDetails(true)   // development only: every client sees stack traces
```

The body is then the HTML-escaped class, message and stack of Java `Throwable.printStackTrace`, and `listen` writes one warning. After `listen` the call throws `IllegalStateException`. The one exception is the proxy's `ProxyException`: its causes (`Caused by`) and suppressed exceptions appear by class name only, without their messages, because a cause message can name the target address; the cause stays whole in `getCause()` and in logs (`printStackTrace`). Frames vary with Java version and adapter.

Express shows the stack unless `NODE_ENV` is `production`. NaruServe has no such environment value and always starts as in production, so that a forgotten setting exposes nothing. Up to 0.13.0 the stack was shown by default.

Standard JSON remains available through explicit error renderers/`StandardErrors`, pre-request adapter rejection and retained WS/static extension boundaries. Do not assume every common HTTP default error is JSON. An error after response commit does not produce a second HTTP response.

## Application responsibilities

- **Authentication and authorization:** use the built-in [auth module](auth.md) (`app.use(auth)`: login, tokens, roles and groups), or implement your own [middleware](middleware.md).
- **CSRF:** protect APIs that authenticate with cookies in middleware.
- **WebSocket authentication:** authenticate before Upgrade. Default Origin checks accept missing or same-origin headers and reject others with `403`. Set `app.webSocket(o -> o.allowedOrigins("https://app.example.com"))` to allow others; `"*"` allows every Origin. Origin checks do not authenticate users. See [WebSocket](websocket.md#authentication-and-origin).
- **Upload filenames and contents:** validate them; see [uploads](multipart.md).
- **TLS:** the TinyHttpd adapter (`NaruServe-tinyhttpd`) serves plain HTTP by default, and HTTPS, WSS and SSE over TLS when built with `new TinyHttpdAdapter(tls)` ([Serving over TLS](app.md#serving-over-tls)). It may instead stand behind a TLS-terminating reverse proxy with `app.trustProxyHops(1)` (one proxy) or `app.trustProxyCidrs(...)`. A plain HTTP server exposed to the internet is not safe, so use one of the two. `trustProxy(true)` believes the left-most `X-Forwarded-For` entry, which any client sets, so with auth the PROD start-up checks refuse it. TLS on Android devices has not been tested separately.
- **Service thread safety:** see [lifecycle and services](lifecycle.md#storage-scopes).
