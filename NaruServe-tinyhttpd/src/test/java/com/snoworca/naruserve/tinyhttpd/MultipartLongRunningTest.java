package com.snoworca.naruserve.tinyhttpd;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.UploadFile;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.tinyhttpd.RawTargetSocketTest.Http;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The only test that stores a body larger than 4 GiB: one file part of 4294967297 bytes over a TinyHttpd socket, spooled
 * to disk and saved, which needs the space of the temp file and of the saved copy. MultipartParserTest checks the
 * length arithmetic of the same rules in the default build.
 */
public class MultipartLongRunningTest {

    private static final long SIZE = 4294967297L;
    private static final long LIMIT = 5368709120L;
    /** The temp file, the saved copy and 1 GiB that other processes keep. */
    private static final long SPACE_NEEDED = 2 * SIZE + (1L << 30);
    private static final String HEAD = "--big\r\nContent-Disposition: form-data; name=\"f\"; filename=\"big.bin\"\r\n\r\n";
    private static final String TAIL = "\r\n--big--\r\n";

    /** Deletes both files, also when the test fails or times out. */
    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    // FR-MULTIPART-007 AC-1, FR-MULTIPART-007 AC-2, CON-BUILD-023 AC-3: size(), the saved length and the checksum are
    // exact, and the used heap grows by less than 8 MiB while the handler holds the part
    @Test(timeout = 1800000)
    public void FR_MULTIPART_007_AC1_AC2_filePartOverFourGibibytesIsSpooledAndSaved() throws Exception {
        long free = tmp.getRoot().getUsableSpace();
        assertTrue("needs " + SPACE_NEEDED + " bytes free in " + tmp.getRoot() + ", has " + free, free >= SPACE_NEEDED);
        File spool = tmp.newFolder("spool");
        File dest = new File(tmp.getRoot(), "saved.bin");
        long[] heap = new long[2];
        long[] spooled = new long[2];
        RestApp app = Http.app(new TinyHttpdAdapter(), new RecordingLogger());
        app.multipart(o -> o.maxFileSize(LIMIT).maxRequestSize(LIMIT).tempDirectory(spool));
        app.post("/up", (req, res) -> {
            UploadFile f = req.requireFile("f");
            heap[1] = usedHeap();
            File[] files = spool.listFiles();
            spooled[0] = files.length;
            spooled[1] = files[0].length();
            f.save(dest);
            res.send("size=" + f.size());
        });
        int port = app.listen(0).port();
        try {
            CRC32 sent = new CRC32();
            heap[0] = usedHeap();
            String response = upload(port, sent);
            assertEquals(response, 200, Http.status(response));
            assertTrue(response, response.endsWith("\r\n\r\nsize=" + SIZE));
            assertEquals("one temp file", 1, spooled[0]);
            assertEquals("the temp file holds the whole part", SIZE, spooled[1]);
            assertEquals(SIZE, dest.length());
            assertEquals(sent.getValue(), checksum(dest));
            assertEquals("the temp file is gone", 0, spool.list().length);
            long growth = heap[1] - heap[0];
            assertTrue("heap grew by " + growth, growth < 8388608L);
        } finally {
            app.shutdown(10, TimeUnit.SECONDS);
        }
    }

    private static long usedHeap() {
        System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    /** Sends the part block by block, adds its content to {@code sent} and returns the whole response. */
    private static String upload(int port, CRC32 sent) throws IOException {
        try (Socket s = new Socket("127.0.0.1", port)) {
            s.setSoTimeout(900000); // the handler saves the file before it answers
            OutputStream out = s.getOutputStream();
            out.write(ascii("POST /up HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n"
                    + "Content-Type: multipart/form-data; boundary=big\r\n"
                    + "Content-Length: " + (HEAD.length() + SIZE + TAIL.length()) + "\r\n\r\n" + HEAD));
            byte[] block = new byte[1 << 16];
            new Random(70).nextBytes(block);
            long index = 0;
            for (long left = SIZE; left > 0; index++) {
                int n = (int) Math.min(block.length, left);
                for (int i = 0; i < 8; i++) {
                    block[i] = (byte) (index >>> (8 * i)); // no two blocks are equal, so a lost or moved one shows
                }
                sent.update(block, 0, n);
                out.write(block, 0, n);
                left -= n;
            }
            out.write(ascii(TAIL));
            out.flush();
            return Http.readAll(s.getInputStream());
        }
    }

    private static long checksum(File f) throws IOException {
        CRC32 crc = new CRC32();
        byte[] b = new byte[1 << 16];
        try (InputStream in = new FileInputStream(f)) {
            for (int n; (n = in.read(b)) != -1; ) {
                crc.update(b, 0, n);
            }
        }
        return crc.getValue();
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }
}
