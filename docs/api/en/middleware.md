# Middleware and error handling

[한국어](../middleware.md) | [API index](README.md)

This is the common HTTP stack of 0.13.2. Callbacks, responses and errors work on Java 8/API 21 without a mandatory Promise or coroutine library.

## Middleware

The retained core signatures are below. The actual `Next` also has default `route()`/`router()` methods described later.

```java
@FunctionalInterface
public interface Middleware {
    void handle(Request req, Response res, Next next) throws Exception;
}

public interface Next {
    void run();                 // run the next middleware or handler
    void error(Throwable error); // enter error handling (Express: next(err))
}
```

### Registration

| Call | Behavior |
|---|---|
| `app.use(mw)` | Append global middleware at the current position |
| `app.use("/api", mw)` | Run on matching prefixes, removing the consumed prefix during the callback |
| `app.get(path, mw1, mw2, ...)` | Append three-argument callbacks in order |
| `app.get(path, mw, handler)` | Existing middleware plus two-argument terminal-handler convenience |
| `app.route(path).use(mw).get(handler)` | Append callbacks to one Route |

`get(path, Middleware...)` and fixed-arity overloads also support Kotlin trailing lambdas. Null/empty callback arrays are rejected before registration. A Route's `use` applies across its methods but keeps its registration position. It does not automatically run after an earlier handler ends the request.

```java
Middleware adminOnly = (req, res, next) -> next.run();   // the real check is the adminOnly of "Request ID and authentication" below

app.route("/api/admin")
   .use(checkAuth)
   .use(adminOnly)
   .get((req, res) -> res.send("admin"));
```

```kotlin
app.route("/api/admin")
    .use(checkAuth)
    .use(adminOnly)
    .get { req, res -> res.send("admin") }
```

### Request ID and authentication

The application supplies `tokenService`, `checkAuth` (a middleware that checks it), `admin` and `User`. For built-in login, tokens and roles use the [auth module](auth.md), whose `Auth` object is attached only with `app.use(auth)`, without a path. After responding, return without `next.run()` unless continuation is intentional.

```java
app.use((req, res, next) -> {
    req.attribute("requestId", UUID.randomUUID().toString());
    next.run();
});

app.use("/api", (req, res, next) -> {
    if (!tokenService.isAuthorized(req)) {
        res.status(401).json("Unauthorized");
        return;                  // return without next.run() to stop the chain
    }
    next.run();
});

Middleware adminOnly = (req, res, next) -> {
    User user = req.attributeAs("user", User.class);
    if (user == null || !user.isAdmin()) {
        res.status(403).json("Forbidden");
        return;
    }
    next.run();
};
app.get("/api/admin", adminOnly, (req, res) -> res.json(admin.status()));
```

```kotlin
app.use("/api") { req, res, next ->
    if (!tokenService.isAuthorized(req)) {
        res.status(401).json("Unauthorized")
        return@use
    }
    next.run()
}
```

### HTTP CORS

Register CORS before authentication so browser preflight can complete first.

```java
app.cors(cors -> cors
    .allowedOrigins("https://app.example")
    .allowedMethods(Method.GET, Method.POST)
    .allowedHeaders("Content-Type", "Authorization")
    .credentials(true)
    .maxAge(600));
app.use(checkAuth);
```

- `allowedOrigins` contains exact `scheme://host[:port]` origins without paths/trailing slashes (`https://app.example`, `capacitor://localhost`). Default: none. `*` allows every such origin; the string `null` allows opaque origins.
- Default methods are GET, HEAD, POST. `allowedMethods` replaces the set; `allowedHeaders` replaces a case-insensitive allowlist, empty by default.
- `credentials` defaults false. Combining `credentials(true)` and `*` fails registration. `maxAge` uses nonnegative seconds; default 0 omits caching metadata.
- Allowed origins receive `Access-Control-Allow-Origin` and, when enabled, `Access-Control-Allow-Credentials: true`. Disallowed ordinary origins continue without grants. CORS does not authenticate.
- OPTIONS with `Origin` and `Access-Control-Request-Method` is preflight. Allowed method/headers produce empty 204 before authentication. Invalid/disallowed preflight produces 403. Distinguish this from ordinary automatic OPTIONS 200.
- Requests without Origin still set `Vary: Origin`. Ordinary response Vary values, including `*`, are merged; preflight adds method/request-header dimensions.
- **Error fallback with this explicit CORS extension** clears ordinary application headers and restores only tracked framework CORS grants/Vary. Credentials survive; app/`HttpException` headers cannot override the grant. Common HTTP errors without installed CORS retain ordinary app headers.
- Options are copied, and `cors` is configured before listen. WS Upgrade uses the separate `app.webSocket(o -> o.allowedOrigins(...))` policy.

