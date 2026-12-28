package com.snoworca.naruserve.testing;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runners.model.MultipleFailureException;
import org.junit.runners.model.Statement;

/** The rule makes failures on helper threads failures of the test. */
public class HelperThreadsTest {

    private final HelperThreads threads = new HelperThreads(200);

    private Throwable outcome(HelperThreads.Task test) {
        return outcome(threads, test);
    }

    private static Throwable outcome(HelperThreads threads, HelperThreads.Task test) {
        return Assert.assertThrows(Throwable.class, () -> threads.apply(new Statement() {
            @Override
            public void evaluate() throws Throwable {
                test.run();
            }
        }, Description.EMPTY).evaluate());
    }

    private static List<Throwable> failures(Throwable outcome) {
        assertTrue(String.valueOf(outcome), outcome instanceof MultipleFailureException);
        return ((MultipleFailureException) outcome).getFailures();
    }

    private static HelperThreads.Task failing(Throwable failure) {
        return () -> {
            throw failure;
        };
    }

    @Test
    public void runThrowsWhatTheTaskThrew() {
        for (Throwable failure : new Throwable[] {new AssertionError("x"), new java.io.IOException("x")}) {
            assertSame(failure, Assert.assertThrows(Throwable.class, () -> threads.run("fails", failing(failure))));
        }
    }

    @Test
    public void aFailureThatTheCodeUnderTestCaughtStillFailsTheTest() {
        AssertionError failure = new AssertionError("x");
        assertSame(failure, outcome(() -> {
            try {
                threads.run("fails", failing(failure));
            } catch (AssertionError caught) {
                // as the code under test may do
            }
        }));
    }

    @Test
    public void aFailureOfAStartedThreadFailsTheTest() {
        AssertionError failure = new AssertionError("x");
        assertSame(failure, outcome(() -> threads.create("fails", failing(failure)).start()));
    }

    @Test
    public void aThreadThatDoesNotEndFailsTheTest() {
        CountDownLatch never = new CountDownLatch(1);
        Throwable late = outcome(() -> threads.create("hangs", never::await).start());
        never.countDown();
        assertTrue(late.getMessage(), late.getMessage().startsWith("hangs still runs"));
    }

    @Test
    public void aFailureOfTheTestBodyDoesNotHideThatOfAHelper() {
        AssertionError symptom = new AssertionError("symptom");
        AssertionError cause = new AssertionError("cause");
        assertEquals(Arrays.<Throwable>asList(symptom, cause), failures(outcome(() -> {
            threads.create("fails", failing(cause)).start();
            throw symptom;
        })));
    }

    @Test
    public void everyFailedHelperIsReported() {
        AssertionError first = new AssertionError("first");
        AssertionError second = new AssertionError("second");
        assertEquals(Arrays.<Throwable>asList(first, second), failures(outcome(() -> {
            threads.create("first", failing(first)).start();
            threads.create("second", failing(second)).start();
        })));
    }

    @Test
    public void aFailureThatRunThrewIsReportedOnce() {
        AssertionError failure = new AssertionError("x");
        assertSame(failure, outcome(() -> threads.run("fails", failing(failure))));
        CountDownLatch never = new CountDownLatch(1);
        HelperThreads others = new HelperThreads(200);
        Throwable late = outcome(others, () -> others.run("hangs", never::await));
        never.countDown();
        assertTrue(late.getMessage(), late.getMessage().startsWith("hangs still runs"));
    }

    @Test(timeout = 30000)
    public void aFailedTestBodyWaitsShortlyForAllHangingHelpersTogether() {
        HelperThreads patient = new HelperThreads(TimeUnit.MINUTES.toMillis(1));
        AssertionError symptom = new AssertionError("symptom");
        CountDownLatch never = new CountDownLatch(1);
        long start = System.nanoTime();
        List<Throwable> failures = failures(outcome(patient, () -> {
            for (int i = 0; i < 20; i++) {
                patient.create("hangs", never::await).start();
            }
            throw symptom;
        }));
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        never.countDown();
        assertSame(symptom, failures.get(0));
        assertEquals(21, failures.size());
        for (Throwable late : failures.subList(1, 21)) {
            assertTrue(late.getMessage(), late.getMessage().startsWith("hangs still runs"));
        }
        assertTrue(millis + " ms", millis < 10000);
    }
}
