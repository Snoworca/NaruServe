# 파일 업로드

[English](en/multipart.md) | [문서 목록](README.md)

Express에서 `multer`로 하던 일을 내장 기능으로 합니다. 미들웨어를 라우트마다 붙이지 않고, 앱 전체 한도만 설정한 뒤 `req.file(...)`로 꺼냅니다.

| multer | NaruServe |
|---|---|
| `upload.single('avatar')` + `req.file` | `req.file("avatar")` |
| `upload.array('photos')` + `req.files` | `req.files("photos")` |
| `upload.fields(...)` | 필드마다 `req.file(name)` / `req.files(name)` |
| `req.body.title` | `req.form("title")` |
| `limits: { fileSize }` | `app.multipart(c -> c.maxFileSize(...))` |
| `dest: 'uploads/'` | `c.tempDirectory(...)` (임시 폴더) + `file.save(...)` |

아래 공통 HTTP 동작은 NaruServe 0.13.2 기준입니다.

## 예제

서버 시작 전에 저장 폴더를 준비합니다. 전체 import와 main이 있는 [Java](../../examples/java/src/main/java/example/JavaExample.java)·[Kotlin](../../examples/kotlin/src/main/kotlin/example/KotlinExample.kt) 예제도 있습니다.

```java
File uploadDir = new File("./uploads");
if (!uploadDir.isDirectory() && !uploadDir.mkdirs() && !uploadDir.isDirectory()) {
    throw new IOException("Cannot create upload directory: " + uploadDir);
}

app.post("/api/upload", (req, res) -> {
    String title = req.form("title");
    UploadFile file = req.file("file");
    if (file == null || file.size() == 0) {  // an empty browser file input produces a zero-byte file
        res.status(400).json("Missing file");
        return;
    }
    File dest = new File(uploadDir, UUID.randomUUID() + ".bin");  // server-generated filename
    file.save(dest);
    res.status(201).json(Collections.singletonMap("size", file.size()));
});
```

Kotlin:

```kotlin
val uploadDir = File("./uploads")
check(uploadDir.isDirectory || uploadDir.mkdirs()) { "Cannot create upload directory: $uploadDir" }

app.post("/api/upload") { req, res ->
    val file = req.file("file")
    if (file == null || file.size() == 0L) {  // an empty browser file input produces a zero-byte file
        res.status(400).json("Missing file")
        return@post
    }
    file.save(File(uploadDir, "${UUID.randomUUID()}.bin"))
    res.status(201).json(mapOf("size" to file.size()))
}
```

## 한도 설정

```java
app.multipart(config -> {
    config.maxFileSize(100L * 1024 * 1024);    // 100 MiB per file
    config.maxRequestSize(200L * 1024 * 1024); // 200 MiB for the whole request
    config.maxParts(50);                       // part count
    config.memoryThreshold(64 * 1024);         // spill larger files to disk
    config.tempDirectory(new File("./temp"));
});
```

| 설정 | 기본값 | 허용 범위 | 넘으면 |
|---|---|---|---|
| `maxFileSize` | 32 MiB | `1..1099511627776` (1 TiB) | `413` |
| `maxRequestSize` | 64 MiB | `1..1099511627776` (1 TiB) | `413` |
| `maxParts` | 20 | `1..10000` | `413` |
| `memoryThreshold` | 64 KiB | `1..16777216` (16 MiB) | 디스크 임시 파일로 전환 |
| `tempDirectory` | `java.io.tmpdir` (Android에서는 앱 캐시 폴더) | `null`이면 `NullPointerException` | |

