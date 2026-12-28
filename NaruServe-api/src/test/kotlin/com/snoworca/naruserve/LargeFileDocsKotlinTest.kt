package com.snoworca.naruserve

import com.snoworca.naruserve.testing.InMemoryHttpAdapter
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse
import com.snoworca.naruserve.testing.TestApp
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Runs the Kotlin blocks of request.md and response.md about preconditions, transfer rates and progress. */
// @req OPS-DX-014
// @req OPS-DX-015
class LargeFileDocsKotlinTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val adapter = InMemoryHttpAdapter()
    private val t = TestApp.create(adapter)
    private val app: RestApp = t.app()
    private var started = false

    @After
    fun tearDown() {
        if (started) {
            app.shutdown(2, TimeUnit.SECONDS)
        }
    }

    private fun send(method: String, path: String, body: String?, vararg headers: Pair<String, String>): ClientResponse {
        if (!started) {
            t.start()
            started = true
        }
        val request = ClientRequest.of(method, path)
        headers.forEach { (name, value) -> request.header(name, value) }
        if (body != null) {
            request.header("Content-Length", body.length.toString()).body(body.toByteArray(Charsets.US_ASCII))
        }
        return adapter.send(request)
    }

    // docs-example: request.md#9
    // adapted: the file is in a temporary folder, and a GET route gives the test the current ETag
    @Test
    fun `OPS-DX-014 AC-4 PUT and DELETE refuse a change based on an old state`() {
        val note = File(folder.root, "note.txt")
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
        app.get("/note") { _, res -> res.file(note) }

        assertEquals("nothing to match", 412, send("PUT", "/note", "a", "If-Match" to "*").status())
        assertFalse(note.exists())
        assertEquals(201, send("PUT", "/note", "first", "If-None-Match" to "*").status())
        assertEquals("create only", 412, send("PUT", "/note", "second", "If-None-Match" to "*").status())
        assertEquals("first", note.readText())
        val tag = send("GET", "/note", null).header("ETag")!!
        assertEquals(204, send("PUT", "/note", "second, longer", "If-Match" to tag).status())
        assertEquals("the tag is old now", 412, send("PUT", "/note", "third", "If-Match" to tag).status())
        assertEquals("second, longer", note.readText())
        assertEquals(412, send("DELETE", "/note", null, "If-Match" to tag).status())
        assertEquals(204, send("DELETE", "/note", null, "If-Match" to send("GET", "/note", null).header("ETag")!!).status())
        assertEquals(404, send("DELETE", "/note", null).status())
    }

    // docs-example: response.md#9
    // adapted: the mount is a temporary folder, and the listener also keeps its calls for the test
    @Test
    fun `OPS-DX-015 AC-7 a middleware throttles and reports the files of a mount`() {
        File(folder.root, "a.txt").writeText("0123456789")
        val calls = java.util.Collections.synchronizedList(ArrayList<String>())
        app.use("/downloads") { _, res, next ->
            res.throttle(5L * 1024 * 1024)
                .onProgress { transferred, total -> calls.add("$transferred of $total") }
            next.run()
        }
        app.staticFiles("/downloads", folder.root)

        val r = send("GET", "/downloads/a.txt", null)
        assertEquals(200, r.status())
        assertEquals("0123456789", r.text())
        assertEquals("one call at the normal end of a short transfer", listOf("10 of 10"), calls)
    }

    // docs-example: request.md#10
    // adapted: the file is in a temporary folder, and the listener also keeps its calls for the test
    @Test
    fun `OPS-DX-015 AC-7 an upload is throttled and reported`() {
        val calls = java.util.Collections.synchronizedList(ArrayList<String>())
        val backup = File(folder.root, "backup.bin")
        app.put("/backup") { req, res ->
            req.throttle(2L * 1024 * 1024)
                .onProgress { transferred, total -> calls.add("$transferred of $total") }
            req.bodyStream(1024L * 1024 * 1024).use { input ->
                backup.outputStream().use { input.copyTo(it) }
            }
            res.sendStatus(204)
        }

        assertEquals(204, send("PUT", "/backup", "0123456789").status())
        assertEquals("0123456789", backup.readText())
        assertEquals("one call at the normal end of a short transfer", listOf("10 of 10"), calls)
    }
}
