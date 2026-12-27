package com.snoworca.naruserve

import com.snoworca.naruserve.internal.AppStarter
import com.snoworca.naruserve.spi.AppFactory
import com.snoworca.naruserve.spi.HttpAdapter
import com.snoworca.naruserve.spi.JsonCodec
import com.snoworca.naruserve.testing.SettingsCapturingAdapter
import com.snoworca.naruserve.testing.TestSupport
import java.io.File
import java.io.Reader
import java.io.Writer
import java.lang.reflect.Type
import java.net.URLClassLoader
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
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

/** FR-DX-012 AC-8 and FR-DX-013 AC-4 in the engine-free NaruServe-api test run; the real engine run is in NaruServe-kotlin. */
class StartKotlinTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `FR-DX-016 AC-9 start and create with an adapter compile and run from Kotlin`() {
        val services = File(temp.root, "META-INF/services/" + AppFactory::class.java.name)
        assertTrue(services.parentFile.mkdirs())
        services.writeText(KotlinStartFactory::class.java.name)
        val classPath = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it) }
        val urls = (listOf(temp.root) + classPath).map { it.toURI().toURL() }.toTypedArray()
        URLClassLoader(urls, ClassLoader.getSystemClassLoader().parent).use { own ->
            val result = own.loadClass(KotlinStartEntry::class.java.name).getMethod("run").invoke(null)
            assertEquals("http://127.0.0.1:8080 binds=1 TERMINATED NEW", result)
        }
    }

    @Test
    fun `FR-DX-016 AC-9 RestApp is a Java 8 class file with the new methods`() {
        RestApp::class.java.getMethod("create", HttpAdapter::class.java)
        RestApp::class.java.getMethod("start", Int::class.java, HttpAdapter::class.java, Configurer::class.java)
        assertEquals(52, TestSupport.classFileMajorVersion(RestApp::class.java))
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
