package com.snoworca.naruserve.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import com.snoworca.naruserve.HttpException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

public class BufferedBodyDeadlineTest {

    private long now = 5;
    private final TransferTime clock = new TransferTime() {
        @Override
        public long nanoTime() {
            return now;
        }

        @Override
        public void await(Object monitor, long nanos) {
            throw new AssertionError("no wait");
        }
    };

    private BufferedBodyDeadline body(long timeoutMillis, long bytes) {
        return new BufferedBodyDeadline(new ByteArrayInputStream(new byte[10]), timeoutMillis, bytes, clock);
    }

    // SEC-ENGINE-011 AC-2
    @Test
    public void SEC_ENGINE_011_AC2_theTimeGrowsWithTheSizeOfTheBody() throws IOException {
        BufferedBodyDeadline in = body(30000, 1048576);
        now += TimeUnit.SECONDS.toNanos(30 + 128);
        assertEquals(0, in.read());
        now++;
        try {
            in.read(new byte[4], 0, 4);
            fail("read past the time");
        } catch (HttpException e) {
            assertEquals(408, e.status());
        }
    }

    // SEC-ENGINE-012 AC-5
    @Test
    public void SEC_ENGINE_012_AC5_responseTimeoutDefaultsToFiveMinutesAndTakesUpToADay() {
        DefaultServerOptions o = new DefaultServerOptions();
        assertEquals(300000, o.responseTimeoutMillis());
        o.responseTimeout(24, TimeUnit.HOURS);
        assertEquals(86400000, o.responseTimeoutMillis());
        for (long bad : new long[] {0, -1, 25}) {
            try {
                o.responseTimeout(bad, TimeUnit.HOURS);
                fail("accepted " + bad);
            } catch (IllegalArgumentException e) {
                assertEquals("responseTimeout must be in 1 ms..24 h: " + bad + " HOURS", e.getMessage());
            }
        }
    }

    // SEC-ENGINE-011 AC-2: the default of the constant is the one of the server options
    @Test
    public void SEC_ENGINE_011_AC2_theDefaultIsTheBodyReadTimeoutOfTheOptions() {
        assertEquals(30000, new DefaultServerOptions().bodyReadTimeoutMillis());
        assertEquals(30000, new DefaultServerOptions().freeze(0, new com.snoworca.naruserve.ConsoleLogger(),
                StandardErrors.renderer()).bodyReadTimeoutMillis());
    }
}