### Route groups

`group(prefix, configurer)` retains safe string-prefix joining and common middleware. Distinguish this convenience from remountable independent Router/Pattern APIs.

```java
Middleware adminOnly = (req, res, next) -> {
    if (!"admin".equals(req.header("X-Role"))) {
        res.status(403).end();
        return;
    }
    next.run();
};
Middleware audit = (req, res, next) -> {
    req.application().logger().info("audit " + req.path());
    next.run();
};
app.group("/api", api -> {
    api.use(checkAuth);
    api.get("/users", (req, res) -> res.send("users"));
    api.group("/admin", admin -> {
        admin.use(adminOnly);
        admin.route("/reports").use(audit).get((req, res) -> res.send("reports"));
    });
});
```

The example `/api/admin/reports` runs group checkAuth, adminOnly, audit, then handler. Group `use` applies before routes in the group and descendants regardless of where it appears in the configuration callback. Parent middleware precedes child middleware. Separate routes outside the group do not inherit it merely by sharing a prefix.

A group's `route(path)` also has one persistent Route builder; its `.use`/method callbacks retain order. Paths start with `/`; boundary slashes join (`/api/` + `/users` → `/api/users`, `/api` + `/` → `/api`). Dot/dot-dot, query, fragment, backslash and encoded separators are rejected. Call `group` before listen and use groups/group builders only inside their configuration callbacks. A throwing callback does not partially publish that group's routes.

### Execution order

Common HTTP global/prefix `use`, Routes, mounted Routers, static files and error layers follow **one registration order**. Later global middleware is not moved ahead of earlier routes. The next layer runs only when the previous one continues. Static misses and final 404 use this same sequence.

```java
Middleware requestId = (req, res, next) -> next.run();   // placeholder global request-ID middleware
app.use(requestId);          // runs first
app.use("/api", checkAuth);       // runs second for /api paths
```

### next.run rules

On the execution thread, `next.run()` usually invokes downstream callbacks before returning, allowing before/after work. Deep chains may yield for bounded stack use; calls from other threads enter a safe queue. User callbacks never execute under a request-wide monitor. A callback that joins a child thread invoking Next does not deadlock merely for that reason.

```java
app.use((req, res, next) -> {
    long start = System.nanoTime();
    next.run();
    long ms = (System.nanoTime() - start) / 1_000_000;
    app.logger().debug(req.path() + " " + ms + "ms");
});
```

This measures callback work rather than total network transmission. Streams, SSE and WS can continue afterward. Repeated next and explicit next after a response are not categorically rejected. They advance the actual cursor; do not use repeated invocation as a deduplication mechanism. Calls after terminal abort/cancellation/shutdown cannot resurrect closed resources or application services.

| Call | Common HTTP meaning |
|---|---|
| `next.run()` | Continue normal flow; in error middleware, clear the error and resume normal flow |
| `next.error(error)` | Pass to later error layers; null is rejected |
| `next.route()` | Skip the rest of the current Route; ordinary use continues normally |
| `next.router()` | Exit the nearest Router; at top level, leave the app stack |

Captures after continuing in the same router are not blindly reset to earlier values. Exiting a mounted child restores parent path/url/baseUrl/params views. `next.route()` does not rewrite the URL or select a named route.

Returning without response or next **leaves the request pending**, rather than logging a warning and automatically ending empty 200. A saved callback can later next, send, stream or start SSE. The application must provide completion, timeout and cancellation paths. The embedded engine cannot tell that the client left while a request waits, so a request whose response has not started within [`responseTimeout`](defaults.md) (5 minutes by default) of the return of its handler is logged as `WARN` and ends with `503`. Return a `Deferred` for work that takes longer: while it is open the request is only logged and keeps waiting, and it uses one worker.

### What path-mounted middleware covers

