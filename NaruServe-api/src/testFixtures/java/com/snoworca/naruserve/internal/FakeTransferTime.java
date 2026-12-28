package com.snoworca.naruserve.internal;

import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.LongUnaryOperator;
import org.jspecify.annotations.NullMarked;

/**
 * The time of paced transfers under test: it stands still except that a wait passes at once and moves it by exactly
 * the time asked for, unless {@link #takes} says otherwise.
 */
@NullMarked
public final class FakeTransferTime implements TransferTime {

    private long now;
    private long asked;
    private int held;
    private final List<Long> waits = new ArrayList<>();
    /** Runs at the start of every wait, on the waiting thread, before the time moves. */
    public volatile Runnable onWait = () -> { };
    /** How far a wait of the given nanoseconds moves the time; a system with coarse timers wakes late. */
    public volatile LongUnaryOperator takes = nanos -> nanos;
    /** Lets the time stand still in a wait too, so that only a notification ends it. */
    public volatile boolean hold;

    /** Makes the transfers of both sides of one exchange use this time. */
    public FakeTransferTime installOn(Request req, Response res) {
        ((DefaultRequest) req).transferTime(this);
        ((DefaultResponse) res).transferTime(this);
        return this;
    }

    @Override
    public synchronized long nanoTime() {
        asked++;
        return now;
    }

    @Override
    public void await(Object monitor, long nanos) throws InterruptedException {
        if (!Thread.holdsLock(monitor)) {
            throw new IllegalMonitorStateException("a wait needs its monitor");
        }
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        onWait.run();
        if (hold) {
            holdOn(monitor, nanos);
            return;
        }
        synchronized (this) {
            waits.add(nanos);
            now += takes.applyAsLong(nanos);
        }
    }

    private void holdOn(Object monitor, long nanos) throws InterruptedException {
        synchronized (this) {
            waits.add(nanos);
            held++;
        }
        try {
            monitor.wait();
        } finally {
            synchronized (this) {
                held--;
            }
        }
    }

    /** Returns once a transfer sits in a wait that only a notification ends. */
    public void awaitHeld() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!held()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("no transfer waits");
            }
            Thread.sleep(1);
        }
    }

    private synchronized boolean held() {
        return held > 0;
    }

    public synchronized void advance(long nanos) {
        now += nanos;
    }

    /** The waits so far in nanoseconds, in order. */
    public synchronized List<Long> waits() {
        return new ArrayList<>(waits);
    }

    /** The sum of {@link #waits}. */
    public synchronized long waited() {
        long sum = 0;
        for (long w : waits) {
            sum += w;
        }
        return sum;
    }

    /** Whether anything read this time or waited on it. */
    public synchronized boolean used() {
        return asked > 0 || !waits.isEmpty();
    }
}
