package com.snoworca.naruserve.testing;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.MultipleFailureException;
import org.junit.runners.model.Statement;

/**
 * JUnit 4 rule for tests that work or assert on threads of their own: what a task throws fails the test, and so does a
 * thread that does not end in time. {@link #run} reports it at once; the end of the test reports it for every thread,
 * also when the code under test caught what {@code run} threw, and beside a failure of the test body.
 */
@NullMarked
public final class HelperThreads implements TestRule {

    /** What a helper thread does. */
    public interface Task {
        void run() throws Throwable;
    }

    private static final long DEFAULT_WAIT_MILLIS = 10000;
    private static final long WAIT_MILLIS_AFTER_A_FAILURE = 1000;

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
        Helper helper = (Helper) create(name, task);
        helper.start();
        Throwable failure = failureOf(helper, System.nanoTime(), waitMillis);
        if (failure != null) {
            TestSupport.<RuntimeException>raise(failure);
        }
    }

    /** What {@code helper} threw, or that it still runs {@code millis} after {@code start}; null when it ended well. */
    private static @Nullable Throwable failureOf(Helper helper, long start, long millis) {
        try {
            helper.join(Math.max(1, millis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            helper.failure.compareAndSet(null,
                    new AssertionError("interrupted while " + helper.getName() + " ran", e));
        }
        if (helper.isAlive()) {
            helper.failure.compareAndSet(null,
                    new AssertionError(helper.getName() + " still runs after " + millis + " ms"));
        }
        return helper.failure.get();
    }

    @Override
    public Statement apply(Statement base, Description description) {
        return new Statement() {
            @Override
            public void evaluate() throws Throwable {
                List<Throwable> failures = new ArrayList<>();
                try {
                    base.evaluate();
                } catch (Throwable e) {
                    failures.add(e);
                }
                addHelperFailures(failures);
                MultipleFailureException.assertEmpty(failures);
            }
        };
    }

    /** Adds what each helper failed with, once; behind a failure of the test body all of them share a short wait. */
    private void addHelperFailures(List<Throwable> failures) {
        List<Helper> all;
        synchronized (helpers) {
            all = new ArrayList<>(helpers);
        }
        boolean bodyFailed = !failures.isEmpty();
        long millis = bodyFailed ? Math.min(waitMillis, WAIT_MILLIS_AFTER_A_FAILURE) : waitMillis;
        long bodyEnd = System.nanoTime();
        for (Helper helper : all) {
            Throwable failure = failureOf(helper, bodyFailed ? bodyEnd : System.nanoTime(), millis);
            if (failure != null && failures.stream().noneMatch(known -> known == failure)) {
                failures.add(failure);
            }
        }
    }
}
