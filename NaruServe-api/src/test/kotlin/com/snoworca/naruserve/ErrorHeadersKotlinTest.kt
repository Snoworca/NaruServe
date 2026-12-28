package com.snoworca.naruserve

import com.snoworca.naruserve.common.ResponseValues
import com.snoworca.naruserve.testing.InMemoryHttpAdapter
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest
import com.snoworca.naruserve.testing.TestApp
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ResponseValues.errorHeaders in an error handler that writes its own body. */
class ErrorHeadersKotlinTest {

    // IR-AUTH-006 AC-4: the rule the PROD error layer of auth uses is there for an app's own handler too
    @Test
    fun `IR-AUTH-006 AC-4 an error handler of the app keeps the headers of the exception`() {
        val adapter = InMemoryHttpAdapter()
        val t = TestApp.create(adapter)
        t.app().get("/busy") { _, _ -> throw HttpException(503).withHeader("Retry-After", "1") }
        t.app().get("/broken") { _, res ->
            res.type("text/csv").header("Content-Encoding", "gzip")
            throw IllegalStateException("broken")
        }
        t.app().onError { error, _, res ->
            ResponseValues.errorHeaders(res, error)
            res.status(503).send("later")
        }
        t.start()
        try {
            val busy = adapter.send(ClientRequest.of("GET", "/busy"))
            assertEquals("later", busy.text())
            assertEquals("1", busy.header("Retry-After"))
            assertEquals("text/plain; charset=UTF-8", busy.header("Content-Type"))
            val broken = adapter.send(ClientRequest.of("GET", "/broken"))
            assertNull(broken.header("Retry-After"))
            assertNull(broken.header("Content-Encoding"))
            assertEquals("text/plain; charset=UTF-8", broken.header("Content-Type"))
        } finally {
            t.app().shutdown(2, TimeUnit.SECONDS)
        }
    }
}
