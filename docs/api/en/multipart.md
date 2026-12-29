# File uploads

[한국어](../multipart.md) | [API index](README.md)

The built-in multipart reader replaces typical multer usage. Configure app-wide limits, then read files with req.file; there is no per-route upload middleware requirement.

| multer | NaruServe |
|---|---|
| upload.single('avatar') + req.file | req.file("avatar") |
| upload.array('photos') + req.files | req.files("photos") |
| upload.fields(...) | file/files accessors for each name |
| req.body.title | req.form("title") |
| limits.fileSize | app.multipart(c -> c.maxFileSize(...)) |
| dest: uploads | tempDirectory for temporary storage, then file.save for persistence |

The common HTTP behavior below targets NaruServe 0.13.1.

## Example

Prepare the destination directory before starting. See complete [Java](../../../examples/java/src/main/java/example/JavaExample.java) and [Kotlin](../../../examples/kotlin/src/main/kotlin/example/KotlinExample.kt) programs for imports and entry points. The following snippets run inside an app configuration.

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

## Configure limits

```java
app.multipart(config -> {
    config.maxFileSize(100L * 1024 * 1024);    // 100 MiB per file
    config.maxRequestSize(200L * 1024 * 1024); // 200 MiB for the whole request
    config.maxParts(50);                       // part count
    config.memoryThreshold(64 * 1024);         // spill larger files to disk
    config.tempDirectory(new File("./temp"));
});
```

| Option | Default | Inclusive range | Exceeded |
|---|---|---|---|
| `maxFileSize` | 32 MiB | `1..1099511627776` (1 TiB) | `413` |
| `maxRequestSize` | 64 MiB | `1..1099511627776` (1 TiB) | `413` |
| `maxParts` | 20 | `1..10000` | `413` |
| `memoryThreshold` | 64 KiB | `1..16777216` (16 MiB) | Spill file content to disk |
| `tempDirectory` | `java.io.tmpdir`, the app cache directory on Android | `null` throws `NullPointerException` | Storage failure gives `500` |

Small defaults target low-memory Android 5.0 use; this is not a claim of device testing. Increase them explicitly within the ranges. Unlimited values are unsupported: zero, negatives or values above the maximum throw `IllegalArgumentException` naming the setting, preventing accidental unbounded storage/memory use.

