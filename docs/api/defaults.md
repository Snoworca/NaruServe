# 기본값과 보안

[English](en/defaults.md) | [문서 목록](README.md)

> **버전 범위:** NaruServe 0.13.2 기준입니다. 0.13.2는 아직 릴리스되지 않았고, Maven Central의 최신 릴리스는 0.13.1입니다([설치 안내](README.md)).

NaruServe는 저사양 Android 5.0 기기에서도 안전하게 돌도록 **모든 입력에 한도를 켠 채로** 시작합니다. 무제한을 기본값으로 쓰지 않고, 어떤 설정도 무제한 값을 받지 않습니다. 모든 설정에 최대값이 있고, 범위를 벗어난 값은 설정 이름과 범위를 담은 `IllegalArgumentException`으로 거부합니다. 무제한을 막은 이유는 설정 실수 하나로 저사양 기기의 메모리와 스레드가 바닥나지 않게 하려는 것입니다. 필요하면 최대값 안에서 명시적으로 올리세요.

## 크기·개수 한도

아래 기본값은 자원 사용에 한도를 두기 위한 설계값입니다. JVM 자동 테스트로 확인했으며 저사양 Android 기기에서 검증하거나 튜닝한 값은 아닙니다. `maxHeaderSize`처럼 이름만 적은 설정은 `app.server(options -> options.maxHeaderSize(32768))`로 바꾸는 `ServerOptions` 설정입니다([RestApp](app.md#서버-설정)).

| 항목 | 기본값 | 최대값 | 넘으면 | 설정 |
|---|---:|---:|---|---|
| JSON 요청 본문 | 1 MiB | 1 GiB | `413` | `app.jsonLimit(bytes)` |
| JSON 중첩 깊이 | 64 | 255 | `400` | `new GsonJsonCodec(gson, maxDepth)` |
| JSON 구조 토큰 수 | 262144 | `jsonLimit`의 4분의 1 | `413` | 따로 없습니다. 문자열 밖의 `{`, `[`, `,`를 셉니다. `app.jsonLimit(bytes)`를 1 MiB보다 크게 하면 4바이트에 하나꼴로 함께 커집니다. |
| 폼 본문 | 1 MiB | 1 GiB | `413` | `app.formLimit(bytes)`. urlencoded 본문의 크기이자 한 요청의 multipart 텍스트 필드 내용 합계입니다. |
| 폼·쿼리 이름-값 쌍 | 1000 | 1000000 | 폼 `413`, 쿼리 `400` | `app.parameterLimit(count)`. 쿼리 문자열과 urlencoded 본문을 따로 셉니다. |
| 원시 본문(`req.bodyStream()`) | 1 MiB | 1 TiB | `413` | `app.rawBodyLimit(bytes)`. 큰 본문을 받는 라우트에서는 `req.bodyStream(maxBytes)`로 그 호출의 한도만 올리세요. |
| 업로드 파일 하나 | 32 MiB | 1 TiB | `413` | `app.multipart(c -> c.maxFileSize(...))` |
| 업로드 요청 전체 | 64 MiB | 1 TiB | `413` | `c.maxRequestSize(...)` |
| 업로드 파트 수 | 20 | 10000 | `413` | `c.maxParts(...)` |
| 업로드 메모리 임계값 | 64 KiB | 16 MiB | 디스크로 전환 | `c.memoryThreshold(...)` |
| 파트 헤더 한 줄 | 8192 B | — | `413` | 따로 없습니다(고정). |
| 파트 헤더 전체 | 16 KiB | — | `413` | 따로 없습니다(고정). 파트 하나의 헤더 줄 합계입니다. |
| `UploadFile.bytes()` | 8 MiB | — | `IllegalStateException` | 따로 없습니다(고정). 더 큰 파트는 `inputStream()`, `transferTo`, `save`로 읽습니다. |
| HTTP 헤더 전체 | 16 KiB | 1 MiB | `431` | `maxHeaderSize` |
| 헤더 한 줄 | 8190 B | — | `431` | 따로 없습니다. TinyHttpd 입력 버퍼의 `inputBufferBytes - 2`이며, 어댑터가 버퍼를 `max(8192, maxRequestLineLength + 2)`로 잡으므로 `maxRequestLineLength`를 8190보다 크게 할 때만 함께 커집니다. `maxHeaderSize`로는 바뀌지 않습니다. |
| 헤더 개수 | 100 | 10000 | `431` | `maxHeaderCount` |
| 요청 줄 길이 | 8190 B | 65534 B | `414` | `maxRequestLineLength` |
| WebSocket 메시지 | 1 MiB | 16 MiB | 연결 종료(1009) | `app.webSocket(o -> o.maxMessageSize(bytes))`. 프레임 하나와 조각난 메시지 전체에 똑같이 걸립니다. |
| WebSocket 송신 큐(연결당) | 1 MiB | 64 MiB | 연결 종료(1008) | `app.webSocket(o -> o.sendQueueSize(bytes))`. 넘친 메시지와 큐에 남은 메시지를 버리고 이유 `send queue overflow`로 닫으며, 보내기 호출은 정상으로 돌아옵니다. |
| SSE 송신 큐(연결당) | 256 KiB | 16 MiB | 스트림 종료 | `app.sse(o -> o.sendQueueSize(bytes))` |
| `shutdown` 대기 | 호출 인자(예: 10초) | — | 강제 종료 | `app.shutdown(timeout, unit)` |

업로드 임시 폴더의 기본값은 `java.io.tmpdir`(Android에서는 앱 캐시 폴더)이며 `c.tempDirectory(dir)`로 바꿉니다. 업로드 한도는 모두 1 이상이고 최대값을 넘는 값은 받지 않습니다. [파일 업로드](multipart.md#한도-설정)

요청 줄 길이는 URL만이 아니라 `GET /path?query HTTP/1.1` 한 줄 전체의 바이트 수입니다. URL 길이 대신 요청 줄을 재는 이유는 TinyHttpd가 그 줄을 한 번에 읽어 한도를 검사하기 때문입니다.

## 시간·연결 수 한도

소켓 시간 한도는 `headerTimeout`, `bodyReadTimeout`, `writeTimeout`으로, 헤더 개수는 `maxHeaderCount`로, 동시 연결은 `maxWorkers`, `maxSseStreams`, `maxConnections`, `maxUpgradedConnections`, `maxConnectionsPerAddress`로 정하며, 대기 큐 길이는 따로 설정하지 않고 이 값들에서 계산됩니다. 모두 `app.server(options -> ...)`의 `ServerOptions` 설정입니다.

| 항목 | 기본값 | 최대값 | 넘으면 | 설정 |
|---|---:|---:|---|---|
| 헤더 수신 시간 | 10초 | 1시간 | `408` | `headerTimeout(timeout, unit)` |
| 본문 읽기 timeout | 30초 | 1시간 | `408` | `bodyReadTimeout(timeout, unit)` |
| JSON·폼 본문 전체 시간 | 30초 + 8192바이트마다 1초 | — | `408` | `bodyReadTimeout`에서 계산합니다. 크기는 `Content-Length`, 없으면 바이트 한도로 셉니다. 1 MiB면 158초입니다. `req.bodyStream()`과 multipart에는 걸리지 않습니다. |
| 응답 대기 시간 | 5분 | 24시간 | `WARN` 로그와 `503` | `responseTimeout(timeout, unit)`. 핸들러가 돌아온 뒤부터 셉니다. 아직 결정되지 않은 `Deferred`를 반환한 요청은 로그만 남기고 계속 기다립니다. |
| 쓰기 timeout | 30초 | 1시간 | 연결 종료 | `writeTimeout(timeout, unit)` |
| 최소 본문 전송 속도 | 240 B/s | 104857600 B/s | `408` | `minBodyRate(bytesPerSecond)` |
| 최소 응답 전송 속도 | 240 B/s | 104857600 B/s | 연결 종료 | `minResponseRate(bytesPerSecond)`. 쓰기가 클라이언트를 기다린 시간만 세고, 그 시간이 모두 5초를 넘은 뒤부터 판정합니다. 앱이 데이터를 만드는 시간과 속도 제한으로 쉬는 시간은 세지 않습니다. |
| HTTP 작업 스레드 | 64 | 1024 | 대기 큐에서 기다림 | `maxWorkers(workers)`. 엔진 스레드 풀은 `maxWorkers + maxSseStreams`(기본 192)이고, SSE 스트림은 그중 `maxSseStreams`개까지만 쓰므로 일반 요청에는 항상 `maxWorkers`개 이상이 남습니다. 열린 SSE 스트림이 없으면 일반 요청이 풀 전체를 쓸 수 있어, `maxWorkers`는 일반 요청 스레드의 상한이 아니라 보장된 몫입니다. |
| 동시 SSE 스트림 | 128 | 1024 | `503` | `maxSseStreams(streams)` |
| 열린 연결 | 512 | 65536 | 소켓 수준 `503` | `maxConnections(connections)`. `maxWorkers + maxSseStreams` 이상이어야 하며, 작으면 `listen()`이 `IllegalStateException`을 던집니다. |
| 대기 큐 | 320 | — | 소켓 수준 `503` | 따로 없습니다. `maxConnections - maxWorkers - maxSseStreams`로 정해집니다. |
| 업그레이드 연결 | 128 | 65536 | `503` | `maxUpgradedConnections(connections)` (WebSocket 연결 수) |
| 주소 하나의 연결 | 64 | 65536 | 소켓 수준 `503` | `maxConnectionsPerAddress(connections)` |

`maxConnectionsPerAddress`의 기본값 64는 기본 작업 스레드 192개보다 작아서, 주소 하나가 연결을 한도까지 열어 두어도 다른 주소의 요청을 처리할 스레드가 남습니다. 한도는 사용자가 아니라 소켓의 상대 주소로 셉니다. 리버스 프록시나 NAT 뒤의 클라이언트는 모두 한 주소로 보이고 `trustProxy` 계열 설정도 이 계산을 바꾸지 않으므로, 그런 앱은 `app.server(options -> options.maxConnectionsPerAddress(512))`처럼 값을 올리고 클라이언트별 제한은 프록시에서 거세요. 주소 하나가 열 수 있는 WebSocket 연결도 같은 값까지입니다. 여러 주소에서 나누어 연 연결은 이 한도로 막지 못하고 `maxConnections`만 적용됩니다.

시간 설정의 최소값은 1 ms, 나머지 설정의 최소값은 1입니다.

TLS 포트는 소켓 수준 `503`을 보내지 않고 연결을 닫습니다([전송 수준 거부](#전송-수준-거부)).

WebSocket 시간 한도는 `ServerOptions`가 아니라 `app.webSocket(o -> ...)`로, SSE heartbeat는 `app.sse(o -> ...)`로 정합니다([WebSocket](websocket.md#설정), [SSE](sse.md#설정)).

| 항목 | 기본값 | 최대값 | 넘으면 | 설정 |
|---|---:|---:|---|---|
| WebSocket Ping 주기 | 30초 | 1시간 | 한 주기 동안 받은 프레임이 없으면 Ping을 보내고, 다음 주기에도 없으면 연결 종료(1001) | `pingInterval(time, unit)`. 최소 1초 |
| WebSocket idle timeout | 5분 | 24시간 | 연결 종료(1001) | `idleTimeout(time, unit)`. 최소 1초. 텍스트·바이너리 메시지만 셉니다. |
| SSE heartbeat 주기 | 15초 | 1시간 | 한 주기 동안 쓴 것이 없으면 `: ping` 주석을 보냄 | `heartbeatInterval(time, unit)`. 최소 1초 |

Pong timeout은 Ping 주기와 같습니다. TinyHttpd의 `WebSocketListener`에 Pong 콜백이 없어 별도 Pong timeout은 지원하지 않습니다. WebSocket handshake는 `headerTimeout`과 `bodyReadTimeout`으로만 제한되고 전용 upgrade 기한은 지원하지 않습니다.

### 스레드 수와 stack

기본 한도에서 앱 하나가 띄울 수 있는 스레드 수입니다. 어느 설정도 무제한이 아니므로 스레드 수도 위 한도에서 정해집니다.

| 항목 | 기본값 | 최대값 | 넘으면 | 설정 |
|---|---:|---:|---|---|
| 앱 하나의 스레드 합계 | 452 | — | — | 따로 없습니다. 엔진 스레드 풀 `maxWorkers + maxSseStreams`(192) + 업그레이드 연결 읽기 스레드 `maxUpgradedConnections`(128) + WebSocket 송신 스레드 `maxUpgradedConnections`(128) + WebSocket idle 스케줄러 1 + TinyHttpd acceptor·watchdog 2 + `naruserve-keeper` 1입니다. 설계에서 정한 451에 `listen()`부터 `shutdown`까지 도는 daemon이 아닌 `naruserve-keeper` 하나를 더한 값입니다. |
| 요청 경로 스레드 stack | 256 KiB | — | — | 따로 없습니다. 위 스레드 중 acceptor·watchdog·keeper를 뺀 요청 경로의 449개(엔진 풀 192, 업그레이드 연결 읽기 128, WebSocket 송신 128, idle 스케줄러 1)가 스레드마다 256 KiB stack을 요청하므로, API 21 기기에서 모두 띄우면 112.25 MiB입니다. |

## 저사양 Android 튜닝(수동 후속 작업)

위 기본값은 JVM 부하 테스트(WebSocket 60개와 SSE 60개를 함께 연 T26)로 확인한 값입니다. 저사양 Android 5.0 기기에 맞춘 `maxSseStreams`, `maxUpgradedConnections`, WebSocket과 SSE의 `sendQueueSize` 조정은 v1 이후 항목입니다. Android 기기 검증이 v1 범위 밖이므로 이 조정은 v1 릴리스의 수동 후속 작업이 아니며, 위 기본값은 자동 테스트가 JVM에서 확인한 값이며 기기에 맞춘 값이 아닙니다. 메모리가 작은 기기에서는 이 값들을 직접 낮춰 보세요.

## 공통 HTTP 기본값 (0.13.2)

- 문자열 라우트는 대소문자를 구분하지 않고 끝의 슬래시 하나를 허용합니다. 반복 구분자는 그대로 구분합니다. Java `Pattern`은 Java 정규식 규칙을 유지합니다. [라우팅](routing.md)을 참고하세요.
- 라우트·미들웨어·정적 서비스·오류 계층은 등록 위치에서 실행됩니다. 맞는 메서드·경로가 없으면 전역 `405`가 아니라 `404`입니다. 실제 정적 리소스와 별도 WS 네임스페이스의 메서드 응답은 유지됩니다.
- `HEAD`는 스택 순서대로 각 Route 안에서 `GET`에 대체 매칭됩니다. 일반 `OPTIONS`는 맞는 라우트의 메서드를 모아 `GET`의 `HEAD`를 포함하고 중복 제거·정렬한 뒤 `Allow`와 평문 `200`을 보냅니다. 뒤의 미들웨어가 대신 응답할 수도 있습니다. `OPTIONS *`는 별도 사례입니다. 코어·내장 어댑터는 `204`로 답할 수 있고 Servlet 매핑은 그 전에 JSON `404`로 거부합니다.
- 응답을 끝내거나 다음 단계로 넘기지 않고 반환한 콜백은 요청을 대기시킵니다. 미완료 `Deferred`는 응답 종료 뒤에도 요청 입력을 보존합니다. 정상 완료는 작업 임대를 기다리고, 비정상 종료·시간 초과·강제 종료는 임대를 해제하며 입력을 다시 열지 않습니다. [앱](app.md)과 [Servlet](servlet.md)을 참고하세요.

## 기본 보안 정책

| 항목 | 기본 | 바꾸려면 |
|---|---|---|
| 바인딩 주소 | `127.0.0.1`(IPv4 루프백). `RestApp.start(...)`도 같은 `127.0.0.1`에 바인딩합니다. | `app.server(options -> ...)`의 `bindAddress("0.0.0.0")`. 루프백이 아닌 주소면 `listen()`이 인증 여부와 상관없이 항상 보안 경고 로그를 남기며, 인증은 앱이 미들웨어로 직접 붙여야 합니다. 프레임워크는 앱에 인증이 있는지 알 수 없어 경고를 끄지 않습니다. |
| 정적 폴더 목록 | 꺼짐 | `options.directoryListing(true)` |
| 정적 폴더 index 파일 | `index.html` | `options.index(name)` |
| SPA fallback | 꺼짐 | `options.spaFallback(true)`. 켜도 `/api/`, `/ws/` 아래에는 동작하지 않습니다. |
| 숨김 파일(`.env`, `.git`) | 차단 | — |
| 심볼릭 링크 | 차단 | `options.allowSymlinks(true)`로 허용합니다. 허용해도 링크의 실제 대상이 마운트 루트 밖이면 `404`입니다. |
| `Cache-Control` | 붙이지 않음 | `app.defaultCache(policy)`로 정하면 `Cache-Control`이 없는 응답에 붙습니다. `res.cache`, `res.header`, `options.cache`가 정한 값은 그대로 둡니다. `res.relay`로 쓴 응답에는 `defaultCache` 정책을 붙이지 않습니다. |
| `X-Content-Type-Options` | 파일 응답·공통 finalhandler HTML·공통 자동 OPTIONS에 `nosniff` | 일반 `send`·JSON 응답에는 자동으로 추가하지 않음 |
| 공통 HTTP 기본 오류 | 상태의 설명 문구만 담은 HTML(예: `Internal Server Error`) | 개발할 때만 `app.errorDetails(true)`로 예외 클래스·메시지·스택을 보입니다. 다른 본문은 오류 핸들러에서 직접 보내세요 |
| 접근 로그의 민감 값 | 기록하지 않음 | 바꾸지 않는 것을 권장 |
| 프록시 헤더(`X-Forwarded-*`) | 믿지 않음 | `app.trustProxy(true)`. 첫 `X-Forwarded-For` 헤더의 맨 왼쪽 값과 첫 `X-Forwarded-Proto` 값을 `req.remoteAddress()`와 `req.isSecure()`에 씁니다. 값은 검증하지 않고 그대로 쓰므로 그 헤더를 덮어쓰는 리버스 프록시 뒤에서만 켜세요. `Forwarded` 헤더는 읽지 않습니다. |
| `Host` 헤더 | 바인딩 주소, `localhost`, IP 리터럴만 받음 | `app.server(options -> options.allowedHosts("myphone.local"))`. 목록에 없는 `Host`는 `421`과 표준 오류 본문으로 거부합니다(DNS rebinding 방어). |
| `TRACE`, `CONNECT` 메서드 | 공통 HTTP는 `app.method(...)`로 명시 등록 가능. 전송 계층의 제한은 별도 | `routerPolicy`의 확장 메서드 가드는 유지되는 엄격/WS 프로필에 적용되며 공통 메서드 등록을 차단하지 않습니다 |
| JSON 다형성 자동 바인딩 | 끔 | — |

## HTTP 프로토콜 방어

- `Content-Length`와 `Transfer-Encoding`이 충돌하는 요청(HTTP Request Smuggling)을 거부합니다.
- 헤더·응답 분할(CR/LF 삽입)을 막습니다. `res.header`, `res.addCookie`, `res.download`의 파일 이름도 검사합니다.
- 헤더나 본문을 아주 천천히 보내는 공격(slowloris)을 timeout으로 끊습니다.

### 전송 수준 거부

TinyHttpd가 요청을 해석하기 전에 거부하는 `400`(요청 형식), `408`(헤더 시간 초과), `414`(요청 줄), `417`(`Expect`), `431`(헤더), `501`(`Transfer-Encoding`), `505`(HTTP 버전)와 소켓 용량 `503`은 짧은 평문입니다. 아직 앱 `Request`가 없어 `onError`·공통 HTML·표준 오류 JSON·접근 로그를 거치지 않습니다. TLS 포트에서는 연결 한도를 넘은 연결을 이 평문 `503` 없이 닫습니다.

0.13.2 TinyHttpd 어댑터는 TinyHttpd 3.2.0의 RAW request-target 정책을 사용합니다. 공통 HTTP는 원본 경로를 매칭한 뒤 참여한 캡처만 엄격 UTF-8로 한 번 디코딩합니다. 인코딩된 `/`·NUL·`.`/`..`를 코어가 전역 거부하지는 않습니다. 잘못된 캡처는 오류 경로의 `400`이고, 정적 파일 및 WebSocket의 엄격 경로 검사·전송 형식/Host/framing 검사는 유지됩니다. 컨테이너 고유 제한은 [Servlet 경로 표](servlet.md#경로-처리)를 참고하세요.

본문 읽기의 복구 가능한 `400`·`408`·`413`은 출력이 가능한 동안 선언된 HTTP 오류로 응답할 수 있습니다. 처리하지 않은 공통 HTTP 오류는 아래 HTML을 사용하며, 오류를 매핑했다는 이유만으로 먼저 연결을 중단하지 않습니다. 실제 I/O 단절·비동기 수명 시간 초과·오류 응답 쓰기 실패는 중단을 알립니다. `Host` 허용 목록의 `421` 같은 어댑터 생성 오류는 기존 설정된 표준 JSON 렌더러를 유지합니다.

### 기본 오류 본문과 노출 정보

공통 HTTP의 최종 처리는 `text/html; charset=utf-8`, `Content-Security-Policy: default-src 'none'`, `X-Content-Type-Options: nosniff`와 정확한 바이트 `Content-Length`를 보냅니다. 라우트 미일치는 쿼리를 제외한 원본 경로를 사용한 `Cannot METHOD /path`이고, 처리하지 않은 예외는 상태의 설명 문구(`Internal Server Error`, `Not Found` 등, 문구가 없는 상태는 `Error`)입니다. 예외의 클래스·메시지·스택·파일 경로는 클라이언트에 보내지 않습니다.

`500`으로 답한 예외와, 핸들러에서 나와 연결을 끊은 `java.lang.Error`는 스택과 함께 앱 로거에 `ERROR`로 남습니다. `500`이 아닌 `HttpException`은 로그에 남지 않으므로, 메시지를 클라이언트에 알리거나 기록하려면 `app.onError`에서 처리하세요.

개발할 때는 `app.errorDetails(true)`로 예외를 페이지에 표시할 수 있습니다.

```java
app.errorDetails(true);   // development only: every client sees stack traces
```

Kotlin:

```kotlin
app.errorDetails(true)   // development only: every client sees stack traces
```

이때 본문은 Java `Throwable.printStackTrace`의 클래스·메시지·스택을 HTML 이스케이프한 것이고, `listen`이 경고 한 줄을 남깁니다. `listen` 뒤에 부르면 `IllegalStateException`입니다. 다만 프록시의 `ProxyException`은 원인(`Caused by`)과 `Suppressed`를 클래스 이름으로만 보여 주고 메시지는 싣지 않습니다. 원인 메시지에 대상 주소가 들어 있을 수 있기 때문이며, 원인은 `getCause()`와 로그(`printStackTrace`)에 그대로 남습니다. Java 버전·어댑터에 따라 프레임은 달라집니다.

Express는 `NODE_ENV`가 `production`이 아니면 스택을 보여 줍니다. NaruServe에는 그런 환경 값이 없어, 설정을 잊어도 내부 정보가 나가지 않도록 항상 production과 같게 시작합니다. 0.13.0까지는 스택이 기본으로 보였습니다.

표준 JSON은 명시적인 오류 렌더러·`StandardErrors` 도우미, 어댑터의 요청 전 거부 및 유지되는 WS/정적 확장 경계에 남습니다. 공통 HTTP 기본 오류 전체를 JSON으로 가정하지 마세요. 응답 커밋 뒤의 오류는 두 번째 HTTP 응답을 만들지 않습니다.

## 앱이 할 일

프레임워크가 대신하지 않는 것입니다.

- **인증과 권한**: 내장 [auth 모듈](auth.md)(`app.use(auth)`: 로그인·토큰·역할·그룹)을 쓰거나 [미들웨어](middleware.md)로 직접 구현하세요.
- **CSRF**: 쿠키로 인증하는 API라면 미들웨어로 막으세요.
- **WebSocket 인증**: 미들웨어로 구현하세요. 프레임워크는 Upgrade 전에 `Origin`을 검사하며, 기본값은 `Origin`이 없거나 같은 출처인 요청만 허용하고 나머지는 `403`으로 거부합니다. 다른 출처는 `app.webSocket(o -> o.allowedOrigins("https://app.example.com"))`로 허용하며, `allowedOrigins("*")`는 모든 `Origin`을 허용합니다. `Origin` 검사는 인증을 대신하지 않습니다. [WebSocket](websocket.md#인증과-origin)
- **업로드 파일 이름·내용 검증**: [파일 업로드](multipart.md#보안)
- **TLS**: TinyHttpd 어댑터(`NaruServe-tinyhttpd`)는 기본으로 평문 HTTP로 서비스하고, `new TinyHttpdAdapter(tls)`로 만들면 HTTPS, WSS, TLS 위의 SSE를 제공합니다([TLS로 서비스하기](app.md#tls로-서비스하기)). 그 대신 TLS를 끝내는 리버스 프록시 뒤에 두고 `app.trustProxyHops(1)`(프록시 한 대) 또는 `app.trustProxyCidrs(...)`를 켜도 됩니다. 인터넷에 노출하는 평문 서버는 안전하지 않으므로 둘 중 하나를 쓰세요. `app.trustProxy(true)`는 클라이언트가 보낸 `X-Forwarded-For`의 맨 왼쪽 값을 믿으므로 auth를 쓰면 PROD 시작 점검이 거부합니다. Android 기기에서의 TLS는 따로 시험하지 않았습니다.
- **서비스의 스레드 안전성**: [수명주기와 서비스](lifecycle.md#저장소-범위)
