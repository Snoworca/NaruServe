package com.snoworca.naruserve.testing;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import org.junit.Assert;
import org.junit.Test;
import org.junit.runner.Description;
import org.junit.runners.model.Statement;

/** The rule makes failures on helper threads failures of the test. */
public class HelperThreadsTest {

    private final HelperThreads threads = new HelperThreads(200);

    private Throwable outcome(HelperThreads.Task test) {
        return Assert.assertThrows(Throwable.class, () -> threads.apply(new Statement() {
            @Override
            public void evaluate() throws Throwable {
                test.run();
            }
        }, Description.EMPTY).evaluate());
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
}