java.io.tmpdir uses app-private cache storage on Android. If the directory is missing/unwritable or the disk is full, accessors such as req.file throw HttpException(500), since it is a server storage failure (see [cleanup](#temporary-file-cleanup)). Malformed multipart still gives 400. Limits count received bytes even without Content-Length or with chunked transfer.

Options are copied and frozen at listen. Retaining and changing the config object afterward does not change a running server.

### Text fields and part headers

- Text parts without filename remain in memory. app.formLimit, default 1 MiB, limits their aggregate content for one request; exceeding it gives 413. Unlike multer fieldSize, it is an aggregate rather than per-field bound, sharing the urlencoded memory budget.
- Text parts count toward maxRequestSize and maxParts, but not maxFileSize.
- Part headers have fixed limits of 8192 bytes per line and 16384 bytes per part. Exceeding either gives 413. Normal upload headers do not need configurable larger limits.

```java
app.formLimit(2L * 1024 * 1024);   // 2 MiB for urlencoded bodies and aggregate multipart text fields
```

## Large uploads

One file and the whole request can each be raised to 1 TiB. File content goes through the disk, so heap use does not depend on the file size. Prepare the disk and the limits instead:

- **Disk space**: every file part above `memoryThreshold` is stored in `tempDirectory` until the request ends or `save` succeeds. `save` copies the temporary file instead of moving it, so during the copy the temporary file and the destination need space at the same time. Concurrent uploads add up.
- **Temporary directory**: the default temporary directory (`java.io.tmpdir`) can be small, or a file system held in memory instead of on disk. For large uploads, set `tempDirectory` to a directory on a disk with enough space. The directory must already exist.
- **Request limit**: `maxRequestSize` covers the whole request body, so it must be larger than `maxFileSize` by what multipart adds: the delimiters, the part headers and the other parts. With equal limits, a file of exactly `maxFileSize` bytes does not fit in the request.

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

If you do not need a multipart form, let the client send the file as the raw request body. `req.bodyStream(maxBytes)` reads that raw request body directly, without a temporary copy. See [Raw body stream](request.md#raw-body-stream).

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

| Method | Use |
|---|---|
| save(File) | Persist to a destination; success releases temporary content |
| transferTo(OutputStream) | Copy to Android SAF, cloud storage or another output |
| inputStream() | Read content yourself |
| `bytes()` | Read at most 8 MiB / 8388608 bytes; larger parts throw `IllegalStateException` naming size and limit |

The fixed bytes limit prevents accidentally loading a large file into the heap; use streams, transferTo or save for larger parts. transferTo flushes but does not close the target: the caller owns it. After save/close/request completion, content access is forbidden, but name, filename, contentType and size metadata remains readable.

`req.parts()` returns every part in body order as `List<UploadFile>`, text fields included; the `filename()` of a text field is `null`. An empty browser file input sends filename="": it is still a file part, represented by a non-null UploadFile with empty filename and size zero. Check for missing or zero-size files, or use req.requireFile(name).

The API uses File and streams rather than java.nio.file.Path, which is unavailable on Android 5.0.

Malformed multipart, limit and storage failures enter the common ordered error path. The default unhandled response is HTML; explicitly configured JSON errors remain available. Limits, part ownership and path/file safety are unchanged.

## Security

- filename preserves client input. Backslashes in names such as C:\fakepath\a.txt remain; only escaped quote/backslash sequences inside quoted header values are unescaped.
- Turn on [`untrustedContent(true)`](static.md#files-uploaded-by-users) for a static mount that sends uploaded files back, so that an HTML or SVG file does not run as a page of the app.
- Never directly use filename as a destination path: it can contain traversal such as ../../etc/passwd. Generate a server-side name, validate permitted types and content, and save only within a fixed directory.
- contentType and extensions are client-controlled. Inspect contents to identify file types.

## Temporary-file cleanup

- Files larger than memoryThreshold spool to temporary storage rather than buffering the whole request.
- Temporary files are deleted when the request ends, after a successful `save()`, after a `413` for a passed limit, on client disconnect and at app `shutdown`.
- Only the owner can read and write a temporary file. On a file system with owner permissions no other user can open it even while it is being created.
- A process that is killed (`kill -9`, Android ending the process, a power loss) leaves the `naru-upload-*` files that were open. NaruServe does not remove them, because it cannot tell them from the files of another process that uses the same directory. See [removing leftover files](#removing-leftover-temporary-files).
- When a temporary file cannot be written, for example on a full disk, the result is `500` and every temporary file of the request is deleted, those of earlier parts included.
- A `save(dest)` that fails while copying rethrows the exception. It deletes `dest` if it did not exist before the call; an existing `dest` stays as the copy left it. The old content of an existing file is truncated when the copy starts, so it cannot be restored. The uploaded content stays available until the request ends, so you can save it elsewhere.
- Two requests must not save to the same `dest` at the same time: the contents can mix, or the save that fails can delete the file of the one that succeeded. A unique server-generated name, as in the example, avoids this.
- Normal request cleanup waits for response completion, active callbacks, queued continuations and every pending `Deferred` returned from an async callback. Sending an early 202 does not release uploads while such work still owns them. You may save within the active handler or in the producer covered by that returned result.
- Return the pending result through `app.getAsync`/`app.methodAsync`, and settle it only after the producer's last upload or input access. A detached thread or a `Deferred` merely stored in a variable does not acquire that lease. After cleanup, content access fails; persist data with `save` for later use. Abort/timeout/shutdown can cancel pending ownership, and late settlement cannot reopen it. See [lifetime](lifecycle.md#deferred-callbacks-and-request-resources).
- save and close first close streams obtained from that part, then delete its temporary file, so Windows open handles do not block deletion. Failed deletions remain tracked for a shutdown retry.
- Calling save on a released part throws IllegalStateException before touching the destination, preserving an already saved file.

### Removing leftover temporary files

Set `tempDirectory` to a directory only this process uses, and delete what is left when the app starts, before `listen`. Do not do this in a directory that several processes share, the default `java.io.tmpdir` included: it would delete the uploads of another running process.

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
