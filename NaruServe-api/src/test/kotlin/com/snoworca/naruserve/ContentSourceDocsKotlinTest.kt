package com.snoworca.naruserve

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse
import com.snoworca.naruserve.testing.TestApp
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/api/response.md and its English mirror state the ContentSource contract, and their Kotlin example runs here. */
class ContentSourceDocsKotlinTest {

    private val t = TestApp.create()
    private val app: RestApp = t.app()

    private val ko = section("docs/api/response.md", "## 파일이 아닌 콘텐츠 보내기")
    private val en = section("docs/api/en/response.md", "## Sending content that is not a file")

    /** The page from [heading] to the next heading of the same level. */
    private fun section(page: String, heading: String): String {
        val text = File(File(System.getProperty("user.dir")).parentFile, page).readText()
        return text.substringAfter("\n$heading\n", "").substringBefore("\n## ")
    }

    private fun states(korean: List<String>, english: List<String>) {
        for ((page, facts) in listOf(ko to korean, en to english)) {
            for (fact in facts) {
                assertTrue("missing: $fact", page.contains(fact))
            }
        }
    }

    @Test
    fun `OPS-DX-013 AC-1 the pages document the five members and their unknown and invalid values`() {
        val members = listOf("| `length()` |", "| `lastModified()` |", "| `etag()` |", "| `open(offset)` |", "| `close()` |",
            "`W/\"v1\"`", "`IllegalArgumentException`", "`Content-Length`", "`Accept-Ranges`", "`Last-Modified`")
        states(members + listOf("전체 바이트 수", "epoch 밀리초", "따옴표까지 포함한 완전한 엔티티 태그",
            "`null`. 응답에 `ETag`가 없고", "기본 구현은 아무것도 하지 않습니다", "`-1`보다 작거나"),
            members + listOf("size in bytes", "epoch milliseconds", "complete entity tag with its quotes",
                "`null`: the response has no `ETag`", "The default does nothing", "is below `-1`"))
    }

    @Test
    fun `OPS-DX-013 AC-2 the pages state when open is called and where its stream starts`() {
        states(listOf("응답 하나에 많아야 한 번, 보낼 첫 바이트의 위치로", "`HEAD` 요청과 `304`, `412`, `416` 응답에서는 불리지 않습니다",
            "`offset` 앞의 바이트를 읽거나 건너뛰지 않습니다", "이미 `offset`에 위치한 스트림"),
            listOf("at most once per response, with the position of the first byte to send",
                "never called for a `HEAD` request or for a `304`, `412` or `416` response",
                "never reads or skips a byte before `offset`", "already positioned at `offset`"))
    }

    @Test
    fun `OPS-DX-013 AC-3 the pages state the close contract and the length mismatch`() {
        states(listOf("연 스트림을 먼저 한 번 닫고, 그다음 `source.close()`를 정확히 한 번", "거부된 호출과 본문 없는 응답",
            "소스 객체 하나는 응답 하나에만", "앱 로거에 기록만 하고 응답은 바꾸지 않습니다",
            "`length()`보다 먼저 끝나면 연결을 끊어", "남는 바이트는 보내지 않습니다"),
            listOf("closes the opened stream once and then calls `source.close()` exactly once",
                "a refused call and an answer without a body", "a source object serves one response",
                "only written to the app logger; it does not change the response",
                "ends before `length()` aborts the response by closing the connection", "are not sent"))
    }

    @Test
    fun `OPS-DX-013 AC-4 the pages show the source forms beside the file forms with Express and the statuses`() {
        val rows = listOf("| `res.file(file)` | `res.sendFile(path)` |", "| `res.file(source, contentType)` |",
            "| `res.download(file, filename)` | `res.download(path, name)` |", "| `res.download(source, filename)` |")
        states(rows + listOf("`res.sendFile`과 `res.download`는 경로만 받습니다", "범위 하나는 `206`", "충족할 수 없는 범위는 `416`",
            "조건은 `304`", "여러 범위는 전체를 담은 `200`", "약한 태그는 `If-Range`를 충족하지 못합니다"),
            rows + listOf("`res.sendFile` and `res.download` take only a path", "A single range gives `206`",
                "an unsatisfiable one `416`", "condition `304`", "several ranges the full `200`",
                "A weak tag never satisfies `If-Range`"))
    }

    @Test
    fun `OPS-DX-013 AC-5 the SAF source is application code`() {
        val code = listOf("import android.content.ContentResolver;", "implements ContentSource", "Storage Access Framework")
        states(code + listOf("앱에 두는 코드이고, NaruServe에는 이런 클래스가 들어 있지 않습니다"),
            code + listOf("code of the application; NaruServe ships no such class"))
    }

    @Test
    fun `OPS-DX-013 AC-6 the pages state that staticFiles takes no source`() {
        states(listOf("`app.staticFiles`는 `java.io.File` 디렉터리만 제공하며 `ContentSource`를 받지 않습니다"),
            listOf("`app.staticFiles` serves `java.io.File` directories only and takes no `ContentSource`"))
    }

    // docs-example: response.md#8
    @Test
    fun `OPS-DX-013 AC-7 the Kotlin example answers ranges, conditions and downloads`() {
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

        val whole: ClientResponse = t.send("GET", "/report")
        assertEquals(200, whole.status())
        assertEquals("id,total\n1,42\n", whole.text())
        assertEquals("text/csv; charset=UTF-8", whole.header("Content-Type"))
        val part = t.send("GET", "/report", "Range", "bytes=3-7")
        assertEquals(206, part.status())
        assertEquals("total", part.text())
        assertEquals(304, t.send("GET", "/report", "If-None-Match", "\"v1\"").status())
        assertEquals(412, t.send("GET", "/report", "If-Match", "\"v2\"").status())
        assertTrue(t.send("GET", "/report.csv").header("Content-Disposition")!!.startsWith("attachment"))
    }
}
