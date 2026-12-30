# Request

[English](en/request.md) | [문서 목록](README.md)

`Request`는 Express의 `req`에 해당합니다. Express는 `req.params.id`처럼 속성으로 읽지만, NaruServe는 `req.param("id")`처럼 메서드로 읽습니다.

`Request`는 요청이 살아 있는 동안만 쓰세요. 응답을 먼저 보낸 뒤에도 본문이나 업로드를 읽어야 하면 `getAsync`·`methodAsync`·`useAsync`에서 아직 결정하지 않은 `Deferred`를 돌려주세요. 응답을 다 보냈다고 요청이 계속 살아 있다는 보장은 없습니다([Deferred의 요청 보유](#deferred의-요청-보유)).

## 요청 정보

| 메서드 | 반환 | Express | 설명 |
|---|---|---|---|
| `method()` | `Method` | — | 기존 아홉 enum. 확장 토큰에서는 IllegalStateException |
| `path()` | `String` | `req.path` | 현재 raw 경로. 쿼리 제외, 마운트 접두사는 제거 |
| `rawPath()` | `String` | `req.path` (디코딩 전) | 원래 raw 경로. 쿼리 제외, 마운트해도 변하지 않음 |
| `remoteAddress()` | `String` | `req.ip` | 접속한 상대 주소 |
| `isSecure()` | `boolean` | `req.secure` | TLS 연결이면 `true` |
| `socketAddress()` | `String` | `req.socket.remoteAddress` | 실제 연결 상대 주소. 프록시 설정과 무관 |
| `requestId()` | `String` | 없음(Express에는 기본 요청 ID가 없습니다) | 이 요청의 ID. 오류 본문·접근 로그와 같은 값 |
| `isFromTrustedProxy()` | `boolean` | `app.get('trust proxy fn')(req.socket.remoteAddress, 0)` | 앱의 프록시 신뢰 설정이 직접 연결한 상대를 믿으면 `true`. [프록시에서 온 요청](#프록시에서-온-요청) |

`remoteAddress()`와 `isSecure()`는 기본으로 `X-Forwarded-For` 같은 프록시 헤더를 보지 않습니다. 리버스 프록시 뒤에서 `app.trustProxy(true)`를 켜면 첫 `X-Forwarded-For` 헤더의 맨 왼쪽 값과 첫 `X-Forwarded-Proto` 값(`https`이면 `true`)을 씁니다. Express의 `app.set('trust proxy', true)`에 해당하며, 값은 검증하지 않으므로 그 헤더를 덮어쓰는 프록시 뒤에서만 켜세요. `Forwarded` 헤더는 읽지 않습니다. [서버 설정](app.md#서버-설정)

`trustProxy(true)`의 맨 왼쪽 값은 검증되지 않은, 클라이언트가 고를 수 있는 값입니다. 0.10.0 앱과의 호환을 위해 남겨 두었고, auth 모듈의 doctor는 `PROD`에서 이 설정을 FAIL로 보고합니다(R32). 프록시 뒤에서는 [`trustProxyHops`·`trustProxyCidrs`](app.md#프록시-신뢰)를 쓰세요.

홉 모드 `app.trustProxyHops(1)`(Express `app.set('trust proxy', 1)`)은 소켓 상대를 믿고 `X-Forwarded-For`의 오른쪽에서 n번째 항목을 `remoteAddress()`로 씁니다. 이 노드에 로드 밸런서를 거쳐서만 접속할 수 있을 때만 쓰세요. CIDR 모드 `app.trustProxyCidrs("10.0.0.0/8")`(Express의 CIDR 목록)는 소켓 상대가 신뢰 CIDR 안일 때만 믿고 오른쪽부터 그 밖의 첫 항목을 씁니다. 두 모드에서 `isSecure()`는 믿는 프록시의 `X-Forwarded-Proto`를 같은 위치로 읽고, 애매하면 `false`입니다. nginx는 `proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;`와 `proxy_set_header X-Forwarded-Proto $scheme;`를 쓰세요. 프록시가 `X-Forwarded-Proto`를 덮어쓰지 않고 그대로 넘기는 구성은 지원하지 않습니다. 자세한 규칙은 [프록시 신뢰](app.md#프록시-신뢰)에 있습니다.

`socketAddress()`는 `trustProxy`·`trustProxyHops`·`trustProxyCidrs`와 `X-Forwarded-*`·`Forwarded` 헤더의 프록시 설정과 헤더를 모두 무시하고 어댑터가 알려 준 연결 상대 주소를 그대로 돌려줍니다(`::1`도 바꾸지 않습니다). `remoteAddress()`는 프록시 신뢰 설정을 따릅니다. 로컬 요청인지 판단하려면 `socketAddress()`를 보세요.

`requestId()`는 디스패처가 요청마다 붙인 ID로, 미들웨어·마운트된 Router·라우트·오류 미들웨어 어디서 읽어도 같고, 자동 오류 응답의 표준 오류 본문의 `requestId`와 접근 로그의 `rid`와 같은 값입니다. WebSocket 업그레이드 요청도 `101` 전 미들웨어에서 그 핸드셰이크 줄의 `rid`를 읽습니다. 직접 JSON 오류를 쓸 때 이 값을 넣으면 로그와 맞출 수 있습니다.

## 경로 변수·쿼리·헤더

| 메서드 | 반환 | 없을 때 | Express |
|---|---|---|---|
| `param(name)` | `String` | IllegalArgumentException (빠진 선택 캡처 포함) | `req.params.name` |
| `query(name)` | `String` | `null` | `req.query.name` |
| `queries(name)` | `List<String>` | 빈 리스트 | `req.query.name` (배열) |
| `header(name)` | `String` | `null` | `req.get(name)` |
| `headers(name)` | `List<String>` | 빈 리스트 | — |
| `headerNames()` | `Set<String>` | 빈 집합 | `Object.keys(req.headers)` |
| `rawHeaders()` | `List<Map.Entry<String, String>>` | 빈 리스트 | `req.rawHeaders` |

- 참여한 경로 캡처는 정확히 한 번 디코딩하지만 pathname 자체는 raw입니다. 쿼리는 별도 쿼리 디코더로 읽고 헤더 값은 URL 디코딩하지 않습니다. 숫자는 아래의 `queryInt`·`paramInt` 등으로 읽거나 직접 검증해 변환합니다.
- 같은 이름이 여러 번 오면 `query`/`header`는 첫 번째 값을, `queries`/`headers`는 모든 값을 돌려줍니다.
- 헤더 이름은 대소문자를 구분하지 않습니다.
- 모든 헤더를 훑어보려면 `headerNames()`와 `rawHeaders()`를 쓰세요. [헤더 목록](#헤더-목록)

```java
// GET /users/42/posts?page=2&tag=a&tag=b
app.get("/users/:id/posts", (req, res) -> {
    String id = req.param("id");                    // "42"
    String pageText = req.query("page");            // "2"
    int page = pageText == null ? 1 : Integer.parseInt(pageText);
    List<String> tags = req.queries("tag");         // ["a", "b"]
    String token = req.header("authorization");     // 대소문자 무시
    res.json(postService.find(id, page, tags));
});
```

잘못된 숫자로 `Integer.parseInt`가 실패하면 `NumberFormatException`이 오류 처리로 가서 `500`이 됩니다. 사용자 입력 오류는 직접 검사해 `400`으로 답하세요.

## 입력 검증 편의 함수

| 호출 | 동작 |
|---|---|
| `req.requireQuery("name")` | 쿼리 필수값. 누락·빈 문자열·공백뿐이면 `400` |
| `req.requireHeader("Authorization")` | 헤더 필수값. 누락·빈 값이면 `400` |
| `req.requireForm("name")` | 폼 필수값. 누락·빈 값이면 `400` |
| `req.requireFile("file")` | 필수 업로드. 파일이 없거나 0바이트이면 `400` |
| `req.queryInt("page", 1)` | 쿼리가 없으면 1, 숫자 형식 오류·32비트 범위 초과이면 `400` |
| `req.formInt("count", 1)` | 폼 필드가 없으면 1, 잘못된 숫자는 `400` |
| `req.paramInt("id")` | 경로 변수를 정수로 읽고 잘못된 숫자는 `400` |

숫자 기본값은 누락된 값에만 적용합니다. 빈 문자열, 소수, 공백이 붙은 숫자는 오류입니다. 음수는 유효한 정수이며, 양수만 허용하는 등 업무상 범위는 앱에서 검사합니다. 선언하지 않은 경로 변수 이름은 프로그래밍 오류입니다. 빠질 수 있는 선택 캡처는 paramOrNull로 확인하고 기본값을 고르세요. paramInt가 기본값을 제공하지는 않습니다. 필수 문자열은 검사 후 원래 값을 그대로 반환합니다.

## 본문

본문을 받은 그대로의 바이트로 읽으려면 [원시 본문 스트림](#원시-본문-스트림)을 쓰세요.

### JSON

| 메서드 | 설명 |
|---|---|
| `body(Class<T> type)` | JSON 본문을 `type`으로 읽습니다. |
| `body(TypeRef<T> type)` | `List<User>` 같은 제네릭 타입으로 읽습니다. |

```java
User user = req.body(User.class);
List<User> users = req.body(new TypeRef<List<User>>() {});
```

위 두 줄은 서로 다른 요청 본문 타입을 읽는 대안입니다. 한 요청에서 두 줄을 연속 실행하면 두 번째 호출은 `BodyAlreadyConsumedException`을 던집니다.

- `Content-Type`이 `application/json` 또는 `application/<이름>+json`(예: `application/merge-patch+json`)일 때만 읽습니다.
- 본문은 UTF-8로만 읽습니다. `charset` 파라미터가 있으면 `utf-8`(대소문자 무관)이어야 하고, 다른 charset(예: `charset=iso-8859-1`)은 Express body-parser처럼 `415`입니다. 잘못된 UTF-8 바이트는 `400`입니다.
- 본문 맨 앞의 UTF-8 BOM(`EF BB BF`) 하나는 기본 Gson 코덱이 건너뛰므로, Express body-parser처럼 BOM이 붙은 본문도 읽힙니다. BOM이 두 번 이상이면 `400`입니다. 직접 만든 `JsonCodec`에서는 BOM 처리를 그 코덱이 정합니다.
- 본문이 JSON `null`이면 `null`을 돌려줍니다(`@Nullable`). 빈 본문은 `null`이 아니라 `400`입니다.
- Express의 `req.body`처럼 타입 없이 아무 Map으로 바꾸지 않습니다. 필요하면 `req.body(Map.class)`를 쓰세요. 기본 Gson에서는 숫자가 `Double`(`42` → `42.0`)로, 중첩 객체가 `Map`으로 들어옵니다.
- `jsonTree()`/`jsonMap()`은 없습니다. 타입 없는 값은 `req.body(Map.class)`로 읽습니다. 이렇게 정한 이유는 JSON 트리 타입을 공개 API에 두면 Gson 같은 특정 JSON 라이브러리의 타입이 드러나거나 별도 트리 모델을 하나 더 만들어야 하기 때문입니다.
- JSON 엔진과 설정은 [JSON](json.md).
- `req.body(...)`, `req.cookie(...)`, `req.getCookies()`와 `res.json(...)`, `res.addCookie(...)`는 인터페이스의 default 메서드입니다. 테스트용으로 `Request`/`Response`를 직접 구현하고 이 메서드를 재정의하지 않으면 `UnsupportedOperationException`을 던집니다. 이전 버전에 맞춰 만든 구현이 그대로 컴파일되게 하려는 것입니다.

| 상황 | 결과 |
|---|---|
| `Content-Type`이 JSON이 아님, `charset`이 UTF-8이 아님 | `415` |
| JSON 문법 오류, 값 뒤의 다른 데이터, 빈 본문, 잘못된 UTF-8 | `400` (`BAD_REQUEST`) |
| 본문이 한도(기본 1 MiB, `app.jsonLimit(bytes)`)를 넘음 | `413` |
| 중첩 깊이가 한도(기본 64)를 넘음 | `400` |
| 다른 타입으로 읽거나 JSON·폼을 혼용함 | `BodyAlreadyConsumedException` |

### 폼과 파일

| 메서드 | 반환 | 없을 때 | 설명 |
|---|---|---|---|
| `form(name)` | `String` | `null` | `application/x-www-form-urlencoded` 또는 multipart의 텍스트 필드 |
| `file(name)` | `UploadFile` | `null` | multipart 파일 하나 |
| `files(name)` | `List<UploadFile>` | 빈 리스트 | 같은 이름의 파일 여러 개 |
| `parts()` | `List<UploadFile>` | 빈 리스트 | multipart의 모든 파트를 본문 순서대로. 텍스트 필드도 포함하며, 텍스트 필드는 `filename()`이 `null`입니다 |

`parts()`가 텍스트 필드도 `UploadFile`로 돌려주는 이유는 파트 하나를 한 타입으로 다뤄 본문 순서를 그대로 보여 주기 위해서입니다.

| 설정 | 기본값 | Express | 설명 |
|---|---|---|---|
| `app.formLimit(bytes)` | 1 MiB | `express.urlencoded({ limit })` | urlencoded 본문의 최대 크기이자, 한 요청의 multipart 텍스트 필드 내용 합계 한도입니다. 범위는 1 – 1073741824(1 GiB)이고, 넘는 요청은 `413`입니다 |
| `app.parameterLimit(count)` | 1000 | `express.urlencoded({ parameterLimit })` | urlencoded 본문 하나와 쿼리 문자열 하나에 담을 수 있는 이름-값 쌍 수입니다. 같은 이름을 되풀이해도 하나씩 셉니다. 범위는 1 – 1000000이고, 넘으면 폼은 `413`, 쿼리는 `400`입니다. Express는 한도를 넘은 쿼리 쌍을 말없이 버리지만, 버려진 값 때문에 요청의 뜻이 달라질 수 있어 거절합니다 |

`jsonLimit`과 같은 모양으로 `formLimit`이라는 이름을 정한 이유는 Express의 `express.json({ limit })`/`express.urlencoded({ limit })` 짝을 그대로 옮기기 위해서입니다.

```java
app.formLimit(2L * 1024 * 1024);   // 2 MiB

app.post("/profile", (req, res) -> {
    String name = req.form("name");                  // 텍스트 필드
    UploadFile avatar = req.file("avatar");          // 파일 하나, 없으면 null
    List<UploadFile> photos = req.files("photos");   // 같은 이름의 파일 여러 개
    int fields = 0;
    for (UploadFile part : req.parts()) {            // 텍스트 필드도 포함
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

[파일 업로드](multipart.md)

### JSON 본문은 같은 타입으로 재사용합니다

요청 본문 스트림은 한 번 읽습니다. 성공한 `body(...)` 결과는 같은 타입이면 null을 포함해 다시 조회할 수 있습니다. 다른 타입으로 읽거나 `form(...)`과 혼용하면 `BodyAlreadyConsumedException`입니다.
같은 방식의 `form`/`file`/`files`/`parts`는 처음 호출할 때 한 번 파싱하고 그 결과를 함께 씁니다.

```java
User user = req.body(User.class);   // 한 번 읽고
validate(user);                     // 변수로 넘깁니다
service.save(user);
```

크기 한도는 파싱을 시작하기 전부터 적용됩니다. 한도는 [기본값과 보안](defaults.md).

## Cookie

| 메서드 | 반환 | 없을 때 |
|---|---|---|
| `cookie(name)` | `Cookie` | `null` |
| `getCookies()` | `Cookie[]` | 빈 배열 |

```java
Cookie session = req.cookie("session");
if (session != null) {
    String token = session.getValue();
}
```

요청 쿠키에는 `HttpOnly`, `Secure`, `SameSite` 같은 속성이 오지 않습니다. 브라우저는 이름과 값만 보냅니다. 요청에서 읽은 `Cookie`의 그런 속성값을 믿지 마세요. [Cookie](cookie.md)

## 요청 속성

Express에서 `req.user = user`나 `res.locals.user = user`로 미들웨어끼리 값을 넘기던 것을 `attribute`로 합니다. 로그인한 사용자는 [auth](auth.md)를 붙이면 `auth.user(req)`로 읽습니다.

| 메서드 | 설명 |
|---|---|
| `attribute(key, value)` | 값 저장. `value`가 `null`이면 지웁니다 |
| `attributeAs(key, Class<T> type)` | 값 읽기. 없으면 `null` |
| `removeAttribute(key)` | 명시적으로 지웁니다. 없는 키도 괜찮습니다 |

```java
app.use((req, res, next) -> {
    req.attribute("user", sessions.userFor(req.header("Authorization")));   // sessions: 앱의 서비스
    next.run();
});

app.get("/me", (req, res) -> {
    User user = req.attributeAs("user", User.class);
    res.json(user);
});
```

요청 속성은 그 요청이 끝나면 사라집니다. 다른 요청과 공유되지 않습니다.
저장된 값이 `type`이 아니면 `ClassCastException`이 납니다. `int.class`나 Kotlin의 `Int::class.java` 같은 기본형 클래스는 래퍼 타입(`Integer`)으로 읽습니다.

`attribute(key, null)`은 캐스팅 없이 값을 지웁니다. 명시적인 삭제는 `removeAttribute(key)`, 타입 지정 조회는 `attributeAs(key, type)`를 사용합니다.

```java
Object none = null;
req.attribute("user", none);                       // "user" 속성을 지웁니다
String left = req.attributeAs("user", String.class); // null
```

Kotlin:

```kotlin
req.attribute("user", null)                // "user" 속성을 지웁니다
val left = req.attributeAs("user", String::class.java)
```

## 서비스와 앱 전역 값

| 메서드 | 반환 | 설명 |
|---|---|---|
| `service(Class<T> type)` | `T` | `onStart`에서 등록한 서비스. 없으면 `ServiceNotFoundException` |
| `application()` | `ApplicationContext` | 앱 전역 속성과 서비스 저장소 |

```java
app.get("/users", (req, res) -> {
    UserService users = req.service(UserService.class);
    res.json(users.findAll());
});

String version = req.application().attributeAs("appVersion", String.class);
```

모든 요청이 같은 서비스 객체를 씁니다. 서비스 안의 공유 상태는 스레드 안전해야 합니다. [수명주기와 서비스](lifecycle.md)

## SSE

| 메서드 | 반환 | 없을 때 |
|---|---|---|
| `lastEventId()` | `String` | `null` |

`Last-Event-ID` 헤더 값입니다. EventSource가 재접속할 때 보냅니다. [SSE](sse.md)

## 마운트와 경로 뷰

| 메서드 | 일반 HTTP의 의미 |
|---|---|
| `methodToken()` | COPY/PROPFIND를 포함한 실제 메서드. 확장 토큰에서는 method() 대신 사용 |
| `rawPath()` | 원래 raw pathname. 쿼리 제외, 마운트해도 불변 |
| `path()` | 소비한 마운트 접두사를 뺀 현재 raw 경로 |
| `url()` | 현재 raw 경로와 원래 raw 쿼리. 빈 쿼리는 끝의 ?도 보존 |
| `originalUrl()` | 원래 raw 경로·쿼리. 마운트해도 불변 |
| `baseUrl()` | 실제로 매칭한 raw 마운트 접두사의 누적. 최상위에서는 빈 문자열 |

`/api/users/a%2Fb?x=%2B`를 `/api`에 마운트한 안에서는 path가 `/users/a%2Fb`, url이 `/users/a%2Fb?x=%2B`, baseUrl이 `/api`, originalUrl이 `/api/users/a%2Fb?x=%2B`입니다. 매칭한 `:id`는 `a/b`이고 원래 rawPath는 `/api/users/a%2Fb`입니다. 접두사 미들웨어도 콜백 안에서 제거된 뷰를 보고 자식에서 나가면 부모 뷰를 복원합니다. 본문 캐시·속성·쿠키·서비스는 모두 같은 요청 객체입니다. 같은 라우터에서 계속한 뒤의 뷰를 일괄 옛 상태로 되돌리지 않습니다.

캡처만 디코딩하므로 리터럴 `%ZZ`는 리터럴 경로와 맞을 수 있지만 `%ZZ`를 캡처하면 400입니다. 경로 캡처는 +를 유지하고 쿼리 디코딩은 +를 공백으로 봅니다. 일반 HTTP 캡처에 인코딩된 슬래시가 들어갈 수 있습니다. 정적 파일 containment·WS 업그레이드 경로 제한·전송 Host/프레이밍 검증은 별도의 엄격한 경계입니다.

## 파라미터 형태와 전처리

| 메서드 | 반환/동작 |
|---|---|
| `param(name)` | scalar/list의 첫 값. 없는 이름은 IllegalArgumentException |
| `paramOrNull(name)` | 첫 값, 없으면 null |
| `paramValues(name)` | 불변 scalar singleton 또는 wildcard 조각 목록. 없으면 빈 목록 |
| `pathParams()` | 불변 Map. scalar는 String, wildcard는 불변 List<String>. 빠진 선택 값은 없음 |
| `param(name, value)` | 디코딩된 scalar 변경. null은 삭제 |
| `paramValues(name, values)` | 디코딩된 조각들의 불변 복사본으로 변경 |

패턴에 선언된 선택 `:id`라도 실제 매칭에서 빠지면 값이 없습니다. `/files/*parts`가 `a%2Fb/c`를 잡으면 먼저 분할하므로 `["a/b", "c"]`입니다. 세그먼트 하나인 wildcard도 pathParams에서는 리스트이므로 길이로 종류를 추측하지 마세요. 중복 이름은 실제 참여한 마지막 바인딩이 형태를 정합니다. scalar 편의 조회만으로 컬렉션 관찰을 대신하지 마세요.

`Router.create(true)`는 부모 파라미터를 합칩니다. 이름 충돌은 자식이 이기고 숫자 키는 라우팅 병합 규칙을 따릅니다. param 훅은 존재하는 지역 캡처에만 실행됩니다. setter로 후속 값을 전처리하세요. 훅은 원래 디코딩된 캡처 값을 받고 캐시는 변경한 값과 제어 결과를 보존합니다. [라우팅](routing.md#독립-router-마운트와-param-훅)

## Deferred의 요청 보유

미완료 콜백은 반환한 뒤 나중에 재개할 수 있습니다. 응답한 뒤에도 body/input/upload가 필요한 작업은 AsyncRouteHandler에서 pending Deferred를 반환하세요. 마지막 사용 뒤 결정하며 resolve는 응답을 끝내거나 계속하지 않습니다. 여러 pending 결과는 별도 lease를 보유하고 abort·timeout·종료 취소가 철회할 수 있습니다. 내장 어댑터 보유는 소유 중인 미독 입력/context를 지키며 본문을 미리 읽는 동작이 아닙니다. 사용자 어댑터의 호환용 no-op은 물리적 보유를 제공하지 않습니다. 최종 정리 뒤 관계없는 작업에 Request를 보관하지 마세요. [Deferred](middleware.md#deferred와-늦은-작업), [수명주기](lifecycle.md)

## 선택 와일드카드 예제

/files에서는 키가 없고 빈 목록을 응답합니다. /files/a%2Fb/c에서는 불변 목록 ["a/b", "c"]를 응답합니다. bindings는 scalar/list 형태를 관찰하는 불변 Map입니다.

```java
app.get("/files{/*parts}", (request, response) -> {
    Map<String, Object> bindings = request.pathParams();
    List<String> parts = request.paramValues("parts");
    String optional = request.paramOrNull("parts");
    response.json(parts);
});
```

## 연결 주소와 요청 ID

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

## 원시 본문 스트림

`req.bodyStream()`과 `req.bodyStream(maxBytes)`는 요청 본문을 받은 그대로 읽는 `InputStream`을 돌려줍니다. Express에서 `req`를 스트림으로 읽던 것(`req.on('data', ...)`, `req.pipe(...)`)에 해당하고, 라우트마다 한도를 정하는 `bodyStream(maxBytes)`는 `express.raw({ limit })`에 해당합니다. Webhook 서명 검사나 파일 전달처럼 본문을 가공하지 않고 써야 할 때 씁니다.

| 메서드 | 반환 | Express | 한도 |
|---|---|---|---|
| `bodyStream()` | `InputStream` | `req` 스트림 | `app.rawBodyLimit(bytes)`(기본 1 MiB) |
| `bodyStream(maxBytes)` | `InputStream` | `express.raw({ limit })` | 이 호출에만 쓰는 `maxBytes` |

- **받은 그대로**: chunked 전송 코딩만 벗기고 `Content-Encoding`(예: gzip)은 풀지 않습니다. JSON의 공백과 줄바꿈, 바이너리 바이트, urlencoded 본문도 바꾸지 않습니다.
- **본문이 없을 때**: `null`이 아닌 빈 스트림을 돌려줍니다. 첫 `read()`가 `-1`입니다.
- **한도**: `bodyStream()`의 한도는 `app.rawBodyLimit(bytes)`이고([원시 본문 한도](app.md#원시-본문-한도)), `bodyStream(maxBytes)`는 그 호출에만 `maxBytes`를 한도로 씁니다. `maxBytes`의 범위는 `1..1099511627776`(1 TiB)이고 밖이면 `IllegalArgumentException`입니다. 한도를 넘었을 때는 [한도를 넘은 원시 본문](#한도를-넘은-원시-본문)을 보세요.
- **한 번 읽기**: 본문은 한 번만 읽습니다. `bodyStream`이 스트림을 돌려준 뒤에는 한 바이트도 읽지 않았어도 `body(...)`, `form(...)`, `parts()`가 `BodyAlreadyConsumedException`을 던집니다. 반대로 `body(...)`가 본문을 읽은 뒤에 부른 `bodyStream`도 `BodyAlreadyConsumedException`입니다. `Content-Type`이 JSON인 요청에서 `form(...)`과 `parts()`는 본문을 읽지 않으므로 그 뒤의 `bodyStream()`은 본문 전체를 돌려줍니다.
- **다시 부를 때**: 스트림에서 아무것도 소비하지 않았으면 같은 한도로 다시 부르면 같은 스트림 객체를 돌려주고, 다른 한도로 부르면 `IllegalStateException`입니다. `bodyStream()`은 앱의 `rawBodyLimit`을 넘긴 `bodyStream(maxBytes)`와 같은 한도로 봅니다. 한 바이트 이상을 돌려준 `read`, 앞으로 나아간 `skip`, `close` 가운데 하나라도 있었으면 그 뒤의 호출은 한도와 상관없이 `BodyAlreadyConsumedException`입니다. `available()`은 소비로 세지 않습니다.
- **정리**: 핸들러가 끝까지 읽지 않았거나 닫지 않은 스트림은 응답이 끝난 뒤 요청 정리에서 프레임워크가 닫습니다. `try`-with-resources(Kotlin은 `use`)로 직접 닫아도 됩니다.

```java
app.post("/webhook", (req, res) -> {
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    try (InputStream in = req.bodyStream()) {                        // 앱의 rawBodyLimit
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            raw.write(buf, 0, n);
        }
    }
    res.send("received " + raw.size() + " bytes");
});

app.put("/backup", (req, res) -> {
    long size = 0;
    try (InputStream in = req.bodyStream(64L * 1024 * 1024)) {       // 이 호출에만 64 MiB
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

## 한도를 넘은 원시 본문

`bodyStream`으로 읽는 본문이 한도를 넘으면 예외가 두 가지 모양으로 옵니다.

| 상황 | 예외 | 던지는 곳 |
|---|---|---|
| 선언한 `Content-Length`가 한도보다 큼 | `status()`가 `413`인 `HttpException` | `bodyStream` 호출 자체. 본문을 한 바이트도 읽기 전에 던집니다 |
| 길이를 선언하지 않은 본문(chunked)이 한도를 넘음 | `BodyTooLargeException`(`IOException`의 하위 클래스, `limit()`은 넘은 한도) | 스트림. 한도까지의 바이트는 그대로 읽히고, 한도를 넘는 바이트를 읽으려는 `read`가 던집니다 |

`onError`에서 본문 한도 초과를 알아보려면 두 모양을 모두 확인하세요. 감싸지 않은 채 핸들러 밖으로 나간 `BodyTooLargeException`은 `413` 응답이 되고, `onError`는 그 예외 객체를 그대로 받습니다. `onError`가 응답하지 않으면 이 `413`은 공통 HTTP 기본 오류 페이지입니다. 본문은 상태 문구 `Payload Too Large`만 담은 `text/html; charset=utf-8`이고, `code`가 있는 JSON 오류 본문이 아닙니다([기본 오류 본문과 노출 정보](defaults.md#기본-오류-본문과-노출-정보)). 이 `413`은 `500`이 아니므로 앱 로거에 기록하지 않습니다. JSON이나 다른 본문으로 답하려면 아래 예처럼 `onError`에서 직접 응답하세요. 다른 예외로 감싼 것(예: `new RuntimeException(e)`)은 일반 예외로 처리되어 `500`이 됩니다(감싼 예외가 `HttpException`이면 그 예외의 상태입니다). `onError`가 응답하지 않으면 오류는 다음 오류 처리로 넘어갑니다([app.onError](middleware.md#apponerror)).

TinyHttpd 어댑터는 `413`으로 답한 뒤 아직 읽지 않은 본문이 65536바이트보다 많으면 연결을 닫습니다. 그래서 큰 본문을 아직 보내고 있는 클라이언트는 `413` 응답 대신 연결 재설정(connection reset)을 볼 수 있습니다.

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

`com.snoworca.naruserve.BodyTooLargeException`은 본문이 바이트 한도를 넘었다는 공개 예외입니다(0.12.0부터 공개). Express에서 해당하는 것은 `raw-body`(`body-parser`와 `express.raw`·`express.json`이 씁니다)가 한도를 넘은 본문에 내는 오류, 곧 `http-errors`의 `PayloadTooLargeError`입니다. 그 오류는 `err.status`가 `413`, `err.type`이 `'entity.too.large'`이고 `err.limit`에 한도를 담습니다. `limit()`은 Express의 `err.limit`에 해당합니다.

| 생성자·메서드 | 반환 | 내용 |
|---|---|---|
| `new BodyTooLargeException(long limit)` | — | 공개 생성자. `limit`은 본문이 넘은 바이트 한도이고, 메시지(`getMessage()`)는 `request body exceeds the limit of <limit> bytes`입니다 |
| `limit()` | `long` | 생성자에 넘긴 바이트 한도 |

- `IOException`의 하위 클래스(`final`)이고 `HttpException`이 아니므로 `status()`가 없습니다. 감싸지 않은 채 오류 흐름에 오면 프레임워크가 `413`으로 답합니다(위 설명과 같습니다).
- 프레임워크는 `bodyStream()`·`bodyStream(maxBytes)`가 돌려준 스트림에서, 길이를 선언하지 않은 본문의 한도를 넘는 바이트를 읽으려는 `read`에서 던집니다. 선언한 `Content-Length`가 한도를 넘으면 이 예외가 아니라 `bodyStream` 호출이 `413` `HttpException`을 던지고, `body(...)`, `form(...)`, `parts()`는 한도를 넘으면 이 예외가 아니라 `413` `HttpException`을 던집니다.
- 생성자가 공개이므로 앱이 스트림을 읽으며 직접 센 한도를 넘었을 때 던져 같은 `413`을 받을 수 있고, 테스트에서 직접 만들어 `onError`를 시험할 수도 있습니다.

```java
app.put("/avatar", (req, res) -> {
    long quota = 256 * 1024;                                         // 스트림 한도(1 MiB)보다 작은 앱의 한도
    long size = 0;
    try (InputStream in = req.bodyStream(1024 * 1024)) {
        byte[] buf = new byte[8192];
        for (int n = in.read(buf); n != -1; n = in.read(buf)) {
            size += n;
            if (size > quota) {
                throw new BodyTooLargeException(quota);              // 감싸지 않고 던지면 413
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
    val quota = 256L * 1024                                          // 스트림 한도(1 MiB)보다 작은 앱의 한도
    var size = 0L
    req.bodyStream(1024L * 1024).use { input ->
        val buf = ByteArray(8192)
        var n = input.read(buf)
        while (n != -1) {
            size += n
            if (size > quota) {
                throw BodyTooLargeException(quota)                   // 감싸지 않고 던지면 413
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

## 헤더 목록

`req.headerNames()`는 Express `Object.keys(req.headers)`에 해당하고, `req.rawHeaders()`는 Express `req.rawHeaders`에 해당합니다. Express의 `req.rawHeaders`는 이름과 값이 번갈아 오는 배열이지만 `rawHeaders()`는 이름·값 쌍(`Map.Entry`)의 목록입니다.

| 메서드 | 반환 | 내용 |
|---|---|---|
| `headerNames()` | `Set<String>` | 소문자로 바꾼 이름. 대소문자만 다른 이름은 하나로 모으고, 처음 온 순서를 따릅니다 |
| `rawHeaders()` | `List<Map.Entry<String, String>>` | 헤더 줄마다 이름·값 쌍 하나. 대소문자와 중복을 그대로 둡니다(서블릿 어댑터는 아래 참고) |

- 두 결과 모두 어댑터가 알려 준 순서를 따릅니다. 이름은 로캘과 상관없이 글자마다 소문자로 바꿉니다.
- 두 결과 모두 수정할 수 없습니다. `add`, `remove`, `set`, 원소의 `setValue`는 `UnsupportedOperationException`을 던집니다.
- 이름마다의 값은 `headers(name)`과 같습니다. 반복된 헤더의 값도 모두 남습니다.
- TinyHttpd 어댑터는 받은 줄의 순서와 대소문자를 그대로 알립니다. 서블릿 어댑터에서는 컨테이너가 헤더 이름을 열거하는 순서대로 이름마다 값을 묶어 알리므로, 같은 이름의 줄이 떨어져 와도 붙어서 나옵니다. 이때 값마다 컨테이너가 열거한 이름 표기를 쓰므로, 같은 이름을 다른 대소문자로 보낸 줄의 표기는 남지 않습니다.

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

## 프록시에서 온 요청

`req.isFromTrustedProxy()`는 앱의 프록시 신뢰 설정이 직접 연결한 상대(`req.socketAddress()`)를 믿는지 알려 줍니다. `true`이면 `remoteAddress()`와 `isSecure()`가 전달 헤더를 따릅니다. Express `app.get('trust proxy fn')(req.socket.remoteAddress, 0)`에 해당하고, Kotlin에서는 `req.isFromTrustedProxy` 속성으로 읽습니다. 신뢰하지 않는 상대가 보낸 `X-Forwarded-*` 헤더를 다음 서버로 넘길지 정할 때 씁니다. 설정은 [프록시 신뢰](app.md#프록시-신뢰)에 있습니다.

| 앱 설정 | `isFromTrustedProxy()` |
|---|---|
| 신뢰 설정 없음 | `false` |
| `trustProxyHops(0)` | `false` |
| 빈 `trustProxyCidrs()` | `false` |
| `trustProxyHops(n)`, n ≥ 1 | `true` |
| 레거시 `trustProxy(true)` | `true` |
| `trustProxyCidrs(...)` | 직접 연결한 상대(`socketAddress()`)가 목록의 CIDR 안일 때만 `true` |

`trustProxyCidrs(...)`에서 직접 연결한 상대의 주소를 IPv4·IPv6 주소로 읽을 수 없으면 `false`입니다. `remoteAddress()`가 전달 헤더를 따를지 정할 때와 같은 판단을 씁니다.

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

## 바꾸기 전에 조건 확인

`req.checkPreconditions(...)`는 리소스를 바꾸기 전에 요청의 조건부 헤더를 리소스의 현재 상태와 비교해, 다른 클라이언트의 변경을 덮어쓰는 일을 막습니다. Express에는 해당하는 메서드가 없고, Express 앱은 `req.headers['if-match']`를 직접 비교합니다.

| 메서드 | 비교하는 현재 상태 |
|---|---|
| `checkPreconditions(etag, lastModified)` | 앱이 넘긴 `ETag`와 수정 시각 |
| `checkPreconditions(file)` | `res.file(file)`이 보내는 `ETag`와 수정 시각 |

- **결과**: 조건이 맞거나 조건부 헤더가 없으면 그대로 반환하고, 맞지 않으면 상태 `412`인 `HttpException`을 던집니다. 본문은 읽지 않으므로 본문을 읽거나 무엇을 쓰기 전에 부르세요.
- **평가 순서**: `If-Match`를 보고, 없으면 `If-Unmodified-Since`를 봅니다. `GET`과 `HEAD`가 아닌 메서드에서는 그다음에 `If-None-Match`도 보며, 태그가 맞으면 `412`입니다.
- **생성 전용**: `GET`과 `HEAD`가 아닌 메서드에서 `If-None-Match: *`는 리소스가 없을 때만 통과합니다. 이 헤더를 보낸 `PUT`은 새로 만들기만 하고 있는 것을 덮어쓰지 않습니다.
- **`etag`**: 큰따옴표까지 포함한 엔터티 태그입니다(Java로 `"\"v1\""`, 약한 태그는 `"W/\"v1\""`). `null`은 태그를 모른다는 뜻이고, 이때 `If-Match`는 `*`만 맞습니다.
- **`lastModified`**: 에포크 밀리초입니다. `-1`은 시각을 모른다는 뜻이고, 이때 `If-Unmodified-Since`는 무시합니다.
- **`(null, -1)`**: 둘을 함께 넘기면 리소스가 없다는 뜻입니다. 이때 `If-Match`는 `*`여도 `412`입니다.
- **파일 형태**: 없는 파일은 `(null, -1)`과 같습니다. 디렉터리처럼 있지만 `res.file`이 거부하는 것은 태그를 모르는 리소스입니다.
- **잘못된 인자**: 큰따옴표로 감싸지 않은 `etag`와 `-1`보다 작은 `lastModified`는 `IllegalArgumentException`입니다.
- **잠금은 앱의 몫**: 이 메서드는 부른 순간만 확인하고, 확인과 쓰기는 원자적이지 않습니다. 앱이 확인과 쓰기를 함께 감싸는 잠금을 직접 잡고, 같은 리소스를 바꾸는 코드는 모두 그 잠금을 써야 합니다.

아래 예제는 파일 하나를 바꾸고 지웁니다. 본문을 받다가 실패하면 파일이 일부만 쓰인 채 남으므로, 중요한 파일은 임시 파일에 쓴 뒤 이름을 바꾸세요.

```java
File note = new File("note.txt");
Object lock = new Object();                      // 이 파일을 바꾸는 코드는 모두 이 잠금을 씁니다

app.put("/note", (req, res) -> {
    synchronized (lock) {
        req.checkPreconditions(note);            // 본문을 읽기 전에 412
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

## 업로드 속도와 진행 상황

`req.throttle(bytesPerSecond)`는 `req.bodyStream()`으로 본문을 읽는 속도를 제한하고, `req.onProgress(listener)`는 읽는 동안 진행 상황을 알려 줍니다. Express에는 해당하는 메서드가 없고, Express 앱은 변환 스트림을 거쳐 `pipe`합니다. 응답 본문에는 [`res.throttle`과 `res.onProgress`](response.md#전송-속도와-진행-상황)를 씁니다.

- **범위**: `bytesPerSecond`는 `1..1099511627776`(초당 1 TiB)이고 밖이면 `IllegalArgumentException`입니다.
- **기본값**: 부르지 않으면 속도 제한도 리스너도 없습니다. 다시 부르면 마지막 호출이 앞의 것을 대신합니다.
- **부를 수 있는 때**: `bodyStream`을 부르기 전입니다. `bodyStream`을 부른 뒤에는 `IllegalStateException`입니다.
- **적용되는 본문**: `bodyStream()`과 `bodyStream(maxBytes)`로 읽는 본문뿐이며, [프록시](proxy.md) 마운트가 백엔드로 넘기는 업로드도 여기에 듭니다. `body(...)`, `form(...)`, `parts()`에는 적용되지 않습니다.
- **본문 한도**: `bodyStream`의 바이트 한도는 그대로 적용됩니다.
- **정확도**: 클라이언트와 본문을 읽는 앱이 제한보다 빠르면, 5초 이상 걸리는 전송의 평균 속도는 정한 값의 10% 안에 듭니다. 한 번에 몰아 읽는 양은 많아야 100밀리초 분량입니다.
- **시간 제한과의 관계**: 속도 제한 때문에 기다리는 시간은 `minBodyRate`나 `writeTimeout`에 걸리지 않습니다.
- **리스너의 인자**: `ProgressListener`는 `(transferred, total)`을 받습니다. `total`은 본문의 전체 길이이고, 길이를 모르면 `-1`입니다(chunked 요청처럼 `Content-Length`가 없는 요청).
- **부르는 때**: 많아야 200밀리초에 한 번, 그리고 정상으로 끝났을 때 한 번 더 부릅니다. 본문이 0바이트여도 읽기가 끝을 알릴 때 한 번 부르며, 이때 `transferred`는 0입니다. 중단된 뒤에는 부르지 않습니다. 응답의 리스너는 본문이 없는 응답(`HEAD`, `204`, `304`)에서 부르지 않습니다.
- **부르는 스레드**: 본문을 복사하는 스레드에서 부르므로 느린 리스너는 전송을 늦춥니다. 리스너가 던진 예외는 전송마다 한 번만 앱 로거에 기록하고, 전송은 계속합니다.
- **여러 스레드로 읽을 때**: 속도 제한이나 리스너가 있는 스트림 하나를 여러 스레드가 함께 읽으면 차례대로 읽습니다.

```java
app.put("/backup", (req, res) -> {
    req.throttle(2L * 1024 * 1024)                                 // 초당 2 MiB
        .onProgress((transferred, total) ->
            System.out.println(transferred + " of " + total));
    try (InputStream in = req.bodyStream(1024L * 1024 * 1024);     // 한도는 그대로 적용됩니다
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

## 0.12.0 호환성 메모

0.12.0은 `BodyTooLargeException`에 관한 두 가지 동작을 바꿨습니다.

- 오류 흐름에 도착한 감싸지 않은 `BodyTooLargeException`은 이제 `413`이 됩니다. 0.11.0에서는 `500`이었습니다. 감싼 예외는 0.11.0과 같이 일반 예외로 처리됩니다.
- `BodyTooLargeException`이 `com.snoworca.naruserve.internal`에서 `com.snoworca.naruserve`로 옮겨졌습니다. 내부 클래스를 import하던 코드는 `import com.snoworca.naruserve.BodyTooLargeException;`으로 import를 바꿔야 합니다.
