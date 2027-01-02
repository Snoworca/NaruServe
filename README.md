# NaruServe

![NaruServe: embedded HTTP for Java and Kotlin on JVM and Android](docs/assets/naruserve-banner-features.png)

English | [한국어](README.ko.md)

NaruServe is a lightweight HTTP server library for Java 8 and Kotlin that you use like Express.js.
The same API runs on Android 5.0 (API 21) and later and on any Java 8+ JVM.

Read the [English API guide](docs/api/en/README.md) or the [한국어 API 문서](docs/api/README.md).
Start with installation and the runnable example below; use the API guides for signatures, defaults and error contracts.

> This guide describes the NaruServe 0.14.0 common HTTP profile and retained extensions.

## Install

NaruServe 0.14.0 is on Maven Central, so its coordinates resolve with `mavenCentral()` as the repository.
The [v0.14.0 GitHub release](https://github.com/Snoworca/NaruServe/releases/tag/v0.14.0) carries the same five main artifacts as Maven Central (four JARs and the AAR) with their signatures, `SHA256SUMS` and `LICENSE`, and the [publication record](docs/release/verification/central-0.14.0.md) shows how the published files were checked.
0.14.0 merges six former artifacts into `naruserve`. **When you come from 0.13.2 or earlier, change your dependencies by hand** as in [Upgrading from 0.13.2 or earlier](docs/api/en/README.md#upgrading-from-0132-or-earlier): nothing is published under the six former coordinates any more. The [release notes](docs/release/0.14.0-release-notes.md) list what else differs.

To try changes that are not released yet, see [Build from a source checkout](#build-from-a-source-checkout).

- Central page: [central.sonatype.com/artifact/com.snoworca.naruserve/naruserve](https://central.sonatype.com/artifact/com.snoworca.naruserve/naruserve)
  (all modules: [namespace com.snoworca.naruserve](https://central.sonatype.com/namespace/com.snoworca.naruserve))
- Repository path: [repo.maven.apache.org/maven2/com/snoworca/naruserve/](https://repo.maven.apache.org/maven2/com/snoworca/naruserve/)

`build.gradle` (Groovy DSL):

```groovy
repositories {
    mavenCentral()
}

dependencies {
    implementation 'com.snoworca.naruserve:naruserve:0.14.0'
}
```

`build.gradle.kts` (Kotlin DSL):

```kts
repositories {
    mavenCentral()
}

dependencies {
    implementation("com.snoworca.naruserve:naruserve:0.14.0")
}
```

Pick the one line that matches the project; each brings the rest (TinyHttpd engine, Gson codec, logger) with it:

| Project | Gradle dependency |
|---|---|
| Java application on any JDK 8+ | `implementation 'com.snoworca.naruserve:naruserve:0.14.0'` |
| Kotlin application | `implementation 'com.snoworca.naruserve:naruserve-kotlin:0.14.0'` |
| Android app (API 21+) | `implementation 'com.snoworca.naruserve:naruserve-android:0.14.0'` plus the `pickFirsts` setting below |

An Android project that was created by Android Studio already lists `google()` and `mavenCentral()` in the
`dependencyResolutionManagement` block of `settings.gradle`; nothing else is needed there.

`NaruServe` resolves the TinyHttpd 3.2.0 engine from Maven Central; see
[TinyHttpd](#tinyhttpd) below. Kotlin projects depend on `NaruServe-kotlin`, and Android apps on
`NaruServe-android`, each of which includes `NaruServe`.

An Android app also needs the following, because the TinyHttpd 3.2.0 core and websocket JARs carry identical
license notices at the same paths, which otherwise fails the app's resource merge; one copy keeps the notices:

```groovy
android {
    packaging {
        resources {
            pickFirsts += ['META-INF/LICENSE-tinyhttpd.txt', 'META-INF/LICENSE-nanohttpd.txt', 'META-INF/NOTICE-tinyhttpd.txt']
        }
    }
}
```

Each artifactId is the module name in lower case.

| Module | Coordinates | Contents |
|---|---|---|
| `NaruServe` | `com.snoworca.naruserve:naruserve:0.14.0` | The public API with the auth module `utils.auth`, the TinyHttpd engine, the Gson codec, the console, Logcat and file loggers, and the reverse proxy; start with `RestApp.create()` |
| `NaruServe-kotlin` | `com.snoworca.naruserve:naruserve-kotlin:0.14.0` | `NaruServe` plus Kotlin-only extensions; the only module that uses `kotlin-stdlib` |
| `NaruServe-android` | `com.snoworca.naruserve:naruserve-android:0.14.0` | Android library (AAR): `NaruServe` and the `INTERNET` permission; built only when an Android SDK is found |
| `NaruServe-slf4j` | `com.snoworca.naruserve:naruserve-slf4j:0.14.0` | `NaruServe` plus the SLF4J `Logger` adapter (JVM only) |
| `NaruServe-servlet` | `com.snoworca.naruserve:naruserve-servlet:0.14.0` | `NaruServe` plus the adapter that runs an app on a Servlet 3.1+ container (JVM only) |

`naruserve` holds the source modules `NaruServe-api`, `NaruServe-gson`, `NaruServe-tinyhttpd`, `NaruServe-logcat`, `NaruServe-filelog` and `NaruServe-proxy`, which were artifacts of their own up to 0.13.2. Packages and classes are unchanged. When you come from 0.13.2 or earlier, change your dependencies as in [Upgrading from 0.13.2 or earlier](docs/api/en/README.md#upgrading-from-0132-or-earlier).

An app that serves HTTPS itself needs `com.snoworca.naruserve:naruserve` only, which holds `TinyHttpdAdapter` and brings `TlsConfig`; guide: [Serving over TLS](docs/api/en/app.md#serving-over-tls).

The reverse proxy is there too; guide: [Reverse proxy](docs/api/en/proxy.md).

### Build from a source checkout

Build from source only to work on NaruServe itself or to try changes that are not released yet; 0.14.0 comes from Maven Central as shown above.
Build with **JDK 17** and the supplied **Gradle 8.14.3** wrapper. Library bytecode targets Java 8; the build JDK and runtime minimum differ. Check `java -version` and `./gradlew --version`.

The following commands use released TinyHttpd JARs, so no TinyHttpd checkout is needed:

```bash
./gradlew -PtinyHttpdFromMaven=true build
./gradlew -PtinyHttpdFromMaven=true publishToMavenLocal
```

`publishToMavenLocal` publishes this checkout under the coordinates above, with the version 0.14.0. For a separate consumer of this local build, add `mavenLocal()` before `mavenCentral()`:

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}
```

While `mavenLocal()` comes first, a local build wins over a release of the same version; a build of the tag v0.14.0, for example, shadows the Maven Central 0.14.0 for that consumer. To return to the released artifacts, remove `mavenLocal()` or delete `~/.m2/repository/com/snoworca/naruserve`.

The Android AAR is included only when an SDK directory is found in `local.properties` (`sdk.dir`), `ANDROID_HOME`, or `ANDROID_SDK_ROOT`, in that order. It uses Android Gradle Plugin 8.13.2, `compileSdk 36` and `minSdk 21`. Without an SDK, the ten JAR source modules still build.

To work on TinyHttpd source, replace `-PtinyHttpdFromMaven=true` with `-PtinyHttpdDir=/absolute/path/to/TinyHttpd`. The default source path is specific to the original development machine; set one of these properties explicitly on a new checkout.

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

The complete [Java](examples/java) and [Kotlin](examples/kotlin) applications include DTO validation, a thread-safe user service, uploads and streaming. See [running the examples](examples/README.md).

Run one source example from this checkout with JDK 17:

```bash
./gradlew -p examples/java -PtinyHttpdFromMaven=true run
# Or Kotlin:
./gradlew -p examples/kotlin -PtinyHttpdFromMaven=true run
```

In another terminal: `curl http://127.0.0.1:3000/hello`. `RestApp.start` listens on `127.0.0.1` only (this device), writes one `Listening on ...` line and stops on Ctrl+C; open the LAN inside the lambda with `app.server(o -> o.bindAddress("0.0.0.0"))`. `RestApp.create()` plus `app.listen(...)` remains the lower-level path.
The examples use a Gradle composite build of this source checkout; they do not require local Maven publication.
A separate consumer project uses the Maven Central coordinates in [Install](#install).

## Login and roles (auth, 0.11.0)

The auth module adds JWT login, users, groups and scope-based roles to an app with one line, `app.use(auth)`: the built-in `POST /auth/login`, refresh, logout and account endpoints, admin endpoints, and guards such as `auth.require("posts:write")`. Users live in memory or a file by default; to use your own database, implement the `UserStore` interface. It ships in the Maven Central artifacts since **0.11.0**, so the dependency from [Install](#install) already includes it. Start with the runnable quick start in the [auth guide](docs/api/en/auth.md).

## Coming from Express

NaruServe uses a similar route-and-middleware API: register `app.get`/`app.post` handlers, read the request and write the response. Compare these complete servers; both set `X-Example: demo` and return `{"id":"42"}` for `GET /users/42`.

### Express 5 (JavaScript)

Requires Node.js 18 or later and npm ([Express prerequisites](https://expressjs.com/en/starter/installing/)). Save as `server.cjs`, run `npm install express@5`, then `node server.cjs`:

```javascript
const express = require('express');
const app = express();

app.use((req, res, next) => {
  res.set('X-Example', 'demo');
  next();
});

app.get('/users/:id', (req, res) => {
  res.status(200).json({ id: req.params.id });
});

app.listen(3000, '127.0.0.1');
```

### NaruServe (Java)

With the `naruserve` dependency from Install, save as `ExpressStyleServer.java` in your application's Java source directory and run its `main`:

```java
import com.snoworca.naruserve.RestApp;
import java.util.Collections;

public class ExpressStyleServer {
    public static void main(String[] args) {
        RestApp app = RestApp.create();

        app.use((req, res, next) -> {
            res.header("X-Example", "demo");
            next.run();
        });

        app.get("/users/:id", (req, res) -> {
            res.status(200).json(Collections.singletonMap("id", req.param("id")));
        });

        app.listen(3000);
    }
}
```

Run one server at a time, then request the same loopback URL:

```bash
curl -i http://127.0.0.1:3000/users/42
```

Both return HTTP 200, the custom header and the JSON body above. The examples bind `127.0.0.1` explicitly in Express to match NaruServe's default.

| Task | Express | NaruServe |
|---|---|---|
| Create an app | `express()` | `RestApp.create()` |
| Register a GET route | `app.get('/users/:id', handler)` | `app.get("/users/:id", handler)` |
| Continue middleware | `next()` | `next.run()` |
| Read a path parameter | `req.params.id` | `req.param("id")` |
| Set status and send JSON | `res.status(200).json(value)` | `res.status(200).json(value)` |

The 0.14.0 common HTTP profile follows Express 5 registration order, named wildcards and optional groups, mounted routers, parameter callbacks, route/router skips, HEAD/OPTIONS and HTML final handling. The committed differential corpus pins Express 5.1.0; see the [migration guide](docs/api/en/express-migration.md) for the tested boundary.

NaruServe uses Java `Pattern` for regular expressions. Typed body reads, plain-text `res.send("text")`, bounded inputs, static-file protections and existing WebSocket APIs remain NaruServe features. Callbacks may resume later through a saved `Next` or a returned `Deferred`; handlers can run concurrently, so protect shared mutable state. Resolving a `Deferred` neither calls `next.run()` nor ends the response.

Compared against the official Express 5 [routing guide](https://expressjs.com/en/guide/routing/), [middleware guide](https://expressjs.com/en/guide/using-middleware/) and [response API](https://expressjs.com/en/5x/api/response/).

## API map

NaruServe is an embedded server library. You define your application endpoints; this repository does not provide a fixed REST service.

| Task | Public API | Guide |
|---|---|---|
| Start or configure an app | `RestApp.start(int, Configurer<RestApp>)`, `create()`, `builder()` | [Application](docs/api/en/app.md) |
| Register routes and groups | `get`, `post`, `route`, `group`, `Router.create()` | [Routing](docs/api/en/routing.md) |
| Read and validate input | `Request.param`, `queryInt`, `requireQuery`, `body`, `requireFile` | [Request](docs/api/en/request.md) |
| Send a response | `Response.status`, `send`, `json`, `file`, `stream` | [Response](docs/api/en/response.md) |
| Handle cross-cutting behavior | `use`, `cors`, `onError`, `next.run()` | [Middleware](docs/api/en/middleware.md) |
| Keep a connection open | `ws`, `Response.sse` | [WebSocket](docs/api/en/websocket.md), [SSE](docs/api/en/sse.md) |
| Resume work later | `getAsync`, `methodAsync`, `useAsync`, `Deferred`, saved `Next` | [Middleware](docs/api/en/middleware.md), [Lifecycle](docs/api/en/lifecycle.md) |
| Own application services | `onStart`, `onStop`, `ApplicationContext` | [Lifecycle](docs/api/en/lifecycle.md) |
| Log users in and check roles (0.11.0) | `Auth.builder`, `app.use(auth)`, `auth.require`, `auth.user(req)` | [Auth](docs/api/en/auth.md) |

Configure server options, services and WebSocket routes before listening. Ordinary HTTP routes can be appended while the app is running and execute in registration order. A saved `Next` can resume after callback return; serialize your continuation and response work. After `res.stream(...)`, NaruServe owns and closes the stream. A pending `Deferred` returned by an async callback retains request resources even after an early response; settle it after the producer's last request/upload access. Cancellation and forced shutdown end that ownership. See the linked guides for the complete contracts.

## Repository structure

```text
NaruServe-api/          Public interfaces, routing, common helpers, internal implementation and SPI
NaruServe/              Default app factory (TinyHttpd + Gson)
NaruServe-tinyhttpd/    Embedded HTTP/WebSocket engine adapter
NaruServe-gson/         Default JSON codec
NaruServe-kotlin/       Reified Kotlin extensions
NaruServe-android/      Manifest-only Android AAR
NaruServe-servlet/      Servlet 3.1 adapter
NaruServe-proxy/        Reverse proxy middleware (new in 0.12.0)
NaruServe-{filelog,slf4j,logcat}/  Logger implementations
examples/{java,kotlin}/ Runnable applications
src/test/              Build, publication and documentation checks
docs/api/              Korean guides; en/ contains their English counterparts
docs/spec/             Requirements (source of truth)
build.gradle           Shared configuration of all modules
settings.gradle        Module inclusion and optional TinyHttpd composite
```

## Troubleshooting

| Symptom | Cause and action |
|---|---|
| `tinyHttpdDir: TinyHttpd checkout not found` | Select published engine JARs with `-PtinyHttpdFromMaven=true`, or pass a valid `-PtinyHttpdDir` path. |
| `Could not find` names one of the six former artifacts (`-api`, `-gson`, `-tinyhttpd`, `-logcat`, `-filelog`, `-proxy`) at 0.14.0 | That artifact ends with 0.13.2 and is part of `naruserve` now. Replace the declaration, or exclude it where another library brings it, as in [Upgrading from 0.13.2 or earlier](docs/api/en/README.md#upgrading-from-0132-or-earlier). |
| `Could not find com.snoworca.naruserve:...:0.14.0` | Add `mavenCentral()` to the consumer's `repositories` (an Android project lists it in `dependencyResolutionManagement` of `settings.gradle`) and compare the coordinates with [Install](#install). A company mirror or proxy must also serve Maven Central. |
| `No com.snoworca.naruserve.spi.AppFactory provider found` | Check whether the step that merges or shrinks your JARs dropped the `META-INF/services` files, or use `RestApp.builder()` with explicit `httpAdapter` and `jsonCodec`. |
| Other devices cannot connect | The default bind is `127.0.0.1`. Set `bindAddress("0.0.0.0")` inside the configuration lambda and check device network/firewall settings. |
| Android resource merge reports duplicate TinyHttpd notices | Apply the `packaging.resources.pickFirsts` configuration from Install. |

## Releases

| Release | Documents |
|---|---|
| 0.14.0 (latest release) | [GitHub release v0.14.0](https://github.com/Snoworca/NaruServe/releases/tag/v0.14.0), [release notes](docs/release/0.14.0-release-notes.md), [test results](docs/release/0.14.0-test-results.md), [Maven Central verification](docs/release/verification/central-0.14.0.md) |
| 0.13.2 (previous) | [GitHub release v0.13.2](https://github.com/Snoworca/NaruServe/releases/tag/v0.13.2), [release notes](docs/release/0.13.2-release-notes.md), [test results](docs/release/0.13.2-test-results.md), [Maven Central verification](docs/release/verification/central-0.13.2.md) |
| 0.13.1 (earlier) | [GitHub release v0.13.1](https://github.com/Snoworca/NaruServe/releases/tag/v0.13.1), [release notes](docs/release/0.13.1-release-notes.md), [test results](docs/release/0.13.1-test-results.md), [Maven Central verification](docs/release/verification/central-0.13.1.md) |
| 0.13.0 (earlier) | [GitHub release v0.13.0](https://github.com/Snoworca/NaruServe/releases/tag/v0.13.0), [release notes](docs/release/0.13.0-release-notes.md), [test results](docs/release/0.13.0-test-results.md), [Maven Central verification](docs/release/verification/central-0.13.0.md) |
| 0.12.0 (earlier) | [GitHub release v0.12.0](https://github.com/Snoworca/NaruServe/releases/tag/v0.12.0), [release notes](docs/release/0.12.0-release-notes.md), [test results](docs/release/0.12.0-test-results.md), [Maven Central verification](docs/release/verification/central-0.12.0.md) |
| 0.11.0 (earlier) | [GitHub release v0.11.0](https://github.com/Snoworca/NaruServe/releases/tag/v0.11.0), [release notes](docs/release/0.11.0-release-notes.md), [test results](docs/release/0.11.0-test-results.md), [Maven Central verification](docs/release/verification/central-0.11.0.md) |
| 0.10.0 (earlier) | [release notes](docs/release/0.10.0-release-notes.md), [test results](docs/release/0.10.0-test-results.md), [Maven Central verification](docs/release/verification/central-0.10.0.md) |
| v1 and 0.9.0 (historical) | [release notes](docs/release/release-notes.md), [test results](docs/release/test-results.md) |

## Scope of v1

The following records the **initial v1 verification scope decided on 2026-10-20**, before the Android AAR module was added. Current source builds can build the AGP-based AAR as described above; that build and local staging checks do not establish API 21 device or emulator verification. The compile-classpath statements below describe the original Java-module baseline.

The Android sample build and API 21 device or emulator verification are not part of v1.
API 21 compatibility rests on compiling with `--release 8` and on the animal-sniffer `android-api-level-21` check that the build runs over every module marked for Android in the API documentation.
The Android sample build, the AGP and R8 builds, StrictMode, Logcat on a device and any API 21 device or emulator run are not part of v1 by the user decision of 2026-10-20; issue #17 is closed by that decision (2026-10-20) and has no remaining deliverable.
The third part of the API 21 basis is the D-385 rule: no module has a compile-time `android.*` reference; the build's `checkClassReferences` check fails on an `android/` class reference in `NaruServe-api` and `NaruServe-logcat`, and no module has an Android artifact on its compile classpath.

## TinyHttpd

TinyHttpd is not published by this repository. The adapter pins
`com.snoworca:tinyhttpd-core:3.2.0` and `com.snoworca:tinyhttpd-websocket:3.2.0` from Maven Central.
The adapter uses the `RequestTargetPolicy.RAW` API of TinyHttpd 3.1.1, which 3.1.0 lacks, and the response rate and per-address WebSocket limits of 3.2.0. Use both 3.2.0 artifacts.

A consumer of the NaruServe modules on Maven Central resolves TinyHttpd 3.2.0 from Maven Central with them, and a
consumer of locally published NaruServe modules configures both `mavenLocal()` and `mavenCentral()`. No TinyHttpd
source checkout is required. To build this repository using the published JARs:

```bash
./gradlew -PtinyHttpdFromMaven=true build
```

The default repository build uses a source composite at `tinyHttpdDir`. Override it with
`-PtinyHttpdDir=/path/to/TinyHttpd`. NaruServe uses TinyHttpd commit `f783542` (tag `v3.2.0`, version 3.2.0).
The adapter selects `RequestTargetPolicy.RAW` to preserve encoded paths and raw queries for framework routing.
TinyHttpd still checks HTTP syntax, Host and framing; its standalone default remains `STRICT`.
See [integration verification](docs/release/verification/tinyhttpd-3.1.1.md) for the tested boundary.
A consumer may also opt into that source build in `settings.gradle`:

```groovy
includeBuild('/path/to/TinyHttpd')
```


## License

NaruServe is under the BSD 3-Clause License ([LICENSE](LICENSE)). The licenses of the shipped dependencies are listed
in [THIRD-PARTY-LICENSES.md](THIRD-PARTY-LICENSES.md).
