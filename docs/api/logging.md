# 로깅

[English](en/logging.md) | [문서 목록](README.md)

로그는 두 종류입니다.

| 종류 | 내용 | Express |
|---|---|---|
| 접근 로그 `AccessLog` | 요청마다 메서드, 경로, 상태, 걸린 시간, 바이트, requestId | `morgan` |
| 앱 로그 `Logger` | 앱과 프레임워크 이벤트 | `console.log` |

## 접근 로그

```java
app.accessLog(options -> {
    options.enabled(true);
    options.level(LogLevel.INFO);
    options.includeRequestId(true);
    options.includeDuration(true);
    options.includeBytes(true);
    options.exclude("/health");
    options.exclude("/favicon.ico");
});
```

| 옵션 | 설명 |
|---|---|
| `enabled(boolean)` | 켜기/끄기 |
| `level(LogLevel)` | 기록할 레벨 |
| `includeRequestId(boolean)` | requestId 포함 |
| `includeDuration(boolean)` | 처리 시간 포함 |
| `includeBytes(boolean)` | 주고받은 바이트 포함 |
| `exclude(path)` | 이 경로는 기록하지 않음 |

기본값: `enabled(true)`, `level(LogLevel.INFO)`, `includeRequestId(true)`, `includeDuration(true)`, `includeBytes(true)`, 제외 경로 없음. 기본을 모두 켠 이유는 저사양 기기에서도 문제를 추적할 정보가 처음부터 남게 하려는 것입니다.
`accessLog(...)`는 여러 번 불러도 앱의 옵션 하나에 순서대로 쌓이고, `listen()` 때 그 값으로 고정됩니다. `exclude(path)`는 쿼리를 뺀 원본 경로(`req.rawPath()`)와 대소문자까지 정확히 같을 때만 제외합니다.

### 한 줄 형식

요청 하나에 한 줄을 씁니다: `<method> <path> <status>[ aborted][ <n>ms][ in=<i> out=<o>][ rid=<id>]`. 대괄호 부분은 해당 옵션이 켜져 있을 때만 붙고(`aborted`는 응답이 중단됐을 때), 순서를 고정한 이유는 `grep`·`awk`로 바로 자르기 위해서입니다.

```text
GET /api/users/42 200 3ms in=0 out=27 rid=000000005f2c9a1e
POST /upload 413 aborted 12ms in=1048576 out=0 rid=000000005f2c9a1f
```

- `<path>`는 쿼리 문자열을 뺀 원본 경로입니다.
- `in`/`out`은 실제로 읽고 쓴 본문 바이트입니다(헤더 제외).
- `rid`는 요청 ID이며 표준 JSON 오류 envelope를 명시적으로 사용하는 경우 그 본문의 `requestId`와 같습니다. 기본 공통 HTTP HTML 오류에는 `requestId` 필드가 없으므로 접근·앱 로그로 연결하세요.

### 언제 기록하나

| 대상 | 기록 시점 |
|---|---|
| 일반 HTTP 요청 | 응답이 끝나거나 중단될 때 |
| WebSocket | Upgrade(`101`)할 때 한 줄, 연결이 끝날 때 close 코드·연결 시간을 한 줄 |
| SSE | 연결이 끝나거나 오류로 끊길 때 한 줄(시작부터 종료까지의 정보 포함). 시작할 때는 쓰지 않습니다 |

WebSocket은 `101`을 보낸 뒤 첫 프레임을 읽기 전에 요청과 같은 형식의 handshake 줄(`GET /ws 101 2ms in=0 out=0 rid=000000005f2c9a20`)을 쓰고, 연결이 끝나면 `WS <path> <closeCode>[ <n>ms][ rid=<id>]` 형식의 close 줄을 한 번 씁니다. close 줄은 HTTP 메서드 대신 `WS`로 시작해 요청 줄과 구분되고, `rid`는 handshake 줄과 같으며, 시간은 연결이 열린 뒤부터 닫힐 때까지입니다. close 코드는 `ws.close()`면 `1000`, 종료 때 `1001`, 송신 큐가 넘치면 `1008`, 클라이언트가 닫으면 그 코드, close 프레임 없이 끊기면 `1006`입니다. `101` 전에 거부된 Upgrade(`403`, `426`, `503`)는 그 상태의 일반 줄만 남습니다.

