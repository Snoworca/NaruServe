package com.snoworca.naruserve

import com.snoworca.naruserve.routing.RouterPolicy
import com.snoworca.naruserve.testing.InMemoryHttpAdapter
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest
import com.snoworca.naruserve.testing.TestApp
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fixed-value Request written in Kotlin; the `T : Any` bound shows Kotlin reads the package as @NullMarked. */
private class FixedRequest : Request {
    private val attributes = HashMap<String, Any>()
    override fun method(): Method = Method.GET
    override fun path(): String = "/a b"
    override fun rawPath(): String = "/a%20b"
    override fun param(name: String): String = if (name == "id") "7" else throw IllegalArgumentException(name)
    override fun query(name: String): String? = if (name == "q") "x" else null
    override fun queries(name: String): List<String> = if (name == "q") listOf("x", "y") else emptyList()
    override fun header(name: String): String? = if (name.equals("Host", true)) "h" else null
    override fun headers(name: String): List<String> = if (name.equals("Host", true)) listOf("h") else emptyList()
    override fun remoteAddress(): String = "127.0.0.1"
    override fun isSecure(): Boolean = false
    override fun lastEventId(): String? = null
    override fun attribute(key: String, value: Any?) {
        if (value == null) attributes.remove(key) else attributes[key] = value
    }
    override fun <T : Any> attributeAs(key: String, type: Class<T>): T? = attributes[key]?.let { type.cast(it) }
}

/** Response that records each call so the test can check what the Kotlin lambda did. */
private class RecordingResponse : Response {
    val calls = ArrayList<String>()
    override fun status(code: Int): Response = apply { calls += "status $code" }
    override fun header(name: String, value: String): Response = apply { calls += "header $name=$value" }
    override fun send(body: Any?) {
        if (body is ByteArray) calls += "sendBytes ${body.size}" else calls += "send $body"
    }
    override fun html(body: String) { calls += "html $body" }
    override fun stream(input: InputStream, contentType: String) {
        input.use { calls += "stream ${it.readBytes().size} $contentType" }
    }
    override fun end() { calls += "end" }
    override fun isCommitted(): Boolean = calls.isNotEmpty()
    override fun abort(error: Throwable?) { calls += "abort ${error?.message}" }
}

class HttpApiKotlinTest {

