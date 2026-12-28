package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.ProgressListener;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What {@code throttle} and {@code onProgress} set for the one body of a request or a response. Immutable; null
 * stands for no setting, so a transfer without one costs nothing.
 */
// @req IR-HTTP-018
// @req FR-HTTP-040
final class TransferSettings {

    /** The largest rate in bytes per second, 1 TiB. */
    private static final long MAX_RATE = 1099511627776L;
    private static final long UNLIMITED = 0;

    private final long rate;
    private final @Nullable ProgressListener listener;

    private TransferSettings(long rate, @Nullable ProgressListener listener) {
        this.rate = rate;
        this.listener = listener;
    }

    /** {@code bytesPerSecond} checked against 1..{@link #MAX_RATE}. */
    static long checkRate(long bytesPerSecond) {
        if (bytesPerSecond < 1 || bytesPerSecond > MAX_RATE) {
            throw new IllegalArgumentException(
                    "bytesPerSecond must be in 1.." + MAX_RATE + ": " + bytesPerSecond);
        }
        return bytesPerSecond;
    }

    /** {@code earlier} with the checked rate {@code bytesPerSecond} in place of its own. */
    static TransferSettings withRate(@Nullable TransferSettings earlier, long bytesPerSecond) {
        return new TransferSettings(bytesPerSecond, earlier == null ? null : earlier.listener);
    }

    /** {@code earlier} with {@code listener} in place of its own. */
    static TransferSettings withListener(@Nullable TransferSettings earlier, ProgressListener listener) {
        return new TransferSettings(earlier == null ? UNLIMITED : earlier.rate, Objects.requireNonNull(listener));
    }

    /**
     * The meter of a transfer that starts now; {@code total} is its body length, or -1 when unknown, and {@code waits}
     * are those of its app, null outside one.
     */
    TransferMeter meter(long total, TransferTime time, SafeLogger log, @Nullable ThrottleWaits waits) {
        ProgressListener reported = listener;
        return new TransferMeter(total, rate == UNLIMITED ? null
                : new TransferThrottle(rate, time, waits == null ? new ThrottleWaits() : waits),
                reported == null ? null : new TransferProgress(reported, total, time, log));
    }
}