기본값은 Android 5.0 저사양 기기를 기준으로 작게 잡았습니다. 큰 파일을 받으려면 허용 범위 안에서 명시적으로 올리세요.
무제한 설정 허용 여부: 허용하지 않습니다. 범위는 양 끝을 포함하며, `0`, 음수, 상한보다 큰 값은 설정 이름을 담은 `IllegalArgumentException`입니다. 무제한을 막은 이유는 설정 실수 하나로 저사양 기기의 메모리와 저장 공간이 바닥나지 않게 하려는 것입니다.
`tempDirectory`의 기본값을 `java.io.tmpdir`로 정한 이유는 Android가 이 값을 앱 전용 캐시 폴더로 잡아 주어 따로 설정하지 않아도 쓸 수 있는 폴더이기 때문입니다.
`tempDirectory`가 없거나 쓸 수 없거나 디스크가 가득 차서 임시 파일을 만들지 못하면, 클라이언트의 잘못이 아니므로 `req.file(...)` 같은 접근자가 `HttpException(500)`을 던집니다([임시 파일 정리](#임시-파일-정리)). 본문이 깨진 경우는 그대로 `400`입니다.
`Content-Length`가 없거나 chunked 전송이어도 받은 크기를 누적해서 검사합니다.
설정은 `listen` 때 복사해 고정합니다. 설정 함수가 받은 `config`를 붙잡아 두었다가 `listen` 뒤에 바꿔도 실행 중인 앱의 한도는 바뀌지 않습니다.

### 텍스트 필드와 파트 헤더

- 텍스트 필드(`filename`이 없는 파트)는 디스크로 옮기지 않고 메모리에 둡니다. 한 요청의 텍스트 필드 내용 합계는 `app.formLimit(bytes)`(기본 1 MiB)로 제한하며, 넘으면 `413`입니다. multer의 `fieldSize`와 비슷하지만 필드 하나가 아니라 요청 전체 합계입니다. 이렇게 정한 이유는 텍스트 필드가 차지하는 메모리를 urlencoded 본문과 같은 한도로 묶으려는 것입니다.
- 텍스트 필드도 `maxRequestSize`와 `maxParts`에는 들어가지만 `maxFileSize`에는 들어가지 않습니다.
- 파트 헤더는 한 줄 8192바이트, 파트 하나의 헤더 합계 16384바이트로 고정되어 있고, 넘으면 `413`입니다. 이 두 값을 설정으로 열지 않은 이유는 정상 업로드의 파트 헤더가 이 한도에 가까이 가지 않기 때문입니다.

```java
app.formLimit(2L * 1024 * 1024);   // 2 MiB for urlencoded bodies and aggregate multipart text fields
```

## 큰 파일 업로드

파일 하나와 요청 전체를 각각 1 TiB까지 받도록 올릴 수 있습니다. 파일 내용은 디스크를 거치므로 힙 사용량은 파일 크기와 상관없습니다. 대신 디스크와 한도를 다음과 같이 준비하세요.

- **디스크 공간**: `memoryThreshold`를 넘는 파일 파트는 모두 요청이 끝나거나 `save`가 성공할 때까지 `tempDirectory`에 저장됩니다. `save`는 임시 파일을 옮기지 않고 복사하므로, 복사하는 동안에는 임시 파일과 저장할 파일의 공간이 동시에 필요합니다. 동시 업로드가 쓰는 공간은 모두 더해집니다.
- **임시 폴더**: 기본 임시 폴더(`java.io.tmpdir`)는 용량이 작거나, 디스크가 아니라 메모리에 있는 파일 시스템일 수 있습니다. 큰 파일을 받을 때는 공간이 넉넉한 디스크의 폴더를 `tempDirectory`로 정하세요. 폴더는 미리 만들어 두어야 합니다.
- **요청 한도**: `maxRequestSize`는 요청 본문 전체의 크기라서 `maxFileSize`보다 multipart가 더하는 만큼 커야 합니다. 구분자, 파트 헤더, 다른 파트가 여기에 들어갑니다. 두 한도가 같은 값이면 크기가 정확히 `maxFileSize`인 파일은 요청에 들어가지 않습니다.

```java
File spoolDir = new File("/data/upload-tmp");
if (!spoolDir.isDirectory() && !spoolDir.mkdirs() && !spoolDir.isDirectory()) {
    throw new IOException("Cannot create upload temp directory: " + spoolDir);
}

app.multipart(config -> {
    config.maxFileSize(10L * 1024 * 1024 * 1024);                          // 10 GiB per file
    config.maxRequestSize(10L * 1024 * 1024 * 1024 + 2L * 1024 * 1024);    // plus 2 MiB for everything else
    config.tempDirectory(spoolDir);
});
```

Kotlin:

```kotlin
val spoolDir = File("/data/upload-tmp")
check(spoolDir.isDirectory || spoolDir.mkdirs()) { "Cannot create upload temp directory: $spoolDir" }

app.multipart { config ->
    config.maxFileSize(10L * 1024 * 1024 * 1024)
    config.maxRequestSize(10L * 1024 * 1024 * 1024 + 2L * 1024 * 1024)
    config.tempDirectory(spoolDir)
}
```

multipart 폼이 꼭 필요하지 않다면 파일을 요청 본문 그대로 보내게 하세요. `req.bodyStream(maxBytes)`는 그 본문을 임시 복사본 없이 바로 읽습니다. [원시 본문 스트림](request.md#원시-본문-스트림)을 참고하세요.

## UploadFile

```java
import org.jspecify.annotations.Nullable;

public interface UploadFile extends AutoCloseable {
    String name();                     // form field name
    @Nullable String filename();       // untrusted client filename; null if absent
    @Nullable String contentType();    // untrusted client type; null if absent
    long size();
    InputStream inputStream() throws IOException;
    void save(File destination) throws IOException;
    void transferTo(OutputStream target) throws IOException;
    byte[] bytes() throws IOException; // at most 8 MiB
    @Override
    void close();                      // no checked exception
}
```

| 메서드 | 쓰는 곳 |
|---|---|
| `save(File)` | 파일로 저장. 성공하면 임시 파일은 정리됩니다. |
| `transferTo(OutputStream)` | Android SAF(`ContentResolver.openOutputStream(uri)`), 클라우드 업로드 등 다른 곳으로 복사 |
| `inputStream()` | 직접 읽기 |
| `bytes()` | 작은 파일을 메모리로. 8 MiB(8388608바이트)를 넘는 파트는 크기와 한도를 담은 `IllegalStateException` |

`bytes()`의 한도를 8 MiB로 고정한 이유는 큰 파일을 실수로 힙에 통째로 올리지 않게 하려는 것입니다. 더 큰 파일은 `inputStream()`, `transferTo`, `save`로 다루세요.
`transferTo(target)`는 대상 스트림을 flush하지만 닫지 않습니다. 대상 스트림은 호출자가 닫으세요. `save`·`close`·요청 종료 후에는 내용 접근이 막히지만 `name`·`filename`·`contentType`·`size` 메타데이터는 계속 읽을 수 있습니다.
`req.parts()`는 텍스트 필드까지 포함한 모든 파트를 본문 순서대로 `List<UploadFile>`로 돌려줍니다. 텍스트 필드는 `filename()`이 `null`입니다.

브라우저의 비어 있는 파일 입력은 `filename=""`인 파트를 보냅니다. `filename` 파라미터가 있는 파트는 모두 파일이므로, `req.file(name)`은 `null`이 아니라 `filename()`이 빈 문자열이고 `size()`가 0인 `UploadFile`을 돌려줍니다. 파일이 실제로 왔는지는 `file == null || file.size() == 0`으로 확인하세요.

`java.nio.file.Path`는 Android 5.0에 없어서 받지 않습니다. `File`과 스트림을 씁니다.

잘못된 multipart·한도·저장소 오류는 공통 오류 경로의 등록 순서를 따릅니다. 처리되지 않은 기본 응답은 HTML이며 명시적으로 설정한 JSON 오류도 사용할 수 있습니다. 한도·파트 소유권·파일 경로 안전성은 유지됩니다.

## 보안

- `filename()`은 클라이언트 값을 그대로 돌려줍니다. 브라우저처럼 역슬래시를 그대로 보낸 이름(`C:\fakepath\a.txt`)도 바뀌지 않고, 따옴표 안의 `\"`와 `\\`만 이스케이프로 풉니다.
- 올라온 파일을 다시 보내는 정적 마운트에는 [`untrustedContent(true)`](static.md#사용자가-올린-파일)를 켜세요. HTML이나 SVG 파일이 앱의 페이지로 실행되지 않습니다.
- **`filename()`을 저장 경로에 그대로 쓰지 마세요.** `../../etc/passwd` 같은 값이 올 수 있습니다. 서버에서 이름을 만들고, 허용 확장자와 내용을 검사하고, 정해진 폴더 안에만 저장하세요.
- `contentType()`과 확장자는 클라이언트가 마음대로 정합니다. 파일 종류는 내용으로 확인하세요.

## 임시 파일 정리

- 업로드 파일은 `memoryThreshold`를 넘으면 임시 폴더에 저장됩니다. 요청 전체를 메모리에 올리지 않습니다.
- 임시 파일은 요청이 끝날 때, `save()`가 성공한 뒤, 한도를 넘어 `413`으로 답한 뒤, 클라이언트가 중간에 끊었을 때, 앱을 `shutdown`할 때 지워집니다.
- 임시 파일은 소유자만 읽고 쓸 수 있습니다. 소유자 권한을 지원하는 파일 시스템에서는 만드는 순간에도 다른 사용자가 열 수 없습니다.
- 프로세스가 강제로 종료되면(`kill -9`, Android의 프로세스 종료, 정전) 그때 열려 있던 `naru-upload-*` 임시 파일이 남습니다. NaruServe는 이 파일을 지우지 않습니다. 같은 폴더를 쓰는 다른 프로세스의 파일인지 알 수 없기 때문입니다. [남은 임시 파일 지우기](#남은-임시-파일-지우기)를 참고하세요.
- 디스크가 가득 차는 등 임시 파일을 쓰지 못하면 `500`이 되고, 그 요청의 임시 파일을 모두 지웁니다. 앞서 받은 파트의 파일도 함께 지웁니다.
- `save(dest)`가 복사하다 실패하면 예외를 그대로 다시 던집니다. 이때 호출 전에 없던 `dest`는 지우고, 이미 있던 `dest`는 복사가 멈춘 상태 그대로 둡니다. 이미 있던 파일의 이전 내용은 복사를 시작할 때 지워지므로 되돌릴 수 없습니다. 업로드 내용은 요청이 끝날 때까지 남아 있어 다른 곳에 다시 저장할 수 있습니다.
- 두 요청이 같은 `dest`에 동시에 저장하지 마세요. 내용이 섞이거나, 실패한 쪽이 성공한 쪽의 파일을 지울 수 있습니다. 예제처럼 서버가 만든 고유한 이름을 쓰면 겹치지 않습니다.
- 정상 요청 정리는 응답 완료·활성 콜백·대기 중인 continuation·async 콜백이 반환한 모든 미완료 `Deferred`를 기다립니다. 먼저 `202`로 응답해도 작업이 소유한 업로드를 바로 해제하지 않습니다. 활성 핸들러 안이나 반환한 결과의 보유권으로 보호되는 생산자 안에서 저장할 수 있습니다.
- 미완료 결과를 `app.getAsync`/`app.methodAsync`로 반환하고 생산자의 마지막 업로드·입력 접근을 마친 뒤 확정하세요. 따로 시작한 스레드나 변수에만 저장한 `Deferred`는 보유권을 얻지 않습니다. 정리 후에는 내용 접근이 실패하므로 이후에도 쓸 데이터는 `save`로 영구 저장하세요. abort·timeout·shutdown은 미완료 보유권을 취소할 수 있고 늦은 결과 확정으로 다시 열 수 없습니다. [수명주기](lifecycle.md#지연-콜백과-요청-자원)를 참고하세요.
- `save()`나 `close()`는 그 파트의 `inputStream()`으로 받은 스트림을 먼저 닫고 임시 파일을 지웁니다. 열린 스트림이 Windows에서 삭제를 막지 않게 하려는 것입니다. 삭제가 실패한 임시 파일은 계속 추적해 `shutdown` 때 다시 지웁니다.
- 이미 쓸 수 없게 된 파트에 `save(dest)`를 부르면 `dest`를 건드리지 않고 `IllegalStateException`을 던집니다. 앞서 저장한 파일이 지워지지 않습니다.

### 남은 임시 파일 지우기

`tempDirectory`를 이 프로세스만 쓰는 폴더로 정하고, 앱을 시작할 때 `listen` 전에 남은 파일을 지우세요. 여러 프로세스가 함께 쓰는 폴더(기본값 `java.io.tmpdir`를 포함해)에서는 이렇게 하지 마세요. 실행 중인 다른 프로세스의 업로드가 지워집니다.

```java
File spoolDir = new File("./upload-spool");   // used by this process only
spoolDir.mkdirs();
File[] leftovers = spoolDir.listFiles((dir, name) -> name.startsWith("naru-upload-"));
if (leftovers != null) {
    for (File leftover : leftovers) {
        File[] inside = leftover.listFiles();   // a directory left by an interrupted creation
        if (inside != null) {
            for (File file : inside) {
                file.delete();
            }
        }
        leftover.delete();
    }
}
app.multipart(config -> config.tempDirectory(spoolDir));
```

Kotlin:

```kotlin
val spoolDir = File("./upload-spool")   // used by this process only
spoolDir.mkdirs()
spoolDir.listFiles { _, name -> name.startsWith("naru-upload-") }?.forEach { it.deleteRecursively() }
app.multipart { config -> config.tempDirectory(spoolDir) }
```
