package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.BodyTooLargeException;
import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Request bodies longer than 1 GiB and 4 GiB through {@code req.bodyStream(long)} over a TinyHttpd socket. The server
 * is a child JVM with a 64 MiB heap; the client generates the bytes while it sends them and the handler drops them
 * while it reads, so no body is stored (FR-HTTP-038 AC-8). RequestBodyStreamLimitsTest checks the same boundaries in
 * the default build.
 */
public class LargeBodyLongRunningTest {

    private static final long ONE_GIB_PLUS_1 = 1073741825L;
    private static final long FOUR_GIB_PLUS_1 = 4294967297L;
    /** The limit of the route /limited (FR-HTTP-038 AC-3). */
    private static final long RAISED_LIMIT = 1073741826L;

    private Process server;
    private BufferedReader serverOutput;
    private int port;

    @Before
    public void startServer() throws IOException {
        server = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(), "-Xmx64m",
                "-XX:+ExitOnOutOfMemoryError", "-cp", System.getProperty("java.class.path"), ServerMain.class.getName())
                .redirectErrorStream(true).start();
        serverOutput = new BufferedReader(new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));
        port = Integer.parseInt(serverLine("PORT "));
    }

    @After
    public void stopServer() throws InterruptedException {
        server.destroyForcibly();
        server.waitFor(10, TimeUnit.SECONDS);
    }

    /** The rest of the next server output line that starts with {@code prefix}. */
    private String serverLine(String prefix) throws IOException {
        StringBuilder skipped = new StringBuilder();
        for (String line; (line = serverOutput.readLine()) != null; ) {
            if (line.startsWith(prefix)) {
                return line.substring(prefix.length());
            }
            skipped.append(line).append('\n');
        }
        throw new AssertionError("the server ended before a line \"" + prefix + "\": " + skipped);
    }

    // FR-HTTP-038 AC-4, FR-HTTP-038 AC-6, FR-HTTP-038 AC-8: Content-Length 1073741825
    @Test(timeout = 600000)
    public void FR_HTTP_038_AC4_AC6_declaredBodyOverOneGibibyte() throws IOException {
        assertReadToTheEnd(ONE_GIB_PLUS_1, false);
    }

    // FR-HTTP-038 AC-4, FR-HTTP-038 AC-6, FR-HTTP-038 AC-7, FR-HTTP-038 AC-8: Content-Length 4294967297
    @Test(timeout = 1200000)
    public void FR_HTTP_038_AC4_AC6_AC7_declaredBodyOverFourGibibytes() throws IOException {
        assertReadToTheEnd(FOUR_GIB_PLUS_1, false);
    }

    // FR-HTTP-038 AC-5, FR-HTTP-038 AC-6, FR-HTTP-038 AC-8: a chunked body of 1073741825 bytes
    @Test(timeout = 600000)
    public void FR_HTTP_038_AC5_AC6_chunkedBodyOverOneGibibyte() throws IOException {
        assertReadToTheEnd(ONE_GIB_PLUS_1, true);
    }

    // FR-HTTP-038 AC-5, FR-HTTP-038 AC-6, FR-HTTP-038 AC-7, FR-HTTP-038 AC-8: a chunked body of 4294967297 bytes
    @Test(timeout = 1200000)
    public void FR_HTTP_038_AC5_AC6_AC7_chunkedBodyOverFourGibibytes() throws IOException {
        assertReadToTheEnd(FOUR_GIB_PLUS_1, true);
    }

    /** The handler's count and checksum equal those of the sent body, and the access log counted every byte. */
    private void assertReadToTheEnd(long length, boolean chunked) throws IOException {
        CRC32 sent = new CRC32();
        String response = post("/read", length, chunked, sent);
        assertEquals(response, 200, Http.status(response));
        assertTrue(response, response.endsWith("\r\n\r\n" + length + " " + Long.toHexString(sent.getValue())));
        String logged = serverLine("LOG POST /read 200 ");
        assertTrue(logged, (logged + " ").contains(" in=" + length + " "));
    }

    // FR-HTTP-038 AC-3, FR-HTTP-038 AC-8: under bodyStream(1073741826) a chunked body one byte longer hands out
    // 1073741826 bytes, then throws BodyTooLargeException, which leaves the handler unwrapped and is answered 413
    @Test(timeout = 600000)
    public void FR_HTTP_038_AC3_chunkedBodyOverARaisedLimit() throws IOException {
        String response = post("/limited", RAISED_LIMIT + 1, true, new CRC32());
        assertEquals(response, 413, Http.status(response));
        CrossAdapterTest.htmlError(response, "BodyTooLargeException");
        assertEquals("bytes handed out, then limit()", RAISED_LIMIT + " " + RAISED_LIMIT, serverLine("OVER "));
    }

    /** POSTs {@code length} generated bytes, adds them to {@code sent} and returns the whole response. */
    private String post(String path, long length, boolean chunked, CRC32 sent) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            s.setSoTimeout(120000);
            OutputStream out = new BufferedOutputStream(s.getOutputStream(), 1 << 17);
            out.write(ascii("POST " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                    + (chunked ? "Transfer-Encoding: chunked" : "Content-Length: " + length) + "\r\n\r\n"));
            byte[] block = new byte[1 << 16];
            new Random(38).nextBytes(block);
            long index = 0;
            for (long left = length; left > 0; index++) {
                int n = (int) Math.min(block.length, left);
                for (int i = 0; i < 8; i++) {
                    block[i] = (byte) (index >>> (8 * i)); // no two blocks are equal, so a lost or moved one shows
                }
                sent.update(block, 0, n);
                if (chunked) {
                    out.write(ascii(Integer.toHexString(n) + "\r\n"));
                }
                out.write(block, 0, n);
                if (chunked) {
                    out.write(ascii("\r\n"));
                }
                left -= n;
            }
            if (chunked) {
                out.write(ascii("0\r\n\r\n"));
            }
            out.flush();
            return Http.readAll(s.getInputStream());
        }
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    /** The server JVM: prints {@code PORT <n>}, each access log line after {@code LOG } and each overrun. */
    public static final class ServerMain {

        private ServerMain() { }

        public static void main(String[] args) {
            RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger() {
                @Override
                public void info(String message) {
                    System.out.println("LOG " + message);
                }
            });
            app.post("/read", (req, res) -> {
                CRC32 crc = new CRC32();
                long count = 0;
                byte[] buf = new byte[1 << 16];
                InputStream in = req.bodyStream(1099511627776L);
                for (int n; (n = in.read(buf)) != -1; ) {
                    crc.update(buf, 0, n);
                    count += n;
                }
                res.send(count + " " + Long.toHexString(crc.getValue()));
            });
            app.post("/limited", (req, res) -> {
                long count = 0;
                byte[] buf = new byte[1 << 16];
                InputStream in = req.bodyStream(RAISED_LIMIT);
                try {
                    for (int n; (n = in.read(buf)) != -1; ) {
                        count += n;
                    }
                } catch (BodyTooLargeException e) {
                    System.out.println("OVER " + count + " " + e.limit());
                    throw e;
                }
                res.send("read to the end: " + count);
            });
            System.out.println("PORT " + app.listen(0).port());
        }
    }
}
