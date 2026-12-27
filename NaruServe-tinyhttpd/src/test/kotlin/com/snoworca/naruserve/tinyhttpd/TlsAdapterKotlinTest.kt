package com.snoworca.naruserve.tinyhttpd

import com.snoworca.naruserve.RestApp
import com.snoworca.naruserve.testing.StubJsonCodec
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http
import com.snoworca.naruserve.tinyhttpd.TlsAdapterTest.Tls
import com.snoworca.tinyhttpd.TlsConfig
import java.io.DataInputStream
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TLS constructor from Kotlin; the API 21 half of AC-8 is the module's animal-sniffer task of the build. */
class TlsAdapterKotlinTest {

    // FR-ENGINE-015 AC-8
    @Test(timeout = 30000)
    fun `FR-ENGINE-015 AC-8 an app on TinyHttpdAdapter(tls) serves HTTPS from Kotlin`() {
        val tls: TlsConfig = Tls.config()
        val adapter = TinyHttpdAdapter(tls)
        assertTrue(adapter.isSecure)
        val app = RestApp.builder().httpAdapter(adapter).jsonCodec(StubJsonCodec()).build()
        app.get("/k") { req, res -> res.send("secure=${req.isSecure}") }
        val handle = app.listen(0)
        try {
            assertEquals("secure=true", Http.body(Tls.send(handle.port(), Http.get("/k"))))
        } finally {
            handle.shutdown(2, TimeUnit.SECONDS)
        }
    }

    // FR-ENGINE-015 AC-8: class file major version 52 with the constructor present
    @Test
    fun `FR-ENGINE-015 AC-8 the adapter is a Java 8 class file with the constructor`() {
        TinyHttpdAdapter::class.java.getConstructor(TlsConfig::class.java)
        DataInputStream(TinyHttpdAdapter::class.java.getResourceAsStream("TinyHttpdAdapter.class")!!).use {
            it.readInt()
            it.readUnsignedShort()
            assertEquals(52, it.readUnsignedShort())
        }
    }
}
