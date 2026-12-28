package com.snoworca.naruserve.proxy;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/**
 * Uploads longer than 1 GiB and 4 GiB through a proxy mount. {@link ProxyRequestBodyTest.HugeBodyMain} runs the proxy in a child
 * JVM with a 64 MiB heap, generates the bytes at its client and drops them at its backend, so nothing is stored
 * (FR-PROXY-023 AC-6). ProxyOptionsTest and ProxyRequestBodyTest check the limit's boundaries in the default build
 * (CON-BUILD-023 AC-4).
 */
public class ProxyLargeBodyLongRunningTest {

    private static final long ONE_GIB_PLUS_1 = 1073741825L;
    private static final long FOUR_GIB_PLUS_1 = 4294967297L;
    private static final long TIB = 1099511627776L;

    // FR-PROXY-023 AC-4, FR-PROXY-023 AC-6: .bodyLimit(1 TiB).totalTimeout(1, HOURS), sent with Content-Length
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC4_AC6_declaredUploadKeepsItsLength() throws Exception {
        assertRelayed("length", ONE_GIB_PLUS_1, "mount-1h");
    }

    // FR-PROXY-023 AC-4, FR-PROXY-023 AC-6: past the unsigned int range too, with Content-Length and chunked
    @Test(timeout = 1200000)
    public void fr_PROXY_023_AC4_AC6_uploadsOverFourGibibytes() throws Exception {
        assertRelayed("length", FOUR_GIB_PLUS_1, "mount-1h");
        assertRelayed("chunked", FOUR_GIB_PLUS_1, "mount-1h");
    }

    // FR-PROXY-023 AC-4, FR-PROXY-023 AC-6: the same upload sent chunked arrives chunked
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC4_AC6_chunkedUploadStaysChunked() throws Exception {
        assertRelayed("chunked", ONE_GIB_PLUS_1, "mount-1h");
    }

    // FR-PROXY-023 AC-5: a mount without bodyLimit in an app with rawBodyLimit(1 TiB)
    @Test(timeout = 600000)
    public void fr_PROXY_023_AC5_uploadUnderTheAppsRaisedRawBodyLimit() throws Exception {
        assertRelayed("length", ONE_GIB_PLUS_1, "app");
    }

    /** The backend got every byte with the framing the client sent; the client got the backend's response. */
    private static void assertRelayed(String framing, long total, String limitedBy) throws Exception {
        String output = ProxyRequestBodyTest.forwardHugeBody(framing, total, limitedBy, TIB);
        ProxyRequestBodyTest.assertForwarded(total, output);
        String framingLine = framing.equals("chunked")
                ? "BACKEND transfer-encoding: chunked" : "BACKEND content-length: " + total;
        List<String> framingLines = new ArrayList<>();
        for (String line : output.split("\\R")) {
            if (line.startsWith("BACKEND ")) {
                framingLines.add(line);
            }
        }
        assertEquals(Collections.singletonList(framingLine), framingLines);
    }
}