Middleware mounted on a path (`use(path, ...)`, `useAsync(path, ...)`, and the middleware inside a mounted `Router`) covers **every spelling** that a later handler or `staticFiles` could resolve below that path: it runs, or the request is refused with `400` when the path has two readings, as described below. The raw path is compared first. If it does not match, the comparison is repeated with each segment decoded once and composed to Unicode NFC, with `%2F` and a backslash (also `%5C`) as separators, repeated slashes merged, and `.` segments removed. Non-ASCII text in a prefix, as in `app.use("/files/비공개", guard)`, matches its UTF-8 escapes in the request.

- Routes and `staticFiles` are unchanged and match the raw path only. A Router that the raw path does not reach runs its middleware but none of its routes.
- A path that contains a `..` segment, also an encoded one, gets `400` as soon as it reaches middleware or a `Router` mounted on a path, and that middleware does not run. Such a path can name two places, so no choice of middleware is right for it. Browsers and ordinary HTTP clients resolve `..` before they send a request.
- For the same reason middleware or a `Router` that captures a value, as in `app.use("/files/:folder", guard)`, answers `400` when the two comparisons capture different values: the `folder` of `/files/private%2Fx` can be `private` or `private/x`. With a wildcard, an optional group or a list of paths, a repeated slash or a `.` segment can make the values differ too. Escapes that do not divide a segment, such as `%20` or a non-ASCII letter, are not affected.
- When only the normalised path matches and the path holds `%2F`, a backslash (also `%5C`) or a `.` segment anywhere, the answer is `400` as well. A later route could divide the same path differently and capture another value than the one that was checked. A prefix written with non-ASCII letters never matches the raw path of an escaped request, so a `%2F` below it falls under this rule.
- To accept ids that contain a separator, such as `group%2Fapp`, handle them in a route or in a `Router` without middleware, or mount `app.use("/projects/:id", (ExactPathMiddleware) (req, res, next) -> { ... })`. It runs with the value of the raw path (`group/app`) only. The `param` callbacks for the mount path of a `Router` without middleware also run only when the raw path matches, with its value. An `ExactPathMiddleware` does not run for other spellings, so do not use it for a check that keeps requests out.
- A captured value is cut from the raw path as a route cuts it, decoded but not composed to NFC. The prefix may hold characters that can only be sent escaped, such as Hangul or a space. If a prefix that captures a value matches only in another spelling, that is, needless escapes (`%66iles`, or `%26` where `encodeURIComponent` replaced `&`), repeated slashes or letters that are equal only after composition to NFC or in another case (`é` and `É`), the answer is `400`. In an optional group of a prefix that captures a value, write Hangul or a space escaped, as in `{/%EB%AC%B8}`. Also keep characters that some clients escape and others do not, such as `|`, `[`, `]`, `^` and the double quote, and needless escapes such as `%40` out of optional groups and the part after them, lists of paths, the part after a wildcard and segments with a parameter. The place where a value ends is not certain there, so a request that matches only with escapes gets `400`. A `Pattern` that captures a value needs such characters written escaped, as in `%EB%AC%B8`, and then misses other spellings such as `%eb%ac%b8`. Use a string path for a check that keeps requests out. A check that refuses certain values should compose them with `java.text.Normalizer` before it compares. If a prefix matches only because of letters that Unicode case rules alone make equal, such as `ſ` and `s`, the answer is `400`. `app.ws` routes compare by the same rules, so middleware on a prefix that captures nothing still runs for an upgrade. A `Pattern` follows only its own rule for letter case.
- Middleware inside a mounted `Router` also reads the values a route reads, or the request gets `400`. When the mount path has an optional group or a wildcard, or is a list or a `Pattern`, the place where the `Router` starts is not fixed. Inside such a `Router`, keep characters with two spellings, such as `%40` or `|`, out of prefixes. A request that matches only in another spelling gets `400` if the prefix captures a value, mounts another `Router` or inherits outer values through `mergeParams`. In an optional group of such a mount path, too, write Hangul or a space escaped, as in `/회원{/%EA%B4%80%EB%A6%AC}`. Written as it is, a request that matches only with escapes gets `400`. In a `Router` that was reached in another spelling than the raw path, as below a Hangul prefix, the same three cases answer `400` even where the raw path matches, when the path has repeated slashes or the prefix has a character such as `|` that leaves the place where a value ends uncertain. With `mergeSlashes(true)` in the `RouterPolicy`, a prefix is compared with the merged path, as routes are, but inside a `Router` reached this way repeated slashes still give `400`.
- A prefix sees only the start of the path, so one with a wildcard or an optional group can cut values otherwise than a longer route. For `/w/a/b/c` the `id` of `use("/w/*dir/:id", ...)` is `c`, but the `id` of the route `/w/*dir/:id{/:tab}` is `b`. Express does the same. Register a check that grants access by a value on the route itself, as in `app.get("/w/*dir/:id{/:tab}", check, handler)`. It then reads the values the handler reads.
- When a route that writes the same path with escapes can cut the values otherwise than the prefix, the request gets `400` even where the raw path matches. This applies to a prefix that captures a value or mounts a `Router` with middleware. Examples are a request with a bare `|` for a prefix that has a bare `|` in an optional group or a list, a request that holds both `|` and `%7C`, and a value that ends in an escaped delimiter, such as `x-7%2D`. If only the app has `mergeSlashes(true)`, repeated slashes can give `400` inside a `Router` created without a policy for the same reason. Write such characters escaped in a `Pattern` too. A `Pattern` that captures a value refuses a request that holds one character in both spellings anywhere, such as `|` and `%7C`, with `400`. Under a case-sensitive policy, such as `RouterPolicy.strict()`, `%eb` and `%EB` differ as letters do, so write the escapes of routes and prefixes in upper case, as in `%EB%AC%B8`. A route with lower-case escapes does not count as the same path as the prefix and can read another value than the check.
- In a list, `/` matches the path `/` only, as in Express, and covers nothing below it. To cover every path, register the check separately with `use(handler)`. In a `Router` whose start is not fixed, let a check compare captured values rather than `req.path()`, which can differ from the remainder a route sees.
- Error middleware mounted on a path (four arguments) is not a check and runs only when the raw path matches.
- For middleware matched this way, `req.baseUrl()` and `req.path()` split the normalised path, with each segment spelled as the client sent it. `req.originalUrl()` and `req.rawPath()` do not change.
- **This differs from Express.** `use(path)` in Express 5 compares the raw path only. The difference is deliberate: a check that runs too often is safer than one that is missed. An ordinary path, without `%`, a backslash, a non-ASCII character, a repeated slash or a segment starting with a dot, behaves the same.
- Code that answers instead of checking should be a route, or an `ExactPathMiddleware`, rather than plain `use(path, ...)`. An `ExactPathMiddleware` runs only when the raw path matches; [`Proxy`](proxy.md) is one. It does not refuse a path with `..`, so do not let it leave a mark that grants access: `/public/../private` would get the mark of `/public`.
- Register a check before the handlers and `staticFiles` it protects. A check that compares the `req.path()` string inside a handler gets no help from this rule.

