# NaruServe API 문서

한국어 | [English](en/README.md)

NaruServe는 Express.js처럼 쓰는 Java 8 / Kotlin용 경량 HTTP 서버 라이브러리입니다.
Android 5.0(API 21)부터 최신 Android, 그리고 일반 JVM에서 같은 API로 동작합니다.

> **문서 상태:** 0.14.0 공통 HTTP 프로파일과 기존 확장 API를 설명합니다. 설치 좌표, Maven Central의 최신 릴리스, 아직 릴리스되지 않은 변경을 쓰는 소스 빌드는 [설치 안내](../../README.ko.md#설치)를 따르세요. 라우팅·오류·비동기 계약과 Java Pattern 경계는 [Express에서 오신 분께](express-migration.md)를 참고하세요.

Express를 써 봤다면 [Express에서 오신 분께](express-migration.md)부터 읽으세요.

## 읽는 순서

이 문서는 라이브러리를 사용하는 Java/Kotlin 개발자를 위한 가이드입니다. NaruServe에서 직접 경로를 등록하므로 고정된 REST 엔드포인트 목록은 없습니다.

1. [설치와 프로젝트 구조](../../README.ko.md)를 확인하고 아래 최소 서버를 실행합니다.
2. [RestApp](app.md)과 [라우팅](routing.md)에서 앱 조립과 경로 등록을 익힙니다.
3. [Request](request.md), [Response](response.md), [미들웨어](middleware.md)에서 입력 검증, 응답, 오류 처리를 확인합니다.
4. 필요에 따라 JSON, 업로드, 정적 파일, WebSocket, SSE, Kotlin, Servlet 가이드를 선택합니다.

가이드의 `app`, `req`, `res`를 사용하는 코드는 기존 앱이나 핸들러 내부에 넣는 예제입니다. 인터페이스 선언은 API 설명용 발췌입니다. import와 실행 진입점을 갖춘 전체 앱은 아래 예제 링크를 사용하세요.

## 5분 시작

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

위 코드는 import와 실행 진입점을 포함한 최소 서버입니다. `curl http://127.0.0.1:3000/hello`로 확인하세요. `RestApp.start`는 `127.0.0.1`에서만 받고(이 기기 전용) 시작 로그를 한 줄 남기며 Ctrl+C로 종료합니다. 다른 기기에 열려면 람다 안에서 `app.server(o -> o.bindAddress("0.0.0.0"))`를 호출하세요. 자세한 차이는 [start](app.md#start)에 있고, `RestApp.create()`와 `app.listen(...)`을 따로 쓰는 방법도 그대로 있습니다.

DTO 검증, 스레드 안전한 사용자 서비스, 업로드, 스트림 응답까지 포함한 [Java 예제](../../examples/java)와 [Kotlin 예제](../../examples/kotlin)는 [실행 안내](../../examples/README.ko.md)를 따라 실행할 수 있습니다. 예제는 이 소스 체크아웃을 Gradle composite build로 사용합니다. 별도 소비자 프로젝트는 [한국어 README](../../README.ko.md#설치)의 Maven Central 좌표를 사용합니다. 소스 체크아웃을 로컬에 게시하는 방법은 아직 릴리스되지 않은 변경을 써 볼 때만 필요합니다.

## 문서 목록

| 문서 | Express에서 해당하는 것 | 내용 |
|---|---|---|
| [Express에서 오신 분께](express-migration.md) | — | Express ↔ NaruServe 대응표, 꼭 알아야 할 차이 |
| [RestApp](app.md) | `express()`, `app` | 앱 생성, 라우트 등록, 설정, `listen`, 종료 |
| [라우팅](routing.md) | `app.METHOD`, `app.route`, `express.Router` | 문자열·Java Pattern 경로, `Route`·`Router`, 마운트·매개변수 콜백, 메서드·HEAD·OPTIONS |
| [Request](request.md) | `req` | 경로 뷰, 문자열·목록 매개변수, query, 헤더, 본문, 속성, 서비스 조회 |
| [Response](response.md) | `res` | 상태, JSON, 텍스트, 파일, 스트림, 캐시 |
| [미들웨어와 오류 처리](middleware.md) | `app.use`, `next`, 오류 미들웨어 | 등록 순서, 지연 `Next`·`Deferred`, route/router 건너뛰기, HTML 최종 오류·명시적 JSON |
| [JSON](json.md) | `express.json()` | `JsonCodec`, `TypeRef`, Gson 설정, 교체 |
| [파일 업로드](multipart.md) | `multer` | `app.multipart`, `req.file`, `UploadFile` |
| [정적 파일·캐시](static.md) | `express.static`, `res.sendFile` | `app.staticFiles`, MIME, `CachePolicy`, Range |
| [Cookie](cookie.md) | `res.cookie`, `cookie-parser` | `Cookie`, `SameSite` |
| [WebSocket](websocket.md) | `express-ws`, `ws` | `app.ws`, `WebSocketSession` |
| [SSE](sse.md) | 직접 `res.write` | `res.sse()`, `SseClient`, `SseEvent` |
| [수명주기와 서비스](lifecycle.md) | `app.locals` | 요청 자원 보존·취소, `onStart`/`onStop`, `ApplicationContext`, `ServiceRegistry` |
| [로깅](logging.md) | `morgan` | `app.accessLog`, `Logger` |
| [기본값과 보안](defaults.md) | — | 크기·시간 한도 기본값, 기본 보안 정책 |
| [인증 모듈](auth.md) | `passport`, `express-jwt` | 0.11.0: `app.use(auth)` 한 줄로 내장 `/auth/login`·refresh·logout·계정·관리 엔드포인트, 가드(`auth.require`), 그룹과 역할, API 키. 저장은 `UserStore` 등 인터페이스(SPI)와 메모리·파일 기본 저장소 |
| [Kotlin](kotlin.md) | — | Kotlin에서 쓰는 법, null 처리, JSON 주의 |
| [Servlet 모듈](servlet.md) | — | `NaruServe-servlet`으로 WAS 위에서 실행 |
| [리버스 프록시](proxy.md) | `http-proxy-middleware` | 0.12.0의 `NaruServe-proxy`: `Proxy.to(url)`로 요청을 백엔드 서버에 넘기는 미들웨어, 옵션, `ProxyException` |

## 모듈

배포하는 아티팩트는 다섯 개이고 Maven group은 `com.snoworca.naruserve`, 버전은 `0.14.0`입니다. 프로젝트에 맞는 하나만 넣으면 됩니다. 0.13.2 이하에서 올린다면 [0.13.2 이하에서 올리기](#0132-이하에서-올리기)를 먼저 보세요.

| 모듈 | 좌표 | 내용 | Android |
|---|---|---|---|
| `NaruServe` | `com.snoworca.naruserve:naruserve` | 공개 API, TinyHttpd 엔진, Gson 코덱, 콘솔·Logcat·파일 로거, 리버스 프록시. `RestApp.create()`로 바로 시작합니다. 일반 JDK와 Android 어디서나 씁니다 | 지원(API 21+) |
| `NaruServe-kotlin` | `com.snoworca.naruserve:naruserve-kotlin` | `NaruServe` + `reified` 등 Kotlin 전용 확장. `kotlin-stdlib`는 이 모듈만 씁니다 | 지원(API 21+) |
| `NaruServe-android` | `com.snoworca.naruserve:naruserve-android` | `NaruServe` + `android.permission.INTERNET` 권한을 담은 Android 라이브러리(AAR) | 전용(API 21+) |
| `NaruServe-slf4j` | `com.snoworca.naruserve:naruserve-slf4j` | `NaruServe` + SLF4J `Logger` 어댑터(`org.slf4j:slf4j-api:1.7.36`) | 미지원(JVM 전용) |
| `NaruServe-servlet` | `com.snoworca.naruserve:naruserve-servlet` | `NaruServe` + Servlet 3.1+ 컨테이너 위에서 앱을 실행하는 어댑터 | 미지원(JVM 전용) |

`naruserve` 하나에 아래 여섯 소스 모듈과 기본 조립 모듈의 클래스가 모두 들어 있습니다. 소스에서는 모듈이 나뉘어 있어 각자의 의존성만으로 컴파일하고 검사합니다.

| 소스 모듈 | 패키지 | 내용 |
|---|---|---|
| `NaruServe-api` | `com.snoworca.naruserve`, `.routing`, `.spi`, `.utils` | 공개 API(`RestApp`, `Request`, `Response`, `Logger` …), auth 모듈 `utils.auth`, SPI(`HttpAdapter`, `JsonCodec`) |
| `NaruServe-gson` | `com.snoworca.naruserve.gson` | `GsonJsonCodec`(`com.google.code.gson:gson:2.14.0`) |
| `NaruServe-tinyhttpd` | `com.snoworca.naruserve.tinyhttpd` | TinyHttpd `HttpAdapter`인 `TinyHttpdAdapter` |
| `NaruServe-logcat` | `com.snoworca.naruserve.logcat` | Logcat `Logger`(Android SDK 없이 빌드, 리플렉션으로 `android.util.Log` 호출) |
| `NaruServe-filelog` | `com.snoworca.naruserve.filelog` | 파일 로테이션 `Logger` |
| `NaruServe-proxy` | `com.snoworca.naruserve.proxy` | 리버스 프록시 미들웨어 `Proxy.to(url)`([리버스 프록시](proxy.md)). `NaruServe-api`에만 의존합니다. 0.12.0에서 새로 생겼고 0.11.0에는 없습니다 |

"지원(API 21+)" 모듈은 빌드 때 animal-sniffer `android-api-level-21` 검사를 받습니다.
`NaruServe-android`는 Android Gradle Plugin으로 만드는 AAR이라 Android SDK가 있을 때만 빌드됩니다(`local.properties`의 `sdk.dir`, `ANDROID_HOME`, `ANDROID_SDK_ROOT` 순서로 찾습니다). SDK가 없으면 경고만 내고 나머지 소스 모듈 열 개를 빌드합니다. 이 모듈에는 자체 코드가 없고 `minSdk`는 21입니다.
기본 HTTP 엔진 빌드는 TinyHttpd 체크아웃을 사용하며, 커밋 `f783542`(TinyHttpd 3.2.0, 태그 `v3.2.0`: RAW 요청 대상 정책)에서 검증했습니다. 체크아웃 HEAD가 다르면 경고를 내고, 릴리스 빌드(`-Prelease`)는 실패합니다. `-PtinyHttpdFromMaven=true`를 지정하면 체크아웃 없이 Maven Central의 3.2.0 JAR로 빌드합니다. 어댑터는 `RequestTargetPolicy.RAW`로 인코딩된 경로와 원본 쿼리를 보존합니다. HTTP 구문·Host·프레이밍 검사와 WebSocket 경로 검사는 유지됩니다.

`RestApp.create()`는 `NaruServe` 모듈이 기본 HTTP 엔진(TinyHttpd)과 Gson을 자동으로 조립합니다.
엔진과 JSON 구현을 직접 고르려면 `RestApp.builder()`에 `httpAdapter`, `jsonCodec`(필수)과 `logger`(선택)를 넘기고 `build()`합니다([RestApp](app.md#앱-만들기) 참고).

`NaruServe` 하나로 `GsonJsonCodec`과 Gson, `TinyHttpdAdapter`와 엔진의 `TlsConfig`도 컴파일 시점에 함께 들어옵니다. 로그는 JVM에서 콘솔 로거로, Android에서 Logcat 로거로 남깁니다.
`NaruServe-kotlin`은 `NaruServe`를 포함합니다. Kotlin 프로젝트는 이 모듈 하나만 넣으면 됩니다.
Android 앱은 `NaruServe-android`를 넣습니다. `NaruServe`에 `android.permission.INTERNET` 권한이 더해집니다. 권한을 앱 매니페스트에 직접 적는다면 `NaruServe`만 넣어도 됩니다.

```groovy
// 일반 JDK(Java 8+): RestApp.create()로 바로 시작합니다.
implementation 'com.snoworca.naruserve:naruserve:0.14.0'

// Kotlin: NaruServe와 reified 확장
implementation 'com.snoworca.naruserve:naruserve-kotlin:0.14.0'

// Android 앱: NaruServe와 INTERNET 권한
implementation 'com.snoworca.naruserve:naruserve-android:0.14.0'
```

Android 앱 모듈의 `build.gradle`에는 아래 설정도 넣습니다. TinyHttpd 3.2.0의 core와 websocket JAR에 같은 경로, 같은 내용의 라이선스 고지가 들어 있어, 이 설정이 없으면 앱 빌드의 리소스 병합(`mergeDebugJavaResource`)이 중복 파일로 실패합니다. 두 사본의 내용이 같으므로 하나만 남겨도 고지는 그대로 APK에 들어갑니다.

```groovy
android {
    packaging {
        resources {
            pickFirsts += ['META-INF/LICENSE-tinyhttpd.txt', 'META-INF/LICENSE-nanohttpd.txt', 'META-INF/NOTICE-tinyhttpd.txt']
        }
    }
}
```

## 0.13.2 이하에서 올리기

0.13.2까지 따로 배포하던 여섯 아티팩트가 0.14.0에서 `naruserve` 하나로 합쳐졌습니다. 패키지와 클래스 이름은 그대로라 코드는 고치지 않습니다. 의존성 선언만 아래처럼 바꾸고, 같은 줄이 여러 번 생기면 하나만 남기세요.

| 0.13.2까지 | 0.14.0부터 |
|---|---|
| `com.snoworca.naruserve:naruserve-api` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-gson` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-tinyhttpd` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-logcat` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-filelog` | `com.snoworca.naruserve:naruserve` |
| `com.snoworca.naruserve:naruserve-proxy` | `com.snoworca.naruserve:naruserve` |

- `naruserve`, `naruserve-kotlin`, `naruserve-android`, `naruserve-slf4j`, `naruserve-servlet`은 좌표가 그대로이고 버전만 바꿉니다.
- **옛 좌표는 0.13.2가 마지막입니다.** 0.14.0부터는 옛 좌표로 아무것도 게시하지 않아 업데이트 도구도 새 버전을 찾지 못합니다. 직접 바꾸세요.
- **Gradle**: 옛 좌표가 `naruserve` 0.14.0과 함께 남아 있으면 `Could not find`와 그 좌표의 0.14.0을 대며 빌드가 멈춥니다. 선언을 바꾸고, 다른 라이브러리가 가져오면 `exclude group: 'com.snoworca.naruserve', module: 'naruserve-gson'`처럼 빼세요.
- **Maven**: 이런 오류가 나지 않고 옛 버전이 `naruserve`와 함께 남습니다. `pom.xml`에서 옛 여섯 의존성을 지우고, 다른 라이브러리가 가져오면 `exclusions`로 빼세요. 남겨 두면 같은 클래스가 두 JAR에 들어 있게 됩니다.
- **Android에서 `naruserve`만 쓰던 앱**: Logcat 로거가 함께 들어 있으므로 `RestApp.create()`가 콘솔 대신 Logcat에 씁니다. 다른 로거는 `app.logger(...)`로 정합니다.
- **`naruserve-servlet`과 `naruserve-slf4j`**: 이제 `naruserve`를 가져오므로 Gson과 TinyHttpd도 클래스패스에 들어옵니다. 서블릿 앱은 JSON 코덱을 따로 넣지 않아도 됩니다.

## 지원 환경

- Java 8 이상 JVM
- Android 5.0(API 21) 이상
- Kotlin(Java 람다를 그대로 씁니다. 별도 DSL이 필요 없습니다.)

## 실행 계약과 문제 해결

- 서버 옵션·서비스·WebSocket 라우트는 `listen` 이전에 설정합니다. 일반 HTTP 라우트는 실행 중에도 등록 순서대로 추가할 수 있습니다. 핸들러가 동시에 실행되므로 공유 가변 상태를 보호하세요.
- 저장한 `Next`는 콜백 반환 후에도 재개할 수 있습니다. 반복 호출도 같은 커서를 진행하므로 재시도 API로 쓰지 마세요. 지연 작업이 반환하는 `Deferred`의 resolve는 다음 라우트 실행이나 응답 종료를 대신하지 않습니다. [미들웨어](middleware.md)와 [요청 소유권](lifecycle.md)을 참고하세요.
- `res.stream`에 넘긴 스트림은 프레임워크가 전송 후 닫습니다. 업로드 임시 파일은 요청이 끝나기 전에 저장하세요.
- `RestApp.create()`가 `AppFactory provider`를 찾지 못하면 JAR을 하나로 합치거나 줄이는 과정에서 `META-INF/services` 파일이 빠졌는지 확인하세요. [명시적 builder](app.md#앱-만들기)는 이 파일 없이 동작합니다.
- 소스 빌드는 JDK 17과 Gradle 8.14.3 wrapper를 사용합니다. 실행 대상 Java 8과 빌드 JDK를 구분하세요. 설치·엔진 해석·Android 리소스 병합 문제는 [README 문제 해결](../../README.ko.md#문제-해결)을 참고하세요.
