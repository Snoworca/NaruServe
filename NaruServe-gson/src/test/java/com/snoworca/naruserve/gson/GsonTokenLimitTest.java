package com.snoworca.naruserve.gson;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.HttpException;
import com.snoworca.naruserve.spi.JsonCodec;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

/** The limit on the structural tokens of one JSON body, through the default Gson codec. */
public class GsonTokenLimitTest {

    private static final int DEFAULT_TOKENS = 262144;

    private final InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
    private final TestApp t = TestApp.create(adapter);
    private final List<Throwable> errors = new ArrayList<>();

    private void start(JsonCodec codec) {
        t.app().jsonCodec(codec);
        t.app().post("/size", (req, res) -> {
            Object value = req.body(Object.class);
            res.send(value instanceof List ? String.valueOf(((List<?>) value).size()) : String.valueOf(value));
        });
        t.app().onError((error, req, res) -> errors.add(error));
        t.start();
    }

    /** An array of {@code tokens} structural tokens: the bracket and one comma or value start per further token. */
    private static String emptyObjects(int tokens) {
        StringBuilder sb = new StringBuilder(tokens * 2).append("[{}");
        int count = 2;
        for (; count + 2 <= tokens; count += 2) {
            sb.append(",{}");
        }
        return sb.append(count < tokens ? ",1]" : "]").toString();
    }

    private static String repeated(String record, int bytes) {
        StringBuilder sb = new StringBuilder(bytes).append('[').append(record);
        while (sb.length() + record.length() + 2 <= bytes) {
            sb.append(',').append(record);
        }
        return sb.append(']').toString();
    }

    private ClientResponse post(String json) {
        return adapter.send(ClientRequest.of("POST", "/size").header("Content-Type", "application/json")
                .body(json.getBytes(StandardCharsets.UTF_8)));
    }

    // SEC-JSON-001 AC-1
    @Test
    public void SEC_JSON_001_AC1_oneTokenPastTheDefaultIs413() {
        start(new GsonJsonCodec());
        assertEquals(200, post(emptyObjects(DEFAULT_TOKENS)).status());
        String over = emptyObjects(DEFAULT_TOKENS + 1);
        assertTrue(over.length() < 1048576);
        assertEquals(413, post(over).status());
        assertEquals("PAYLOAD_TOO_LARGE", ((HttpException) errors.get(0)).code());
    }

    // SEC-JSON-001 AC-2
    @Test
    public void SEC_JSON_001_AC2_charactersInsideStringsAreNotCounted() {
        start(new GsonJsonCodec());
        String inside = repeated(",[{", 900000).replace("[,[{", ",[{").replace(']', '[');
        assertEquals(200, post("[\"\\\"" + inside + "\\\\\",1]").status());
        assertEquals(413, post("[\"\\\\\"," + emptyObjects(DEFAULT_TOKENS) + "]").status());
    }

    // SEC-JSON-001 AC-3
    @Test
    public void SEC_JSON_001_AC3_theLimitGrowsWithJsonLimit() {
        t.app().jsonLimit(4L * 1048576);
        start(new GsonJsonCodec());
        assertEquals(200, post(emptyObjects(DEFAULT_TOKENS + 1)).status());
        assertEquals(200, post(emptyObjects(4 * DEFAULT_TOKENS)).status());
        assertEquals(413, post(emptyObjects(4 * DEFAULT_TOKENS + 1)).status());
    }

    /** Turns every failure into a value, as a careless codec may. */
    private static final class SwallowingCodec implements JsonCodec {
        @Override
        @SuppressWarnings("unchecked")
        public <T> @Nullable T decode(Reader reader, Type type) throws IOException {
            try {
                while (reader.read() >= 0) {
                    continue;
                }
            } catch (RuntimeException | IOException ignored) {
                return (T) "partial";
            }
            return (T) "whole";
        }

        @Override
        public void encode(@Nullable Object value, Writer writer) throws IOException {
            writer.write(String.valueOf(value));
        }
    }

    // SEC-JSON-001 AC-4
    @Test
    public void SEC_JSON_001_AC4_aSwallowingCodecStillGets413() {
        start(new SwallowingCodec());
        assertEquals("whole", post(emptyObjects(DEFAULT_TOKENS)).text());
        assertEquals(413, post(emptyObjects(DEFAULT_TOKENS + 1)).status());
    }

    /** A small typed record. */
    static final class Point {
        double x;
        double y;
    }

    // SEC-JSON-001 AC-5
    @Test
    public void SEC_JSON_001_AC5_aFullBodyOfSmallRecordsIsDecoded() {
        t.app().post("/points", (req, res) -> {
            List<Point> points = req.body(new com.snoworca.naruserve.TypeRef<List<Point>>() { });
            res.send(String.valueOf(points.get(points.size() - 1).y));
        });
        start(new GsonJsonCodec());
        assertEquals(200, post(repeated("{\"id\":1}", 1048576)).status());
        String points = repeated("{\"x\":1,\"y\":2}", 1048576);
        assertEquals(200, post(points).status());
        ClientResponse typed = adapter.send(ClientRequest.of("POST", "/points")
                .header("Content-Type", "application/json").body(points.getBytes(StandardCharsets.UTF_8)));
        assertEquals("2.0", typed.text());
    }
}
