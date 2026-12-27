package com.snoworca.naruserve.spi

import com.snoworca.naruserve.RestApp
import com.snoworca.naruserve.testing.InMemoryHttpAdapter
import com.snoworca.naruserve.testing.StubJsonCodec
import java.io.DataInputStream
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** The SPI additions for TLS from Kotlin; the API 21 half of AC-5 is the module's animal-sniffer task of the build. */
class TlsSpiKotlinTest {

    private object PlainAdapter : HttpAdapter {
        override fun bind(host: String, port: Int, handler: ExchangeHandler) {}
        override fun boundPort(): Int = 0
        override fun stop(timeout: Long, unit: TimeUnit) {}
        override fun release() {}
    }

    private object CreateOnly : AppFactory {
        override fun create(): RestApp =
            RestApp.builder().httpAdapter(InMemoryHttpAdapter()).jsonCodec(StubJsonCodec()).build()
    }

    // IR-HTTP-015 AC-5: neither object overrides the new methods
    @Test
    fun `IR-HTTP-015 AC-5 a Kotlin adapter and a Kotlin factory need neither new method`() {
        val secure: Boolean = PlainAdapter.isSecure
        assertFalse(secure)
        assertNotNull(CreateOnly.create())
        assertThrows(UnsupportedOperationException::class.java) { CreateOnly.create(PlainAdapter) }
    }

    // IR-HTTP-015 AC-5: class file major version 52 with both methods present
    @Test
    fun `IR-HTTP-015 AC-5 both SPI types are Java 8 class files with the new methods`() {
        HttpAdapter::class.java.getMethod("isSecure")
        AppFactory::class.java.getMethod("create", HttpAdapter::class.java)
        for (type in listOf(HttpAdapter::class.java, AppFactory::class.java)) {
            DataInputStream(type.getResourceAsStream(type.simpleName + ".class")!!).use {
                it.readInt()
                it.readUnsignedShort()
                assertEquals(type.name, 52, it.readUnsignedShort())
            }
        }
    }
}
