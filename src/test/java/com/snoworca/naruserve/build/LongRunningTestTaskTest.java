package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * The longRunningTest task, driven with probe classes in the copied build of {@link BuildChecksTest}. No case runs the
 * task of the whole copy, which would run the real long-running tests inside the default build.
 */
public class LongRunningTestTaskTest {

    private static final String SLF4J = "NaruServe-slf4j";
    private static final String LOGCAT = "NaruServe-logcat";
    private static final String PROBE_DIR = "/com/snoworca/naruserve/probe/";
    private static final String PROBE_HEADER = "package com.snoworca.naruserve.probe;\n\nimport org.junit.Test;\n\n";

    private final BuildChecksTest copy = new BuildChecksTest();

    @BeforeClass
    public static void copyBuild() throws IOException {
        BuildChecksTest.copyBuild();
    }

    @AfterClass
    public static void deleteCopy() throws Exception {
        BuildChecksTest.deleteCopyAndCheckTinyHttpd();
    }

    @After
    public void restore() throws IOException {
        copy.restore();
    }

    private void addJavaTest(String module, String name, String body) throws IOException {
        copy.addSource(module + "/src/test/java" + PROBE_DIR + name + ".java",
                PROBE_HEADER + "public class " + name + " {\n    " + body + "\n}\n");
    }

    /** The simple names of the classes {@code task} of {@code module} ran in the copy, from its XML results. */
    private static Set<String> ranClasses(String module, String task) {
        Set<String> names = new TreeSet<>();
        for (File f : BuildLayoutTest.walk(new File(BuildChecksTest.work, module + "/build/test-results/" + task), ".xml")) {
            String type = f.getName().substring("TEST-".length(), f.getName().length() - ".xml".length());
            names.add(type.substring(type.lastIndexOf('.') + 1));
        }
        return names;
    }

    private static Set<String> set(String... names) {
        return new TreeSet<>(Arrays.asList(names));
    }

    // CON-BUILD-023 AC-1, CON-BUILD-023 AC-2 — a module gains long-running tests by class name alone: longRunningTest
    // runs exactly the Java and Kotlin *LongRunningTest classes, and test runs exactly the others
    @Test
    public void con_BUILD_023_AC1_AC2_theClassNameDecidesWhichTaskRunsATest() throws IOException {
        addJavaTest(SLF4J, "ProbeLongRunningTest", "@Test public void outer() { }\n"
                + "    public static class Nested { @Test public void nested() { } }");
        addJavaTest(SLF4J, "LongRunningTestNamesakeTest", "@Test public void ordinary() { }");
        copy.addSource(LOGCAT + "/src/test/kotlin" + PROBE_DIR + "KotlinLongRunningTest.kt",
                "package com.snoworca.naruserve.probe\n\nimport org.junit.Test\n\n"
                        + "class KotlinLongRunningTest {\n    @Test fun runs() { }\n}\n");
        List<String> tasks = new ArrayList<>();
        for (String module : new String[] {SLF4J, LOGCAT}) {
            tasks.add(":" + module + ":test");
            tasks.add(":" + module + ":longRunningTest");
        }
        BuildResult result = BuildChecksTest.runner(tasks.toArray(new String[0])).build();
        for (String task : tasks) {
            assertEquals(task, TaskOutcome.SUCCESS, result.task(task).getOutcome());
        }
        assertEquals(set("ProbeLongRunningTest", "ProbeLongRunningTest$Nested"), ranClasses(SLF4J, "longRunningTest"));
        assertEquals(set("KotlinLongRunningTest"), ranClasses(LOGCAT, "longRunningTest"));
        Set<String> ordinary = ranClasses(SLF4J, "test");
        ordinary.addAll(ranClasses(LOGCAT, "test"));
        assertTrue(ordinary.toString(), ordinary.containsAll(
                set("Slf4jLoggerTest", "LongRunningTestNamesakeTest", "LogcatLoggerTest")));
        for (String name : ordinary) {
            assertFalse(name, name.matches(".*LongRunningTest(\\$.*)?"));
        }
    }

    // CON-BUILD-023 AC-3 (its last clause: a failing long-running test fails the task) — test stays green, and so does
    // the task of a module without such a class
    @Test
    public void con_BUILD_023_AC3_aFailingLongRunningTestFailsTheTask() throws IOException {
        addJavaTest(SLF4J, "FailingLongRunningTest",
                "@Test public void fails() { throw new AssertionError(\"probe failure\"); }");
        BuildResult result = BuildChecksTest.runner("--continue", ":" + SLF4J + ":test", ":" + SLF4J + ":longRunningTest",
                ":" + LOGCAT + ":longRunningTest").buildAndFail();
        String out = result.getOutput();
        assertTrue(out, out.contains("FailingLongRunningTest > fails FAILED"));
        assertEquals(TaskOutcome.FAILED, result.task(":" + SLF4J + ":longRunningTest").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":" + SLF4J + ":test").getOutcome());
        // SUCCESS instead of NO_SOURCE when the task removes the outputs of an earlier case.
        TaskOutcome empty = result.task(":" + LOGCAT + ":longRunningTest").getOutcome();
        assertTrue(empty.toString(), empty == TaskOutcome.NO_SOURCE || empty == TaskOutcome.SUCCESS);
    }

    // CON-BUILD-023 AC-1, CON-BUILD-023 AC-2 — longRunningTest at the root selects the task of every module without
    // -Prelease, while build and check select none
    @Test
    public void con_BUILD_023_AC1_AC2_onlyAnExplicitRequestSelectsTheTask() {
        String requested = BuildChecksTest.runner("-m", "longRunningTest").build().getOutput();
        for (String module : BuildLayoutTest.MODULES) {
            assertTrue(module + "\n" + requested, requested.contains(":" + module + ":longRunningTest SKIPPED"));
        }
        for (String lifecycle : new String[] {"build", "check"}) {
            String dry = BuildChecksTest.runner("-m", lifecycle).build().getOutput();
            assertTrue(dry, dry.contains(":" + SLF4J + ":test SKIPPED"));
            assertFalse(lifecycle + "\n" + dry, dry.contains("longRunningTest"));
        }
    }

    // CON-BUILD-023 AC-1 — a *LongRunningTest class outside a module's test source set would run in no longRunningTest
    // task, so there is none in the root build, in NaruServe-android or in another source set
    @Test
    public void con_BUILD_023_AC1_everyLongRunningTestSourceIsInAModuleTestSourceSet() {
        File root = new File(BuildLayoutTest.property("naruserve.rootDir"));
        List<String> misplaced = new ArrayList<>();
        List<String> projects = new ArrayList<>(BuildLayoutTest.MODULES);
        projects.add(BuildLayoutTest.ANDROID_MODULE);
        projects.add(".");
        for (String project : projects) {
            File src = new File(root, project + "/src");
            for (String suffix : new String[] {"LongRunningTest.java", "LongRunningTest.kt"}) {
                for (File f : BuildLayoutTest.walk(src, suffix)) {
                    String path = f.getPath().substring(src.getPath().length()).replace(File.separatorChar, '/');
                    if (!BuildLayoutTest.MODULES.contains(project) || !path.startsWith("/test/")) {
                        misplaced.add(project + "/src" + path);
                    }
                }
            }
        }
        assertEquals(new ArrayList<String>(), misplaced);
    }
}
