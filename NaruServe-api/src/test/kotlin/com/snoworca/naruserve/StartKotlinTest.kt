package com.snoworca.naruserve

import com.snoworca.naruserve.internal.AppFactoryLoaderTest
import com.snoworca.naruserve.internal.AppStarter
import com.snoworca.naruserve.spi.AppFactory
import com.snoworca.naruserve.spi.ExchangeHandler
import com.snoworca.naruserve.spi.HttpAdapter
import com.snoworca.naruserve.spi.JsonCodec
import com.snoworca.naruserve.spi.ServerSettings
import com.snoworca.naruserve.testing.SettingsCapturingAdapter
import com.snoworca.naruserve.testing.TestSupport
import java.io.Reader
import java.io.Writer
import java.lang.reflect.Type
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private object StartCodec : JsonCodec {
    override fun <T : Any> decode(reader: Reader, type: Type): T = throw UnsupportedOperationException("decode")
    override fun encode(value: Any?, writer: Writer) = throw UnsupportedOperationException("encode")
}

/** The provider of the FR-DX-016 AC-9 run; its apps differ only in the adapter. */
class KotlinStartFactory : AppFactory {
    override fun create(): RestApp = create(SettingsCapturingAdapter())
    override fun create(adapter: HttpAdapter): RestApp =
        RestApp.builder().httpAdapter(adapter).jsonCodec(StartCodec).build()
}

/** The Kotlin calls of FR-DX-016 AC-9, run where RestApp's own loader sees [KotlinStartFactory]. */
object KotlinStartEntry {
    @JvmStatic
    fun run(): String {
        val adapter = SettingsCapturingAdapter()
        val handle: ServerHandle = RestApp.start(0, adapter) { app -> app.get("/x") { _, res -> res.send("ok") } }
        val url: String = handle.url()
        handle.shutdown(1, TimeUnit.SECONDS)
        val created: RestApp = RestApp.create(adapter)
        return "$url binds=${adapter.binds.size} ${handle.state()} ${created.state()}"
    }
}

/** An adapter written in Kotlin that serves one app and refuses the next, as [HttpAdapter] asks. */
private class OneAppAdapter(private val engine: HttpAdapter = SettingsCapturingAdapter()) : HttpAdapter by engine {
    private var bound = false

    override fun bind(settings: ServerSettings, handler: ExchangeHandler) {
        if (bound) {
            throw AdapterInUseException("one app only")
        }
        bound = true
        engine.bind(settings, handler)
    }
}

/** FR-DX-012 AC-8 and FR-DX-013 AC-4 in the engine-free NaruServe-api test run; the real engine run is in NaruServe-kotlin. */
class StartKotlinTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `FR-DX-016 AC-9 start and create with an adapter compile and run from Kotlin`() {
        val result = AppFactoryLoaderTest.callWithProviders(temp.root, KotlinStartEntry::class.java, "run",
            KotlinStartFactory::class.java)
        assertEquals("http://127.0.0.1:8080 binds=1 TERMINATED NEW", result)
    }

    @Test
    fun `FR-DX-016 AC-9 RestApp is a Java 8 class file with the new methods`() {
        RestApp::class.java.getMethod("create", HttpAdapter::class.java)
        RestApp::class.java.getMethod("start", Int::class.java, HttpAdapter::class.java, Configurer::class.java)
        assertEquals(52, TestSupport.classFileMajorVersion(RestApp::class.java))
    }

    // OPS-REL-019 AC-10, FR-DX-016 AC-11
    @Test
    fun `OPS-REL-019 AC-10 a Kotlin adapter refuses a second app with AdapterInUseException`() {
        val adapter = OneAppAdapter()
        val first = RestApp.builder().httpAdapter(adapter).jsonCodec(StartCodec).build()
        val second = RestApp.builder().httpAdapter(adapter).jsonCodec(StartCodec).build()
        first.listen(0)
        try {
            val refused: AdapterInUseException = assertThrows(AdapterInUseException::class.java) { second.listen(0) }
            assertEquals("one app only", refused.message)
            assertEquals(AppState.RUNNING, first.state())
        } finally {
            first.shutdown(1, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `FR-DX-012 AC-8 start compiles with a trailing lambda and without a provider throws the create error`() {
        try {
            // The chain app.get(...) is the last expression: its RestApp value is dropped by the void SAM.
            val handle: ServerHandle = RestApp.start(0) { app -> app.get("/x") { _, res -> res.send("ok") } }
            handle.shutdown(1, TimeUnit.SECONDS)
            fail("no AppFactory provider is on this class path")
        } catch (e: IllegalStateException) {
            assertTrue(e.message, e.message!!.contains("com.snoworca.naruserve:naruserve"))
        }
    }

    @Test
    fun `FR-DX-013 AC-4 url and shutdown are non-null and callable on the start handle`() {
        val adapter = SettingsCapturingAdapter()
        val app = RestApp.builder().httpAdapter(adapter).jsonCodec(StartCodec).build()
        val handle = AppStarter.start(app, 0, { a -> a.get("/x") { _, res -> res.send("ok") } },
            AppStarterKotlinSupport.loader(), AppStarterKotlinSupport.noHooks())
        val url: String = handle.url()
        assertEquals("http://127.0.0.1:8080", url)
        handle.shutdown(1, TimeUnit.SECONDS)
        assertEquals(AppState.TERMINATED, handle.state())
    }
}

/** Keeps the internal starter's registry out of the real JVM in the test above. */
private object AppStarterKotlinSupport {
    fun loader(): ClassLoader = StartKotlinTest::class.java.classLoader

    fun noHooks(): AppStarter.Hooks = object : AppStarter.Hooks {
        override fun add(hook: Thread) {}
        override fun remove(hook: Thread) {}
    }
}