SSE는 스트림이 끝날 때 요청 줄 뒤에 ` sse start=<epochMillis> cause=<client|app|overflow|shutdown|error>`를 붙인 한 줄을 씁니다(`GET /events 200 30512ms in=0 out=812 rid=000000005f2c9a21 sse start=1760918400000 cause=client`). 시간은 스트림 전체, `out`은 스트림에 쓴 바이트, `start`는 시작 시각(epoch 밀리초)이고, `cause`는 처음 기록된 종료 이유입니다: `close()`면 `app`, 송신 큐가 넘치면 `overflow`, 종료면 `shutdown`, 클라이언트가 끊으면(쓰기 실패) `client`, 그 밖의 오류면 `error`. `HEAD` 요청은 `sse` 부분이 없는 일반 줄입니다. `exclude(path)`, `enabled(false)`, `level(...)`은 이 줄들에도 똑같이 걸립니다.

### 기록하지 않는 것

다음 값은 기본으로 접근 로그에 남기지 않습니다.

- `Authorization`, `Cookie` 헤더
- 비밀번호, 토큰
- 요청·응답 본문, 업로드 파일 내용
- 전체 query string

로그에 들어가는 값의 줄바꿈 등은 이스케이프해서 로그 위조를 막습니다.

콘솔 로거와 파일 로거는 스택 트레이스를 쓸 때 예외 메시지(원인과 suppressed 예외 포함) 속 줄바꿈과 제어 문자도 `\n`, `\r`, `\u001b`처럼 이스케이프합니다. `app.logger()`에 앱이 넘긴 메시지 문자열은 그대로 쓰므로, 요청에서 온 값을 넣을 때는 앱이 줄바꿈을 걸러야 합니다. SLF4J와 Logcat 로거는 예외를 그대로 넘기므로 표시 형식은 그쪽 설정을 따릅니다. 직접 만든 로거가 같은 형식으로 쓰려면 `ConsoleLogger.stackTrace(error)`가 이스케이프한 줄들을 `List<String>`으로 돌려줍니다.

### 공통 HTTP 오류 기록

순서가 있는 오류 처리기가 원래 실패 기록을 없애지는 않습니다. 내부 `StandardErrors.statusOf` 분류가 500인 오류는 요청별·`Throwable` 객체별로 한 번 `logger.error(message, throwable)`에 전달됩니다. 이후 처리기가 응답했거나 성공 응답 뒤에 발생한 경우도 같습니다. 같은 객체를 다시 전달해도 중복 기록하지 않지만 서로 다른 서버 실패는 각각 기록될 수 있습니다. 기본 본문이 HTML이라는 이유만으로 클라이언트 오류를 ERROR로 기록하지 않습니다. 응답은 여전히 한 번만 확정됩니다.

접근 로그와 요청 정리는 별개입니다. 반환한 미완료 `Deferred`가 응답의 접근 로그 한 줄이 기록된 뒤에도 입력·업로드를 보유할 수 있으며, 결과를 확정해도 로그를 추가하지 않습니다. 기존 접근 로그의 개인정보 제외 규칙은 유지됩니다. 앱 로그와 `app.errorDetails(true)`를 켠 오류 페이지의 Java 스택과 예외 메시지가 앱이 넣은 비밀 값을 자동으로 제거하지는 않습니다.

아래 모듈 좌표와 공통 HTTP 동작은 NaruServe 0.13.1 기준입니다. 설치는 [설치 안내](README.md)를 참고하세요.

## 앱 로거

