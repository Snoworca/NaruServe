# Response

[English](en/response.md) | [문서 목록](README.md)

`Response`는 Express의 `res`에 해당합니다. `status`, `header`, `addCookie`, `cache`는 `Response`를 돌려주므로 Express처럼 이어서 씁니다.

```java
res.status(201).header("X-Request-ID", id).json(created);
```

아래 공통 HTTP 동작은 NaruServe 0.13.0 기준입니다.

## 메서드 요약

### 상태와 헤더

| 메서드 | 반환 | Express | 설명 |
|---|---|---|---|
| `status(code)` | `Response` | `res.status(code)` | 상태 코드. 기본은 `200`. `100`–`999` 밖이면 `IllegalArgumentException` |
| `header(name, value)` | `Response` | `res.set(name, value)` | 응답 헤더. 같은 이름(대소문자 무시)이 있으면 바꿔 씁니다. 이름이 HTTP 토큰이 아니거나(빈 이름, 공백·`:` 포함 등) 값에 CR/LF·NUL 같은 제어 문자(탭 제외)나 U+00FF를 넘는 문자(헤더는 ISO-8859-1, 한 글자 1바이트)가 있으면 `IllegalArgumentException` |
| `append(name, value)` | `Response` | `res.append(name, value)` | 헤더 줄을 하나 더합니다. 같은 이름의 헤더를 바꾸지 않으므로 `Set-Cookie` 같은 헤더를 여러 줄 보낼 수 있습니다. 이름과 값은 `header`와 같은 검사를 받습니다. [헤더 줄 더하기](#헤더-줄-더하기) |
| `cookie(name, value[, configurer])` | `Response` | `res.cookie(...)` | 기본 Path=/인 쿠키. 옵션은 `CookieOptions`로 설정합니다. |
| `clearCookie(name[, configurer])` | `Response` | `res.clearCookie(...)` | 같은 Path/Domain의 쿠키를 Max-Age=0으로 삭제합니다. |
| `addCookie(cookie)` | `Response` | `res.cookie(...)` | `Set-Cookie` 추가. [Cookie](cookie.md) |
| `cache(policy)` | `Response` | `res.set('Cache-Control', ...)` | `Cache-Control`을 정합니다. 보내기 전에 다시 부르면 마지막 값이 이깁니다. [캐시](static.md#캐시-정책) |
| `location(url)` | `Response` | `res.location(url)` | Location 헤더. 빈 주소나 유효하지 않은 헤더 값은 거부합니다. |
| `type(value)` | `Response` | `res.type(value)` | MIME 문자열 또는 `png`·`.PNG` 같은 확장자. 기본 MIME 표에 없는 확장자는 `application/octet-stream`입니다. |
| `isCommitted()` | `boolean` | `res.headersSent` | 상태·헤더를 이미 보냈는지 |

### 본문 보내기

| 메서드 | Content-Type | Express | 설명 |
|---|---|---|---|
| `json(object)` | `application/json; charset=UTF-8` | `res.json(o)` | 설정된 `JsonCodec`으로 직렬화 |
| `send(Object)` — 문자열 | `text/plain; charset=UTF-8` | `res.send('text')` | 텍스트. 직접 지정한 Content-Type이 있으면 그것을 씁니다. |
| `html(String)` | `text/html; charset=UTF-8` | `res.send('<p>..</p>')` | HTML |
| `send(Object)` — 바이트 배열 | 직접 지정. 없으면 `application/octet-stream` | `res.send(buffer)` | 바이트 |
| `stream(InputStream, contentType)` | 인자 | `stream.pipe(res)` | 헤더를 확정하고, 최초 콜백 흐름이 끝난 뒤 복사합니다. 그 이후의 호출은 호출 스레드에서 복사할 수 있습니다. 성공·실패·`abort` 어느 경우든 프레임워크가 입력을 한 번 닫습니다. |
| `relay(in, contentLength)` | 앱이 정한 값(더하거나 바꾸지 않음) | 없음. Express에서는 `Content-Length`를 정하고 `stream.pipe(res)` | 길이를 아는 스트림을 그 길이로 보냅니다. 입력 소유권은 `stream`과 같습니다. [길이를 아는 스트림 전달](#길이를-아는-스트림-전달) |
| `file(File)` | 확장자로 결정 | `res.sendFile(path)` | 파일. Range·조건부 요청 지원. Express `res.sendFile`처럼 `Content-Disposition`을 보내지 않습니다 |
| `download(File, filename)` | 확장자로 결정 | `res.download(path, name)` | `Content-Disposition: attachment` |
| `fileFrom(File root, String path)` | 확장자로 결정 | `res.sendFile(path, { root })` | `root` 아래에서 `path`가 가리키는 파일. 요청에서 온 이름에 씁니다. [요청이 정한 이름으로 파일 보내기](#요청이-정한-이름으로-파일-보내기) |
| `downloadFrom(File root, String path, String filename)` | 확장자로 결정 | `res.download(path, name, { root })` | 위와 같고 `Content-Disposition: attachment` |
| `file(ContentSource, contentType)` | 인자 | 없음. 가장 가까운 것은 `res.sendFile` | 파일이 아닌 콘텐츠를 파일처럼 보냅니다. [파일이 아닌 콘텐츠 보내기](#파일이-아닌-콘텐츠-보내기) |
| `download(ContentSource, filename)` | `filename`의 확장자로 결정 | 없음. 가장 가까운 것은 `res.download` | 위와 같고 `Content-Disposition: attachment` |
| `end()` | — | `res.end()` | 본문 없이 끝냅니다. |
| `redirect([status,] url)` | — | `res.redirect([status,] url)` | 기본 `302`와 `Location`. 301·302·303·307·308만 허용 |
| `sendStatus(code)` | `text/plain; charset=UTF-8` | `res.sendStatus(code)` | 상태와 그 설명 텍스트. 204·304·HEAD는 빈 본문 |
| `sse()` | `text/event-stream` | — | SSE 스트림 시작. `SseClient` 반환. [SSE](sse.md) |
| `abort(error)` | — | `res.destroy()` | 응답을 비정상 종료합니다(연결 끊기). 이미 끝났거나 끊긴 응답에서는 아무것도 하지 않습니다. |
| `onAbort(listener)` | — | `res.on('close', ...)`에서 `!res.writableFinished` 확인 | 응답이 비정상 종료될 때 한 번 부를 리스너를 등록합니다. 반환은 `void`. [중단 알림](#중단-알림) |
| `throttle(bytesPerSecond)` | — | 없음. 변환 스트림을 거쳐 `pipe` | 본문의 전송 속도를 제한합니다. 반환은 `Response`. [전송 속도와 진행 상황](#전송-속도와-진행-상황) |
| `onProgress(listener)` | — | 없음. 변환 스트림을 거쳐 `pipe` | 본문을 보내는 동안 진행 상황을 알려 줄 리스너를 정합니다. 반환은 `Response`. [전송 속도와 진행 상황](#전송-속도와-진행-상황) |

`send(Object)` — 바이트 배열에 `Content-Type`이 없으면 Express가 `Buffer`에 그러듯 `application/octet-stream`을 씁니다. `stream(InputStream, contentType)`은 스트림의 소유권을 가져가서 성공·실패·`abort` 어느 경우든 닫습니다. [스트림](#스트림)

### 값의 타입에 따른 `send` 응답

NaruServe의 `send(Object)`는 실제 값이 문자열이면 텍스트, `byte[]`이면 바이너리, 객체·목록·숫자·불리언이면 JSON을 보냅니다. `Object` 변수에 담아도 같은 규칙입니다. `send(null)`은 빈 본문으로 끝내며, JSON `null`을 보내려면 `json(null)`을 사용합니다. HTML은 `html(...)`로 명시합니다.

| 하고 싶은 것 | Express | NaruServe |
|---|---|---|
| 텍스트 | `res.send('ok')` (→ `text/html`) | `res.send("ok")` (→ `text/plain`) |
| HTML | `res.send('<b>ok</b>')` | `res.html("<b>ok</b>")` |
| JSON 객체 | `res.send({ok: true})` 또는 `res.json(...)` | `res.send(map)` 또는 `res.json(map)` |
| JSON 문자열 | `res.json('hello')` | `res.json("hello")` → 본문 `"hello"` |

## 리다이렉트와 상태 응답

```java
res.redirect("/login");                    // 302, Location, empty body
res.redirect(307, "/login");               // method-preserving redirect
res.status(201).location("/users/7").send(user);
res.type("png").send(new byte[] {1, 2});    // image/png
res.sendStatus(404);                        // 404, plain-text Not Found
```

`redirect`는 301·302·303·307·308만 허용하며 상태와 주소를 모두 검증한 후 응답을 바꿉니다. 주소의 CR/LF 등은 기존 헤더 검증 규칙으로 거부합니다. `sendStatus`는 공유 HTTP 상태 설명을 텍스트로 보냅니다. 설명이 없는 상태는 `Error`, 204·304와 HEAD 요청은 빈 본문입니다. 이 함수들은 응답 완료 후에는 기존 쓰기 메서드와 같이 예외를 냅니다.

## json

```java
res.json(user);                                        // POJO
res.json(Arrays.asList(user1, user2));                 // array
res.json(Collections.singletonMap("success", true));  // {"success":true}
res.json("Unauthorized");                              // "Unauthorized"
res.json(null);                                        // null
```

Kotlin:

```kotlin
res.json(mapOf("success" to true))
```

직렬화 중 예외가 나면, 아직 응답을 보내지 않은 경우에만 오류 응답으로 바뀝니다.

## 한 번만 보냅니다

응답은 한 번만 확정(commit)됩니다. 상태는 `NEW → COMMITTED → COMPLETED`(스트리밍 응답은 `COMMITTED → STREAMING → COMPLETED`)로 진행하고, 비정상 종료 시 `ABORTED`가 됩니다.

- 본문을 보낸 뒤 `status`, `header`, `addCookie`를 부르거나 다시 `json`/`send`를 부르면 `IllegalStateException`이 납니다(메시지에 현재 상태가 들어갑니다). `isCommitted()`와 `req`의 읽기 메서드는 응답이 끝난 뒤에도 그대로 씁니다.
- 공통 HTTP에서 응답을 보내거나 다음으로 진행하지 않고 반환하면 요청은 대기합니다. `send`, `json`, `end` 등으로 명시적으로 끝내거나, 응답을 보관해 나중의 콜백에서 완료하세요. `next.run()`은 다음 계층으로 진행하며 응답을 자동 종료하지 않습니다.
- 예외와 `next.error(error)`는 등록 위치 이후의 오류 계층으로 전달됩니다. 확정 전 기본 최종 처리는 상태의 설명 문구만 담은 HTML이며([기본 오류 본문](defaults.md#기본-오류-본문과-노출-정보)) `Content-Security-Policy`와 `X-Content-Type-Options`를 포함합니다. 오류 미들웨어에서 JSON을 명시적으로 보낼 수 있습니다. 확정 후 처리되지 않은 오류는 진행 중 응답을 중단하고, 이미 완료됐다면 다시 확정하지 않고 로그로 관찰할 수 있습니다.
- `status(code)`는 `100`–`999` 밖의 코드(`0`, `-1`, `1000` 등)를 받으면 `IllegalArgumentException`을 던집니다. Express 5의 `res.status`가 같은 범위 밖에서 `RangeError`를 던지는 것과 같습니다.
- `204`, `304` 응답과 `HEAD` 요청에는 본문을 보내지 않습니다. `res.status(204).json(x)`의 `x`는 버려집니다.
- 나중의 콜백에서 JSON을 보내거나 스트림/SSE를 시작할 수 있습니다. 응답 완료와 요청 자원 정리는 별개이며, 반환한 미완료 `Deferred`는 응답 바이트 전송 후에도 입력과 업로드를 보유할 수 있습니다. [요청 소유권](lifecycle.md#지연-콜백과-요청-자원)을 참고하세요.

## 파일

```java
app.get("/report", (req, res) -> res.file(new File("/data/report.pdf")));

app.get("/export", (req, res) -> {
    res.cache(CachePolicy.noStore())
       .download(new File("/data/export.bin"), "export.bin");
});
```

- 큰 파일도 메모리에 올리지 않고 스트리밍합니다.
- `Range` 요청에 `206`으로 답합니다. 범위를 충족할 수 없으면(시작 위치 ≥ 파일 크기) `416`, 잘못된 형식이거나 여러 범위면 `Range`를 무시하고 `200`입니다. `ETag`/`Last-Modified` 조건부 요청에 `304`로 답합니다. [정적 파일](static.md#range와-조건부-요청)
- `GET`과 `HEAD` 요청의 `If-Match`나 `If-Unmodified-Since`가 맞지 않으면 `res.file`과 `res.download`는 파일을 열지 않고 `412`로 답합니다. 이 오류는 상태 `412`인 `HttpException`으로 `app.onError`에 도착합니다. 다른 메서드에서는 두 메서드가 이 헤더들을 보지 않으므로, 파일을 바꾸는 요청에는 [`req.checkPreconditions`](request.md#바꾸기-전에-조건-확인)를 쓰세요.
- `File`이 아닌 콘텐츠는 `ContentSource`로 보냅니다. [파일이 아닌 콘텐츠 보내기](#파일이-아닌-콘텐츠-보내기)
- `file()`과 `download()`에 사용자 입력으로 만든 경로를 넘기지 마세요. 두 메서드는 넘긴 파일만 검사하고 폴더를 벗어났는지는 검사하지 않습니다. 요청에서 온 이름에는 [`fileFrom`과 `downloadFrom`](#요청이-정한-이름으로-파일-보내기)을 쓰세요.
- `res.file`/`res.download`는 넘긴 파일 자체가 심볼릭 링크이거나 일반 파일이 아니면(폴더, 없는 파일) 보내지 않고 HTTP `404` 오류를 순서가 있는 오류 경로로 전달합니다. 처리되지 않은 공통 HTTP 결과는 HTML입니다.
- `file()`이 `Content-Disposition`을 보내지 않는 이유는 Express `res.sendFile`과 같게 브라우저가 내용을 그대로 보여 주게 하려는 것입니다. 저장 대화상자가 필요하면 `download()`를 쓰세요.
- `download()`의 `filename`은 헤더 인젝션 문자를 걸러서 씁니다.

### 기본 캐시 정책

`cache(policy)`를 부르지 않은 응답에 붙일 `Cache-Control`은 `app.defaultCache(policy)`로 정합니다. 기본값은 `null`이라 아무 헤더도 붙이지 않고, 응답이 이미 `Cache-Control`을 가지고 있으면 그 값을 둡니다. `res.relay`로 쓴 응답에는 `defaultCache` 정책을 붙이지 않습니다. [서버 기본 정책](static.md#서버-기본-정책)

```java
app.defaultCache(CachePolicy.noCache());
app.get("/me", (req, res) -> res.cache(CachePolicy.noStore()).json(Collections.singletonMap("id", 1)));
```

Kotlin:

```kotlin
app.defaultCache(CachePolicy.noCache())
app.get("/report") { req, res -> res.file(File("/data/report.pdf")) }
```

## 스트림

`stream(in, contentType)`은 상태와 헤더를 확정하므로 먼저 설정하세요. 이후 `status`/`header` 변경은 `IllegalStateException`입니다. 최초 복사는 콜백 흐름이 끝날 때까지 미룹니다. 최초 반환 시점을 지난 뒤에는 늦은 콜백 안의 호출도 호출 스레드에서 복사를 마친 뒤 반환할 수 있으므로 늦은 호출은 I/O 동안 대기할 수 있습니다. 모든 전송이 하나의 디스패치 스레드에서 실행된다고 가정하지 마세요. 입력은 NaruServe가 한 번 닫습니다. try-with-resources나 Kotlin `use`로 전송 전에 닫지 마세요. 반환한 미완료 `Deferred`가 요청 입력을 보유하더라도 이 응답 스트림의 소유권이 앱으로 돌아오지는 않습니다.

```java
app.get("/video", (req, res) -> {
    InputStream in = new FileInputStream(new File("/data/video.mp4"));
    res.stream(in, "video/mp4");   // NaruServe closes the stream
});
```

Kotlin (`use { }`로 감싸지 않습니다):

```kotlin
app.get("/video") { req, res ->
    res.stream(FileInputStream(File("/data/video.mp4")), "video/mp4")
}
```

Express: `fs.createReadStream(path).pipe(res)`.

## 헤더 줄 더하기

`res.append(name, value)`는 Express `res.append`처럼 헤더 줄을 하나 더하고 `Response`를 돌려줍니다. 같은 이름의 헤더가 이미 있어도 지우지 않으므로 `Set-Cookie` 같은 헤더를 여러 줄 보낼 수 있습니다. 이름과 값은 `res.header`와 같은 이름·값 검사를 받아, 이름이 HTTP 토큰이 아니거나 값에 CR/LF 같은 제어 문자(탭 제외)나 U+00FF를 넘는 문자가 있으면 `IllegalArgumentException`입니다. 응답을 보낸 뒤에 부르면 `res.header`처럼 `IllegalStateException`입니다. `res.header`는 같은 이름의 헤더를 바꿔 씁니다(Express `res.set`). [헤더 검사](#헤더-검사)

```java
app.get("/login", (req, res) -> {
    res.append("Set-Cookie", "theme=dark; Path=/")
       .append("Set-Cookie", "lang=ko; Path=/")   // 두 번째 줄을 더합니다
       .send("ok");
});
```

Kotlin:

```kotlin
app.get("/login") { req, res ->
    res.append("Set-Cookie", "theme=dark; Path=/")
        .append("Set-Cookie", "lang=ko; Path=/")
        .send("ok")
}
```

## 중단 알림

`res.onAbort(listener)`는 응답이 정상적으로 끝나기 전에 비정상 종료될 때 부를 리스너를 등록합니다. 반환값은 `void`이고, `null`을 넘기면 `NullPointerException`입니다.

- 클라이언트가 연결을 끊거나 앱이 `res.abort`를 부르면 리스너가 한 번 실행됩니다. 정상적으로 완료된 응답에서는 실행되지 않습니다.
- 응답이 중단된 뒤에 등록한 리스너는 바로 실행됩니다(등록한 스레드에서).
- 리스너는 요청 스레드가 아닌 스레드에서 실행될 수 있습니다. `res.abort`를 부른 스레드나 연결 끊김을 감지한 어댑터 스레드입니다. 리스너가 건드리는 상태는 스레드 안전하게 다루세요.
- 한 리스너가 던진 예외는 앱 로거에 기록되고, 나머지 리스너는 그대로 실행됩니다.
- NaruServe는 연결 끊김을 따로 감지하지 않습니다. 어댑터는 유휴 시간에 생긴 연결 끊김을 다음 I/O에서야 알릴 수 있습니다.

Express 대응: `res.on('close', () => { if (!res.writableFinished) { ... } })`. Express의 `close`는 정상 완료 뒤에도 오므로 `!res.writableFinished`로 끝나지 않았는지 확인하지만, `onAbort`는 비정상 종료에만 실행됩니다.

```java
ExecutorService workers = Executors.newCachedThreadPool();
app.get("/report", (req, res) -> {
    Future<?> job = workers.submit(() -> {
        Thread.sleep(5000);                    // 오래 걸리는 작업
        res.send("report");
        return null;
    });
    res.onAbort(() -> job.cancel(true));       // 클라이언트가 떠나면 작업을 취소합니다
});
```

Kotlin:

```kotlin
val workers = Executors.newCachedThreadPool()
app.get("/report") { req, res ->
    val job = workers.submit(Runnable {
        Thread.sleep(5000)
        res.send("report")
    })
    res.onAbort { job.cancel(true) }
}
```

직접 만든 어댑터의 한계: `HttpExchange.onAbort`의 SPI 기본 구현은 인자를 검사하고 아무것도 하지 않습니다. 그래서 직접 만든 `HttpAdapter`의 exchange가 이 메서드를 재정의하지 않으면, 클라이언트가 연결을 끊어도 `onAbort` 리스너가 한 번도 불리지 않을 수 있습니다. 앱이 `res.abort`를 부르면 그때도 실행됩니다. 기본 제공 TinyHttpd 어댑터와 서블릿 어댑터는 연결 끊김을 알립니다.

## 길이를 아는 스트림 전달

`res.relay(in, contentLength)`는 스트림을 정해진 길이로 보냅니다. 다른 서버에서 받은 응답을 상태·헤더·길이 그대로 넘기는 프록시처럼, 앱이 헤더를 모두 정한 본문을 보낼 때 씁니다. `res.stream(in, contentType)`과 다른 점은 다음과 같습니다.

- `Content-Type`을 더하거나 바꾸지 않습니다. 앱이 먼저 정한 값이 있으면 그 값을 보내고, 없으면 보내지 않습니다.
- `Content-Type`과 `Content-Length` 말고는 `relay`를 부르기 전에 앱이 정한 헤더만 보냅니다. 앱이 정한 `Content-Length`와 `Transfer-Encoding`은 버리고 `contentLength`로 다시 정합니다.
- `app.defaultCache`를 붙이지 않습니다.
- `contentLength`가 0 이상이면 정확히 `contentLength` 바이트를 보내고, 스트림이 먼저 끝나면 응답을 중단합니다(연결을 끊습니다). 스트림이 더 길면 그 길이에서 자릅니다.
- `-1`이면 길이를 정하지 않고 보냅니다. 프레이밍(chunked 등)은 어댑터가 정합니다.
- `-1`보다 작으면 `IllegalArgumentException`을 던지고 입력을 닫습니다.
- `HEAD` 요청과 `304` 응답은 0 이상의 길이를 `Content-Length`로 두고 본문은 보내지 않습니다. `204` 응답은 본문도 `Content-Length`도 보내지 않습니다.
- 스트림 소유권은 `res.stream`과 같습니다. 성공·실패·`abort` 어느 경우든 NaruServe가 입력을 한 번 닫으므로 앱이 미리 닫지 마세요.

`304` 응답에서 `res.relay`는 길이를 어댑터에 넘기고, 클라이언트는 어댑터가 그 `Content-Length`를 쓸 때만 봅니다. TinyHttpd 3.1.1은 `304`에 `Content-Length`를 쓰지 않으며(RFC 9110 §8.6이 허용합니다), 서블릿 어댑터는 길이를 컨테이너에 넘깁니다. `HEAD` 응답은 모든 기본 제공 어댑터에서 `Content-Length`를 유지합니다.

Express에는 대응 API가 없습니다. 가장 가까운 방법은 `res.set('Content-Length', n)` 뒤 `upstream.pipe(res)`입니다.

```java
app.get("/backup", (req, res) -> {
    File backup = new File("/data/backup.bin");
    res.type("application/octet-stream");
    res.relay(new FileInputStream(backup), backup.length());   // NaruServe가 스트림을 닫습니다
});
```

Kotlin:

```kotlin
app.get("/backup") { req, res ->
    val backup = File("/data/backup.bin")
    res.type("application/octet-stream")
    res.relay(FileInputStream(backup), backup.length())
}
```

## 헤더 검사

`com.snoworca.naruserve.common` 패키지의 `HttpHeaderValues`는 `res.header`와 `res.append`가 쓰는 헤더 검사를 공개합니다. 이름은 `HttpHeaderValues.isToken(name)`, 값은 `HttpHeaderValues.isFieldValue(value)`가 검사합니다. 보내기 전에 값을 확인해서 예외 대신 다른 응답을 고를 때 씁니다.

| 메서드 | 검사 대상 | 결과 |
|---|---|---|
| `HttpHeaderValues.isToken(name)` | 헤더 이름(HTTP 토큰) | 빈 문자열, 공백·`:`이 든 이름은 `false` |
| `HttpHeaderValues.isFieldValue(value)` | 헤더 값 | 빈 문자열과 HTAB(탭)은 `true`, CR, LF, NUL, DEL과 U+00FF를 넘는 문자는 `false` |

Express에는 없습니다. 가장 가까운 것은 Node의 `http.validateHeaderName`과 `http.validateHeaderValue`이며, 불리언을 돌려주지 않고 예외를 던집니다.

```java
import com.snoworca.naruserve.common.HttpHeaderValues;

app.get("/echo", (req, res) -> {
    String value = req.query("v");
    if (value == null || !HttpHeaderValues.isFieldValue(value)) {
        res.status(400).send("bad header value");   // 예외 대신 400
        return;
    }
    res.header("X-Echo", value).send("ok");
});
```

Kotlin:

```kotlin
app.get("/echo") { req, res ->
    val value = req.query("v")
    if (value == null || !HttpHeaderValues.isFieldValue(value)) {
        res.status(400).send("bad header value")
    } else {
        res.header("X-Echo", value).send("ok")
    }
}
```

## 파일이 아닌 콘텐츠 보내기

`ContentSource`는 `java.io.File`이 아닌 콘텐츠를 파일처럼 보내기 위한 인터페이스입니다. 데이터베이스 값, 원격 저장소의 객체, Android 문서처럼 원하는 위치부터 읽을 수 있는 바이트면 됩니다. 앱이 구현해서 `res.file(source, contentType)`이나 `res.download(source, filename)`에 넘깁니다.

| NaruServe | Express | `Content-Type` | `Content-Disposition` |
|---|---|---|---|
| `res.file(file)` | `res.sendFile(path)` | 파일 확장자로 결정 | 없음 |
| `res.file(source, contentType)` | 없음. 가장 가까운 것은 `res.sendFile` | 인자 | 없음 |
| `res.download(file, filename)` | `res.download(path, name)` | 파일 확장자로 결정 | `attachment` |
| `res.download(source, filename)` | 없음. 가장 가까운 것은 `res.download` | `filename`의 확장자로 결정 | `attachment` |

Express의 `res.sendFile`과 `res.download`는 경로만 받습니다. 경로가 없는 콘텐츠는 Express 앱이 `Range`와 조건부 요청을 직접 처리하지만, NaruServe는 `ContentSource`도 `File`과 같은 규칙으로 처리합니다.

```java
import java.nio.charset.StandardCharsets;

byte[] data = "id,total\n1,42\n".getBytes(StandardCharsets.UTF_8);   // 예: 데이터베이스에서 읽은 값

class BlobSource implements ContentSource {
    private final byte[] data;
    private final long version;

    BlobSource(byte[] data, long version) {
        this.data = data;
        this.version = version;
    }

    @Override
    public long length() {
        return data.length;
    }

    @Override
    public long lastModified() {
        return -1;                          // 수정 시각을 모릅니다
    }

    @Override
    public String etag() {
        return "\"v" + version + "\"";      // 내용이 바뀌면 같이 바뀌어야 합니다
    }

    @Override
    public InputStream open(long offset) {
        int from = (int) offset;            // 처음부터가 아니라 offset부터 읽습니다
        return new ByteArrayInputStream(data, from, data.length - from);
    }
}

app.get("/report", (req, res) -> res.file(new BlobSource(data, 1), "text/csv; charset=UTF-8"));
app.get("/report.csv", (req, res) -> res.download(new BlobSource(data, 1), "report.csv"));
```

Kotlin:

```kotlin
class BlobSource(private val data: ByteArray, private val version: Long) : ContentSource {
    override fun length() = data.size.toLong()
    override fun lastModified() = -1L
    override fun etag() = "\"v$version\""
    override fun open(offset: Long): InputStream =
        ByteArrayInputStream(data, offset.toInt(), data.size - offset.toInt())
}

val data = "id,total\n1,42\n".toByteArray()
app.get("/report") { req, res -> res.file(BlobSource(data, 1), "text/csv; charset=UTF-8") }
app.get("/report.csv") { req, res -> res.download(BlobSource(data, 1), "report.csv") }
```

### `ContentSource`가 지킬 것

| 메서드 | 돌려줄 값 | 모를 때 |
|---|---|---|
| `length()` | 전체 바이트 수 | `-1`. 응답에 `Content-Length`와 `Accept-Ranges`가 없고, `Range`를 무시하고 전체를 보냅니다 |
| `lastModified()` | 수정 시각(epoch 밀리초) | `-1`. 응답에 `Last-Modified`가 없고, 날짜 조건을 무시합니다 |
| `etag()` | 따옴표까지 포함한 완전한 엔티티 태그. `"v1"`이나, 앞에 `W/`를 붙인 약한 태그 `W/"v1"`. US-ASCII 문자만 씁니다 | `null`. 응답에 `ETag`가 없고, 길이와 시각으로 만들어 내지도 않습니다 |
| `open(offset)` | `offset` 위치부터 읽는 스트림 | — |
| `close()` | 소스가 직접 쥔 자원을 놓습니다. 기본 구현은 아무것도 하지 않습니다 | — |

- `length()`나 `lastModified()`가 `-1`보다 작거나 `etag()`가 완전한 엔티티 태그가 아니면, 응답을 보내기 전에 `res.file`·`res.download` 호출이 `IllegalArgumentException`을 던집니다.
- `open(offset)`은 응답 하나에 많아야 한 번, 보낼 첫 바이트의 위치로 불립니다. `HEAD` 요청과 `304`, `412`, `416` 응답에서는 불리지 않습니다.
- NaruServe는 `offset` 앞의 바이트를 읽거나 건너뛰지 않습니다. 그러므로 `open`은 이미 `offset`에 위치한 스트림을 돌려줘야 합니다.
- `open`이 `FileNotFoundException`을 던지면 `404`, 다른 `IOException`을 던지면 `500`인 `HttpException`이 오류 경로로 갑니다. 오류 응답이 파일로 저장되지 않도록, 앱이 직접 넣은 `Content-Disposition`도 이때 지웁니다.

### NaruServe가 보장하는 것

- 응답이 어떻게 끝나든 연 스트림을 먼저 한 번 닫고, 그다음 `source.close()`를 정확히 한 번 부릅니다. 거부된 호출과 본문 없는 응답(`HEAD`, `304`, `412`, `416`)도 마찬가지이며, 이때는 스트림을 연 적이 없어도 소스를 닫습니다. 그래서 소스 객체 하나는 응답 하나에만 쓰고, 요청마다 새로 만드세요.
- 닫다가 난 예외는 앱 로거에 기록만 하고 응답은 바꾸지 않습니다.
- 닫는 스레드는 요청 스레드가 아닐 수 있습니다. 응답을 중단한 스레드가 닫기도 합니다.
- 스트림이 `length()`보다 먼저 끝나면 연결을 끊어 응답을 중단합니다. 스트림이 더 길면 남는 바이트는 보내지 않습니다.
- 범위 하나는 `206`, 충족할 수 없는 범위는 `416`, 맞는 `If-None-Match`·`If-Modified-Since` 조건은 `304`, 여러 범위는 전체를 담은 `200`으로 답합니다. 약한 태그는 `If-Range`를 충족하지 못합니다.
- `If-Match`나 `If-Unmodified-Since`가 맞지 않으면 소스를 열지 않고 `412`로 답합니다.

`app.staticFiles`는 `java.io.File` 디렉터리만 제공하며 `ContentSource`를 받지 않습니다.

### Android 문서(SAF) 예제

Storage Access Framework로 고른 문서는 `File` 경로가 없습니다. 아래 클래스는 앱에 두는 코드이고, NaruServe에는 이런 클래스가 들어 있지 않습니다. 쓸 때는 `res.file(new DocumentSource(resolver, uri), "video/mp4")`처럼 넘깁니다. 위치를 옮길 수 없는 문서(예: 파이프로 주는 제공자)는 `position`에서 `IOException`이 나므로 `500`이 됩니다.

```java
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;

public final class DocumentSource implements ContentSource {
    private final ContentResolver resolver;
    private final Uri uri;
    private long length = -1;
    private long modified = -1;

    public DocumentSource(ContentResolver resolver, Uri uri) {
        this.resolver = resolver;
        this.uri = uri;
        String[] columns = {Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
        try (Cursor row = resolver.query(uri, columns, null, null, null)) {
            if (row != null && row.moveToFirst()) {
                length = row.isNull(0) ? -1 : row.getLong(0);
                modified = row.isNull(1) ? -1 : row.getLong(1);
            }
        }
    }

    @Override
    public long length() {
        return length;
    }

    @Override
    public long lastModified() {
        return modified;
    }

    @Override
    public String etag() {
        return null;                        // 수정 시각만으로 조건을 비교합니다
    }

    @Override
    public InputStream open(long offset) throws IOException {
        ParcelFileDescriptor document = resolver.openFileDescriptor(uri, "r");
        if (document == null) {
            throw new FileNotFoundException("no document");
        }
        FileInputStream in = new ParcelFileDescriptor.AutoCloseInputStream(document);
        try {
            in.getChannel().position(offset);   // 앞부분을 읽지 않고 옮깁니다
            return in;
        } catch (IOException | RuntimeException e) {
            in.close();
            throw e;
        }
    }
}
```

## 전송 속도와 진행 상황

`res.throttle(bytesPerSecond)`는 응답 본문을 보내는 속도를 제한하고, `res.onProgress(listener)`는 보내는 동안 진행 상황을 알려 줍니다. Express에는 해당하는 메서드가 없고, Express 앱은 변환 스트림을 거쳐 `pipe`합니다. 요청 본문에는 [`req.throttle`과 `req.onProgress`](request.md#업로드-속도와-진행-상황)를 씁니다.

- **범위**: `bytesPerSecond`는 `1..1099511627776`(초당 1 TiB)이고 밖이면 `IllegalArgumentException`입니다.
- **기본값**: 부르지 않으면 속도 제한도 리스너도 없습니다. 다시 부르면 마지막 호출이 앞의 것을 대신합니다.
- **부를 수 있는 때**: 응답을 커밋하기 전입니다. 커밋한 뒤에 부르면 `IllegalStateException`입니다.
- **적용되는 본문**: `send`, `html`, `json`, `stream`, `relay`, `file`, `download`와 정적 파일까지 모든 응답 본문입니다. 정적 파일에는 아래 예제처럼 앞에 둔 미들웨어에서 정합니다. SSE와 WebSocket에는 적용되지 않습니다.
- **정확도**: 상대와 원본이 제한보다 빠르면, 5초 이상 걸리는 전송의 평균 속도는 정한 값의 10% 안에 듭니다. 한 번에 몰아 보내는 양은 많아야 100밀리초 분량입니다.
- **시간 제한과의 관계**: 속도 제한 때문에 기다리는 시간은 `minBodyRate`나 `writeTimeout`에 걸리지 않습니다.
- **리스너의 인자**: `ProgressListener`는 `(transferred, total)`을 받습니다. `total`은 본문의 전체 길이이고, 길이를 모르면 `-1`입니다(`res.stream`이나 길이 없는 `res.relay`).
- **부르는 때**: 많아야 200밀리초에 한 번, 그리고 정상으로 끝났을 때 한 번 더 부릅니다. 중단된 뒤에는 부르지 않고, 본문이 없는 응답(`HEAD`, `204`, `304`)에서도 부르지 않습니다. 그 밖의 응답에서는 `res.end()`처럼 본문이 0바이트여도 끝에 한 번 부르며, 이때 `transferred`는 0입니다.
- **부르는 스레드**: 본문을 복사하는 스레드에서 부르므로 느린 리스너는 전송을 늦춥니다. 리스너가 던진 예외는 전송마다 한 번만 앱 로거에 기록하고, 전송은 계속합니다.
- **`transferred`의 뜻**: HTTP 엔진에 넘긴 바이트 수입니다. 엔진은 버퍼를 쓰므로 클라이언트가 받은 바이트 수와 다릅니다.
- **연결 끊김**: 속도 제한 때문에 기다리는 동안 끊긴 연결은 다음 쓰기에서야 알게 될 수 있습니다.
- **작업 스레드**: 속도를 제한한 전송은 끝날 때까지 작업 스레드(`maxWorkers`, 기본 64) 하나를 차지합니다.
- **종료**: 앱을 종료하면 전송은 속도 제한 없이 계속되고, 종료 timeout 안에 끝나야 합니다.

```java
app.use("/downloads", (req, res, next) -> {
    res.throttle(5L * 1024 * 1024)                                 // 초당 5 MiB
        .onProgress((transferred, total) ->
            System.out.println(transferred + " of " + total));
    next.run();
});
app.staticFiles("/downloads", new File("./public"));               // 이 마운트의 파일에 적용됩니다
```

Kotlin:

```kotlin
app.use("/downloads") { _, res, next ->
    res.throttle(5L * 1024 * 1024)
        .onProgress { transferred, total -> println("$transferred of $total") }
    next.run()
}
app.staticFiles("/downloads", File("./public"))
```

## 요청이 정한 이름으로 파일 보내기

경로 파라미터나 쿼리에서 받은 이름으로 파일을 보낼 때는 `res.fileFrom(root, path)`를 쓰세요. Express의 `res.sendFile(path, { root })`에 해당합니다. 저장 대화상자가 필요하면 `res.downloadFrom(root, path, filename)`입니다.

```java
File shared = new File("/data/shared");
app.get("/shared/:name", (req, res) -> res.fileFrom(shared, req.param("name")));
app.get("/save/:name", (req, res) -> res.downloadFrom(shared, req.param("name"), "copy.bin"));
```

Kotlin:

```kotlin
val shared = File("/data/shared")
app.get("/shared/:name") { req, res -> res.fileFrom(shared, req.param("name")) }
app.get("/save/:name") { req, res -> res.downloadFrom(shared, req.param("name"), "copy.bin") }
```

- `path`는 `req.param`과 `req.query`가 돌려주는 그대로의 디코딩된 상대 경로이고, 폴더 구분자는 `/`입니다. `docs/a.txt`처럼 하위 폴더도 됩니다.
- [정적 파일](static.md#막혀-있는-것)과 같은 규칙으로 검사합니다. `.`·`..`, 역슬래시, `NUL`, `/`로 시작하거나 끝나는 경로, 빈 세그먼트, 숨김 파일, 심볼릭 링크, 실제 이름과 철자가 다른 이름은 보내지 않습니다. 이런 경로와 폴더, 없는 파일은 모두 같은 `404`이고, 상태 `404`인 `HttpException`으로 오류 경로에 도착합니다.
- `Range`, 조건부 요청, `Content-Type`은 `res.file`과 같습니다.
- 누가 그 파일을 볼 수 있는지는 앱이 정합니다. 이 메서드는 `root` 아래의 파일인지만 검사합니다.
