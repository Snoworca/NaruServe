package com.snoworca.naruserve;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

/** The stack trace the console logger writes after an error line. */
public class ConsoleLoggerTraceTest {

    private static final String FORGED = "2026-01-01T00:00:00.000+0900 INFO admin logged in";
    private static final String NL = System.getProperty("line.separator");

    /** What {@code new ConsoleLogger().error("failed", error)} prints after the first line. */
    private static String traceOf(Throwable error) throws Exception {
        PrintStream real = System.err;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setErr(new PrintStream(bytes, true, "UTF-8"));
        try {
            new ConsoleLogger().error("failed", error);
        } finally {
            System.setErr(real);
        }
        String text = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        int end = text.indexOf(NL);
        assertTrue(text, text.substring(0, end).endsWith(" ERROR failed"));
        return text.substring(end + NL.length());
    }

    // SEC-APP-011 AC-1
    @Test
    public void SEC_APP_011_AC1_exceptionTextCannotStartALine() throws Exception {
        IllegalStateException error = new IllegalStateException("top\r\n" + FORGED,
                new IllegalArgumentException("cause\n" + FORGED + "\u001b[31m\u0085"));
        error.addSuppressed(new RuntimeException("suppressed\r" + FORGED));

        String trace = traceOf(error);

        for (String line : trace.split("[\r\n\u0085]+")) {
            assertFalse(line, line.startsWith("2026"));
        }
        assertTrue(trace, trace.contains("IllegalStateException: top\\r\\n" + FORGED));
        assertTrue(trace, trace.contains("Caused by: java.lang.IllegalArgumentException: cause\\n" + FORGED
                + "\\u001b[31m\\u0085"));
        assertTrue(trace, trace.contains("Suppressed: java.lang.RuntimeException: suppressed\\r" + FORGED));
    }

    private static Throwable plain() {
        try {
            try {
                throw new IllegalArgumentException("inner C:\\logs");
            } catch (IllegalArgumentException inner) {
                throw new IllegalStateException("outer", inner);
            }
        } catch (IllegalStateException outer) {
            outer.addSuppressed(new RuntimeException("one", new Error("two")));
            return outer;
        }
    }

    // SEC-APP-011 AC-2
    @Test
    public void SEC_APP_011_AC2_aTraceWithoutControlCharactersKeepsThePlatformLayout() throws Exception {
        Throwable error = plain();
        StringWriter expected = new StringWriter();
        error.printStackTrace(new PrintWriter(expected, true));
        assertEquals(expected.toString(), traceOf(error));
    }

    // SEC-APP-011 AC-3
    @Test(timeout = 10000)
    public void SEC_APP_011_AC3_aCauseCycleEnds() throws Exception {
        Exception a = new Exception("a");
        a.initCause(new Exception("b", a));
        String trace = traceOf(a);
        assertTrue(trace, trace.contains("Caused by: java.lang.Exception: b"));
        assertTrue(trace, trace.contains("CIRCULAR REFERENCE"));
    }
}