```java
app.logger().info("Server initialized");
app.logger().error("Upload failed", new IOException("disk full"));
```

인터페이스는 `spi`가 아니라 API 패키지의 `com.snoworca.naruserve.Logger`입니다(`import com.snoworca.naruserve.Logger;`).

```java
public interface Logger {
    void trace(String m);
    void debug(String m);
    void info(String m);
    void warn(String m);
    void error(String m);
    void error(String m, Throwable t);
}
```

`onStart`/`onStop` 안에서는 `ctx.logger()`로도 같은 로거를 씁니다.

`RestApp.builder()`에서 `logger(...)`를 부르지 않으면 `ConsoleLogger`를 씁니다. 형식은 `<timestamp> <LEVEL> <message>`(timestamp는 `yyyy-MM-dd'T'HH:mm:ss.SSSZ`)이고, 기본 레벨은 `INFO`이며, `TRACE`·`DEBUG`·`INFO`는 `System.out`, `WARN`·`ERROR`는 `System.err`로 씁니다. `new ConsoleLogger(LogLevel.DEBUG)`처럼 레벨을 정할 수 있습니다.

같은 형식으로 쓰는 로거를 직접 만들 때는 `ConsoleLogger.format(level, message)`를 쓰세요. 줄 끝 없이 `<timestamp> <LEVEL> <message>` 한 줄을 돌려주고, 시간대는 부를 때마다 기본 시간대를 읽습니다. 파일 로테이션 로거도 이 메서드로 줄을 만들고 스택 트레이스를 뒤에 붙입니다. Express에는 대응 API가 없습니다(`morgan`의 사용자 형식 함수에 가깝습니다).

```java
import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.LogLevel;

String line = ConsoleLogger.format(LogLevel.WARN, "disk almost full");
```

```kotlin
import com.snoworca.naruserve.ConsoleLogger
import com.snoworca.naruserve.LogLevel

val line = ConsoleLogger.format(LogLevel.WARN, "disk almost full")
```

### 로거 교체

`Logger`를 구현해 `app.logger(customLogger)`로 바꿉니다.

| 환경 | 기본 로거 | 선택 |
|---|---|---|
| Android (`NaruServe-android`) | Logcat | 파일 로거 또는 사용자 `Logger` |
| JVM (`NaruServe`) | 콘솔 | SLF4J 어댑터, 파일 로테이션 로거 |

`NaruServe-api`는 SLF4J와 `android.*`에 의존하지 않습니다. 로거 구현은 각자 모듈에 있습니다.

| 로거 | 모듈 | 좌표 | Android |
|---|---|---|---|
| Logcat | `NaruServe-logcat` | `com.snoworca.naruserve:naruserve-logcat:0.13.1` | 지원(API 21+). Android SDK 없이 빌드하고 `android.util.Log`는 리플렉션으로 부릅니다 |
| 파일 로테이션 | `NaruServe-filelog` | `com.snoworca.naruserve:naruserve-filelog:0.13.1` | 지원(API 21+) |
| SLF4J 어댑터 | `NaruServe-slf4j` | `com.snoworca.naruserve:naruserve-slf4j:0.13.1` (`org.slf4j:slf4j-api:1.7.36`) | 미지원(JVM 전용) |

`RestApp.create()`용 `NaruServe` 모듈은 일반 JDK에서 쓰도록 `NaruServe-logcat`을 포함하지 않고 콘솔 로거를 씁니다. Android 앱은 `NaruServe-android`를 넣으세요. 이 모듈이 `NaruServe-logcat`을 함께 가져오고, 그때 `RestApp.create()`는 Logcat 로거를 씁니다. 로거 클래스를 코드에서 직접 쓰려면 해당 모듈을 의존성에 넣으세요.
로그 쓰기가 실패해도 HTTP 서비스는 멈추지 않습니다.

### Logcat 로거

`new LogcatLogger()`는 태그 `NaruServe`로 씁니다. 다른 태그는 `new LogcatLogger("MyServer")`로 정합니다. Android가 아닌 JVM에서 만들면 `IllegalStateException`입니다.

