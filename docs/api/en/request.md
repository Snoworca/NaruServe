# Request

[한국어](../request.md) | [API index](README.md)

Request corresponds to Express's req. Use methods such as `req.param("id")` rather than properties such as req.params.id. Use Request only while the request is alive. To read the body or uploads after an early response, return an unsettled `Deferred` from `getAsync`, `methodAsync` or `useAsync`. A finished response alone does not keep the request alive (see [Deferred ownership](#deferred-ownership)). Examples are API fragments with application-defined DTOs and services.

## Request information

| Method | Returns | Express | Meaning |
|---|---|---|---|
| `method()` | Method | — | Retained nine-value enum; extended tokens throw IllegalStateException |
| `path()` | String | req.path | Current raw path without query; matching mount prefixes are removed |
| `rawPath()` | String | Encoded req.path | Original raw path without query; never trimmed by mounts |
| `remoteAddress()` | String | req.ip | Peer address |
| `isSecure()` | boolean | req.secure | Whether transport uses TLS |
| `socketAddress()` | String | `req.socket.remoteAddress` | The real connection peer; independent of proxy settings |
| `requestId()` | String | none (Express has no built-in request id) | This request's id; the same value as the error body and the access log |
| `isFromTrustedProxy()` | boolean | `app.get('trust proxy fn')(req.socket.remoteAddress, 0)` | `true` when the app's proxy trust setting trusts the direct peer; see [Requests from a trusted proxy](#requests-from-a-trusted-proxy) |

