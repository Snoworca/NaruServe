# 미들웨어와 오류 처리

[English](en/middleware.md) | [문서 목록](README.md)

0.13.2의 일반 HTTP 스택입니다. 콜백·응답·오류를 Java 8/API 21에서 사용하며 Promise·Coroutine 라이브러리를 필수로 요구하지 않습니다.

## 미들웨어

기존 핵심 시그니처는 다음과 같습니다. 실제 `Next`에는 아래에서 설명하는 기본 메서드 `route()`·`router()`도 있습니다.

```java
@FunctionalInterface
public interface Middleware {
    void handle(Request req, Response res, Next next) throws Exception;
}

public interface Next {
    void run();                 // 다음 미들웨어 또는 핸들러 실행
    void error(Throwable error); // 오류 처리로 넘김 (Express: next(err))
}
```

### 등록

| 호출 | 동작 |
|---|---|
| `app.use(mw)` | 현재 위치에 전역 미들웨어 추가 |
| `app.use("/api", mw)` | 접두사가 맞을 때 실행. 콜백 안에서 매칭 접두사를 제거 |
| `app.get(path, mw1, mw2, ...)` | 세 인자 콜백들을 순서대로 추가 |
| `app.get(path, mw, handler)` | 기존 미들웨어 + 두 인자 최종 핸들러 편의 API |
| `app.route(path).use(mw).get(handler)` | 같은 Route에 콜백을 차례로 추가 |

`get(path, Middleware...)`와 고정 인자 오버로드는 Kotlin 후행 람다도 받습니다. null·빈 콜백 배열은 등록 전에 거부합니다. Route 안의 `use`는 모든 메서드에 적용되는 콜백이지만 등록 순서는 그대로입니다. 앞 핸들러가 끝내면 뒤에 붙인 `use`가 자동으로 실행되지 않습니다.

```java
Middleware adminOnly = (req, res, next) -> next.run();   // 실제 검사는 아래 "요청 ID와 인증"의 adminOnly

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

### 요청 ID와 인증

아래 `tokenService`, `checkAuth`(그것을 검사하는 미들웨어), `admin`, `User`는 앱에서 제공합니다. 내장 로그인·토큰·역할은 [auth 모듈](auth.md)을 쓰며, 그 `Auth` 객체는 경로 없이 `app.use(auth)`로만 붙입니다. 응답한 뒤 계속할 의도가 없으면 `return`하고 `next.run()`을 부르지 않습니다.

```java
app.use((req, res, next) -> {
    req.attribute("requestId", UUID.randomUUID().toString());
    next.run();
});

