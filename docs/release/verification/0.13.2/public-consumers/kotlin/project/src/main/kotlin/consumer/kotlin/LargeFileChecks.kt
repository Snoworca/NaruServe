package consumer.kotlin

import com.snoworca.naruserve.ContentSource
import com.snoworca.naruserve.RestApp
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter
import com.snoworca.tinyhttpd.TlsConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

private const val PASSWORD = "consumer-test"
private val DATA = "0123456789".toByteArray()

private class Bytes : ContentSource {
    override fun length(): Long = DATA.size.toLong()
    override fun lastModified(): Long = 0
    override fun etag(): String? = "\"v1\""
    override fun open(offset: Long): InputStream = ByteArrayInputStream(DATA, offset.toInt(), DATA.size - offset.toInt())
}

/** What 0.13.0 adds: a Range answer from a ContentSource, a 412 and an app that serves HTTPS itself. */
internal fun largeFileChecks(): List<String> {
    val directory = Files.createTempDirectory("naruserve-consumer").toFile()
    try {
        val store = File(directory, "server.p12")
        createCertificate(store)
        val tls = TlsConfig.builder().keyStore(store, "PKCS12", PASSWORD.toCharArray()).build()
        val app = RestApp.create(TinyHttpdAdapter(tls))
        app.get("/file") { _, res -> res.file(Bytes(), "text/plain") }
        app.get("/secure") { req, res -> res.send(req.isSecure().toString()) }
        val server = app.listen(0)
        try {
            check(server.url().startsWith("https://")) { server.url() }
            val trust = trusting(store)
            fun open(path: String, vararg headers: Pair<String, String>): HttpsURLConnection {
                val connection = URL("https://127.0.0.1:${server.port()}$path").openConnection() as HttpsURLConnection
                connection.sslSocketFactory = trust.socketFactory
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                return connection
            }
            fun HttpsURLConnection.answers(status: Int, text: String) {
                check(responseCode == status) { "status $responseCode" }
                val body = inputStream.use { String(it.readBytes()) }
                check(body == text) { "body $body" }
            }
            open("/secure").answers(200, "true")
            val part = open("/file", "Range" to "bytes=2-5")
            part.answers(206, "2345")
            check(part.getHeaderField("Content-Range") == "bytes 2-5/10")
            open("/file", "If-Match" to "\"v1\"").answers(200, "0123456789")
            check(open("/file", "If-Match" to "\"old\"").responseCode == 412)
        } finally {
            server.shutdown(2, TimeUnit.SECONDS)
        }
    } finally {
        directory.deleteRecursively()
    }
    return listOf("TinyHttpdAdapter(TlsConfig) answers a verified HTTPS request and req.isSecure() is true",
        "ContentSource answers Range with 206 over TLS", "a stale If-Match gives 412")
}

private fun createCertificate(store: File) {
    val keytool = ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "server",
        "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
        "-storetype", "PKCS12", "-keystore", store.path, "-storepass", PASSWORD, "-keypass", PASSWORD).inheritIO().start()
    check(keytool.waitFor() == 0) { "keytool failed" }
}

private fun trusting(store: File): SSLContext {
    val own = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, PASSWORD.toCharArray()) } }
    val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
    trusted.setCertificateEntry("server", own.getCertificate("server"))
    val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
    return SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
}
