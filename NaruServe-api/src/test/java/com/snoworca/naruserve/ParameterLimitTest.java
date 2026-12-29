package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientRequest;
import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.TestApp;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** The limit on the number of query and urlencoded form pairs of one request. */
public class ParameterLimitTest {

    private final InMemoryHttpAdapter adapter = new InMemoryHttpAdapter();
    private final TestApp t = TestApp.create(adapter);
    private final List<Throwable> errors = new ArrayList<>();

    private void start() {
        t.app().post("/f", (req, res) -> res.send(req.form("p0") + "," + req.form("last")));
        t.app().get("/q", (req, res) -> res.send(req.query("p0") + "," + req.queries("p").size()));
        t.app().onError((error, req, res) -> errors.add(error));
        t.start();
    }

    /** {@code count} pairs with different names; the last one is named {@code last}. */
    private static String pairs(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count - 1; i++) {
            sb.append('p').append(i).append("=v&");
        }
        return sb.append("last=z").toString();
    }

    private ClientResponse form(String body) {
        return adapter.send(ClientRequest.of("POST", "/f").header("Content-Type", "application/x-www-form-urlencoded")
                .body(body.getBytes(StandardCharsets.UTF_8)));
    }

    private ClientResponse query(String query) {
        return adapter.send(ClientRequest.of("GET", "/q?" + query));
    }

    // SEC-HTTP-011 AC-1
    @Test
    public void SEC_HTTP_011_AC1_aFormOfMoreThan1000PairsIs413() {
        start();
        ClientResponse ok = form(pairs(1000));
        assertEquals(200, ok.status());
        assertEquals("v,z", ok.text());
        assertEquals(413, form(pairs(1001)).status());
        assertEquals(1, errors.size());
        assertEquals("PAYLOAD_TOO_LARGE", ((HttpException) errors.get(0)).code());
    }

    // SEC-HTTP-011 AC-2
    @Test
    public void SEC_HTTP_011_AC2_aQueryOfMoreThan1000PairsIs400BeforeTheHandler() {
        start();
        assertEquals(200, query(pairs(1000)).status());
        ClientResponse refused = query(pairs(1001));
        assertEquals(400, refused.status());
        assertEquals(1, errors.size());
        assertEquals("BAD_REQUEST", ((HttpException) errors.get(0)).code());
    }

    // SEC-HTTP-011 AC-3
    @Test
    public void SEC_HTTP_011_AC3_theSettingMovesBothLimitsAndIsChecked() {
        for (int bad : new int[] {0, -1, 1000001}) {
            try {
                t.app().parameterLimit(bad);
                fail("accepted " + bad);
            } catch (IllegalArgumentException e) {
                assertEquals("parameterLimit must be in 1..1000000: " + bad, e.getMessage());
            }
        }
        assertSame(t.app(), t.app().parameterLimit(1000000).parameterLimit(3));
        start();
        assertEquals(200, form(pairs(3)).status());
        assertEquals(413, form(pairs(4)).status());
        assertEquals(200, query(pairs(3)).status());
        assertEquals(400, query(pairs(4)).status());
        try {
            t.app().parameterLimit(5);
            fail("accepted after listen");
        } catch (IllegalStateException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("parameterLimit"));
        }
    }

    // SEC-HTTP-011 AC-4
    @Test
    public void SEC_HTTP_011_AC4_repeatedNamesCountAndEmptyPairsDoNot() {
        start();
        StringBuilder same = new StringBuilder("p=1");
        for (int i = 1; i < 1000; i++) {
            same.append("&&p=1");
        }
        ClientResponse ok = query(same.toString());
        assertEquals(200, ok.status());
        assertTrue(ok.text(), ok.text().endsWith(",1000"));
        assertEquals(400, query(same + "&p=1").status());
        assertEquals(413, form(same + "&p=1").status());
    }
}
