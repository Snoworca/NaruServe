package consumer;

import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.ServerHandle;
import com.snoworca.naruserve.tinyhttpd.TinyHttpdAdapter;
import com.snoworca.tinyhttpd.TlsConfig;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** What 0.13.0 adds: a Range answer from a ContentSource, a 412 and an app that serves HTTPS itself. */
final class LargeFileChecks {
    private static final char[] PASSWORD = "consumer-test".toCharArray();
    private static final byte[] DATA = "0123456789".getBytes(StandardCharsets.UTF_8);

    private LargeFileChecks() { }

    private static final class Bytes implements ContentSource {
        @Override public long length() { return DATA.length; }
        @Override public long lastModified() { return 0; }
        @Override public String etag() { return "\"v1\""; }
        @Override public InputStream open(long offset) {
            return new ByteArrayInputStream(DATA, (int) offset, DATA.length - (int) offset);
        }
        @Override public void close() { }
    }

    static List<String> run() throws Exception {
        Path directory = Files.createTempDirectory("naruserve-consumer");
        File store = new File(directory.toFile(), "server.p12");
        try {
            createCertificate(store);
            TlsConfig tls = TlsConfig.builder().keyStore(store, "PKCS12", PASSWORD).build();
            RestApp app = RestApp.create(new TinyHttpdAdapter(tls));
            app.get("/file", (req, res) -> res.file(new Bytes(), "text/plain"));
            app.get("/secure", (req, res) -> res.send(String.valueOf(req.isSecure())));
            ServerHandle server = app.listen(0);
            try {
                check(server.url().startsWith("https://"), "url " + server.url());
                SSLContext trust = trusting(store);
                expect(open(server, trust, "/secure", null, null), 200, "true");
                HttpURLConnection part = open(server, trust, "/file", "Range", "bytes=2-5");
                expect(part, 206, "2345");
                check("bytes 2-5/10".equals(part.getHeaderField("Content-Range")), "Content-Range");
                expect(open(server, trust, "/file", "If-Match", "\"v1\""), 200, "0123456789");
                check(open(server, trust, "/file", "If-Match", "\"old\"").getResponseCode() == 412, "If-Match");
            } finally {
                server.shutdown(2, TimeUnit.SECONDS);
            }
        } finally {
            Files.deleteIfExists(store.toPath());
            Files.deleteIfExists(directory);
        }
        return Arrays.asList("TinyHttpdAdapter(TlsConfig) answers a verified HTTPS request and req.isSecure() is true",
                "ContentSource answers Range with 206 over TLS", "a stale If-Match gives 412");
    }

    private static void createCertificate(File store) throws Exception {
        Process keytool = new ProcessBuilder(System.getProperty("java.home") + "/bin/keytool", "-genkeypair", "-alias", "server",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=localhost", "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
                "-storetype", "PKCS12", "-keystore", store.getPath(), "-storepass", new String(PASSWORD), "-keypass", new String(PASSWORD))
                .inheritIO().start();
        check(keytool.waitFor() == 0, "keytool failed");
    }

    private static SSLContext trusting(File store) throws Exception {
        KeyStore own = KeyStore.getInstance("PKCS12");
        try (InputStream in = new FileInputStream(store)) { own.load(in, PASSWORD); }
        KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
        trusted.load(null, null);
        trusted.setCertificateEntry("server", own.getCertificate("server"));
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(trusted);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, factory.getTrustManagers(), null);
        return context;
    }

    private static HttpURLConnection open(ServerHandle server, SSLContext trust, String path, String name, String value) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) new URL("https://127.0.0.1:" + server.port() + path).openConnection();
        connection.setSSLSocketFactory(trust.getSocketFactory());
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(5000);
        if (name != null) { connection.setRequestProperty(name, value); }
        return connection;
    }

    private static void expect(HttpURLConnection connection, int status, String text) throws Exception {
        check(connection.getResponseCode() == status, "status " + connection.getResponseCode());
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        try (InputStream in = connection.getInputStream()) { for (int b = in.read(); b >= 0; b = in.read()) { body.write(b); } }
        check(text.equals(new String(body.toByteArray(), StandardCharsets.UTF_8)), "body " + body);
    }

    private static void check(boolean condition, String message) {
        if (!condition) { throw new AssertionError(message); }
    }
}
