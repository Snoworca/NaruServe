# NaruServe API guide

English | [한국어](../README.md)

NaruServe is a lightweight HTTP server library for Java 8 and Kotlin with an Express.js-style API.
Use the same API on Android 5.0 (API 21) and later and on a regular JVM.

> **Documentation status:** These guides describe the 0.14.0 common HTTP profile and retained extensions. Follow the [installation guide](../../../README.md#install) for the coordinates, the latest release on Maven Central and the source build of changes that are not released yet. See [Coming from Express](express-migration.md) for routing, errors, asynchronous ownership and the Java Pattern boundary.

If you have used Express, start with [Coming from Express](express-migration.md).

## Reading order

These guides are for Java/Kotlin developers using the library. You register application routes yourself; NaruServe does not supply a fixed set of REST endpoints.

1. Read [installation and project structure](../../../README.md), then run the minimal server below.
2. Learn app assembly and route registration in [RestApp](app.md) and [Routing](routing.md).
3. Read [Request](request.md), [Response](response.md) and [Middleware](middleware.md) for input validation, responses and error handling.
4. Choose the JSON, upload, static files, WebSocket, SSE, Kotlin or Servlet guide as needed.

Snippets that use `app`, `req` or `res` belong inside an existing app or handler. Interface declarations are excerpts that describe the API. For complete applications with imports and entrypoints, use the example links below.

## Quick start

### Java

```java
import com.snoworca.naruserve.RestApp;

public class HelloServer {
    public static void main(String[] args) {
        RestApp.start(3000, app -> app.get("/hello", (req, res) -> res.send("Hello World")));
    }
}
```

### Kotlin

```kotlin
import com.snoworca.naruserve.RestApp

fun main() {
    RestApp.start(3000) { app -> app.get("/hello") { _, res -> res.send("Hello World") } }
}
```

These minimal servers include imports and executable entrypoints. Check the response with `curl http://127.0.0.1:3000/hello`. `RestApp.start` listens only on `127.0.0.1` (this device), writes one startup log line and stops on Ctrl+C. To accept connections from other devices, call `app.server(o -> o.bindAddress("0.0.0.0"))` inside the configuration lambda. See [start](app.md#start) for the differences; separate calls to `RestApp.create()` and `app.listen(...)` remain available.

The complete [Java example](../../../examples/java) and [Kotlin example](../../../examples/kotlin) cover DTO validation, a thread-safe user service, uploads and stream responses. Follow the [run instructions](../../../examples/README.md). These examples use this source checkout as a Gradle composite build. A separate consumer project uses the Maven Central coordinates in the [root README](../../../README.md#install). Publishing the source checkout locally is needed only to try changes that are not released yet.

## Guides

| Guide | Express counterpart | Contents |
|---|---|---|
| [Coming from Express](express-migration.md) | — | Express ↔ NaruServe map and essential differences |
| [RestApp](app.md) | `express()`, `app` | App creation, route registration, configuration, `listen` and shutdown |
| [Routing](routing.md) | `app.METHOD`, `app.route`, `express.Router` | String/Java Pattern paths, `Route`/`Router`, mounts, parameter callbacks, methods, HEAD and OPTIONS |
| [Request](request.md) | `req` | Path views, scalar/list parameters, query, headers, body, attributes and service lookup |
| [Response](response.md) | `res` | Status, JSON, text, files, streams and cache |
| [Middleware and error handling](middleware.md) | `app.use`, `next`, error middleware | Registration order, deferred `Next`/`Deferred`, route/router skips, HTML final errors and explicit JSON |
| [JSON](json.md) | `express.json()` | `JsonCodec`, `TypeRef`, Gson configuration and replacement |
| [File uploads](multipart.md) | `multer` | `app.multipart`, `req.file`, `UploadFile` |
| [Static files and cache](static.md) | `express.static`, `res.sendFile` | `app.staticFiles`, MIME, `CachePolicy` and Range |
| [Cookie](cookie.md) | `res.cookie`, `cookie-parser` | `Cookie`, `SameSite` |
| [WebSocket](websocket.md) | `express-ws`, `ws` | `app.ws`, `WebSocketSession` |
| [SSE](sse.md) | Direct `res.write` | `res.sse()`, `SseClient`, `SseEvent` |
| [Lifecycle and services](lifecycle.md) | `app.locals` | Request retention/cancellation, `onStart`/`onStop`, `ApplicationContext`, `ServiceRegistry` |
| [Logging](logging.md) | `morgan` | `app.accessLog`, `Logger` |
| [Defaults and security](defaults.md) | — | Size and timeout defaults, default security policies |
| [Auth module](auth.md) | `passport`, `express-jwt` | 0.11.0: one `app.use(auth)` adds the built-in `/auth/login`, refresh, logout, account and admin endpoints, guards (`auth.require`), groups and roles, and API keys. Storage is the `UserStore` and other interfaces (SPIs) plus in-memory and file defaults |
| [Kotlin](kotlin.md) | — | Kotlin usage, null handling and JSON considerations |
| [Servlet module](servlet.md) | — | Run on an application server with `NaruServe-servlet` |
| [Reverse proxy](proxy.md) | `http-proxy-middleware` | `NaruServe-proxy` (new in 0.12.0): `Proxy.to(url)`, a middleware that passes requests to a backend server, its options and `ProxyException` |

## Modules

Five artifacts are published, with Maven group `com.snoworca.naruserve` and version `0.14.0`. A project needs the one that fits it. When you come from 0.13.2 or earlier, read [Upgrading from 0.13.2 or earlier](#upgrading-from-0132-or-earlier) first.

| Module | Coordinates | Contents | Android |
|---|---|---|---|
| `NaruServe` | `com.snoworca.naruserve:naruserve` | The public API, the TinyHttpd engine, the Gson codec, the console, Logcat and file loggers, and the reverse proxy. Start with `RestApp.create()`, on a regular JDK or Android | Supported (API 21+) |
| `NaruServe-kotlin` | `com.snoworca.naruserve:naruserve-kotlin` | `NaruServe` + Kotlin extensions such as `reified`. Only this module uses `kotlin-stdlib` | Supported (API 21+) |
| `NaruServe-android` | `com.snoworca.naruserve:naruserve-android` | Android library (AAR) with `NaruServe` and `android.permission.INTERNET` | Android-only (API 21+) |
| `NaruServe-slf4j` | `com.snoworca.naruserve:naruserve-slf4j` | `NaruServe` + SLF4J `Logger` adapter (`org.slf4j:slf4j-api:1.7.36`) | Unsupported (JVM only) |
| `NaruServe-servlet` | `com.snoworca.naruserve:naruserve-servlet` | `NaruServe` + the adapter that runs an app on a Servlet 3.1+ container | Unsupported (JVM only) |

`naruserve` holds the classes of these six source modules and of the default assembly module. They stay separate in the source, so that each compiles against its own dependencies only.

| Source module | Packages | Contents |
|---|---|---|
| `NaruServe-api` | `com.snoworca.naruserve`, `.routing`, `.spi`, `.utils` | Public API (`RestApp`, `Request`, `Response`, `Logger`, …), the auth module `utils.auth`, and SPI (`HttpAdapter`, `JsonCodec`) |
| `NaruServe-gson` | `com.snoworca.naruserve.gson` | `GsonJsonCodec` (`com.google.code.gson:gson:2.14.0`) |
| `NaruServe-tinyhttpd` | `com.snoworca.naruserve.tinyhttpd` | `TinyHttpdAdapter`, the TinyHttpd `HttpAdapter` |
| `NaruServe-logcat` | `com.snoworca.naruserve.logcat` | Logcat `Logger`; builds without an Android SDK and calls `android.util.Log` through reflection |
| `NaruServe-filelog` | `com.snoworca.naruserve.filelog` | Rotating file `Logger` |
| `NaruServe-proxy` | `com.snoworca.naruserve.proxy` | Reverse proxy middleware `Proxy.to(url)` ([Reverse proxy](proxy.md)); depends only on `NaruServe-api`. New in 0.12.0; not in 0.11.0 |

Modules marked “Supported (API 21+)” undergo the animal-sniffer `android-api-level-21` check at build time.
`NaruServe-android` is an Android Gradle Plugin AAR and builds only when an Android SDK is available. The build searches `local.properties` `sdk.dir`, `ANDROID_HOME` and `ANDROID_SDK_ROOT`, in that order. Without an SDK, it warns and builds the other ten source modules. This module has no code of its own and uses `minSdk 21`.
The default HTTP engine build uses a TinyHttpd checkout, verified at commit `f783542` (TinyHttpd 3.2.0, tag `v3.2.0`: RAW request-target policy). A different checkout HEAD produces a warning, and fails a release build (`-Prelease`). Set `-PtinyHttpdFromMaven=true` to use the 3.2.0 JARs from Maven Central without a checkout. The adapter selects `RequestTargetPolicy.RAW` to preserve encoded paths and raw queries; HTTP syntax, Host, framing and WebSocket path checks remain active.

`RestApp.create()` uses `NaruServe` to assemble the default HTTP engine (TinyHttpd) and Gson.
To choose the engine and JSON implementation explicitly, set the required `httpAdapter` and `jsonCodec` and optional `logger` on `RestApp.builder()`, then call `build()` (see [RestApp](app.md)).

`NaruServe` alone also exposes `GsonJsonCodec` and Gson, and `TinyHttpdAdapter` and the `TlsConfig` of the engine, at compile time. The default logger writes to the console on a JVM and to Logcat on Android.
`NaruServe-kotlin` includes `NaruServe`; Kotlin projects need only that module.
Android apps use `NaruServe-android`, which adds `android.permission.INTERNET` to `NaruServe`. An app that declares the permission in its own manifest can use `NaruServe` alone.

```groovy
// Regular JDK (Java 8+): start immediately with RestApp.create().
implementation 'com.snoworca.naruserve:naruserve:0.14.0'

// Kotlin: NaruServe and reified extensions.
implementation 'com.snoworca.naruserve:naruserve-kotlin:0.14.0'

// Android app: NaruServe and the INTERNET permission.
implementation 'com.snoworca.naruserve:naruserve-android:0.14.0'
```

Also add the following to the Android app module's `build.gradle`. The TinyHttpd 3.2.0 core and websocket JARs contain identical license notices at the same paths. Without this configuration, the app's resource merge (`mergeDebugJavaResource`) fails on duplicate files. Keeping one copy preserves the notices in the APK because both copies have the same contents.

```groovy
android {
    packaging {
        resources {
            pickFirsts += ['META-INF/LICENSE-tinyhttpd.txt', 'META-INF/LICENSE-nanohttpd.txt', 'META-INF/NOTICE-tinyhttpd.txt']
        }
    }
}
```

## Upgrading from 0.13.2 or earlier

The six artifacts that were published separately up to 0.13.2 are one artifact, `naruserve`, since 0.14.0. Packages and class names are unchanged, so no code changes. Change the dependency declarations as follows, and keep one line where several become the same.

| Up to 0.13.2 | Since 0.14.0 |
|---|---|
| `com.snoworca.naruserve:naruserve-api` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-gson` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-tinyhttpd` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-logcat` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-filelog` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-proxy` | `com.snoworca.naruserve:naruserve` |

- `naruserve`, `naruserve-kotlin`, `naruserve-android`, `naruserve-slf4j` and `naruserve-servlet` keep their coordinates; change the version only.
- **The former coordinates end with 0.13.2.** Nothing is published under them at 0.14.0 or later, so an update tool finds no new version there. Change them yourself.
- **Gradle**: while a former coordinate remains beside `naruserve` 0.14.0, the build stops with `Could not find` and the coordinate at 0.14.0. Replace the declaration, and where another library brings one, exclude it: `exclude group: 'com.snoworca.naruserve', module: 'naruserve-gson'`.
- **Maven**: there is no such error, and an old version stays beside `naruserve`. Remove the six former dependencies from `pom.xml`, and exclude them with `exclusions` where another library brings one. If one remains, two JARs hold the same classes.
- **An Android app that used `naruserve` alone**: the Logcat logger is included, so `RestApp.create()` logs to Logcat instead of the console. Choose another logger with `app.logger(...)`.
- **`naruserve-servlet` and `naruserve-slf4j`** now bring `naruserve`, and with it Gson and TinyHttpd, onto the classpath. A servlet app no longer adds a JSON codec itself.

## Supported environments

- Java 8 or later JVM
- Android 5.0 (API 21) or later
- Kotlin (use ordinary Java lambdas; no separate DSL is required)

## Execution contracts and troubleshooting

- Configure server options, services and WebSocket routes before `listen`. Ordinary HTTP routes can be appended in registration order while running. Handlers run concurrently, so protect shared mutable state.
- A saved `Next` can resume after callback return. Repeated calls advance the same cursor, so do not use it as a retry API. Resolving a returned `Deferred` neither advances routing nor ends a response. See [middleware](middleware.md) and [request ownership](lifecycle.md).
- The framework closes streams passed to `res.stream` after transmission. Save upload temporary files before the request ends.
- When `RestApp.create()` finds no `AppFactory provider`, check whether the step that merges or shrinks your JARs dropped the `META-INF/services` files. The [explicit builder](app.md) works without them.
- Build the source with JDK 17 and the Gradle 8.14.3 wrapper. Distinguish the Java 8 runtime target from the build JDK. See [README troubleshooting](../../../README.md#troubleshooting) for installation, engine resolution and Android resource-merge problems.
