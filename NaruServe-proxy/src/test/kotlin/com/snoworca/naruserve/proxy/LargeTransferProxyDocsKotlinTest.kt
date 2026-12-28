package com.snoworca.naruserve.proxy

import com.snoworca.naruserve.RestApp
import com.snoworca.naruserve.testing.InMemoryHttpAdapter
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest
import com.snoworca.naruserve.testing.RecordingLogger
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The proxy.md example of a mount for large transfers: its body limit replaces the app's, and it still forwards. */
// @req OPS-DX-012
class LargeTransferProxyDocsKotlinTest {

    // docs-example: proxy.md#13
    @Test(timeout = 60000)
    fun `OPS-DX-012 AC-4 a mount with bodyLimit and totalTimeout forwards a body over the app's raw body limit`() {
        val backend = RawBackend.answering(RawBackend.response(200, "stored"))
        val url = backend.url()
        val adapter = InMemoryHttpAdapter()
        val app = RestApp.builder().httpAdapter(adapter).jsonCodec(GatewayEndToEndTest.MapJsonCodec())
            .logger(RecordingLogger()).build()
        try {
            app.use("/files", Proxy.to(url)
                .bodyLimit(20L * 1024 * 1024 * 1024)
                .totalTimeout(6, TimeUnit.HOURS))
            app.use("/default", Proxy.to(url))
            app.listen(0)

            val body = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
            fun put(path: String) = adapter.send(ClientRequest.of("PUT", path)
                .header("Content-Length", body.size.toString()).body(body))
            assertEquals("a mount without bodyLimit uses the app's rawBodyLimit of 1 MiB", 413, put("/default/a.bin").status())
            val stored = put("/files/a.bin")
            assertEquals(200, stored.status())
            assertEquals("stored", stored.text())
            assertArrayEquals(body, backend.onlyRequest().body)
        } finally {
            app.shutdown(2, TimeUnit.SECONDS)
            backend.close()
        }
    }
}
