package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.TestApp;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** What the default error page tells a client and what the log keeps (SEC-APP-031). */
public class DefaultErrorPageTest {

    private static final String PATH = new File("secret/place.txt").getAbsolutePath();

    private final RecordingLogger log = new RecordingLogger();
    private final TestApp t = TestApp.create();

    private static String page(String text) {
        return "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n<title>Error</title>\n</head>\n"
                + "<body>\n<pre>" + text + "</pre>\n</body>\n</html>\n";
    }

    private void throwing(String path, Exception error) {
        t.app().get(path, (req, res) -> {
            throw error;
        });
    }

    private List<String> logged(String level) {
        List<String> out = new ArrayList<>();
        synchronized (log.lines) {
            for (String line : log.lines) {
                if (line.startsWith(level + " ")) {
                    out.add(line);
                }
            }
        }
        return out;
    }

    // SEC-APP-031 AC-1 AC-2 AC-4
    @Test
    public void ac1_thePageHoldsTheReasonPhraseOnly() {
        t.app().logger(log);
        IllegalStateException failure = new IllegalStateException("cannot read " + PATH, new RuntimeException("cause"));
        throwing("/500", failure);
        throwing("/404", new HttpException(404, "no row in table users"));
        throwing("/503", new HttpException(503, "db1 is down", failure).withHeader("Retry-After", "5"));
        throwing("/413", new BodyTooLargeException(1));
        throwing("/499", new HttpException(499, "odd"));
        t.app().get("/bad/:id", (req, res) -> res.send(req.param("id")));
        assertEquals(page("Internal Server Error"), t.send("GET", "/500").text());
        assertEquals(page("Not Found"), t.send("GET", "/404").text());
        ClientResponse unavailable = t.send("GET", "/503");
        assertEquals(503, unavailable.status());
        assertEquals("5", unavailable.header("Retry-After"));
        assertEquals("default-src 'none'", unavailable.header("Content-Security-Policy"));
        assertEquals(page("Service Unavailable"), unavailable.text());
        assertEquals(page("Payload Too Large"), t.send("GET", "/413").text());
        assertEquals(page("Error"), t.send("GET", "/499").text());
        assertEquals(page("Bad Request"), t.send("GET", "/bad/%zz").text());
        assertEquals(page("Cannot GET /none"), t.send("GET", "/none").text());
        assertEquals(1, logged("ERROR").size());
        assertEquals(Collections.<Throwable>singletonList(failure), log.errors);
        assertEquals(Collections.<String>emptyList(), logged("WARN"));
    }

    // SEC-APP-031 AC-3 AC-4
    @Test
    public void ac3_errorDetailsShowsTheExceptionAndWarnsOnce() {
        t.app().logger(log);
        assertSame(t.app(), t.app().errorDetails(true));
        throwing("/500", new IllegalStateException("cannot read <" + PATH + ">", new RuntimeException("cause")));
        String body = t.send("GET", "/500").text();
        assertTrue(body, body.contains("java.lang.IllegalStateException: cannot read &lt;" + PATH + "&gt;<br>"));
        assertTrue(body, body.contains("<br>\tat "));
        assertTrue(body, body.contains("Caused by: java.lang.RuntimeException: cause<br>"));
        assertEquals(1, logged("ERROR").size());
        assertEquals(1, logged("WARN").size());
        assertTrue(logged("WARN").get(0), logged("WARN").get(0).contains("errorDetails(true)"));
        try {
            t.app().errorDetails(false);
            fail("changed after listen");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("errorDetails"));
        }
    }

    // SEC-APP-031 AC-3
    @Test
    public void ac3_errorDetailsCanBeTurnedOffAgain() {
        t.app().errorDetails(true).errorDetails(false);
        throwing("/500", new IllegalStateException("inside"));
        assertEquals(page("Internal Server Error"), t.send("GET", "/500").text());
    }

    // SEC-APP-031 AC-5
    @Test
    public void ac5_anErrorThatEndsTheRequestIsLoggedOnce() {
        t.app().logger(log);
        Error[] errors = {new StackOverflowError("handler"), new AssertionError("middleware"), new AssertionError("onError")};
        t.app().get("/handler", (req, res) -> {
            throw errors[0];
        });
        t.app().use("/middleware", (req, res, next) -> {
            throw errors[1];
        });
        throwing("/on-error", new HttpException(400));
        t.app().onError((error, req, res) -> {
            throw errors[2];
        });
        String[] paths = {"/handler", "/middleware", "/on-error"};
        for (int i = 0; i < paths.length; i++) {
            log.errors.clear();
            log.lines.clear();
            try {
                assertTrue(paths[i], t.send("GET", paths[i]).abnormallyClosed());
            } catch (Error thrown) {
                assertSame(errors[i], thrown); // the in-memory adapter may hand it to the caller
            }
            assertEquals(paths[i], Collections.<Throwable>singletonList(errors[i]), log.errors);
            assertEquals(paths[i], 1, logged("ERROR").size());
            assertFalse(paths[i], logged("ERROR").get(0).isEmpty());
        }
    }
}
