package com.snoworca.naruserve.bootstrap

import com.snoworca.naruserve.RestApp
import com.snoworca.naruserve.testing.TestCertificates
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter
import com.snoworca.tinyhttpd.TlsConfig
import java.io.File
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The TLS example of app.md on the real bootstrap: both entry points that take an adapter serve HTTPS. */
// @req OPS-ENGINE-003
class TlsDocsKotlinTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpsURLConnection
        c.sslSocketFactory = TestCertificates.selfSignedClient().socketFactory
        c.setHostnameVerifier { _, _ -> true }
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.setRequestProperty("Connection", "close")
        try {
            return "${c.responseCode} ${c.inputStream.readBytes().toString(Charsets.UTF_8)}"
        } finally {
            c.disconnect()
        }
    }

    // docs-example: app.md#7
    // adapted: port 0 instead of 8443 and 8444, and a key store with a password made for this run
    @Test(timeout = 60000)
    fun `OPS-ENGINE-003 AC-3 start and create on a TLS adapter serve HTTPS`() {
        val password = TestCertificates.PASSWORD.toCharArray()
        val file = File(folder.root, "server.p12")
        val keys = java.security.KeyStore.getInstance("PKCS12")
        keys.load(null, null)
        val store = TestCertificates.selfSignedStore()
        for (alias in store.aliases()) {
            keys.setKeyEntry(alias, store.getKey(alias, password), password, store.getCertificateChain(alias))
        }
        file.outputStream().use { keys.store(it, password) }
        val tls = TlsConfig.builder().keyStore(file, "PKCS12", password).build()

        val server = RestApp.start(0, TinyHttpdAdapter(tls)) { app ->
            app.get("/hello") { _, res -> res.send("hello") }
        }
        try {
            assertEquals("https://127.0.0.1:${server.port()}", server.url())
            assertEquals("200 hello", get("${server.url()}/hello"))

            val admin = RestApp.create(TinyHttpdAdapter(tls))
            admin.get("/status") { _, res -> res.send("ok") }
            val handle = admin.listen(0)
            try {
                assertEquals("200 ok", get("${handle.url()}/status"))
            } finally {
                handle.shutdown(5, TimeUnit.SECONDS)
            }
        } finally {
            server.shutdown(5, TimeUnit.SECONDS)
        }
    }
}
