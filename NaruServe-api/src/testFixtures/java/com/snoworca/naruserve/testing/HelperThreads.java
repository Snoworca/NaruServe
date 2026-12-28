package com.snoworca.naruserve.testing;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.rules.Verifier;

/**
 * JUnit 4 rule for tests that work or assert on threads of their own: what a task throws fails the test, and so does a
 * thread that does not end in time. {@link #run} reports it at once; the end of the test reports it for every thread,
 * also when the code under test caught what {@code run} threw.
 */
@NullMarked
public final class HelperThreads extends Verifier {

    /** What a helper thread does. */
    public interface Task {
        void run() throws Throwable;
    }

    private static final long DEFAULT_WAIT_MILLIS = 10000;

    private final long waitMillis;
    private final List<Helper> helpers = new ArrayList<>();

    public HelperThreads() {
        this(DEFAULT_WAIT_MILLIS);
    }

    public HelperThreads(long waitMillis) {
        this.waitMillis = waitMillis;
    }

    private static final class Helper extends Thread {
        private final Task task;
        private final AtomicReference<@Nullable Throwable> failure = new AtomicReference<>();

        Helper(String name, Task task) {
            super(name);
            this.task = task;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                task.run();
            } catch (Throwable e) {
                failure.set(e);
            }
        }
    }

    /** A daemon thread for {@code task} that the test starts itself. */
    public Thread create(String name, Task task) {
        Helper helper = new Helper(name, task);
        synchronized (helpers) {
            helpers.add(helper);
        }
        return helper;
    }

    /** Runs {@code task} on a thread of its own, waits for its end and throws here what it threw there. */
    public void run(String name, Task task) {
        Thread helper = create(name, task);
        helper.start();
        HelperThreads.<RuntimeException>finish((Helper) helper, waitMillis);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void finish(Helper helper, long waitMillis) throws T {
        try {
            helper.join(waitMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while " + helper.getName() + " ran", e);
        }
        if (helper.isAlive()) {
            throw new AssertionError(helper.getName() + " still runs after " + waitMillis + " ms");
        }
        Throwable failure = helper.failure.get();
        if (failure != null) {
            throw (T) failure;
        }
    }

    @Override
    protected void verify() {
        List<Helper> all;
        synchronized (helpers) {
            all = new ArrayList<>(helpers);
        }
        for (Helper helper : all) {
            HelperThreads.<RuntimeException>finish(helper, waitMillis);
        }
    }
}
