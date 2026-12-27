package com.snoworca.naruserve.internal;

import java.util.concurrent.TimeUnit;

/** The clock and the wait of paced and reported transfers; a test replaces it to run without real time. */
// @req FR-HTTP-040
interface TransferTime {

    TransferTime SYSTEM = new TransferTime() {
        @Override
        public long nanoTime() {
            return System.nanoTime();
        }

        @Override
        public void await(Object monitor, long nanos) throws InterruptedException {
            TimeUnit.NANOSECONDS.timedWait(monitor, nanos);
        }
    };

    /** A time that only differences have a meaning of, as {@link System#nanoTime()}. */
    long nanoTime();

    /**
     * Waits on {@code monitor}, which the caller holds, for {@code nanos} above 0 or until it is notified; it may
     * return early.
     */
    void await(Object monitor, long nanos) throws InterruptedException;
}