By default, proxy headers are ignored. With app.trustProxy(true), remoteAddress uses the first X-Forwarded-For header's leftmost trimmed entry; isSecure uses the first X-Forwarded-Proto entry, with https meaning true. Missing/blank entries retain transport values. Values are not validated; enable this only behind a proxy that overwrites these headers. Forwarded is never read. This corresponds to Express's trust proxy setting. See [server options](app.md#server-options).

The left-most value that `trustProxy(true)` uses is unverified and client-controlled. It is kept for compatibility with 0.10.0 apps, and the auth module's doctor reports it as FAIL in `PROD` (R32). Behind a proxy use [`trustProxyHops` or `trustProxyCidrs`](app.md#proxy-trust).

Hop mode `app.trustProxyHops(1)` (Express `app.set('trust proxy', 1)`) trusts the socket peer and uses the nth `X-Forwarded-For` entry from the right as `remoteAddress()`; use it only when the node is reachable only through the load balancer. CIDR mode `app.trustProxyCidrs("10.0.0.0/8")` (an Express CIDR list) trusts the socket peer only inside a trusted CIDR and uses the first entry from the right outside them. In both modes `isSecure()` reads the trusted proxy's `X-Forwarded-Proto` at the same position and is `false` when that is ambiguous. Configure nginx with `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;` and `proxy_set_header X-Forwarded-Proto $scheme;`. A proxy that passes `X-Forwarded-Proto` through without overwriting it is an unsupported setup. The full rules are in [proxy trust](app.md#proxy-trust).

`socketAddress()` ignores every proxy setting and header (`trustProxy`, `trustProxyHops`, `trustProxyCidrs`, `X-Forwarded-*`, `Forwarded`) and returns the connection peer address the adapter reports, unchanged (`::1` stays `::1`). `remoteAddress()` follows the proxy trust setting. Use `socketAddress()` to decide whether a request is local.

`requestId()` is the id the dispatcher gave the request. It is the same in every middleware, mounted Router, route and error middleware, and equals the `requestId` of the standard error body of automatic error answers and the `rid` of the access log. A WebSocket upgrade's middleware before `101` reads the `rid` of its handshake line. Put it into the JSON errors you write yourself to match them with the log.

## Path parameters, query and headers

| Method | Returns | When missing | Express |
|---|---|---|---|
| `param(name)` | String | IllegalArgumentException, including an absent optional capture | req.params.name |
| `query(name)` | String | null | req.query.name |
| `queries(name)` | List<String> | Empty list | Query array |
| `header(name)` | String | null | req.get(name) |
| `headers(name)` | List<String> | Empty list | — |
| `headerNames()` | Set<String> | Empty set | `Object.keys(req.headers)` |
| `rawHeaders()` | List<Map.Entry<String, String>> | Empty list | `req.rawHeaders` |

Participating path captures are decoded exactly once; the pathname remains raw. Query values use their query decoder; headers are not URL-decoded. query/header return the first repeated value, queries/headers return every value as an unmodifiable list. Header names are case-insensitive. Use queryInt/paramInt or validate before converting a number. To walk every header, use `headerNames()` and `rawHeaders()` (see [Header enumeration](#header-enumeration)).

```java
// GET /users/42/posts?page=2&tag=a&tag=b
app.get("/users/:id/posts", (req, res) -> {
    String id = req.param("id");                    // "42"
    String pageText = req.query("page");            // "2"
    int page = pageText == null ? 1 : Integer.parseInt(pageText);
    List<String> tags = req.queries("tag");         // ["a", "b"]
    String token = req.header("authorization");     // case-insensitive
    res.json(postService.find(id, page, tags));
});
```

An uncaught NumberFormatException from Integer.parseInt becomes 500. Treat invalid user input as 400 explicitly or use the convenience methods below.

## Input validation helpers

| Call | Behavior |
|---|---|
| `requireQuery("name")` | 400 if missing, empty or whitespace-only |
| `requireHeader("Authorization")` | 400 if missing, empty or whitespace-only |
| `requireForm("name")` | 400 if missing, empty or whitespace-only |
| `requireFile("file")` | 400 for missing or zero-byte upload |
| `queryInt("page", 1)` | Default 1 only if absent; malformed/overflowing int gives 400 |
| `formInt("count", 1)` | Default only if absent; invalid int gives 400 |
| `paramInt("id")` | Integer path value; invalid int gives 400 |

Empty strings, decimal fractions and surrounding whitespace are not missing numbers and produce errors. Negative integers are valid; enforce business ranges yourself. An undeclared path parameter remains a programming error. For an optional missing capture, use paramOrNull before choosing a default; paramInt does not supply one. Required-string helpers return the original value after checking it.

## Body

To read the body as the bytes received, use the [raw body stream](#raw-body-stream).

### JSON

| Method | Purpose |
|---|---|
| `body(Class<T> type)` | Decode to a concrete class |
| `body(TypeRef<T> type)` | Preserve a generic type such as List<User> |

```java
User user = req.body(User.class);
List<User> users = req.body(new TypeRef<List<User>>() {});
```

These two lines are alternatives for different body types. Running both on one request makes the second throw BodyAlreadyConsumedException.

- Accept application/json or application/<name>+json, such as application/merge-patch+json.
- Read UTF-8 only. A charset parameter must equal utf-8, case-insensitively; other charsets produce 415 as in Express body-parser. Invalid UTF-8 produces 400.
- Default Gson accepts one leading UTF-8 BOM (EF BB BF); repeated BOMs produce 400. A custom JsonCodec defines its own BOM handling.
- JSON null returns @Nullable null; an empty body is 400 rather than null.
- There is no automatically populated untyped map as in Express req.body. Use req.body(Map.class); default Gson reads numbers as Double (42 becomes 42.0) and nested objects as Map.
- There are no jsonTree/jsonMap methods because they would expose library-specific tree types or require another tree model.
- See [JSON](json.md) for codec configuration.
- Body/cookie accessors and Response.json/addCookie are interface default methods. Test fakes that do not override them throw UnsupportedOperationException; this preserves compatibility with older implementations.

| Situation | Outcome |
|---|---|
| Non-JSON Content-Type or non-UTF-8 charset | 415 |
| Malformed JSON, trailing data, empty body or invalid UTF-8 | 400 BAD_REQUEST |
| Body above app.jsonLimit, default 1 MiB | 413 |
| Nesting above the default depth 64 | 400 |
| Different type or mixed JSON/form access | BodyAlreadyConsumedException |

### Forms and files

| Method | Returns | When absent | Meaning |
|---|---|---|---|
| `form(name)` | String | null | Text in urlencoded or multipart form |
| `file(name)` | UploadFile | null | First multipart file |
| `files(name)` | List<UploadFile> | Empty list | All files with the name |
| `parts()` | List<UploadFile> | Empty list | Every multipart part in body order, including text with null filename |

Text parts use UploadFile too, giving every part one type while preserving order. `formLimit(bytes)` limits the whole urlencoded body and aggregate multipart text contents, default 1 MiB, inclusive range 1..1073741824 bytes. Requests above it receive 413. The name mirrors jsonLimit and Express's express.urlencoded({ limit }).

`app.parameterLimit(count)` limits the name-value pairs of one urlencoded body and of one query string, default 1000, inclusive range 1..1000000, as `express.urlencoded({ parameterLimit })`. Repeated names count one by one. A form with more pairs receives `413`, a query string with more `400`. Express drops query pairs past its limit silently; NaruServe refuses the request, because a dropped value can change what the request means.

```java
app.formLimit(2L * 1024 * 1024);   // 2 MiB

app.post("/profile", (req, res) -> {
    String name = req.form("name");                  // text field
    UploadFile avatar = req.file("avatar");          // one file, or null if absent
    List<UploadFile> photos = req.files("photos");   // all files with this name
    int fields = 0;
    for (UploadFile part : req.parts()) {            // includes text fields
        if (part.filename() == null) {
            fields++;
        }
    }
    res.json(Collections.singletonMap("photos", photos.size()));
});
```

Kotlin:

```kotlin
app.formLimit(2L * 1024 * 1024)

app.post("/profile") { req, res ->
    val name: String? = req.form("name")
    val avatar: UploadFile? = req.file("avatar")
    val photos: List<UploadFile> = req.files("photos")
    val fields = req.parts().count { it.filename() == null }
    res.json(mapOf("photos" to photos.size))
}
```

See [uploads](multipart.md).

### Reuse JSON with the same type

The stream is read once. A successful body result, including null, is cached for an equal type. A different type, a JSON/form mix, or retry after parsing failure throws BodyAlreadyConsumedException. The form/file/files/parts accessors share one form parse.

```java
User user = req.body(User.class);   // read once
validate(user);                     // pass the value to other functions
service.save(user);
```

Size enforcement begins before parsing. See [defaults and security](defaults.md).

## Cookie

| Method | Returns | When absent |
|---|---|---|
| `cookie(name)` | Cookie | null |
| `getCookies()` | Cookie[] | Empty array |

```java
Cookie session = req.cookie("session");
if (session != null) {
    String token = session.getValue();
}
```

Browsers send only cookie names and values. HttpOnly, Secure, SameSite and other attributes on request cookies do not describe how the browser stored them. See [cookies](cookie.md).

## Request attributes

Use attributes to pass middleware data, instead of Express's req.user or res.locals.user. With [auth](auth.md) attached, read the signed-in user with `auth.user(req)`.

| Method | Purpose |
|---|---|
| `attribute(key, value)` | Store; null removes |
| `attributeAs(key, Class<T>)` | Typed read; null if missing |
| `removeAttribute(key)` | Explicit removal; absent key is harmless |

```java
app.use((req, res, next) -> {
    req.attribute("user", sessions.userFor(req.header("Authorization")));   // sessions: an app service
    next.run();
});

app.get("/me", (req, res) -> {
    User user = req.attributeAs("user", User.class);
    res.json(user);
});
```

Attributes disappear with the request and are not shared with other requests. An incompatible stored type throws ClassCastException. Primitive class tokens such as int.class and Kotlin Int::class.java read boxed Integer values. Literal null removes without a cast.

```java
Object none = null;
req.attribute("user", none);                       // remove the user attribute
String left = req.attributeAs("user", String.class); // null
```

Kotlin:

```kotlin
req.attribute("user", null)                // remove the user attribute
val left = req.attributeAs("user", String::class.java)
```

## Services and app-wide values

| Method | Returns | Meaning |
|---|---|---|
| `service(Class<T>)` | T | Service registered in onStart; missing service throws ServiceNotFoundException |
| `application()` | ApplicationContext | Shared attributes and service registry |

```java
app.get("/users", (req, res) -> {
    UserService users = req.service(UserService.class);
    res.json(users.findAll());
});

String version = req.application().attributeAs("appVersion", String.class);
```

Every request uses the same service objects. Make shared service state thread-safe. See [lifecycle and services](lifecycle.md).

## SSE

`lastEventId()` returns the Last-Event-ID header, or null if absent. EventSource sends it on reconnection. See [SSE](sse.md).

## Mounts and path views

| Method | Common HTTP meaning |
|---|---|
| `methodToken()` | Actual wire method, including COPY/PROPFIND; use this rather than `method()` for extended tokens |
| `rawPath()` | Original raw pathname without query, unchanged across mounts |
| `path()` | Current raw pathname after consumed mount prefixes |
| `url()` | Current raw path plus exact raw query; an empty query preserves trailing `?` |
| `originalUrl()` | Original raw path/query, unchanged across mounts |
| `baseUrl()` | Accumulated actual raw matched mount prefixes; empty at top level |

For `/api/users/a%2Fb?x=%2B` inside a `/api` mount, path is `/users/a%2Fb`, url is `/users/a%2Fb?x=%2B`, baseUrl is `/api`, and originalUrl is `/api/users/a%2Fb?x=%2B`. A matching `:id` is `a/b`. The request's original rawPath is `/api/users/a%2Fb`. Prefix middleware also sees trimmed views during its callback; exiting a child restores parent views. Body cache, attributes, cookies and services belong to the same request identity throughout. Views after same-router continuation reflect the actual cursor rather than a blanket rollback.

Only matched captures are decoded: literal `%ZZ` can match a literal route, while capturing `%ZZ` is 400. A path capture keeps `+`; query decoding treats `+` as space. Encoded slash can occur in a common HTTP capture. Static filesystem containment, WS upgrade path restrictions and transport Host/framing validation remain separate strict boundaries.

## Parameter shape and preprocessing

| Method | Result |
|---|---|
| `param(name)` | First scalar/list value; absent name throws IllegalArgumentException |
| `paramOrNull(name)` | First value, null for absence |
| `paramValues(name)` | Immutable scalar singleton or wildcard segment list; empty for absence |
| `pathParams()` | Immutable map: String scalars and immutable List<String> wildcards; omitted optionals absent |
| `param(name, value)` | Replace decoded scalar; null removes binding |
| `paramValues(name, values)` | Replace with immutable snapshot of decoded segments |

An optional `:id` missing from the actual match is absent even if declared in the pattern. `/files/*parts` capturing `a%2Fb/c` yields `["a/b", "c"]`, split before decoding. A one-segment wildcard remains a list in pathParams; do not infer its kind from length. Last participating duplicate binding controls shape. Request-level scalar convenience does not replace collection observation.

`Router.create(true)` merges parent parameters; child values win and numeric keys follow the routing merge rules. Param hooks run only for present local captures. Use setters in hooks to preprocess downstream observations; hooks receive original decoded capture values, while cached results preserve modifications and control flow. See [routing](routing.md#independent-router-mounts-and-param-hooks).

## Deferred ownership

An unfinished callback may return and resume later. For work that still needs body/input/uploads after responding, return pending Deferred from an AsyncRouteHandler. Settle after last use; resolving does not end/continue a response. Multiple returned pending results hold independent leases. Abort, timeout or shutdown cancellation may revoke them. Built-in exchange retention keeps unread input/context while owned; this is not eager body parsing and a custom adapter's compatibility no-op does not provide physical retention. Never retain Request for unrelated work after final cleanup. See [Deferred](middleware.md#deferred-and-late-work) and [lifecycle](lifecycle.md).

## Optional wildcard example

/files has no key and responds with an empty list. /files/a%2Fb/c responds with the immutable list ["a/b", "c"]. bindings is the immutable scalar/list observation map.

```java
app.get("/files{/*parts}", (request, response) -> {
    Map<String, Object> bindings = request.pathParams();
    List<String> parts = request.paramValues("parts");
    String optional = request.paramOrNull("parts");
    response.json(parts);
});
```

## Connection address and request id

```java
app.get("/whoami", (req, res) -> {
    String peer = req.socketAddress();
    String client = req.remoteAddress();
    String id = req.requestId();
    res.send(peer + " " + client + " " + id);
});
```

Kotlin:

```kotlin
app.get("/whoami") { req, res ->
    val peer: String = req.socketAddress()
    val client: String = req.remoteAddress()
    val id: String = req.requestId()
    res.send("$peer $client $id")
}
```

## Raw body stream

`req.bodyStream()` and `req.bodyStream(maxBytes)` return an `InputStream` that reads the request body as received. They correspond to reading Express `req` as a stream (`req.on('data', ...)`, `req.pipe(...)`), and `bodyStream(maxBytes)`, which sets the limit per route, corresponds to `express.raw({ limit })`. Use them when the body must stay untouched, as for a webhook signature check or a file relay.

| Method | Returns | Express | Limit |
|---|---|---|---|
| `bodyStream()` | `InputStream` | the `req` stream | `app.rawBodyLimit(bytes)` (default 1 MiB) |
| `bodyStream(maxBytes)` | `InputStream` | `express.raw({ limit })` | `maxBytes`, for this call only |

- **As received**: the stream removes only the chunked transfer coding and keeps `Content-Encoding` (for example gzip). Spaces and line breaks of JSON, binary bytes and urlencoded bodies stay unchanged.
- **Without a body**: you get an empty, non-null stream; its first `read()` returns `-1`.
- **Limits**: the limit of `bodyStream()` is `app.rawBodyLimit(bytes)` (see [Raw body limit](app.md#raw-body-limit)), and `bodyStream(maxBytes)` uses `maxBytes` for that call only. `maxBytes` takes `1..1099511627776` (1 TiB); a value outside throws `IllegalArgumentException`. For a body over the limit see [Raw body over the limit](#raw-body-over-the-limit).
- **One read**: the body is read once. Once `bodyStream` returned a stream, even with no byte read, `body(...)`, `form(...)` and `parts()` throw `BodyAlreadyConsumedException`. In the other direction, a `bodyStream` call after `body(...)` read the body throws `BodyAlreadyConsumedException`. On a request whose `Content-Type` is JSON, `form(...)` and `parts()` do not read the body, so a later `bodyStream()` returns the whole body.
- **Repeated calls**: while nothing of the stream was consumed, a repeated call with the same limit returns the same stream object, and another limit throws `IllegalStateException`. `bodyStream()` counts as `bodyStream(maxBytes)` with the app's `rawBodyLimit`. After a `read` that returned at least one byte, a `skip` that advanced or a `close`, a further call throws `BodyAlreadyConsumedException` whatever the limit. `available()` does not count as consumption.
- **Cleanup**: when a handler neither reads the stream to its end nor closes it, the framework closes it in the request cleanup after the response ends. You may close it yourself with try-with-resources (`use` in Kotlin).

```java
app.post("/webhook", (req, res) -> {
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    try (InputStream in = req.bodyStream()) {                        // the app's rawBodyLimit
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            raw.write(buf, 0, n);
        }
    }
    res.send("received " + raw.size() + " bytes");
});

app.put("/backup", (req, res) -> {
    long size = 0;
    try (InputStream in = req.bodyStream(64L * 1024 * 1024)) {       // 64 MiB for this call only
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            size += n;
        }
    }
    res.send("stored " + size + " bytes");
});
```

Kotlin:

```kotlin
app.post("/webhook") { req, res ->
    val raw = req.bodyStream().use { it.readBytes() }
    res.send("received ${raw.size} bytes")
}

app.put("/backup") { req, res ->
    var size = 0L
    req.bodyStream(64L * 1024 * 1024).use { input ->
        val buf = ByteArray(8192)
        var n = input.read(buf)
        while (n != -1) {
            size += n
            n = input.read(buf)
        }
    }
    res.send("stored $size bytes")
}
```

## Raw body over the limit

A body read through `bodyStream` that is over its limit arrives in two forms.

| Case | Exception | Thrown by |
|---|---|---|
| the declared `Content-Length` exceeds the limit | `HttpException` with `status()` `413` | the `bodyStream` call itself, before any byte is read |
| a body without a declared length (chunked) passes the limit | `BodyTooLargeException` (an `IOException` subclass; `limit()` is the limit it passed) | the stream: the bytes up to the limit are read as usual, and the `read` that would return a byte beyond the limit throws |

So an `onError` handler that wants to recognise an over-limit body must check both forms. Note that an unwrapped `BodyTooLargeException` that leaves the handler becomes a `413` response, and `onError` receives that exception object itself. When `onError` does not answer, this `413` is the common HTTP default error page: a `text/html; charset=utf-8` body with the exception's class, message and stack escaped, not a JSON error body with a `code` ([Default error body and exposed details](defaults.md#default-error-body-and-exposed-details)). Because it is not a `500`, it is not written to the app logger. To answer JSON or another body, answer in `onError` as the example below does. One wrapped in another exception (for example `new RuntimeException(e)`) is handled as an ordinary exception and answered `500` (or with its own status when the wrapper is an `HttpException`). When `onError` does not answer, the error moves on to the next error layer ([app.onError](middleware.md#apponerror)).

After a `413` the TinyHttpd adapter closes the connection when more than 65536 bytes of the body are still unread. A client that is still sending a large body can therefore see a connection reset instead of the `413` response.

```java
app.onError((error, req, res) -> {
    boolean tooLarge = error instanceof BodyTooLargeException
            || (error instanceof HttpException && ((HttpException) error).status() == 413);
    if (tooLarge) {
        res.status(413).send("body too large");
    }
});
```

Kotlin:

```kotlin
app.onError { error, req, res ->
    val tooLarge = error is BodyTooLargeException ||
        (error is HttpException && error.status() == 413)
    if (tooLarge) {
        res.status(413).send("body too large")
    }
}
```

### `BodyTooLargeException`

`com.snoworca.naruserve.BodyTooLargeException` is the public exception for a body over its byte limit (public since 0.12.0). Its Express counterpart is the error `raw-body` (used by `body-parser`, `express.raw` and `express.json`) raises for an over-limit body: the `http-errors` `PayloadTooLargeError`, with `err.status` `413`, `err.type` `'entity.too.large'` and the limit in `err.limit`. `limit()` is the counterpart of Express `err.limit`.

| Constructor or method | Returns | Content |
|---|---|---|
| `new BodyTooLargeException(long limit)` | — | public constructor; `limit` is the byte limit the body passed, and the message (`getMessage()`) is `request body exceeds the limit of <limit> bytes` |
| `limit()` | `long` | the byte limit given to the constructor |

- It is a (`final`) `IOException` subclass and not an `HttpException`, so it has no `status()`. Unwrapped in the error flow, the framework answers it `413` (as described above).
- The framework throws it from the stream `bodyStream()` or `bodyStream(maxBytes)` returned, on the `read` that would return a byte beyond the limit of a body without a declared length. When the declared `Content-Length` exceeds the limit, the `bodyStream` call throws an `HttpException` `413` instead, and `body(...)`, `form(...)` and `parts()` throw an `HttpException` `413` over their limits, not this exception.
- Because the constructor is public, app code that counts its own limit while reading a stream can throw it to get the same `413`, and a test can create one to exercise `onError`.

```java
app.put("/avatar", (req, res) -> {
    long quota = 256 * 1024;                                         // the app's own limit, under the stream limit (1 MiB)
    long size = 0;
    try (InputStream in = req.bodyStream(1024 * 1024)) {
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            size += n;
            if (size > quota) {
                throw new BodyTooLargeException(quota);              // thrown unwrapped: 413
            }
        }
    }
    res.send("stored " + size + " bytes");
});

app.onError((error, req, res) -> {
    if (error instanceof BodyTooLargeException) {
        long limit = ((BodyTooLargeException) error).limit();
        res.status(413).send("body over " + limit + " bytes");
    }
});
```

Kotlin:

```kotlin
app.put("/avatar") { req, res ->
    val quota = 256L * 1024                                          // the app's own limit, under the stream limit (1 MiB)
    var size = 0L
    req.bodyStream(1024L * 1024).use { input ->
        val buf = ByteArray(8192)
        var n = input.read(buf)
        while (n != -1) {
            size += n
            if (size > quota) {
                throw BodyTooLargeException(quota)                   // thrown unwrapped: 413
            }
            n = input.read(buf)
        }
    }
    res.send("stored $size bytes")
}

app.onError { error, req, res ->
    if (error is BodyTooLargeException) {
        res.status(413).send("body over ${error.limit()} bytes")
    }
}
```

## Header enumeration

`req.headerNames()` is the counterpart of Express `Object.keys(req.headers)`, and `req.rawHeaders()` the counterpart of Express `req.rawHeaders`. Where Express `req.rawHeaders` is one array alternating names and values, `rawHeaders()` is a list of name-value pairs (`Map.Entry`).

| Method | Returns | Content |
|---|---|---|
| `headerNames()` | `Set<String>` | lowercase names; names that differ only in case become one, in the order first seen |
| `rawHeaders()` | `List<Map.Entry<String, String>>` | one name-value pair per header line; keeps case and duplicates (for the servlet adapter see below) |

- Both results list names and pairs in the order the adapter reported. Names are lowercased character by character, independent of the locale.
- Both results are unmodifiable: `add`, `remove`, `set` and `setValue` on an entry throw `UnsupportedOperationException`.
- The values of each name equal `headers(name)`, so every value of a repeated header is kept.
- The TinyHttpd adapter reports the lines in their order and case as received. The servlet adapter groups the values by name in the container's enumeration order, so lines of one name come out together even when they arrived apart, and each value carries the name spelling the container enumerated, so a line that sent the same name in another case loses its spelling.

```java
app.get("/headers", (req, res) -> {
    Set<String> names = req.headerNames();                      // [x-a, x-b]
    List<Map.Entry<String, String>> raw = req.rawHeaders();     // X-A=1, x-a=2, X-B=3
    StringBuilder lines = new StringBuilder();
    for (Map.Entry<String, String> h : raw) {
        lines.append(h.getKey()).append(": ").append(h.getValue()).append('\n');
    }
    res.send(names + "\n" + lines);
});
```

Kotlin:

```kotlin
app.get("/headers") { req, res ->
    val names: Set<String> = req.headerNames()
    val raw: List<Map.Entry<String, String>> = req.rawHeaders()
    val lines = raw.joinToString("") { "${it.key}: ${it.value}\n" }
    res.send("$names\n$lines")
}
```

## Requests from a trusted proxy

`req.isFromTrustedProxy()` tells whether the app's proxy trust setting trusts the direct peer (`req.socketAddress()`); when it is `true`, `remoteAddress()` and `isSecure()` follow the forwarding headers. It is the counterpart of Express `app.get('trust proxy fn')(req.socket.remoteAddress, 0)`, and Kotlin reads it as the property `req.isFromTrustedProxy`. Use it to decide whether to pass on `X-Forwarded-*` headers that a peer sent. The settings are in [proxy trust](app.md#proxy-trust).

| App setting | `isFromTrustedProxy()` |
|---|---|
| no trust setting | `false` |
| `trustProxyHops(0)` | `false` |
| empty `trustProxyCidrs()` | `false` |
| `trustProxyHops(n)`, n ≥ 1 | `true` |
| legacy `trustProxy(true)` | `true` |
| `trustProxyCidrs(...)` | `true` only when the direct peer (`socketAddress()`) lies inside a listed CIDR |

Under `trustProxyCidrs(...)`, a direct peer whose address does not parse as an IPv4 or IPv6 address gives `false`. The answer is the same decision that makes `remoteAddress()` follow the forwarding headers.

```java
app.trustProxyHops(1);
app.get("/via", (req, res) -> {
    if (req.isFromTrustedProxy()) {
        res.send("forwarded for " + req.remoteAddress() + " by " + req.socketAddress());
    } else {
        res.send("direct from " + req.socketAddress());
    }
});
```

Kotlin:

```kotlin
app.trustProxyHops(1)
app.get("/via") { req, res ->
    if (req.isFromTrustedProxy) {
        res.send("forwarded for ${req.remoteAddress()} by ${req.socketAddress()}")
    } else {
        res.send("direct from ${req.socketAddress()}")
    }
}
```

## Checking preconditions before a change

`req.checkPreconditions(...)` compares the conditional headers of the request with the current state of a resource before you change it, so that a client does not overwrite another client's change. Express has no method for it; an Express app compares `req.headers['if-match']` itself.

| Method | Current state it compares with |
|---|---|
| `checkPreconditions(etag, lastModified)` | the `ETag` and modification time the app passes |
| `checkPreconditions(file)` | the `ETag` and modification time that `res.file(file)` sends |

- **Result**: it returns normally when the conditions hold or no conditional header is present, and throws an `HttpException` with status `412` when they fail. It does not read the body, so call it before you read the body or write anything.
- **Evaluation order**: `If-Match`, else `If-Unmodified-Since`. For methods other than `GET` and `HEAD` it then also evaluates `If-None-Match`, and a matching tag gives `412`.
- **Create only**: for methods other than `GET` and `HEAD`, `If-None-Match: *` passes only when the resource does not exist. A `PUT` with this header only creates and never overwrites what is there.
- **`etag`**: the entity tag with its double quotes (in Java `"\"v1\""`, and `"W/\"v1\""` for a weak tag). `null` means that the tag is unknown, and then only `*` satisfies `If-Match`.
- **`lastModified`**: epoch milliseconds. `-1` means that the time is unknown, and then `If-Unmodified-Since` is ignored.
- **`(null, -1)`**: both together mean that the resource does not exist. Then `If-Match` gives `412`, even for `*`.
- **File form**: a missing file is the same as `(null, -1)`. Something that exists but that `res.file` refuses, such as a directory, is a resource whose tag is unknown.
- **Invalid arguments**: an `etag` that is not in double quotes and a `lastModified` below `-1` throw `IllegalArgumentException`.
- **The lock is the app's job**: the method checks only the moment of the call, and the check and the write are not atomic. The app has to hold its own lock around both, and all code that changes the resource has to use that lock.

The example below changes and deletes one file. When receiving the body fails, the file stays partly written, so write an important file to a temporary file first and then rename it.

```java
File note = new File("note.txt");
Object lock = new Object();                      // all code that changes the file takes this lock

app.put("/note", (req, res) -> {
    synchronized (lock) {
        req.checkPreconditions(note);            // 412 before the body is read
        boolean created = !note.exists();
        try (InputStream in = req.bodyStream(); OutputStream out = new FileOutputStream(note)) {
            byte[] buf = new byte[8192];
            for (int n = in.read(buf); n != -1; n = in.read(buf)) {
                out.write(buf, 0, n);
            }
        }
        res.sendStatus(created ? 201 : 204);
    }
});

app.delete("/note", (req, res) -> {
    synchronized (lock) {
        req.checkPreconditions(note);
        if (!note.delete()) {
            throw new HttpException(404, "no such note");
        }
        res.sendStatus(204);
    }
});
```

Kotlin:

```kotlin
val note = File("note.txt")
val lock = Any()

app.put("/note") { req, res ->
    synchronized(lock) {
        req.checkPreconditions(note)
        val created = !note.exists()
        req.bodyStream().use { input -> note.outputStream().use { input.copyTo(it) } }
        res.sendStatus(if (created) 201 else 204)
    }
}

app.delete("/note") { req, res ->
    synchronized(lock) {
        req.checkPreconditions(note)
        if (!note.delete()) {
            throw HttpException(404, "no such note")
        }
        res.sendStatus(204)
    }
}
```

## Upload rate and progress

`req.throttle(bytesPerSecond)` limits how fast the body is read through `req.bodyStream()`, and `req.onProgress(listener)` reports the progress while it is read. Express has no methods for them; an Express app uses `pipe` through a transform stream. For the response body use [`res.throttle` and `res.onProgress`](response.md#transfer-rate-and-progress).

- **Range**: `bytesPerSecond` takes `1..1099511627776` (1 TiB per second); a value outside throws `IllegalArgumentException`.
- **Defaults**: without a call there is neither a limit nor a listener. When you call a method again, the last call replaces the earlier one.
- **When you may call them**: before `bodyStream`. A call after `bodyStream` throws `IllegalStateException`.
- **Which bodies**: only a body read through `bodyStream()` or `bodyStream(maxBytes)`, which includes the upload a [proxy](proxy.md) mount passes to its backend. They do not apply to `body(...)`, `form(...)` and `parts()`.
- **Body limit**: the byte limit of `bodyStream` still applies.
- **Accuracy**: when the client and the app that reads the body are faster than the limit, the average rate of a transfer of at least 5 seconds is within 10 percent of the value you set. A burst holds at most 100 milliseconds worth of bytes.
- **Time limits**: the waits of the throttle do not trip `minBodyRate` or `writeTimeout`.
- **Listener arguments**: a `ProgressListener` receives `(transferred, total)`. `total` is the length of the whole body, or `-1` when the length is unknown (a request without a `Content-Length`, such as a chunked one).
- **When it is called**: at most once per 200 milliseconds, and once more at the normal end. A body of 0 bytes brings one call too, when a read reports the end, with `transferred` 0. It is not called after an abort. The listener of a response is not called for a response without a body (`HEAD`, `204`, `304`).
- **Which thread calls it**: the thread that copies the body, so a slow listener slows the transfer. An exception from the listener is written to the app logger once per transfer, and the transfer goes on.
- **Several reading threads**: threads that read one stream with a throttle or a listener together take turns.

```java
app.put("/backup", (req, res) -> {
    req.throttle(2L * 1024 * 1024)                                 // 2 MiB per second
        .onProgress((transferred, total) ->
            System.out.println(transferred + " of " + total));
    try (InputStream in = req.bodyStream(1024L * 1024 * 1024);     // the limit still applies
            OutputStream out = new FileOutputStream("backup.bin")) {
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            out.write(buf, 0, n);
        }
    }
    res.sendStatus(204);
});
```

Kotlin:

```kotlin
app.put("/backup") { req, res ->
    req.throttle(2L * 1024 * 1024)
        .onProgress { transferred, total -> println("$transferred of $total") }
    req.bodyStream(1024L * 1024 * 1024).use { input ->
        File("backup.bin").outputStream().use { input.copyTo(it) }
    }
    res.sendStatus(204)
}
```

## 0.12.0 compatibility notes

0.12.0 makes two behaviour changes around `BodyTooLargeException`.

- In the error flow, an unwrapped `BodyTooLargeException` now gives `413` where 0.11.0 gave `500`. A wrapped one is still handled as an ordinary exception, as in 0.11.0.
- `BodyTooLargeException` moved from `com.snoworca.naruserve.internal` to `com.snoworca.naruserve`. Code that imported the internal class must change its import to `import com.snoworca.naruserve.BodyTooLargeException;`.