### 파일 로거

`RotatingFileLogger.builder()`의 기본값은 폴더 `./logs`, 파일당 5 MiB(5242880 바이트), 최대 5개, 대기 큐 1024건, 레벨 `INFO`이며, 파일 이름은 `naruserve.log`이고 가득 차면 `naruserve.log.1`, `naruserve.log.2` … `naruserve.log.4`로 밀려나고 가장 오래된 파일은 지워집니다.
줄 형식은 콘솔 로거와 같은 `<timestamp> <LEVEL> <message>`입니다. 별도 스레드가 파일에 쓰며, 큐가 가득 차거나 쓰기가 실패하면(쓰기 중 `OutOfMemoryError` 같은 `Error`도 포함) 그 줄을 버리고 `droppedCount()`로 센 뒤 다음 줄부터 계속 씁니다.
`naruserve.log`나 백업의 이름을 바꾸지 못해 회전이 실패하면(백업 이동이 하나라도 실패하면 `naruserve.log.1`을 덮어쓰지 않도록 회전을 멈춥니다) 기존 줄을 지우지 않고 같은 파일에 이어 쓰며, 실패 횟수는 `rotationFailureCount()`로 셉니다. 다음 회전은 그 파일이 `maxFileBytes`만큼 더 커진 뒤에 다시 시도하고, 백업은 빈 번호가 없을 때만 가장 오래된 것을 지우므로 실패가 되풀이되어도 백업이 더 지워지지 않습니다. 실패가 계속되는 동안 `naruserve.log`는 `maxFileBytes`보다 커질 수 있으니 `rotationFailureCount()`가 0이 아니면 폴더 권한과 디스크를 확인하세요.

로거가 새로 만드는 로그 폴더와 파일은 소유자만 읽고 쓸 수 있습니다(POSIX에서 폴더 `rwx------`, 파일 `rw-------`). 이미 있는 폴더와 파일의 권한은 바꾸지 않습니다. 로그 수집기처럼 다른 계정이 읽어야 하면 폴더와 `naruserve.log`를 원하는 권한으로 미리 만들고, 회전으로 새로 생기는 파일은 소유자 전용이 된다는 점을 고려해 같은 계정으로 읽거나 SLF4J 로거를 쓰세요.

Android에서는 작업 폴더 `./logs`에 쓸 수 없으므로 `context.getFilesDir()` 같은 쓰기 가능한 폴더를 넘기세요. 기본 폴더를 Android용으로 바꾸지 않은 이유는 `NaruServe-filelog`가 `android.*`에 의존하지 않기 때문입니다.

```java
RotatingFileLogger logger = RotatingFileLogger.builder()
    .directory(new File(context.getFilesDir(), "logs"))
    .build();
```

### 종료와 로거

`shutdown(...)`과 시작 실패 정리는 끝 무렵(HTTP 어댑터를 놓기 직전)에 앱 로거를 `flush()`(`Flushable`일 때)한 뒤 `close()`(`AutoCloseable`일 때)하며, 그렇게 하는 이유는 파일 로거의 큐에 남은 줄을 잃지 않기 위해서입니다. 파일 로거의 `flush()`와 `close()`는 쓰기에 걸려 멈춘 스레드(응답 없는 NFS 마운트 등)를 최대 5초만 기다립니다. 그 뒤에는 큐에 남은 줄을 버린 것으로 세고 돌아오므로 종료가 로그 파일 때문에 막히지 않습니다. `ConsoleLogger`의 `close()`는 `System.out`/`System.err`를 flush만 하고 닫지 않습니다.
여러 앱이 로거 하나를 같이 쓰면 먼저 종료한 앱이 그 로거를 닫으므로, 앱마다 `close()`가 아무것도 하지 않는(`AutoCloseable`을 구현하지 않은) 위임 로거를 넘기세요.