### WebSocket

A WebSocket upgrade passes through the same middleware as an HTTP GET to its path, in registration order. That includes `useAsync`, list, `Pattern` and `:param` paths, and the middleware of a mounted `Router`. Route callbacks, `staticFiles` and error middleware do not run for it, and no middleware runs for the messages of an open connection. [WebSocket](websocket.md#handler) has the details.

## Error handling

### Throw an exception

Synchronous exceptions, `next.error(e)` and rejection of a returned Deferred proceed to error layers **after the current position**, skipping normal layers without restarting earlier error handlers.

```java
app.get("/users/:id", (req, res) -> {
    User user = users.findById(req.param("id"));
    if (user == null) throw new NotFoundException();   // application-defined exception
    res.json(user);
});
```

### app.onError

The retained three-argument `ErrorHandler` permits checked exceptions.

```java
@FunctionalInterface
public interface ErrorHandler {
    void handle(Throwable error, Request req, Response res) throws Exception;
}
```

```java
app.onError((error, req, res) -> {
    if (res.isCommitted()) {   // abort if the response has already started
        res.abort(error);
        return;
    }
    if (error instanceof HttpException) {   // framework 4xx errors and application HttpException errors
        HttpException http = (HttpException) error;
        res.status(http.status()).send(http.code());
    } else {
        app.logger().error("Unhandled", error);
        res.status(500).send("Internal Server Error");
    }
});
```

Configure `onError` before listen. It occupies **its registration position** in the error stack. A response stops automatic propagation; if it leaves the response unstarted, the same error continues. A new exception thrown by the callback advances to later error layers. The example's explicit application logging is additional to the framework's once-only 500 logging.

Alternatively register four-argument `ErrorMiddleware` with `app.use((error, req, res, next) -> ...)` or `app.use(path, errorMiddleware)`. `next.error(e)` propagates/replaces; `next.run()` resumes normal flow. A committed response never receives a second error body. Late errors enter logging/abort handling without a second commit.

### Rejection headers

`HttpException.status()` is 400..599; `code()` retains standard-code convenience values. `UnsupportedMediaTypeException` is the 415 subclass. Do not turn every error into 500 without inspecting status. `withHeader(name, value)` appends to the same exception; `headers()` is an ordered read-only list.

```java
app.get("/api/busy", (req, res) -> {
    throw new HttpException(503).withHeader("Retry-After", "1");
});
```

```kotlin
app.get("/api/busy") { req, res ->
    throw HttpException(503).withHeader("Retry-After", "1")
}
```

Common HTTP final handling applies exception headers and removes Content-Encoding, Content-Language and Content-Range to suit the generated body. Explicit CORS retains its privacy rules above. Invalid headers, including CR/LF, throw `IllegalArgumentException`; the response writer controls framing headers. Duplicate names can be appended, so create a new exception for each request.

### Exception headers in your own error answer

An error handler that writes its own body does not send the headers of the `HttpException` by itself. Call `ResponseValues.errorHeaders(res, error)` before writing the body. For every error, it first removes the `Content-Type`, `Content-Encoding` and `Content-Range` that a handler or a middleware set on the response before, because they do not describe your body. Then it adds the headers of an `HttpException`, each in place of those of the same name; the other headers of the response stay. The `Content-Type` of the exception is left out, because it does not describe your body. Once `app.cors` has run for the request, the exception's `Access-Control-*` and `Vary` headers are left out too. Register the handler after the routes. In Express, the counterpart is `res.set(err.headers)` in the error handler.

```java
import com.snoworca.naruserve.common.ResponseValues;

app.onError((error, req, res) -> {
    ResponseValues.errorHeaders(res, error);
    int status = error instanceof HttpException ? ((HttpException) error).status() : 500;
    res.status(status).json(Collections.singletonMap("status", status));
});
```

```kotlin
import com.snoworca.naruserve.common.ResponseValues

app.onError { error, req, res ->
    ResponseValues.errorHeaders(res, error)
    val status = (error as? HttpException)?.status() ?: 500
    res.status(status).json(mapOf("status" to status))
}
```

### Standard error format

The common HTTP default is **HTML**. A 404 uses `Cannot METHOD /raw/path`, HTML-escaped. Errors use the `HttpException` status, otherwise an already-selected valid 400..599 response status, otherwise 500, and the body holds only the reason phrase of that status. Responses include `Content-Type: text/html; charset=utf-8`, `Content-Security-Policy: default-src 'none'`, `X-Content-Type-Options: nosniff` and the UTF-8 byte length. HEAD retains that length without transmitting body bytes. The exception class, message and stack trace appear only with [`app.errorDetails(true)`](defaults.md#default-error-body-and-exposed-details), for development. To tell the client a reason, send the response from an application error handler.

The following JSON is an **example of the retained standard-error extension format**, not the common HTTP default. Pre-request validation, lifecycle rejection and retained WS/legacy paths may still use it. `HttpException.code()` does not make the default HTML become JSON. Do not assume an unspecified public standard-JSON renderer exists; send `res.json(...)` explicitly in your `onError`/`ErrorMiddleware`.

```json
{"error":{"code":"BAD_REQUEST","message":"Invalid JSON request","requestId":"..."}}
```

| Cause | Status |
|---|---|
| Invalid participating capture/query/JSON/form | 400 |
| Body/upload over limit | 413 |
| Unsupported Content-Type/charset | 415 |
| Common HTTP final path/method miss | 404 |
| Unhandled server exception | 500 |
| App lifecycle rejection | 503 with `Connection: close`, retained error profile |

Host, framing and overload rejections before application dispatch can instead be transport plain text or connection closure. Not every 400 is generated by this HTML handler or application `onError`. See [defaults and security](defaults.md).

## Deferred and late work

`AsyncRouteHandler` is `Deferred handle(Request, Response, Next) throws Exception`. Use `getAsync(path, handler)`, `methodAsync(token, path, handler)` or `useAsync(path, handler)`. A returned pending Deferred holds an explicit request work lease even if the response finishes first. Merely saving Request or starting an arbitrary thread does not create this lease.

| Deferred API | Contract |
|---|---|
| `new Deferred()` / `Deferred.pending()` | Pending result |
| `Deferred.resolved()` / `Deferred.rejected(error)` | Already settled result |
| `resolve()` / `reject(error)` | First outcome returns true; later attempts false; null errors rejected |
| `onRejected(FailureHandler)` | Observe original failure, including late registration |
| `onSettled(Runnable)` | Observe successful/failed settlement, including late registration |
| `isDone()` | Whether settled |

Resolution **never automatically calls next or ends a response**. Settle after the producer's last request/upload access. Multiple leases delay cleanup until all settle or terminal cancellation occurs. Observers run outside internal locks; one throwing observer cannot prevent others. Settlement observers registered before rejection run after the captured rejection observers; late rejection observers may run concurrently.

Built-in adapters and core use `HttpExchange.retainRequest()` to separate wire-response finish from request input/context release. This does not promise body prefetch. Work needing its first `req.body(...)` after an early response must remain inside a **returned pending Deferred** and settle after last use. A custom exchange's default retainRequest is a compatibility no-op; its implementation must supply physical input/context retention. Forced cancellation/timeouts may revoke holds, and closed input is never reopened. See [lifecycle](lifecycle.md) and the [Kotlin example](kotlin.md#deferred-work-and-request-retention).

## First body read after an early response

POST the JSON string "hello" to /work. The demonstration Thread first reads the body after early 202 and settles after last request access. Use an application-managed bounded executor and cancellation policy for production load. A rejection after commitment passes onward without writing a second JSON response.

```java
app.methodAsync("POST", "/work", (request, response, next) -> {
    Deferred work = Deferred.pending();
    response.status(202).send("accepted");
    new Thread(() -> {
        try {
            String value = request.body(String.class);
            request.attribute("processed", value);
            work.resolve();
        } catch (Throwable error) {
            work.reject(error);
        }
    }, "retained-work-example").start();
    return work;
});
app.use((error, request, response, next) -> {
    if (response.isCommitted()) {
        next.error(error);
        return;
    }
    response.status(500).json(Collections.singletonMap("error", "Request failed"));
});
```

## Capacitor and WebView apps

A [Capacitor](https://capacitorjs.com/) app runs its web code in a WebView inside the app, so the request `Origin` is not a real domain. The Capacitor defaults are `capacitor://localhost` on iOS and `https://localhost` on Android, and changing `server.iosScheme`, `server.androidScheme` or `server.hostname` in `capacitor.config` changes them. List the origins the app sends both in `app.cors(...)` for HTTP and in `app.webSocket(...)` for WebSocket. CORS does not apply to a WebSocket upgrade, so the two are set separately.

```java
app.cors(cors -> cors
    .allowedOrigins("capacitor://localhost", "https://localhost")
    .allowedHeaders("Content-Type", "Authorization")
    .credentials(true));
app.webSocket(ws -> ws.allowedOrigins("capacitor://localhost", "https://localhost"));
```

```kotlin
app.cors { cors ->
    cors.allowedOrigins("capacitor://localhost", "https://localhost")
        .allowedHeaders("Content-Type", "Authorization")
        .credentials(true)
}
app.webSocket { ws -> ws.allowedOrigins("capacitor://localhost", "https://localhost") }
```

- A custom scheme (`capacitor://`, `ionic://` and so on) has no default port. The port must match exactly, so `capacitor://localhost:8100` does not match `capacitor://localhost`. Scheme and host are compared case-insensitively.
- A custom scheme is never same-origin. Unless it is listed, an HTTP response gets no CORS grant and a WebSocket upgrade gets 403.
- A value with a path, a trailing slash or user info (`capacitor://localhost/`) is a configuration error in `app.cors`; in `app.webSocket` it logs a warning at startup and never matches.
- When a development server serves the app, for example `npx cap run --livereload`, the origin is that server's `http://<IP>:<port>`, so list it too.
- Express counterpart: `app.use(cors({ origin: ["capacitor://localhost", "https://localhost"], credentials: true }))`, and checking the Origin in the `verifyClient` of `ws`.