app.use("/api", (req, res, next) -> {
    if (!tokenService.isAuthorized(req)) {
        res.status(401).json("Unauthorized");
        return;                  // next.run()을 부르지 않으면 여기서 끝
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

브라우저 preflight를 인증보다 먼저 처리하려면 CORS를 먼저 등록합니다.

```java
app.cors(cors -> cors
    .allowedOrigins("https://app.example")
    .allowedMethods(Method.GET, Method.POST)
    .allowedHeaders("Content-Type", "Authorization")
    .credentials(true)
    .maxAge(600));
app.use(checkAuth);
```

- `allowedOrigins`는 경로·끝 슬래시 없는 정확한 `scheme://host[:port]` 출처 목록입니다(`https://app.example`, `capacitor://localhost`). 기본은 없음이며 `*`는 그런 출처 모두, 문자열 `null`은 opaque origin을 허용합니다.
- 기본 메서드는 GET, HEAD, POST입니다. `allowedMethods`는 집합을 바꾸고 `allowedHeaders`는 대소문자를 구분하지 않는 허용 목록(기본 빈 목록)을 바꿉니다.
- `credentials` 기본은 false입니다. `credentials(true)`와 `*`를 함께 쓰면 등록 오류입니다. `maxAge`는 0 이상의 초이며 기본 0은 캐시 헤더를 생략합니다.
- 허용 origin에는 `Access-Control-Allow-Origin`을, credentials를 켰으면 `Access-Control-Allow-Credentials: true`를 붙입니다. 보통 요청의 비허용 origin은 grant 없이 계속합니다. CORS 자체가 인증은 아닙니다.
- `Origin`과 `Access-Control-Request-Method`가 있는 OPTIONS는 preflight입니다. 허용 메서드·헤더이면 본문 없는 204로 종료하고 인증 콜백은 실행하지 않습니다. 잘못되거나 비허용이면 403입니다. 일반 자동 OPTIONS `200`과 구분하세요.
- Origin이 없는 요청도 `Vary: Origin`을 설정합니다. 보통 응답의 기존 Vary(`*` 포함)는 합치며 preflight는 메서드·요청 헤더 차원도 더합니다.
- **이 명시적 CORS 확장의 오류 응답**은 앱의 일반 헤더를 지우고 프레임워크가 추적한 CORS grant·Vary만 복원합니다. credentials도 유지하며 앱/`HttpException`의 헤더가 grant를 덮어쓰지 못합니다. CORS를 설치하지 않은 일반 HTTP 오류는 보통 앱 헤더를 유지합니다.
- 옵션은 복사하며 `cors`는 listen 전에 설정합니다. WS Upgrade에는 이 정책 대신 `app.webSocket(o -> o.allowedOrigins(...))`를 씁니다.

### 라우트 그룹

`group(prefix, configurer)`는 안전한 문자열 접두사와 공통 미들웨어를 묶는 기존 편의 API입니다. 독립 `Router`의 재마운트·Pattern 경로 API와 구분하세요.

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

위 `/api/admin/reports`는 그룹 checkAuth → adminOnly → audit → handler 순서입니다. 그룹의 `use`는 구성 콜백 안의 위치와 무관하게 그 그룹·하위 그룹 라우트 앞에 적용됩니다. 부모 미들웨어가 자식보다 먼저입니다. 그룹 밖의 같은 접두사 라우트에는 자동으로 붙지 않습니다.

그룹의 `route(path)`도 하나의 지속적인 Route builder이며 `.use`·메서드 콜백은 그 안에서 등록 순서대로 실행됩니다. 경로는 `/`로 시작하고 경계 슬래시를 합칩니다(`/api/` + `/users` → `/api/users`, `/api` + `/` → `/api`). dot/dot-dot, 쿼리, fragment, 역슬래시와 인코딩된 구분자를 거부합니다. `group`는 listen 전에 부르고, 그룹·그룹 builder는 구성 콜백 안에서만 사용하세요. 콜백이 실패하면 그 그룹의 라우트를 일부만 등록하지 않습니다.

### 실행 순서

일반 HTTP의 전역/prefix `use`, Route, 마운트 Router, 정적 파일, 오류 레이어는 **하나의 등록 순서**를 따릅니다. 뒤에 등록한 전역 미들웨어를 앞으로 옮기지 않습니다. 앞 레이어가 계속할 때만 다음으로 갑니다. 정적 파일 미스와 전체 스택 종료의 404도 이 순서를 따릅니다.

```java
Middleware requestId = (req, res, next) -> next.run();   // 요청마다 ID를 붙이는 전역 미들웨어라고 합시다
app.use(requestId);          // 1번째로 실행
app.use("/api", checkAuth);       // /api 경로에서 2번째로 실행
```

### next.run 규칙

같은 실행 스레드의 `next.run()`은 일반적으로 후속 콜백을 실행하고 돌아오므로 전후 코드를 둘 수 있습니다. 깊은 체인은 스택 한도를 위해 실행을 넘길 수 있고 다른 스레드의 호출은 안전하게 큐에 들어갑니다. 어떤 경우에도 사용자 콜백을 요청 모니터 안에서 실행하지 않습니다. `next`를 호출한 자식 스레드를 원래 콜백이 기다린다는 이유만으로 교착하지 않습니다.

```java
app.use((req, res, next) -> {
    long start = System.nanoTime();
    next.run();
    long ms = (System.nanoTime() - start) / 1_000_000;
    app.logger().debug(req.path() + " " + ms + "ms");
});
```

이 시간은 전체 네트워크 전송 시간이 아닙니다. 스트림·SSE·WS 작업은 뒤에 계속될 수 있습니다. 반복된 `next`나 응답 후 명시적 `next`를 일괄 금지하지 않습니다. 실제 커서의 다음 단계로 진행하므로 여러 호출을 중복 작업 방지 수단으로 사용하지 마세요. 중단·강제 취소·종료 후 호출은 닫힌 리소스나 앱 서비스를 되살리지 않습니다.

| 호출 | 일반 HTTP에서의 의미 |
|---|---|
| `next.run()` | 정상 흐름 계속; 오류 미들웨어 안에서는 오류를 해제하고 정상 흐름 재개 |
| `next.error(error)` | 뒤의 오류 레이어로 전달. null은 허용하지 않음 |
| `next.route()` | 현재 Route의 나머지 콜백을 건너뜀. 일반 use에서는 정상 계속 |
| `next.router()` | 가장 가까운 Router를 나감. 최상위에서는 앱 스택을 나감 |

같은 라우터에서 다음으로 진행한 뒤의 캡처를 무조건 옛 값으로 되돌리지 않습니다. 자식 마운트를 나갈 때는 부모의 path/url/baseUrl/params 뷰를 복원합니다. `next.route()`는 경로를 바꾸거나 특정 라우트를 이름으로 선택하는 API가 아닙니다.

응답도 next도 없이 반환하면 **경고 후 자동 빈 `200`으로 끝내지 않고 대기**합니다. 저장한 콜백에서 나중에 next·send·stream·SSE를 시작할 수 있습니다. 앱이 완결·시간 제한·취소 경로를 책임지세요. 내장 엔진은 기다리는 동안 클라이언트가 떠난 것을 알 수 없으므로, 핸들러가 돌아온 뒤 [`responseTimeout`](defaults.md)(기본 5분) 안에 응답이 시작되지 않으면 `WARN`을 남기고 `503`으로 끝냅니다. 더 오래 걸리는 작업은 `Deferred`를 반환하세요. 결정되지 않은 `Deferred`가 있으면 로그만 남기고 계속 기다리며, 그동안 작업 스레드 하나를 씁니다.

### 경로에 붙인 미들웨어가 맡는 범위

경로에 붙인 미들웨어(`use(path, ...)`, `useAsync(path, ...)`, 마운트한 `Router` 안의 미들웨어)는 뒤의 핸들러나 `staticFiles`가 그 경로 아래로 해석할 수 있는 **모든 표기**를 맡습니다. 그런 표기에는 실행되거나, 아래처럼 둘로 읽히는 경로이면 `400`으로 거절합니다. 먼저 raw 경로를 비교하고, 맞지 않으면 구간마다 한 번 디코딩하고 유니코드 NFC로 맞춘 경로와 다시 비교합니다. 이때 `%2F`와 백슬래시(`%5C` 포함)는 구분자로 보고, 반복 슬래시를 합치고, `.` 구간을 뺍니다. `app.use("/files/비공개", guard)`처럼 접두사에 쓴 한글도 요청의 UTF-8 이스케이프와 맞습니다.

- 라우트와 `staticFiles`는 바뀌지 않고 raw 경로로만 맞춥니다. raw 경로로 닿지 않던 Router는 안의 미들웨어만 실행하고 라우트는 실행하지 않습니다.
- 경로에 `..` 구간이 있으면(인코딩한 것도 포함) 경로에 붙인 미들웨어나 `Router`에 닿는 순간 `400`이 되고 그 미들웨어는 실행되지 않습니다. 이런 경로는 두 곳을 가리킬 수 있어 어느 미들웨어를 실행해야 맞는지 정할 수 없기 때문입니다. 브라우저와 보통의 HTTP 클라이언트는 `..`을 풀어서 보냅니다.
- `app.use("/files/:folder", guard)`처럼 값을 캡처하는 미들웨어나 `Router`에서 두 비교의 값이 다르면 같은 이유로 `400`이 됩니다. `/files/private%2Fx`의 `folder`는 `private`일 수도 있고 `private/x`일 수도 있습니다. 와일드카드·선택 구간·목록 경로에서는 반복 슬래시나 `.` 구간 때문에 값이 달라져도 `400`입니다. `%20`이나 한글처럼 구간을 나누지 않는 이스케이프는 해당하지 않습니다.
- raw 경로는 맞지 않고 정리한 경로만 맞을 때, 경로 어디든 `%2F`, 백슬래시(`%5C` 포함), `.` 구간이 있으면 역시 `400`입니다. 뒤의 라우트가 같은 경로를 다르게 나누어, 검사한 것과 다른 값을 캡처할 수 있기 때문입니다. 한글을 그대로 쓴 접두사는 이스케이프된 요청과 raw 경로로는 맞지 않으므로, 그 아래의 `%2F`도 여기에 해당합니다.
- `group%2Fapp`처럼 구분자가 든 ID를 받아야 하면 라우트나, 미들웨어가 없는 `Router`에서 처리하거나, `app.use("/projects/:id", (ExactPathMiddleware) (req, res, next) -> { ... })`로 붙이세요. raw 경로의 값(`group/app`) 하나로만 실행됩니다. 미들웨어가 없는 `Router`를 붙인 경로의 `param` 콜백도 raw 경로가 맞을 때만 그 값으로 실행됩니다. `ExactPathMiddleware`는 다른 표기에서는 실행되지 않으므로 접근을 막는 검사에는 쓰지 마세요.
- 캡처한 값은 라우트와 똑같이 raw 경로에서 잘라 디코딩한 것이고, NFC로 합치지 않습니다. 접두사에는 한글이나 공백처럼 이스케이프해야만 보낼 수 있는 글자를 써도 됩니다. 그 밖의 표기, 곧 불필요한 이스케이프(`%66iles`, `encodeURIComponent`가 `&`를 바꾼 `%26`), 반복 슬래시, NFC로 합치거나 `é`와 `É`의 대소문자를 무시해야 같은 글자로만 맞는 접두사가 값을 캡처하면 `400`입니다. 값을 캡처하는 접두사의 선택 구간에는 한글이나 공백을 `{/%EB%AC%B8}`처럼 이스케이프해 적으세요. 또 `|`, `[`, `]`, `^`, 큰따옴표처럼 클라이언트마다 이스케이프 여부가 다른 글자와 `%40`처럼 필요 없는 이스케이프는 선택 구간과 그 뒤, 목록 경로, 와일드카드 뒤, 변수와 같은 구간에 쓰지 마세요. 값을 자르는 위치를 하나로 정할 수 없어, 이스케이프해야 맞는 요청은 `400`이 됩니다. 값을 캡처하는 `Pattern`은 `%EB%AC%B8`처럼 이스케이프해 쓴 글자만 raw 경로와 비교하고 `%eb%ac%b8` 같은 다른 표기는 놓칩니다. 접근을 막는 검사에는 문자열 경로를 쓰세요. 값으로 거절하는 검사는 비교하기 전에 `java.text.Normalizer`로 합치세요. `ſ`와 `s`처럼 유니코드 대소문자 규칙으로만 같은 글자 때문에 접두사가 맞으면 `400`입니다. `app.ws` 라우트는 같은 규칙으로 맞추므로, 값을 캡처하지 않는 접두사의 미들웨어는 Upgrade에 그대로 실행됩니다. `Pattern`은 그 `Pattern`의 대소문자 규칙만 따릅니다.
- 마운트한 `Router` 안의 미들웨어도 라우트와 같은 값을 읽거나 `400`으로 거절합니다. 마운트 경로에 선택 구간이나 와일드카드가 있거나 마운트 경로가 목록이나 `Pattern`이면 `Router`가 시작하는 자리가 하나로 정해지지 않습니다. 이런 `Router` 안에서는 `%40`이나 `|`처럼 두 가지로 쓸 수 있는 글자를 접두사에 쓰지 마세요. 다른 표기로만 맞는 요청은 그 접두사가 값을 캡처하거나, `Router`를 붙인 것이거나, `mergeParams`로 바깥의 값을 물려받으면 `400`입니다. 이런 마운트 경로의 선택 구간에도 한글이나 공백을 `/회원{/%EA%B4%80%EB%A6%AC}`처럼 이스케이프해 적으세요. 그대로 적으면 이스케이프해야 맞는 요청이 `400`이 됩니다. 한글 접두사처럼 raw 경로가 아닌 표기로 닿은 `Router`에서는 경로에 반복 슬래시가 있거나 접두사에 `|`처럼 값을 자르는 위치를 하나로 정할 수 없는 글자가 있으면, 위의 세 경우에 raw 경로가 맞아도 `400`이 됩니다. `RouterPolicy`의 `mergeSlashes(true)`를 켜면 접두사도 라우트처럼 슬래시를 합친 경로와 비교하지만, 이렇게 닿은 `Router` 안에서는 반복 슬래시에 여전히 `400`으로 답합니다.
- 접두사는 경로의 앞부분만 보므로, 와일드카드나 선택 구간이 있는 접두사는 더 긴 라우트와 값을 다르게 자를 수 있습니다. `/w/a/b/c`에서 `use("/w/*dir/:id", ...)`의 `id`는 `c`이지만 라우트 `/w/*dir/:id{/:tab}`의 `id`는 `b`입니다. Express도 같습니다. 값으로 권한을 주는 검사는 `app.get("/w/*dir/:id{/:tab}", check, handler)`처럼 라우트에 함께 등록하세요. 그러면 핸들러와 같은 값을 읽습니다.
- 라우트가 이스케이프해서 적은 같은 경로와 접두사가 값을 다르게 자를 수 있으면, raw 경로가 맞더라도 그 요청은 `400`입니다. 접두사가 값을 캡처하거나 미들웨어가 있는 `Router`를 붙인 것일 때 그렇습니다. 선택 구간이나 목록에 `|`를 그대로 적은 접두사에 `|`가 그대로 온 요청, 한 요청에 `|`와 `%7C`가 섞여 온 경우, 값이 `x-7%2D`처럼 이스케이프한 구분 글자로 끝나는 경우가 여기에 듭니다. 앱에만 `mergeSlashes(true)`를 켜고 정책 없이 만든 `Router` 안에서는 반복 슬래시도 같은 이유로 `400`이 될 수 있습니다. `Pattern`에도 이런 글자는 이스케이프해 적으세요. 값을 캡처하는 `Pattern`은 어느 자리든 `|`와 `%7C`처럼 같은 글자가 두 표기로 섞인 요청을 `400`으로 거절합니다. 대소문자를 구분하는 정책(`RouterPolicy.strict()` 등)에서는 `%eb`와 `%EB`도 서로 다른 글자이므로, 라우트와 접두사의 이스케이프를 `%EB%AC%B8`처럼 대문자로 적으세요. 소문자로 적은 라우트는 접두사와 같은 경로로 보지 않으므로 검사와 다른 값을 읽을 수 있습니다.
- 목록 안의 `/`는 Express처럼 경로 `/`에만 맞고 아래 경로는 맡지 않습니다. 모든 경로를 맡기려면 `use(handler)`로 따로 등록하세요. 또 시작하는 자리가 정해지지 않은 `Router` 안의 검사는 `req.path()` 대신 캡처한 값을 비교하세요. `req.path()`는 라우트가 보는 나머지 경로와 다를 수 있습니다.
- 경로에 붙인 오류 미들웨어(네 인자)는 검사가 아니므로 raw 경로가 맞을 때만 실행됩니다.
- 이렇게 맞은 미들웨어의 `req.baseUrl()`과 `req.path()`는 정리한 경로를 나눈 것이고, 각 구간의 글자는 클라이언트가 보낸 그대로입니다. `req.originalUrl()`과 `req.rawPath()`는 바뀌지 않습니다.
- **Express와 다릅니다.** Express 5의 `use(path)`는 raw 경로만 비교합니다. 검사가 빠지는 것보다 더 실행되는 쪽이 안전하므로 일부러 다르게 했습니다. `%`, 백슬래시, ASCII가 아닌 글자, 반복 슬래시, 점으로 시작하는 구간이 없는 보통 경로에서는 차이가 없습니다.
- 검사하지 않고 스스로 응답하는 코드는 `use(path, ...)` 대신 라우트로 등록하거나 `ExactPathMiddleware`로 만드세요. `ExactPathMiddleware`는 raw 경로가 맞을 때만 실행되며, [`Proxy`](proxy.md)가 그렇습니다. `..`이 든 경로도 거절하지 않으므로, 여기서 권한을 주는 표시를 남기지 마세요. `/public/../private`이 `/public`의 표시를 얻습니다.
- 검사는 보호할 핸들러와 `staticFiles`보다 먼저 등록하세요. 핸들러 안에서 `req.path()` 문자열을 비교하는 검사는 이 규칙의 도움을 받지 못합니다.

### WebSocket과 미들웨어

WebSocket Upgrade는 같은 경로의 HTTP GET과 같은 미들웨어를 등록 순서대로 지납니다. `useAsync`, 목록·`Pattern`·`:param` 경로, 마운트한 `Router`의 미들웨어도 포함합니다. 라우트 콜백, `staticFiles`, 오류 미들웨어는 실행되지 않고, 연결된 뒤의 메시지에는 어떤 미들웨어도 실행되지 않습니다. 자세한 규칙은 [WebSocket](websocket.md#핸들러)에 있습니다.

## 오류 처리

### 예외를 던지면

동기 예외·`next.error(e)`·반환한 Deferred의 rejection은 현재 위치 **뒤**의 오류 레이어로 진행합니다. 일반 레이어를 건너뛰고 앞의 오류 핸들러를 다시 시작하지 않습니다.

```java
app.get("/users/:id", (req, res) -> {
    User user = users.findById(req.param("id"));
    if (user == null) throw new NotFoundException();   // 앱이 정의한 예외
    res.json(user);
});
```

### app.onError

기존 `ErrorHandler`는 세 인자이고 checked exception을 허용합니다.

```java
@FunctionalInterface
public interface ErrorHandler {
    void handle(Throwable error, Request req, Response res) throws Exception;
}
```

```java
app.onError((error, req, res) -> {
    if (res.isCommitted()) {   // 이미 보내기 시작했으면 덧쓰지 말고 끊습니다
        res.abort(error);
        return;
    }
    if (error instanceof HttpException) {   // 프레임워크가 던진 4xx와 앱이 던진 HttpException
        HttpException http = (HttpException) error;
        res.status(http.status()).send(http.code());
    } else {
        app.logger().error("Unhandled", error);
        res.status(500).send("Internal Server Error");
    }
});
```

`onError`는 listen 전에 설정하며 **등록된 위치**의 오류 레이어로 작동합니다. 이미 응답했으면 뒤 오류 핸들러를 자동 실행하지 않고, 응답하지 않으면 같은 오류를 계속 전달합니다. 콜백이 새 예외를 던지면 뒤의 오류 레이어로 그 예외가 갑니다. 위 예제의 앱 로깅은 앱이 추가한 로깅이며 프레임워크의 한 번 500 로깅과 별개입니다.

세 인자 `onError` 대신 네 인자 `ErrorMiddleware`를 `app.use((error, req, res, next) -> ...)` 또는 `app.use(path, errorMiddleware)`로 등록할 수 있습니다. `next.error(e)`는 전파/교체, `next.run()`은 정상 흐름 재개입니다. 이미 보낸 응답에 다른 오류 본문을 덧쓰지 않습니다. 늦은 오류는 로그·중단 경로로 가고 두 번째 commit을 하지 않습니다.

### 거부 응답 헤더

`HttpException.status()`는 400..599이고 `code()`는 기존 표준 코드 편의 값입니다. `UnsupportedMediaTypeException`은 415 하위 타입입니다. 상태를 구분하지 않고 모두 500으로 바꾸지 마세요. `withHeader(name, value)`는 같은 예외에 헤더를 추가하고 `headers()`는 순서 있는 읽기 전용 목록입니다.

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

일반 HTTP 최종 처리에서는 예외 헤더를 적용하고, 본문에 맞춰 Content-Encoding·Content-Language·Content-Range를 제거합니다. 명시 CORS의 개인정보 보호 규칙은 위와 같습니다. 이름/값 CR·LF 등 잘못된 헤더는 `IllegalArgumentException`이고 framing 헤더는 응답 작성자가 정합니다. 같은 이름을 여러 번 추가할 수 있으므로 매 요청 새 예외를 만드세요.

### 직접 쓰는 오류 응답에 예외 헤더 붙이기

오류 핸들러가 본문을 직접 쓰면 `HttpException`의 헤더는 저절로 붙지 않습니다. 본문을 쓰기 전에 `ResponseValues.errorHeaders(res, error)`를 부르세요. 모든 오류에서 먼저 핸들러나 미들웨어가 앞서 응답에 정한 `Content-Type`, `Content-Encoding`, `Content-Range`를 지웁니다. 직접 쓴 본문과 맞지 않기 때문입니다. 그다음 `HttpException`의 헤더를 붙이며, 헤더마다 앞서 정한 같은 이름의 헤더를 바꿉니다. 응답의 나머지 헤더는 그대로 둡니다. 예외의 `Content-Type`은 직접 쓴 본문과 맞지 않으므로 붙이지 않습니다. 그 요청에서 `app.cors`가 이미 실행됐으면 예외의 `Access-Control-*`와 `Vary` 헤더도 붙이지 않습니다. 이 핸들러는 라우트 뒤에 등록하세요. Express에서는 오류 핸들러의 `res.set(err.headers)`에 해당합니다.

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

### 표준 오류 형식

일반 HTTP 기본은 **HTML**입니다. 404는 HTML 이스케이프한 `Cannot METHOD /raw/path`, 오류는 `HttpException` 상태를, 그 외에는 이미 선택된 유효한 400..599 응답 상태를, 모두 아니면 500을 사용하고 본문에는 그 상태의 설명 문구만 담습니다. `Content-Type: text/html; charset=utf-8`, `Content-Security-Policy: default-src 'none'`, `X-Content-Type-Options: nosniff`와 UTF-8 바이트 길이를 보냅니다. HEAD는 같은 길이를 유지하고 본문을 보내지 않습니다. 예외의 클래스·메시지·stack trace는 [`app.errorDetails(true)`](defaults.md#기본-오류-본문과-노출-정보)를 켠 개발 환경에서만 보입니다. 클라이언트에 이유를 알리려면 앱 오류 핸들러에서 응답을 직접 보내세요.

다음 JSON은 **기존 표준 오류 확장 형식의 예**이며 일반 HTTP의 기본 응답 예가 아닙니다. pre-request 검증·수명주기 거부·보존된 WS/legacy 경로에서 이 형식이 남을 수 있습니다. `HttpException.code()`도 이 기본 HTML을 JSON으로 바꾸지 않습니다. 임의의 공개 표준 JSON 렌더러 API가 있다고 가정하지 말고 앱의 `onError`/`ErrorMiddleware`에서 `res.json(...)`을 명시하세요.

```json
{"error":{"code":"BAD_REQUEST","message":"Invalid JSON request","requestId":"..."}}
```

| 원인 | 상태 |
|---|---|
| 잘못된 참여 캡처·쿼리·JSON/폼 | 400 |
| 본문/업로드 한도 초과 | 413 |
| 지원하지 않는 Content-Type/charset | 415 |
| 일반 HTTP 최종 경로·메서드 미스 | 404 |
| 미처리 서버 예외 | 500 |
| 앱 수명주기 거부 | 503 + `Connection: close`, 기존 오류 프로필 |

전송 계층이 앱에 도달하기 전에 거부한 Host·프레이밍·과부하는 별도 평문/연결 종료 결과일 수 있습니다. 모든 400을 위 HTML이나 앱 `onError`가 만들지는 않습니다. [기본값과 보안](defaults.md)

## Deferred와 늦은 작업

`AsyncRouteHandler`는 `Deferred handle(Request, Response, Next) throws Exception`입니다. `getAsync(path, handler)`, `methodAsync(token, path, handler)`, `useAsync(path, handler)`를 사용합니다. 반환한 pending Deferred는 응답이 먼저 끝나도 명시적 요청 작업 lease를 보유합니다. 단순히 저장한 Request나 임의 스레드 자체가 이 lease를 만들지는 않습니다.

| Deferred API | 계약 |
|---|---|
| `new Deferred()` / `Deferred.pending()` | 미완료 결과 |
| `Deferred.resolved()` / `Deferred.rejected(error)` | 이미 결정된 결과 |
| `resolve()` / `reject(error)` | 최초 결정만 true. 이후 호출 false. null 오류는 거부 |
| `onRejected(FailureHandler)` | 원래 오류 관찰. 늦은 등록도 통지 |
| `onSettled(Runnable)` | 성공·실패 결정 관찰. 늦은 등록도 통지 |
| `isDone()` | 결정 여부 |

resolve는 **next나 응답 종료를 자동 호출하지 않습니다**. producer의 마지막 요청·업로드 접근이 끝난 뒤 결정하세요. 여러 lease는 모두 결정되거나 terminal 취소될 때까지 정리를 늦춥니다. observer는 내부 잠금 밖에서 실행되며 하나의 observer 예외가 나머지를 막지 않습니다. 결정 전에 등록된 rejection observer 뒤에 settlement observer가 실행되고, 늦은 rejection observer는 병행할 수 있습니다.

내장 어댑터와 코어는 `HttpExchange.retainRequest()`로 응답 전송 완료와 요청 입력/context 해제를 분리합니다. 요청 본문을 미리 읽겠다는 약속은 아닙니다. 조기 응답 뒤 첫 `req.body(...)`가 필요한 작업은 **반환한 pending Deferred** 안에서 보유하고 마지막 사용 후 결정하세요. 사용자 어댑터의 기본 retainRequest는 호환용 no-op이므로, 물리적 입력/context 보유는 사용자 구현이 제공해야 합니다. 강제 취소·timeout은 보유를 철회할 수 있고 종료된 입력을 다시 열지 않습니다. [수명주기](lifecycle.md), [Kotlin 예제](kotlin.md#deferred-작업과-요청-보유)

## 조기 응답 뒤 첫 본문 읽기

POST /work에 JSON 문자열 "hello"를 보냅니다. 설명용 Thread는 조기 202 뒤 본문을 처음 읽고 마지막 요청 접근 후 결정합니다. 실제 부하에서는 제한된 앱 관리 executor와 취소 정책을 쓰세요. 이미 보낸 응답의 rejection은 뒤 오류 처리로 넘기고 두 번째 JSON을 쓰지 않습니다.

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

## Capacitor·WebView 앱

[Capacitor](https://capacitorjs.com/) 앱은 웹 코드를 앱 안의 WebView에서 실행하므로, 요청의 `Origin`이 실제 도메인이 아닙니다. Capacitor 기본값은 iOS `capacitor://localhost`, Android `https://localhost`이고, `capacitor.config`의 `server.iosScheme`, `server.androidScheme`, `server.hostname`을 바꾸면 그 값도 바뀝니다. 앱이 보내는 출처를 HTTP용 `app.cors(...)`와 WebSocket용 `app.webSocket(...)` 양쪽에 나열합니다. CORS는 WebSocket upgrade에 적용되지 않으므로 둘은 따로 설정합니다.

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

- 사용자 정의 스킴(`capacitor://`, `ionic://` 등)에는 기본 포트가 없습니다. 포트까지 정확히 같아야 하므로 `capacitor://localhost:8100`은 `capacitor://localhost`와 일치하지 않습니다. 스킴과 호스트는 대소문자를 가리지 않습니다.
- 사용자 정의 스킴은 same-origin이 되지 않습니다. 목록에 넣지 않으면 HTTP 응답에는 CORS 허용 헤더가 붙지 않고, WebSocket upgrade는 403입니다.
- 경로·끝 슬래시·사용자 정보가 있는 값(`capacitor://localhost/`)은 `app.cors`에서 등록 오류이고, `app.webSocket`에서는 기동 때 경고를 남기고 어떤 요청과도 일치하지 않습니다.
- 개발 중 `npx cap run --livereload`처럼 개발 서버를 띄우면 출처가 그 서버의 `http://<IP>:<port>`가 되므로, 그 값도 함께 나열합니다.
- Express 대응: `app.use(cors({ origin: ["capacitor://localhost", "https://localhost"], credentials: true }))`와 `ws`의 `verifyClient`에서 Origin을 확인하는 것.