    @Test
    fun `SDS-AC-4 IR-HTTP-001 AC-5 Kotlin lambda calls every wave 3 Request and Response method`() {
        val seen = ArrayList<Any?>()
        val handler = RouteHandler { req, res ->
            val q: String? = req.query("q")
            val missing: String? = req.query("none")
            val p: String = req.path()
            seen.addAll(listOf(req.method(), p, req.rawPath(), req.param("id"), q, missing, req.queries("q"),
                req.header("host"), req.headers("HOST"), req.remoteAddress(), req.isSecure(), req.lastEventId()))
            req.attribute("user", "kim")
            val user: String? = req.attributeAs("user", String::class.java)
            req.attribute("user", null)
            seen.addAll(listOf(user, req.attributeAs("user", String::class.java)))
            val chained: Response = res.status(201).header("X-A", "1")
            chained.send("ok")
            res.send(byteArrayOf(1, 2))
            res.html("<p/>")
            res.stream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), "text/plain")
            seen += res.isCommitted()
            res.end()
            res.abort(null)
            res.abort(IllegalStateException("x"))
        }
        val res = RecordingResponse()
        handler.handle(FixedRequest(), res)

        assertEquals(listOf(Method.GET, "/a b", "/a%20b", "7", "x", null, listOf("x", "y"), "h", listOf("h"),
            "127.0.0.1", false, null, "kim", null, true), seen)
        assertEquals(listOf("status 201", "header X-A=1", "send ok", "sendBytes 2", "html <p/>",
            "stream 3 text/plain", "end", "abort null", "abort x"), res.calls)
    }

    @Test
    fun `SDS-AC-5 IR-HTTP-002 AC-2 Kotlin lambda is a RouteHandler without an adapter type`() {
        var called = false
        val h: RouteHandler = RouteHandler { _, _ -> called = true }
        h.handle(FixedRequest(), RecordingResponse())
        assertTrue(called)
    }

    @Test
    fun `SDS-AC-4 IR-HTTP-005 AC-6 app get with a trailing lambda returns RestApp`() {
        val registered = ArrayList<Any?>()
        // A JDK proxy stands in for the app implementation of a later fragment; it returns itself, as RestApp does.
        val app = Proxy.newProxyInstance(RestApp::class.java.classLoader, arrayOf(RestApp::class.java)) { proxy, m, args ->
            registered += m.name
            registered.add(args?.toList())
            proxy
        } as RestApp
        val result: RestApp = app.get("/x") { _, res -> res.send("ok") }
        assertSame(app, result)
        assertEquals("get", registered[0])
        val handler = (registered[1] as List<*>)[1] as RouteHandler
        val res = RecordingResponse()
        handler.handle(FixedRequest(), res)
        assertEquals(listOf("send ok"), res.calls)
        assertSame(app, app.routerPolicy(RouterPolicy.strict()))
    }

    @Test
    fun `SDS-AC-4 IR-HTTP-005 AC-6 Kotlin trailing lambdas register on the real app and route through TestApp`() {
        val t = TestApp.create()
        val app: RestApp = t.app()
        assertSame(app, app.get("/x") { _, res -> res.send("ok") })
        app.route("/u/:id").post { _, res -> res.end() }
        // Automatic replies only; the next test routes requests into the Kotlin handlers.
        val mismatch = t.send("DELETE", "/x")
        // CON-APP-010 AC-3 AC-5; FR-HTTP-028 AC-4 AC-5: ordinary method misses fall through;
        // automatic OPTIONS observes only traversed common HTTP declarations.
        assertEquals(404, mismatch.status())
        assertEquals(null, mismatch.header("Allow"))
        assertEquals("ok", t.send("GET", "/x").text())
        assertEquals(404, t.send("GET", "/none").status())
        val options = t.send("OPTIONS", "/u/1")
        assertEquals(200, options.status())
        assertEquals("POST", options.header("Allow"))
        assertEquals("POST", options.text())
    }

    @Test
    fun `SDS-AC-4 IR-HTTP-001 AC-5 FR-HTTP-012 AC-1 Kotlin reads an Int attribute with Int class java`() {
        val t = TestApp.create()
        t.app().get("/n") { req, res ->
            req.attribute("n", 5)
            val n: Int? = req.attributeAs("n", Int::class.java)
            val none: Int? = req.attributeAs("none", Int::class.java)
            res.send("$n $none")
        }
        assertEquals("5 null", String(t.send("GET", "/n").body(), Charsets.UTF_8))
    }

    @Test
    fun `SDS-AC-4 IR-HTTP-001 AC-5 Kotlin trailing lambdas handle real requests through TestApp`() {
        val t = TestApp.create()
        val seen = ArrayList<Any?>()
        t.app().get("/u/:id") { req, res ->
            val q: String? = req.query("q")
            val p: String = req.path()
            seen.addAll(listOf(req.method(), p, req.rawPath(), req.param("id"), q, req.query("none"),
                req.queries("q"), req.header("host"), req.headers("HOST"), req.remoteAddress(), req.isSecure(),
                req.lastEventId()))
            req.attribute("user", "kim")
            seen += req.attributeAs("user", String::class.java)
            req.attribute("user", null)
            seen += req.attributeAs("user", String::class.java)
            seen += res.isCommitted()
            res.status(201).header("X-A", "1").send("ok")
            seen += res.isCommitted()
        }
        t.app().get("/bytes") { _, res -> res.send(byteArrayOf(1, 2)) }
        t.app().get("/html") { _, res -> res.html("<p/>") }
        t.app().get("/stream") { _, res -> res.stream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), "text/plain") }
        t.app().get("/end") { _, res -> res.status(202).end() }
        t.app().get("/abort") { _, res -> res.abort(IllegalStateException("x")) }

        val r = t.send("GET", "/u/7?q=x&q=y", "Host", "h")
        assertEquals(201, r.status())
        assertEquals("1", r.header("X-A"))
        assertEquals("ok", String(r.body(), Charsets.UTF_8))
        assertEquals(listOf(Method.GET, "/u/7", "/u/7", "7", "x", null, listOf("x", "y"), "h", listOf("h"),
            "127.0.0.1", false, null, "kim", null, false, true), seen)
        assertArrayEquals(byteArrayOf(1, 2), t.send("GET", "/bytes").body())
        assertEquals("text/html; charset=UTF-8", t.send("GET", "/html").header("Content-Type"))
        assertArrayEquals(byteArrayOf(1, 2, 3), t.send("GET", "/stream").body())
        assertEquals(202, t.send("GET", "/end").status())
        assertTrue(t.send("GET", "/abort").abnormallyClosed())
    }

    // IR-HTTP-013 AC-6: Kotlin accepts these typed declarations from a platform type too; the "no platform type"
    // half rests on the package @NullMarked scope that HttpApiSurfaceTest IR_HTTP_013_AC5 pins for the five methods.
    @Test
    fun `IR-HTTP-013 AC-6 Kotlin reads bodyStream headerNames rawHeaders and isFromTrustedProxy without platform types`() {
        val t = TestApp.create()
        val seen = ArrayList<Any>()
        t.app().get("/raw") { req, res ->
            val s: InputStream = req.bodyStream()
            val names: Set<String> = req.headerNames()
            val raw: List<Map.Entry<String, String>> = req.rawHeaders()
            val trusted: Boolean = req.isFromTrustedProxy
            s.close()
            seen.addAll(listOf(s, names, raw, trusted))
            res.send("raw")
        }
        t.app().get("/big") { req, res ->
            val big: InputStream = req.bodyStream(2048L)
            big.close()
            seen += big
            res.send("big")
        }
        val raw = t.send("GET", "/raw", "X-A", "1")
        assertEquals(200, raw.status())
        assertEquals("raw", raw.text())
        val big = t.send("GET", "/big")
        assertEquals(200, big.status())
        assertEquals("big", big.text())
        assertEquals(5, seen.size)
    }

    // IR-HTTP-014 AC-5: append chains as a Response, onAbort takes a trailing lambda for the Runnable and relay takes a
    // Long length; the typed declarations show no platform type, as the package @NullMarked scope that
    // HttpApiSurfaceTest IR_HTTP_014_AC4 pins for the three methods implies.
    @Test
    fun `IR-HTTP-014 AC-5 Kotlin route lambdas call append onAbort and relay without platform types`() {
        val t = TestApp.create()
        val aborted = AtomicBoolean()
        t.app().get("/append") { _, res ->
            val chained: Response = res.append("Set-Cookie", "a=1").append("Set-Cookie", "b=2")
            res.onAbort { aborted.set(true) }
            chained.send("appended")
        }
        t.app().get("/relay") { _, res ->
            val input: InputStream = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5))
            res.relay(input, 5L)
        }
        val appended = t.send("GET", "/append")
        assertEquals(200, appended.status())
        assertEquals("appended", appended.text())
        assertEquals(listOf("a=1", "b=2"),
            appended.headers().filter { it.key.equals("Set-Cookie", true) }.map { it.value })
        assertFalse(aborted.get())
        val relayed = t.send("GET", "/relay")
        assertEquals(200, relayed.status())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), relayed.body())
    }

    // FR-HTTP-035 AC-1: a Kotlin trailing-lambda listener runs exactly once when the handler aborts twice
    @Test
    fun `FR-HTTP-035 AC-1 Kotlin onAbort lambda runs once over two res abort calls`() {
        val t = TestApp.create()
        val runs = AtomicInteger()
        t.app().get("/abort") { _, res ->
            res.onAbort { runs.incrementAndGet() }
            res.abort(IOException("x"))
            res.abort(IOException("x"))
        }
        assertTrue(t.send("GET", "/abort").abnormallyClosed())
        assertEquals(1, runs.get())
    }

    // IR-HTTP-017 AC-11: null is accepted only for etag, whose position HttpApiSurfaceTest pins as the one @Nullable
    // parameter of the two overloads
    @Test
    fun `IR-HTTP-017 AC-11 Kotlin route lambdas call both checkPreconditions overloads`() {
        val file = File.createTempFile("preconditions", ".txt")
        try {
            val t = TestApp.create()
            t.app().put("/new") { req, res ->
                req.checkPreconditions(null, -1L)
                res.send("created")
            }
            t.app().put("/tag") { req, res ->
                req.checkPreconditions("\"a\"", 0L)
                res.send("updated")
            }
            t.app().put("/file") { req, res ->
                req.checkPreconditions(file)
                res.send("replaced")
            }
            assertEquals("created", t.send("PUT", "/new", "If-None-Match", "*").text())
            assertEquals(412, t.send("PUT", "/new", "If-Match", "*").status())
            assertEquals("updated", t.send("PUT", "/tag", "If-Match", "\"a\"").text())
            assertEquals(412, t.send("PUT", "/tag", "If-Match", "\"b\"").status())
            assertEquals("replaced", t.send("PUT", "/file", "If-Match", "*").text())
            assertEquals(412, t.send("PUT", "/file", "If-None-Match", "*").status())
        } finally {
            file.delete()
        }
    }

    // close() is not overridden; the typed values and the String? of etag() show no platform type
    @Test
    fun `IR-HTTP-016 AC-8 Kotlin implements ContentSource and sends it from route lambdas`() {
        class TextSource(private val text: ByteArray) : ContentSource {
            override fun length(): Long = text.size.toLong()
            override fun lastModified(): Long = 1700000000123L
            override fun etag(): String? = "\"k\""
            override fun open(offset: Long): InputStream =
                ByteArrayInputStream(text, offset.toInt(), text.size - offset.toInt())
        }
        val source: ContentSource = TextSource("hello".toByteArray())
        source.close()
        val t = TestApp.create()
        t.app().get("/file") { _, res -> res.file(source, "text/plain") }
        t.app().get("/download") { _, res -> res.download(source, "a.txt") }
        val file = t.send("GET", "/file")
        assertEquals(200, file.status())
        assertEquals("hello", file.text())
        assertEquals("text/plain", file.header("Content-Type"))
        val download = t.send("GET", "/download")
        assertEquals("hello", download.text())
        assertEquals("attachment; filename=\"a.txt\"", download.header("Content-Disposition"))
    }

    // the typed receivers show that the calls chain without a platform type, a DSL or `!!`
    @Test
    fun `IR-HTTP-018 AC-11 Kotlin route lambdas set throttle and onProgress on req and res`() {
        val adapter = InMemoryHttpAdapter()
        val t = TestApp.create(adapter)
        var last = 0L
        t.app().get("/down") { _, res ->
            val paced: Response = res.throttle(1048576L).onProgress { transferred, total -> last = transferred }
            paced.send("hello")
        }
        var taken = 0L
        t.app().post("/up") { req, res ->
            val paced: Request = req.throttle(1048576L).onProgress { transferred, total -> taken = transferred }
            res.send(paced.bodyStream().readBytes())
        }
        assertEquals("hello", t.send("GET", "/down").text())
        assertEquals(5L, last) // FR-HTTP-040 AC-1
        val up = ClientRequest.of("POST", "/up").header("Content-Length", "6").body("upload".toByteArray())
        assertEquals("upload", adapter.send(up).text())
        assertEquals(6L, taken)
    }
}
