package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/**
 * Negative cases of the build checks, run through Gradle TestKit against one temp copy of the root build.
 * Each test adds files or appends to the copy's build.gradle; {@link #restore()} undoes that.
 * LongRunningTestTaskTest drives the same copy through the package-private members.
 */
public class BuildChecksTest {

    private static File root;
    static File work;
    private static String pristineBuild;
    private final List<File> added = new ArrayList<>();

    @BeforeClass
    public static void copyBuild() throws IOException {
        root = new File(BuildLayoutTest.property("naruserve.rootDir"));
        work = new File(BuildLayoutTest.property("naruserve.testKitWorkDir"));
        deleteTree(work);
        assertTrue(work.mkdirs());
        for (String name : new String[] {"settings.gradle", "build.gradle", "gradle.properties"}) {
            copy(new File(root, name), new File(work, name));
        }
        for (String module : BuildLayoutTest.MODULES) {
            // Every included project gets a directory, even a module with no sources yet.
            assertTrue(new File(work, module).mkdirs());
            copy(new File(root, module + "/src"), new File(work, module + "/src"));
        }
        // FR-BUILD-001: the Android library module (its manifest), included when the nested build finds an SDK.
        copy(new File(root, BuildLayoutTest.ANDROID_MODULE + "/src"), new File(work, BuildLayoutTest.ANDROID_MODULE + "/src"));
        pristineBuild = BuildLayoutTest.read(new File(work, "build.gradle"));
    }

    // SDS-AC-19; CON-BUILD-010 AC-1 — rechecked after the nested builds, which also build TinyHttpd.
    @AfterClass
    public static void deleteCopyAndCheckTinyHttpd() throws Exception {
        deleteTree(work);
        BuildLayoutTest.assertTinyHttpdClean();
    }

    @After
    public void restore() throws IOException {
        write(new File(work, "build.gradle"), pristineBuild);
        for (File f : added) {
            assertTrue(f + " deleted", f.delete());
        }
        added.clear();
    }

    private static void copy(File from, File to) throws IOException {
        if (from.isDirectory()) {
            File[] children = from.listFiles();
            assertTrue(to.isDirectory() || to.mkdirs());
            if (children != null) {
                for (File child : children) {
                    copy(child, new File(to, child.getName()));
                }
            }
        } else if (from.isFile()) {
            write(to, BuildLayoutTest.read(from));
        }
    }

    private static void write(File file, String text) throws IOException {
        File parent = file.getParentFile();
        assertTrue(parent.isDirectory() || parent.mkdirs());
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        if (file.exists()) {
            assertTrue(file + " deleted", file.delete());
        }
    }

    void addSource(String path, String text) throws IOException {
        File file = new File(work, path);
        write(file, text);
        added.add(file);
    }

    private void appendBuild(String text) throws IOException {
        write(new File(work, "build.gradle"), pristineBuild + "\n" + text + "\n");
    }

    /** Runs only the given tasks in the temp copy with the Gradle installation running the root build. */
    static GradleRunner runner(String... args) {
        List<String> arguments = new ArrayList<>(Arrays.asList(args));
        arguments.add("--console=plain");
        // Command-line flags beat ~/.gradle/gradle.properties, so a global configuration cache or build cache
        // cannot change nested results (checkDependencyRules reads Project objects at execution time).
        // shortcut: ~/.gradle/init.d scripts still run, since the TestKit dir is the outer user home (offline cache);
        // seed a dedicated TestKit dir from that cache if an init script ever breaks these builds.
        arguments.add("--no-configuration-cache");
        arguments.add("--no-build-cache");
        arguments.add("--no-configure-on-demand");
        // OPS-BUILD-002 AC-6: the test worker may be Java 8 while the build/compiler stays on JDK 17.
        arguments.add("-Dorg.gradle.java.home=" + System.getProperty(
                "naruserve.buildJavaHome", System.getProperty("java.home")));
        // The copied settings.gradle must resolve the same TinyHttpd checkout as the outer build (OPS-BUILD-001).
        boolean overridden = false;
        for (String a : args) {
            overridden |= a.startsWith("-PtinyHttpdDir=");
        }
        if (!overridden) {
            arguments.add("-PtinyHttpdDir=" + BuildLayoutTest.property("naruserve.tinyHttpdDir"));
        }
        boolean modeOverridden = false;
        for (String a : args) {
            modeOverridden |= a.startsWith("-PtinyHttpdFromMaven=");
        }
        if (!modeOverridden) {
            arguments.add("-PtinyHttpdFromMaven=" + BuildLayoutTest.property("naruserve.tinyHttpdFromMaven"));
        }
        if (Boolean.parseBoolean(BuildLayoutTest.property("naruserve.offline"))) {
            arguments.add("--offline");
        }
        return GradleRunner.create()
                .withGradleInstallation(new File(BuildLayoutTest.property("naruserve.gradleHome")))
                // The outer user home holds the dependency cache, so nested builds neither re-download nor need network.
                .withTestKitDir(new File(BuildLayoutTest.property("naruserve.gradleUserHome")))
                .withProjectDir(work)
                .withArguments(arguments);
    }

    /** The environment of this process without the variables that name an Android SDK. */
    private static Map<String, String> environmentWithoutAndroidSdk() {
        Map<String, String> env = new HashMap<>(System.getenv());
        env.remove("ANDROID_HOME");
        env.remove("ANDROID_SDK_ROOT");
        return env;
    }

    // OPS-BUILD-002 AC-6
    @Test
    public void OPS_BUILD_002_AC6_nestedBuildUsesExplicitCompilerHomeAndCurrentJvmFallback() {
        String original = System.getProperty("naruserve.buildJavaHome");
        try {
            String selected = new File("/explicit/compiler-jdk17").getAbsolutePath();
            System.setProperty("naruserve.buildJavaHome", selected);
            assertTrue(runner("help").getArguments().contains("-Dorg.gradle.java.home=" + selected));
            System.clearProperty("naruserve.buildJavaHome");
            assertTrue(runner("help").getArguments().contains(
                    "-Dorg.gradle.java.home=" + System.getProperty("java.home")));
        } finally {
            if (original == null) System.clearProperty("naruserve.buildJavaHome");
            else System.setProperty("naruserve.buildJavaHome", original);
        }
    }

    // SDS-AC-3; OPS-BUILD-001 AC-1, OPS-BUILD-001 AC-2, CON-BUILD-009 AC-1
    @Test
    public void sdsAc3_OPS_BUILD_001_AC1_AC2_propertyOverridesTheSettingsDefault() throws IOException {
        String settings = BuildLayoutTest.read(new File(root, "settings.gradle"));
        assertTrue(settings.contains("providers.gradleProperty('tinyHttpdDir')"));
        assertTrue(settings.contains("'/Users/beom/work/git/TinyHttpd'"));
        assertFalse("gradle.properties only overrides the default",
                BuildLayoutTest.read(new File(root, "gradle.properties")).contains("tinyHttpdDir"));
        BuildResult result = runner("-PtinyHttpdDir=" + BuildLayoutTest.property("naruserve.tinyHttpdDir"),
                ":NaruServe-tinyhttpd:compileJava").build();
        assertTrue(result.getOutput(), result.getOutput().contains("BUILD SUCCESSFUL"));
    }

    // OPS-BUILD-001 AC-1, OPS-BUILD-001 AC-2, SDS-AC-19 — nested builds use the checkout the outer build resolved.
    @Test
    public void ops_BUILD_001_AC1_AC2_nestedBuildsUseTheOuterTinyHttpdDir() throws IOException {
        appendBuild("println 'nested tinyHttpdDir=' + gradle.ext.tinyHttpdDir.absolutePath");
        String out = runner("help").build().getOutput();
        assertTrue(out, out.contains("nested tinyHttpdDir=" + BuildLayoutTest.property("naruserve.tinyHttpdDir")));
    }

    // SDS-AC-4; OPS-BUILD-001 AC-3
    @Test
    public void sdsAc4_OPS_BUILD_001_AC3_missingCheckoutFailsWhileEvaluatingSettings() {
        String missing = new File(work, "no-such-tinyhttpd").getAbsolutePath();
        BuildResult result = runner("-PtinyHttpdDir=" + missing, "-PtinyHttpdFromMaven=false", "help").buildAndFail();
        String out = result.getOutput();
        assertTrue(out, out.contains("tinyHttpdDir: TinyHttpd checkout not found at " + missing));
        assertTrue(out, out.contains("settings.gradle"));
        assertFalse("no task ran: " + out, out.contains("> Task"));
    }

    // OPS-BUILD-001 AC-4: Maven consumers need no local engine checkout.
    @Test
    public void OPS_BUILD_001_AC4_mavenModeDoesNotRequireSourceCheckout() {
        String missing = new File(work, "no-such-tinyhttpd").getAbsolutePath();
        BuildResult result = runner("-PtinyHttpdDir=" + missing, "-PtinyHttpdFromMaven=true", "help").build();
        assertTrue(result.getOutput(), result.getOutput().contains("BUILD SUCCESSFUL"));
    }

    // OPS-BUILD-001 AC-4: nested validation must use the outer build's dependency mode.
    @Test
    public void OPS_BUILD_001_AC4_nestedBuildsPreserveDependencyMode() throws IOException {
        String mode = BuildLayoutTest.property("naruserve.tinyHttpdFromMaven");
        appendBuild("println 'nested tinyHttpdFromMaven=' + providers.gradleProperty('tinyHttpdFromMaven').getOrElse('false')");
        String out = runner("help").build().getOutput();
        assertTrue(out, out.contains("nested tinyHttpdFromMaven=" + mode));
    }

    // SDS-AC-5; CON-BUILD-004 AC-3
    @Test
    public void sdsAc5_CON_BUILD_004_AC3_kotlinAndJavaTargetsAreConsistent() {
        BuildResult result = runner(":NaruServe-api:compileTestKotlin", ":NaruServe-kotlin:compileKotlin",
                ":NaruServe-kotlin:compileTestKotlin").build();
        assertFalse(result.getOutput(), result.getOutput().contains("Inconsistent JVM-target"));
    }

    // SDS-AC-8; CON-BUILD-011 AC-2
    @Test
    public void sdsAc8_CON_BUILD_011_AC2_nullableReturnDoesNotAssignToString() throws IOException {
        addSource("NaruServe-api/src/test/kotlin/com/snoworca/naruserve/NullableAssign.kt",
                "package com.snoworca.naruserve\n\n"
                        + "fun nullableAssign() {\n"
                        + "    val s: String = NullabilityFixture.annotatedNullable()\n"
                        + "    println(s)\n"
                        + "}\n");
        BuildResult result = runner(":NaruServe-api:compileTestKotlin").buildAndFail();
        String out = result.getOutput();
        assertTrue(out, out.contains("NullableAssign.kt"));
        assertTrue(out, out.contains("String?"));
    }

    // SDS-AC-11; OPS-BUILD-002 AC-4
    @Test
    public void sdsAc11_OPS_BUILD_002_AC4_runnerUsesTheBuildGradleAndATempCopy() throws IOException {
        File gradleHome = new File(BuildLayoutTest.property("naruserve.gradleHome"));
        assertTrue(new File(gradleHome, "lib").isDirectory());
        assertNotEquals(root.getCanonicalFile(), work.getCanonicalFile());
        assertEquals(BuildLayoutTest.read(new File(root, "settings.gradle")),
                BuildLayoutTest.read(new File(work, "settings.gradle")));
        assertEquals(BuildLayoutTest.read(new File(root, "build.gradle")), pristineBuild);
        assertFalse("the copy holds no root test sources", new File(work, "src").exists());
    }

    // SDS-AC-10; CON-BUILD-013 AC-1, CON-BUILD-013 AC-2, CON-BUILD-013 AC-3, CON-BUILD-007 AC-3, CON-BUILD-012 AC-1, OPS-BUILD-002 AC-3
    // CON-BUILD-019 AC-2: NaruServe-proxy joins the API 21 checks through naruModules
    // CON-BUILD-020 AC-1, CON-BUILD-020 AC-3: build runs animal-sniffer and the class-reference check on the eight
    // Android-targeted modules, NaruServe-proxy included
    @Test
    public void con_BUILD_013_buildRunsTheChecks() {
        String out = runner("-m", "build").build().getOutput();
        assertTrue(out, out.contains(":checkDependencyRules"));
        for (String module : Arrays.asList("NaruServe-api", "NaruServe-tinyhttpd", "NaruServe-gson", "NaruServe",
                "NaruServe-kotlin", "NaruServe-filelog", "NaruServe-logcat", "NaruServe-proxy")) {
            assertTrue(module + "\n" + out, out.contains(":" + module + ":checkClassReferences"));
            assertTrue(module + "\n" + out, out.contains(":" + module + ":animalsnifferMain"));
        }
        for (String module : BuildLayoutTest.MODULES) {
            // OPS-BUILD-002 AC-5: the Kotlin plugin is applied to every JAR module (not to NaruServe-android).
            assertTrue(module + "\n" + out, out.contains(":" + module + ":compileTestKotlin"));
        }
        assertTrue(out, out.contains(":NaruServe-api:test"));
        assertTrue(out, out.contains(":NaruServe-kotlin:test"));
    }

    // SDS-AC-12; CON-BUILD-013 AC-1, CON-BUILD-015 AC-1
    @Test
    public void sdsAc12_CON_BUILD_013_AC1_apiMainClassReferencingKotlinFails() throws IOException {
        appendBuild("project(':NaruServe-api') { dependencies { compileOnly 'org.jetbrains.kotlin:kotlin-stdlib:2.2.0' } }");
        addSource("NaruServe-api/src/main/java/com/snoworca/naruserve/probe/UsesKotlinUnit.java",
                "package com.snoworca.naruserve.probe;\n"
                        + "public class UsesKotlinUnit { public Object unit() { return kotlin.Unit.INSTANCE; } }\n");
        addSource("NaruServe-api/src/main/java/com/snoworca/naruserve/kotlin/Marker.java",
                "package com.snoworca.naruserve.kotlin;\npublic class Marker { }\n");
        addSource("NaruServe-api/src/main/java/com/snoworca/naruserve/probe/UsesMarker.java",
                "package com.snoworca.naruserve.probe;\n"
                        + "public class UsesMarker { public com.snoworca.naruserve.kotlin.Marker m; }\n");
        String out = runner(":NaruServe-api:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/probe/UsesKotlinUnit -> kotlin/Unit"));
        assertFalse(out, out.contains("-> com/snoworca/naruserve/kotlin/Marker"));
    }

    // SDS-AC-13; CON-BUILD-013 AC-3
    @Test
    public void sdsAc13_CON_BUILD_013_AC3_androidModuleReferencingServletFails() throws IOException {
        appendBuild("project(':NaruServe-gson') { dependencies { compileOnly 'javax.servlet:javax.servlet-api:3.1.0' } }");
        addSource("NaruServe-gson/src/main/java/com/snoworca/naruserve/gson/probe/UsesServlet.java",
                "package com.snoworca.naruserve.gson.probe;\n"
                        + "public class UsesServlet { public javax.servlet.Servlet servlet; }\n");
        String out = runner(":NaruServe-gson:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/gson/probe/UsesServlet -> javax/servlet/Servlet"));
    }

    // SDS-AC-7; IR-SVL-001 AC-7, CON-SVL-002 AC-1 — a source stub stands in for the jakarta API, so no artifact is resolved
    @Test
    public void sdsAc7_IR_SVL_001_AC7_servletMainReferencingJakartaFails() throws IOException {
        assertFalse(BuildLayoutTest.read(new File(root, "settings.gradle")).contains("jakarta"));
        addSource("NaruServe-servlet/src/main/java/jakarta/servlet/Servlet.java",
                "package jakarta.servlet;\npublic interface Servlet { }\n");
        addSource("NaruServe-servlet/src/main/java/com/snoworca/naruserve/servlet/probe/UsesJakarta.java",
                "package com.snoworca.naruserve.servlet.probe;\n"
                        + "public class UsesJakarta { public jakarta.servlet.Servlet servlet; }\n");
        String out = runner(":NaruServe-servlet:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/servlet/probe/UsesJakarta -> jakarta/servlet/Servlet"));
    }

    // SDS-AC-14; CON-BUILD-008 AC-1, CON-APP-008 AC-1
    @Test
    public void sdsAc14_CON_BUILD_008_AC1_logcatMainReferencingAndroidFails() throws IOException {
        addSource("NaruServe-logcat/src/main/java/android/util/Log.java",
                "package android.util;\n"
                        + "public final class Log { public static int i(String t, String m) { return 0; } }\n");
        addSource("NaruServe-logcat/src/main/java/com/snoworca/naruserve/logcat/probe/UsesLog.java",
                "package com.snoworca.naruserve.logcat.probe;\n"
                        + "public class UsesLog { public int log() { return android.util.Log.i(\"t\", \"m\"); } }\n");
        String out = runner(":NaruServe-logcat:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/logcat/probe/UsesLog -> android/util/Log"));
    }

    // FR-ENGINE-009 AC-6: the bootstrap reaches the Logcat logger by name only, never by a class reference
    @Test
    public void fr_ENGINE_009_AC6_bootstrapMainReferencingTheLogcatLoggerFails() throws IOException {
        appendBuild("project(':NaruServe') { dependencies { compileOnly project(':NaruServe-logcat') } }");
        addSource("NaruServe/src/main/java/com/snoworca/naruserve/bootstrap/probe/UsesLogcat.java",
                "package com.snoworca.naruserve.bootstrap.probe;\n"
                        + "public class UsesLogcat { public com.snoworca.naruserve.logcat.LogcatLogger logger; }\n");
        String out = runner(":NaruServe:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains(
                "com/snoworca/naruserve/bootstrap/probe/UsesLogcat -> com/snoworca/naruserve/logcat/LogcatLogger"));
    }

    // FR-BUILD-001 AC-1: without an Android SDK the build warns and includes the JAR modules only
    @Test
    public void fr_BUILD_001_AC1_withoutAnSdkTheAndroidModuleIsSkippedWithAWarning() {
        assertFalse("the copy has no local.properties", new File(work, "local.properties").exists());
        Map<String, String> env = environmentWithoutAndroidSdk();
        BuildResult result = runner("projects").withEnvironment(env).build();
        String out = result.getOutput();
        assertTrue(out, out.contains("NaruServe-android is not built: no Android SDK found in local.properties sdk.dir, "
                + "ANDROID_HOME or ANDROID_SDK_ROOT"));
        assertFalse(out, out.contains("Project ':NaruServe-android'"));
        for (String module : BuildLayoutTest.MODULES) {
            assertTrue(module + "\n" + out, out.contains("Project ':" + module + "'"));
        }
    }

    // FR-REL-005 AC-7, FR-REL-008 AC-3: without an Android SDK the staging check refuses to stage the JAR modules alone
    @Test
    public void fr_REL_005_AC7_checkCentralStagingFailsWithoutTheAndroidModule() {
        Map<String, String> env = environmentWithoutAndroidSdk();
        String out = runner("checkCentralStaging", "--dry-run").withEnvironment(env).buildAndFail().getOutput();
        assertTrue(out, out.contains("checkCentralStaging needs NaruServe-android"));
    }

    /** The artifactIds FR-REL-008 AC-1 names, sorted as checkCentralStaging reports them. */
    private static final List<String> LIBRARY_IDS = Arrays.asList("naruserve", "naruserve-android", "naruserve-kotlin",
            "naruserve-servlet", "naruserve-slf4j");
    /** The artifactIds MIG-REL-001 AC-1 names, staged as a relocation POM alone. */
    private static final List<String> RELOCATION_IDS = Arrays.asList("naruserve-api", "naruserve-filelog",
            "naruserve-gson", "naruserve-logcat", "naruserve-proxy", "naruserve-tinyhttpd");

    /**
     * Prints the tasks checkCentralStaging depends on, then runs its verifying action alone, without running those
     * clean and publish tasks.
     */
    private static final String STAGING_PROBE = "tasks.register('probeCentralStagingCheck') {\n"
            + "    def check = tasks.getByName('checkCentralStaging')\n"
            + "    doLast {\n"
            + "        println 'staging deps=' + check.taskDependencies.getDependencies(check)*.path.toSorted()\n"
            + "        check.actions.each { it.execute(check) }\n"
            + "    }\n"
            + "}";

    /** The copy's staged file of {@code id} at {@code version} that ends with {@code suffix}. */
    private static File stagedFile(String id, String version, String suffix) {
        return new File(work, "build/central-staging/com/snoworca/naruserve/" + id + "/" + version + "/" + id + "-"
                + version + suffix);
    }

    /** Writes the staged files of {@code id} at {@code version} into the copy's build/central-staging. */
    private static void stage(String id, String version) throws IOException {
        String main = id.equals("naruserve-android") ? ".aar" : ".jar";
        for (String suffix : RELOCATION_IDS.contains(id) ? new String[] {".pom"}
                : new String[] {main, "-sources.jar", "-javadoc.jar", ".pom", ".module"}) {
            write(stagedFile(id, version, suffix), "staged");
        }
    }

    /** What checkCentralStaging says about the staged files of the copy, which it has to refuse. */
    private static String refusedStaging() {
        return runner("probeCentralStagingCheck").withEnvironment(environmentWithoutAndroidSdk()).buildAndFail()
                .getOutput();
    }

    // FR-REL-008 AC-3, MIG-REL-001 AC-1: checkCentralStaging cleans and publishes every module first, accepts exactly the
    // named artifactIds with their files, and fails on an extra or missing artifactId, a missing file or a relocated jar
    @Test
    public void fr_REL_008_AC3_checkCentralStagingExpectsTheFiveLibrariesAndTheSixRelocations() throws IOException {
        String version = BuildLayoutTest.buildVersion(pristineBuild);
        File staging = new File(work, "build/central-staging");
        List<String> ids = new ArrayList<>(LIBRARY_IDS);
        ids.addAll(RELOCATION_IDS);
        java.util.Collections.sort(ids);
        appendBuild(STAGING_PROBE);
        try {
            for (String id : ids) {
                stage(id, version);
            }
            String out = runner("probeCentralStagingCheck").withEnvironment(environmentWithoutAndroidSdk()).build()
                    .getOutput();
            assertTrue(out, out.contains("central-staging: 5 artifactIds at " + version + ": "
                    + String.join(", ", LIBRARY_IDS) + "; 6 relocation POMs: " + String.join(", ", RELOCATION_IDS)));
            // The clean task and the publish task of every JAR module (the AAR is absent without an SDK).
            List<String> deps = new ArrayList<>();
            deps.add(":cleanCentralStaging");
            for (String module : BuildLayoutTest.MODULES) {
                deps.add(":" + module + ":publishAllPublicationsToCentralStagingRepository");
            }
            java.util.Collections.sort(deps);
            assertTrue(out, out.contains("staging deps=" + deps));

            // Each of the five files is required, for a JAR and for the AAR, and the POM of a relocation.
            String[][] required = {{"naruserve", ".jar"}, {"naruserve", "-sources.jar"}, {"naruserve", "-javadoc.jar"},
                {"naruserve", ".pom"}, {"naruserve", ".module"}, {"naruserve-android", ".aar"},
                {"naruserve-proxy", ".pom"}};
            for (String[] r : required) {
                File missing = stagedFile(r[0], version, r[1]);
                assertTrue(missing.delete());
                out = refusedStaging();
                assertTrue(out, out.contains("central-staging misses " + missing.getPath()));
                stage(r[0], version);
            }

            // A relocated artifactId with a jar would put the same classes on a classpath twice.
            File jar = stagedFile("naruserve-proxy", version, ".jar");
            write(jar, "staged");
            out = refusedStaging();
            assertTrue(out, out.contains("central-staging holds " + jar.getPath()
                    + ": naruserve-proxy is a relocation POM only"));
            assertTrue(jar.delete());

            // An artifactId outside the named set fails the check too.
            stage("naruserve-proxy-old", version);
            List<String> withExtra = new ArrayList<>(ids);
            withExtra.add("naruserve-proxy-old");
            java.util.Collections.sort(withExtra);
            out = refusedStaging();
            assertTrue(out, out.contains("central-staging holds " + withExtra + ", expected " + ids));
            deleteTree(new File(staging, "com/snoworca/naruserve/naruserve-proxy-old"));

            deleteTree(new File(staging, "com/snoworca/naruserve/naruserve-proxy"));
            List<String> withoutProxy = new ArrayList<>(ids);
            withoutProxy.remove("naruserve-proxy");
            out = refusedStaging();
            assertTrue(out, out.contains("central-staging holds " + withoutProxy + ", expected " + ids));
        } finally {
            deleteTree(staging);
        }
    }

    // FR-BUILD-001 AC-1: an SDK named by ANDROID_HOME includes the Android module
    @Test
    public void fr_BUILD_001_AC1_anSdkFromAndroidHomeIncludesTheAndroidModule() {
        org.junit.Assume.assumeTrue("no Android SDK resolved for the outer build", BuildLayoutTest.androidIncluded());
        Map<String, String> env = environmentWithoutAndroidSdk();
        env.put("ANDROID_HOME", BuildLayoutTest.property("naruserve.androidSdkDir"));
        String out = runner("projects").withEnvironment(env).build().getOutput();
        assertTrue(out, out.contains("Project ':NaruServe-android'"));
        assertFalse(out, out.contains("NaruServe-android is not built"));
    }

    // SDS-AC-15; CON-BUILD-007 AC-3
    @Test
    public void sdsAc15_CON_BUILD_007_AC3_kotlinStdlibOutsideKotlinModuleFails() throws IOException {
        appendBuild("project(':NaruServe-gson') { dependencies { implementation 'org.jetbrains.kotlin:kotlin-stdlib:2.2.0' } }");
        String out = runner(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains("kotlin-stdlib on runtimeClasspath of :NaruServe-gson"));
    }

    // SDS-AC-16; CON-BUILD-013 AC-2
    @Test
    public void sdsAc16_CON_BUILD_013_AC2_gsonOtherThan2140Fails() throws IOException {
        appendBuild("project(':NaruServe-slf4j') {\n"
                + "    dependencies { implementation 'com.google.code.gson:gson:2.10.1' }\n"
                + "    configurations.configureEach { resolutionStrategy.force 'com.google.code.gson:gson:2.10.1' }\n"
                + "}");
        String out = runner(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains("com.google.code.gson:gson:2.10.1 on runtimeClasspath of :NaruServe-slf4j"));
    }

    // SDS-AC-17; CON-BUILD-009 AC-2, CON-BUILD-009 AC-3, CON-BUILD-009 AC-4, CON-BUILD-022 AC-5
    @Test
    public void sdsAc17_CON_BUILD_009_AC2_AC3_tinyHttpdOutsideAdapterOrRouterFails() throws IOException {
        appendBuild("project(':NaruServe-gson') { dependencies { implementation 'com.snoworca:tinyhttpd-core:3.1.0' } }\n"
                + "project(':NaruServe-tinyhttpd') { dependencies { implementation 'com.snoworca:tinyhttpd-router:3.1.0' } }");
        String out = runner(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-core declared by :NaruServe-gson"));
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-router on runtimeClasspath of :NaruServe-tinyhttpd"));
    }

    /** Runs with the outer build's Android SDK, so the copy includes NaruServe-android exactly when the outer build does. */
    private static GradleRunner runnerWithOuterSdk(String... args) {
        Map<String, String> env = environmentWithoutAndroidSdk();
        if (BuildLayoutTest.androidIncluded()) {
            env.put("ANDROID_HOME", BuildLayoutTest.property("naruserve.androidSdkDir"));
        }
        return runner(args).withEnvironment(env);
    }

    /** Every module the TinyHttpd type ban covers: all but the adapter, NaruServe-android when it is built. */
    private static List<String> modulesOutsideTheAdapter() {
        List<String> modules = new ArrayList<>(BuildLayoutTest.MODULES);
        modules.remove("NaruServe-tinyhttpd");
        if (BuildLayoutTest.androidIncluded()) {
            modules.add(BuildLayoutTest.ANDROID_MODULE);
        }
        return modules;
    }

    // CON-BUILD-022 AC-4 — tinyhttpd-core passes on a compile or test compile classpath it reaches through the module's
    // own dependency on NaruServe-tinyhttpd
    @Test
    public void con_BUILD_022_AC4_coreThroughAnAdapterDependencyPasses() throws IOException {
        appendBuild("project(':NaruServe-filelog') { dependencies { testImplementation project(':NaruServe-tinyhttpd') } }");
        BuildResult result = runner(":checkDependencyRules").build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":checkDependencyRules").getOutcome());
        List<String> report = Arrays.asList(BuildLayoutTest.read(
                new File(work, "build/reports/naruserve/dependency-graphs.txt")).split("\n"));
        for (String reached : new String[] {":NaruServe|compileClasspath", ":NaruServe-proxy|testCompileClasspath",
            ":NaruServe-filelog|testCompileClasspath"}) {
            assertTrue(reached, report.contains(reached + "|com.snoworca:tinyhttpd-core:3.2.0"));
        }
    }

    // CON-BUILD-022 AC-4 — the same on NaruServe-android, whose test classpaths carry a version constraint on every
    // artifact of the main one: a constraint is no declaration
    @Test
    public void con_BUILD_022_AC4_coreThroughTheAdapterPassesOnAndroid() throws IOException {
        assumeTrue(BuildLayoutTest.androidIncluded());
        appendBuild("project(':NaruServe-android') { dependencies { api project(':NaruServe-tinyhttpd') } }");
        BuildResult result = runnerWithOuterSdk(":checkDependencyRules").build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":checkDependencyRules").getOutcome());
    }

    /** NaruServe-filelog hands the adapter on, and NaruServe-logcat gets it without a dependency of its own on it. */
    private static final String ADAPTER_LEAK =
            "project(':NaruServe-filelog') { dependencies { api project(':NaruServe-tinyhttpd') } }\n"
                    + "project(':NaruServe-logcat') { dependencies { implementation project(':NaruServe-filelog') } }\n";

    // CON-BUILD-022 AC-5 — a version constraint on the adapter is no dependency on it, so it excuses no leaked core
    @Test
    public void con_BUILD_022_AC5_aConstraintOnTheAdapterExcusesNoLeakedCore() throws IOException {
        appendBuild(ADAPTER_LEAK + "project(':NaruServe-logcat') { dependencies { constraints {\n"
                + "    implementation project(':NaruServe-tinyhttpd')\n"
                + "} } }");
        String out = runner(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-core on compileClasspath of :NaruServe-logcat "));
    }

    // CON-BUILD-022 AC-5, CON-BUILD-022 AC-1 — a direct declaration fails in any configuration, also in a module that
    // depends on the adapter
    @Test
    public void con_BUILD_022_AC5_aDirectDeclarationOutsideTheAdapterFailsInAnyConfiguration() throws IOException {
        String core = "'com.snoworca:tinyhttpd-core:3.2.0'";
        String websocket = "'com.snoworca:tinyhttpd-websocket:3.2.0'";
        appendBuild("project(':NaruServe-servlet') { dependencies { compileOnly " + core + " } }\n"
                + "project(':NaruServe-slf4j') { dependencies { testRuntimeOnly " + websocket + " } }\n"
                + "project(':NaruServe-api') { dependencies { testFixturesCompileOnly " + core + " } }\n"
                + "project(':NaruServe-logcat') { dependencies { annotationProcessor " + core + " } }\n"
                + "project(':NaruServe-proxy') { dependencies { testImplementation " + core + " } }\n"
                + "if (findProject(':NaruServe-android') != null) {\n"
                + "    project(':NaruServe-android') { dependencies { debugImplementation " + websocket + " } }\n"
                + "}");
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        List<String> declared = new ArrayList<>(Arrays.asList("tinyhttpd-core declared by :NaruServe-servlet",
                "tinyhttpd-websocket declared by :NaruServe-slf4j", "tinyhttpd-core declared by :NaruServe-api",
                "tinyhttpd-core declared by :NaruServe-logcat", "tinyhttpd-core declared by :NaruServe-proxy"));
        if (BuildLayoutTest.androidIncluded()) {
            declared.add("tinyhttpd-websocket declared by :NaruServe-android");
        }
        for (String violation : declared) {
            assertTrue(violation + "\n" + out, out.contains("com.snoworca:" + violation + " "));
        }
    }

    // CON-BUILD-022 AC-5 — tinyhttpd-websocket stays off the compile classpaths of the modules that use the adapter
    @Test
    public void con_BUILD_022_AC5_websocketOnACompileClasspathOutsideTheAdapterFails() throws IOException {
        appendBuild("project(':NaruServe-tinyhttpd') { dependencies { api 'com.snoworca:tinyhttpd-websocket:3.2.0' } }");
        String out = runner(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-websocket on compileClasspath of :NaruServe "));
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-websocket on testCompileClasspath of :NaruServe-proxy "));
        assertFalse(out, out.contains("com.snoworca:tinyhttpd-core on"));
    }

    // CON-BUILD-025 AC-5 — a module that depends on neither owner of TinyHttpd gets no tinyhttpd-core through another one
    @Test
    public void con_BUILD_025_AC5_coreWithoutADependencyOnAnOwnerFails() throws IOException {
        appendBuild(ADAPTER_LEAK);
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        String core = "com.snoworca:tinyhttpd-core on ";
        assertTrue(out, out.contains(core + "compileClasspath of :NaruServe-logcat "));
        assertTrue(out, out.contains(core + "testCompileClasspath of :NaruServe-logcat "));
        for (String passing : new String[] {"", "-filelog", "-proxy", "-kotlin", "-android"}) {
            assertFalse(passing + "\n" + out, out.contains("of :NaruServe" + passing + " "));
        }
    }

    // CON-BUILD-022 AC-5 — the unit-test compile classpath of NaruServe-android is held to the rule too
    @Test
    public void con_BUILD_022_AC5_websocketOnAnAndroidTestCompileClasspathFails() throws IOException {
        org.junit.Assume.assumeTrue("no Android SDK resolved, NaruServe-android is not built",
                BuildLayoutTest.androidIncluded());
        appendBuild("project(':NaruServe-tinyhttpd') { dependencies { api 'com.snoworca:tinyhttpd-websocket:3.2.0' } }\n"
                + "project(':NaruServe-android') { dependencies { testImplementation project(':NaruServe-tinyhttpd') } }");
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        assertTrue(out, out.contains(
                "com.snoworca:tinyhttpd-websocket on debugUnitTestCompileClasspath of :NaruServe-android "));
        assertFalse(out, out.contains("releaseCompileClasspath of :NaruServe-android "));
    }

    // CON-BUILD-022 AC-5 — router and session are refused on every classpath, the test-fixtures and Android ones included
    @Test
    public void con_BUILD_022_AC5_routerOrSessionOnAnyClasspathFails() throws IOException {
        appendBuild("project(':NaruServe-tinyhttpd') { dependencies {\n"
                + "    api 'com.snoworca:tinyhttpd-session:3.2.0'\n"
                + "    annotationProcessor 'com.snoworca:tinyhttpd-router:3.2.0'\n"
                + "} }\n"
                + "project(':NaruServe') { dependencies { api 'com.snoworca:tinyhttpd-session:3.2.0' } }\n"
                + "project(':NaruServe-api') { dependencies { testFixturesImplementation project(':NaruServe-tinyhttpd') } }");
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        List<String> places = new ArrayList<>(Arrays.asList("runtimeClasspath of :NaruServe-tinyhttpd",
                "runtimeClasspath of :NaruServe-kotlin", "testRuntimeClasspath of :NaruServe-proxy",
                "testFixturesCompileClasspath of :NaruServe-api", "testFixturesRuntimeClasspath of :NaruServe-api"));
        if (BuildLayoutTest.androidIncluded()) {
            places.addAll(Arrays.asList("releaseRuntimeClasspath of :NaruServe-android",
                    "debugRuntimeClasspath of :NaruServe-android", "debugUnitTestRuntimeClasspath of :NaruServe-android"));
        }
        for (String place : places) {
            assertTrue(place + "\n" + out, out.contains("com.snoworca:tinyhttpd-session on " + place + " "));
        }
        assertTrue(out, out.contains("com.snoworca:tinyhttpd-router declared by :NaruServe-tinyhttpd "));
    }

    // CON-BUILD-022 AC-5 — router and session are refused on the annotation-processor classpaths too, where only a
    // processor's own dependencies bring them in
    @Test
    public void con_BUILD_022_AC5_routerOrSessionOnAnAnnotationProcessorClasspathFails() throws IOException {
        String adapter = "project(':NaruServe-tinyhttpd')";
        appendBuild(adapter + " { dependencies {\n"
                + "    implementation 'com.snoworca:tinyhttpd-router:3.2.0'\n"
                + "    implementation 'com.snoworca:tinyhttpd-session:3.2.0'\n"
                + "} }\n"
                + "project(':NaruServe-slf4j') { dependencies { annotationProcessor " + adapter + " } }\n"
                + "project(':NaruServe-filelog') { dependencies { testAnnotationProcessor " + adapter + " } }\n"
                + "project(':NaruServe-api') { dependencies { testFixturesAnnotationProcessor " + adapter + " } }\n"
                + "if (findProject(':NaruServe-android') != null) {\n"
                + "    project(':NaruServe-android') { dependencies { annotationProcessor " + adapter + " } }\n"
                + "}");
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        List<String> places = new ArrayList<>(Arrays.asList("annotationProcessor of :NaruServe-slf4j",
                "testAnnotationProcessor of :NaruServe-filelog", "testFixturesAnnotationProcessor of :NaruServe-api"));
        if (BuildLayoutTest.androidIncluded()) {
            places.add("releaseAnnotationProcessorClasspath of :NaruServe-android");
        }
        for (String place : places) {
            for (String artifact : new String[] {"tinyhttpd-router", "tinyhttpd-session"}) {
                String violation = "com.snoworca:" + artifact + " on " + place + " ";
                assertTrue(violation + "\n" + out, out.contains(violation));
            }
        }
    }

    // CON-BUILD-022 AC-5 — "any classpath" includes those of build tools, whatever their name, reached here through a
    // third-party artifact
    @Test
    public void con_BUILD_022_AC5_routerOnABuildToolClasspathFails() throws IOException {
        appendBuild(routerBehindAThirdPartyArtifact(":NaruServe-slf4j", "kotlinCompilerPluginClasspath") + "\n"
                + routerBehindAThirdPartyArtifact(":NaruServe-filelog", "animalsniffer"));
        String out = runnerWithOuterSdk(":checkDependencyRules").buildAndFail().getOutput();
        for (String place : new String[] {"kotlinCompilerPluginClasspathMain of :NaruServe-slf4j",
            "animalsniffer of :NaruServe-filelog"}) {
            String violation = "com.snoworca:tinyhttpd-router on " + place + " ";
            assertTrue(violation + "\n" + out, out.contains(violation));
        }
    }

    private static String routerBehindAThirdPartyArtifact(String module, String configuration) {
        return "project('" + module + "') { dependencies {\n"
                + "    components { withModule('org.hamcrest:hamcrest-library') { allVariants { withDependencies {\n"
                + "        add('com.snoworca:tinyhttpd-router:3.2.0')\n"
                + "    } } } }\n"
                + "    " + configuration + " 'org.hamcrest:hamcrest-library:1.3'\n"
                + "} }";
    }

    // CON-BUILD-022 AC-6 — build runs the class-reference check on every module the TinyHttpd ban covers, and the
    // unchanged modules pass it
    @Test
    public void con_BUILD_022_AC6_buildRunsTheTypeBanAndTheUnchangedModulesPass() {
        String dry = runnerWithOuterSdk("-m", "build").build().getOutput();
        BuildResult result = runnerWithOuterSdk("checkClassReferences").build();
        for (String module : modulesOutsideTheAdapter()) {
            String task = ":" + module + ":checkClassReferences";
            assertTrue(task + "\n" + dry, dry.contains(task + " "));
            assertEquals(task, TaskOutcome.SUCCESS, result.task(task).getOutcome());
        }
    }

    // CON-BUILD-022 AC-6 — NaruServe has tinyhttpd-core on its compile classpath, so only this check stops a main class
    // that uses its types, be it in code, in a member type or in a generic signature alone
    @Test
    public void con_BUILD_022_AC6_bootstrapMainReferencingATinyHttpdTypeFails() throws IOException {
        String dir = "NaruServe/src/main/java/com/snoworca/naruserve/bootstrap/probe/";
        String pkg = "package com.snoworca.naruserve.bootstrap.probe;\n";
        addSource(dir + "EngineInCode.java", pkg
                + "class EngineInCode { Object type() { return com.snoworca.tinyhttpd.TinyHttpd.class; } }\n");
        addSource(dir + "EngineInMember.java", pkg
                + "abstract class EngineInMember { abstract void take(com.snoworca.tinyhttpd.TlsConfig tls); }\n");
        addSource(dir + "EngineInSignature.java", pkg
                + "class EngineInSignature { java.util.List<com.snoworca.tinyhttpd.TlsConfig> all; }\n");
        // The core has no generic public type; a stub stands in for one that is itself a parameterized argument.
        addSource("NaruServe/src/main/java/com/snoworca/tinyhttpd/GenericStub.java",
                "package com.snoworca.tinyhttpd;\npublic class GenericStub<T> { }\n");
        addSource(dir + "EngineInNestedSignature.java", pkg
                + "class EngineInNestedSignature { java.util.List<com.snoworca.tinyhttpd.GenericStub<String>> all; }\n");
        // Only the signature names these bounds, each behind a type parameter whose own name holds an L.
        addSource(dir + "EngineInClassBound.java", pkg
                + "class EngineInClassBound<L extends com.snoworca.tinyhttpd.TlsConfig> { }\n");
        addSource(dir + "EngineInMethodBound.java", pkg
                + "abstract class EngineInMethodBound {\n"
                + "  abstract <LISTENER extends com.snoworca.tinyhttpd.TlsConfig> void on(Class<LISTENER> c);\n}\n");
        BuildResult failed = runner(":NaruServe:checkClassReferences").buildAndFail();
        String out = failed.getOutput();
        assertTrue(out, out.contains("checkClassReferences: :NaruServe main classes reference forbidden packages"));
        assertEquals(TaskOutcome.FAILED, failed.task(":NaruServe:checkClassReferences").getOutcome());
        for (String hit : new String[] {"EngineInCode -> com/snoworca/tinyhttpd/TinyHttpd",
            "EngineInMember -> com/snoworca/tinyhttpd/TlsConfig", "EngineInSignature -> com/snoworca/tinyhttpd/TlsConfig",
            "EngineInNestedSignature -> com/snoworca/tinyhttpd/GenericStub",
            "EngineInClassBound -> com/snoworca/tinyhttpd/TlsConfig",
            "EngineInMethodBound -> com/snoworca/tinyhttpd/TlsConfig"}) {
            assertTrue(hit + "\n" + out, out.contains("com/snoworca/naruserve/bootstrap/probe/" + hit));
        }
    }

    // CON-BUILD-022 AC-6 — the ban holds in every other module, NaruServe-android included (source stubs stand in for the
    // engine type, which those compile classpaths lack), and does not apply to the adapter
    @Test
    public void con_BUILD_022_AC6_everyModuleButTheAdapterRefusesATinyHttpdReference() throws IOException {
        List<String> banned = modulesOutsideTheAdapter();
        List<String> probed = new ArrayList<>(banned);
        probed.add("NaruServe-tinyhttpd");
        for (String module : probed) {
            // Class names of their own: the naruserve jar refuses a path that two bundled modules bring.
            String name = module.replace("-", "");
            addSource(module + "/src/main/java/com/snoworca/tinyhttpd/EngineStub" + name + ".java",
                    "package com.snoworca.tinyhttpd;\npublic class EngineStub" + name + " { }\n");
            // The Kotlin module's own main classes are Kotlin output, so its probe is Kotlin too.
            if (module.equals("NaruServe-kotlin")) {
                addSource(module + "/src/main/kotlin/com/snoworca/naruserve/probe/UsesEngine" + name + ".kt",
                        "package com.snoworca.naruserve.probe\n\nclass UsesEngine" + name
                                + "(val engine: com.snoworca.tinyhttpd.EngineStub" + name + ")\n");
            } else {
                addSource(module + "/src/main/java/com/snoworca/naruserve/probe/UsesEngine" + name + ".java",
                        "package com.snoworca.naruserve.probe;\npublic class UsesEngine" + name
                                + " { public com.snoworca.tinyhttpd.EngineStub" + name + " engine; }\n");
            }
        }
        BuildResult failed = runnerWithOuterSdk("--continue", "checkClassReferences").buildAndFail();
        String out = failed.getOutput();
        for (String module : banned) {
            String task = ":" + module + ":checkClassReferences";
            assertEquals(task + "\n" + out, TaskOutcome.FAILED, failed.task(task).getOutcome());
            int message = out.indexOf("checkClassReferences: :" + module + " main classes reference");
            assertTrue(module + "\n" + out, message >= 0);
            String own = out.substring(message, out.indexOf("* Try:", message));
            assertTrue(module + "\n" + own, own.contains(
                    "com/snoworca/naruserve/probe/UsesEngine" + module.replace("-", "")
                            + " -> com/snoworca/tinyhttpd/EngineStub" + module.replace("-", "")));
        }
        assertEquals(TaskOutcome.SUCCESS, failed.task(":NaruServe-tinyhttpd:checkClassReferences").getOutcome());
    }

    // SDS-AC-18; CON-BUILD-012 AC-1, CON-BUILD-012 AC-2
    @Test
    public void sdsAc18_CON_BUILD_012_AC1_AC2_animalSnifferOnAndroidModulesOnly() throws IOException {
        addSource("NaruServe-gson/src/main/java/com/snoworca/naruserve/gson/probe/UsesOptional.java",
                "package com.snoworca.naruserve.gson.probe;\n"
                        + "public class UsesOptional { public Object none() { return java.util.Optional.empty(); } }\n");
        BuildResult sniffed = runner(":NaruServe-gson:animalsnifferMain").buildAndFail();
        assertEquals(TaskOutcome.FAILED, sniffed.task(":NaruServe-gson:animalsnifferMain").getOutcome());
        String out = sniffed.getOutput();
        assertTrue(out, out.contains("java.util.Optional"));

        String check = runner("-m", "check").build().getOutput();
        assertFalse(check, check.contains(":NaruServe-servlet:animalsniffer"));
        assertFalse(check, check.contains(":NaruServe-slf4j:animalsniffer"));
        String missing = runner(":NaruServe-servlet:animalsnifferMain").buildAndFail().getOutput();
        assertTrue(missing, missing.contains("not found in project ':NaruServe-servlet'"));
    }

    // SDS-AC-5; FR-APP-016 AC-4
    @Test
    public void sdsAc5_FR_APP_016_AC4_logcatMainHasNoAndroidReferenceAndTheFakeLivesInTests() {
        assertTrue(new File(root, "NaruServe-logcat/src/test/java/android/util/Log.java").isFile());
        assertFalse(new File(root, "NaruServe-logcat/src/main/java/android").exists());
        BuildResult result = runner(":NaruServe-logcat:checkClassReferences").build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":NaruServe-logcat:checkClassReferences").getOutcome());
    }

    // SDS-AC-14; CON-APP-001 AC-1, CON-APP-001 AC-3, CON-APP-008 AC-1
    @Test
    public void sdsAc14_CON_APP_001_AC1_AC3_apiMainClassReferencingSlf4jFails() throws IOException {
        for (String row : BuildLayoutTest.read(new File(BuildLayoutTest.property("naruserve.depReport"))).split("\n")) {
            assertFalse(row, row.startsWith(":NaruServe-api|") && row.contains("|org.slf4j:")
                    && (row.contains("|compileClasspath|") || row.contains("|runtimeClasspath|")));
        }
        appendBuild("project(':NaruServe-api') { dependencies { compileOnly 'org.slf4j:slf4j-api:1.7.36' } }");
        addSource("NaruServe-api/src/main/java/com/snoworca/naruserve/probe/UsesSlf4j.java",
                "package com.snoworca.naruserve.probe;\n"
                        + "public class UsesSlf4j { public org.slf4j.Logger logger; }\n");
        String out = runner(":NaruServe-api:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/probe/UsesSlf4j -> org/slf4j/Logger"));
        assertTrue(BuildLayoutTest.read(new File(root, "build.gradle")).contains("'org/slf4j/'"));
    }

    // SDS-AC-15; CON-APP-001 AC-2, CON-APP-001 AC-3, FR-APP-018 AC-3
    @Test
    public void sdsAc15_CON_APP_001_AC2_FR_APP_018_AC3_loggerClassInTheApiJarFailsPlacement() throws IOException {
        String dry = runner("-m", "build").build().getOutput();
        assertTrue(dry, dry.contains(":checkLoggerPlacement"));
        addSource("NaruServe-api/src/main/java/com/snoworca/naruserve/slf4j/Stray.java",
                "package com.snoworca.naruserve.slf4j;\npublic class Stray { }\n");
        String out = runner(":checkLoggerPlacement").buildAndFail().getOutput();
        assertTrue(out, out.contains("checkLoggerPlacement: NaruServe-api jar holds com/snoworca/naruserve/slf4j/Stray.class"));
    }

    // FR-APP-017 AC-6 — :NaruServe-filelog passes the API 21 animal-sniffer check, and that check does bite there
    @Test
    public void fr_APP_017_AC6_filelogPassesAndIsGuardedByTheApi21AnimalSniffer() throws IOException {
        BuildResult clean = runner(":NaruServe-filelog:animalsnifferMain").build();
        assertEquals(TaskOutcome.SUCCESS, clean.task(":NaruServe-filelog:animalsnifferMain").getOutcome());
        addSource("NaruServe-filelog/src/main/java/com/snoworca/naruserve/filelog/probe/UsesOptional.java",
                "package com.snoworca.naruserve.filelog.probe;\n"
                        + "public class UsesOptional { public Object none() { return java.util.Optional.empty(); } }\n");
        BuildResult sniffed = runner(":NaruServe-filelog:animalsnifferMain").buildAndFail();
        assertEquals(TaskOutcome.FAILED, sniffed.task(":NaruServe-filelog:animalsnifferMain").getOutcome());
        assertTrue(sniffed.getOutput(), sniffed.getOutput().contains("java.util.Optional"));
    }

    // CON-BUILD-020 AC-1, CON-BUILD-020 AC-2, CON-BUILD-020 AC-4 — :NaruServe-proxy passes animal-sniffer and the
    // class-reference check on its own sources, and a main class there using an API absent from API 21 fails the check
    @Test
    public void con_BUILD_020_AC1_AC2_proxyPassesAndIsGuardedByTheApi21AnimalSniffer() throws IOException {
        BuildResult clean = runner(":NaruServe-proxy:animalsnifferMain", ":NaruServe-proxy:checkClassReferences").build();
        assertEquals(TaskOutcome.SUCCESS, clean.task(":NaruServe-proxy:animalsnifferMain").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, clean.task(":NaruServe-proxy:checkClassReferences").getOutcome());
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesOptional.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesOptional { public Object none() { return java.util.Optional.empty(); } }\n");
        BuildResult sniffed = runner(":NaruServe-proxy:animalsnifferMain").buildAndFail();
        assertEquals(TaskOutcome.FAILED, sniffed.task(":NaruServe-proxy:animalsnifferMain").getOutcome());
        assertTrue(sniffed.getOutput(), sniffed.getOutput().contains("java.util.Optional"));
    }

    // CON-BUILD-020 AC-2 — no main source of NaruServe-proxy carries an animal-sniffer suppression annotation, and the
    // root build declares no animal-sniffer ignore entry
    @Test
    public void con_BUILD_020_AC2_proxyHasNoAnimalSnifferExemption() throws IOException {
        List<File> sources = new ArrayList<>();
        collectJava(new File(root, "NaruServe-proxy/src/main/java"), sources);
        assertTrue(sources.toString(), sources.size() > 1);
        for (File f : sources) {
            String text = BuildLayoutTest.read(f);
            assertFalse(f.getPath(), text.contains("IgnoreJRERequirement"));
            assertFalse(f.getPath(), text.contains("animal_sniffer"));
            assertFalse(f.getPath(), text.contains("animalsniffer"));
        }
        String build = BuildLayoutTest.read(new File(root, "build.gradle"));
        java.util.regex.Matcher blocks = java.util.regex.Pattern.compile("animalsniffer \\{([^}]*)}").matcher(build);
        int found = 0;
        while (blocks.find()) {
            found++;
            assertFalse(blocks.group(1), blocks.group(1).contains("ignore"));
            assertFalse(blocks.group(1), blocks.group(1).contains("annotation"));
        }
        assertEquals("animalsniffer blocks in build.gradle", 1, found);
        assertFalse(build.contains("IgnoreJRERequirement"));
    }

    private static void collectJava(File dir, List<File> into) {
        File[] children = dir.listFiles();
        if (children != null) {
            for (File c : children) {
                if (c.isDirectory()) {
                    collectJava(c, into);
                } else if (c.getName().endsWith(".java")) {
                    into.add(c);
                }
            }
        }
    }

    // CON-BUILD-020 AC-3 — a NaruServe-proxy main class referencing javax.servlet fails the class-reference check,
    // which names the class and the reference
    @Test
    public void con_BUILD_020_AC3_proxyMainReferencingServletFails() throws IOException {
        addSource("NaruServe-proxy/src/main/java/javax/servlet/Servlet.java",
                "package javax.servlet;\npublic interface Servlet { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesServlet.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesServlet { public javax.servlet.Servlet servlet; }\n");
        String out = runner(":NaruServe-proxy:checkClassReferences").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/proxy/probe/UsesServlet -> javax/servlet/Servlet"));
    }

    // CON-BUILD-020 AC-4, CON-BUILD-020 AC-6 — a NaruServe-proxy main class referencing
    // com.snoworca.naruserve.internal.DefaultRequest fails the class-reference check that build runs
    @Test
    public void con_BUILD_020_AC4_AC6_proxyMainReferencingTheInternalPackageFails() throws IOException {
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesInternal.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesInternal { public com.snoworca.naruserve.internal.DefaultRequest request; }\n");
        BuildResult failed = runner(":NaruServe-proxy:checkClassReferences").buildAndFail();
        assertEquals(TaskOutcome.FAILED, failed.task(":NaruServe-proxy:checkClassReferences").getOutcome());
        String out = failed.getOutput();
        assertTrue(out, out.contains(
                "com/snoworca/naruserve/proxy/probe/UsesInternal -> com/snoworca/naruserve/internal/DefaultRequest"));
        // The proxy's own package is not the forbidden internal prefix: only the probe is named.
        assertFalse(out, out.contains("com/snoworca/naruserve/proxy/Proxy ->"));
    }

    // CON-BUILD-020 AC-4, CON-BUILD-020 AC-6 — a NaruServe-proxy main class referencing
    // com.snoworca.naruserve.spi.HttpExchange, in a method descriptor only, fails the class-reference check
    @Test
    public void con_BUILD_020_AC4_AC6_proxyMainReferencingTheSpiPackageFails() throws IOException {
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesSpi.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public abstract class UsesSpi { public abstract void take(com.snoworca.naruserve.spi.HttpExchange e); }\n");
        BuildResult failed = runner(":NaruServe-proxy:checkClassReferences").buildAndFail();
        assertEquals(TaskOutcome.FAILED, failed.task(":NaruServe-proxy:checkClassReferences").getOutcome());
        assertTrue(failed.getOutput(), failed.getOutput().contains(
                "com/snoworca/naruserve/proxy/probe/UsesSpi -> com/snoworca/naruserve/spi/HttpExchange"));
    }

    // CON-BUILD-020 AC-4 (loop P wave-14 r2 LP-5) — a NaruServe-proxy main class referencing
    // com.snoworca.naruserve.utils.auth.internal.Base64Url, an internal package below the top level, fails the
    // class-reference check naming the class and the reference; a package segment that only starts with internal or
    // spi is not a hit
    @Test
    public void con_BUILD_020_AC4_proxyMainReferencingANestedInternalPackageFails() throws IOException {
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesAuthInternal.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesAuthInternal { public com.snoworca.naruserve.utils.auth.internal.Base64Url b; }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/internals/Marker.java",
                "package com.snoworca.naruserve.proxy.internals;\npublic class Marker { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/spider/Spi.java",
                "package com.snoworca.naruserve.proxy.spider;\npublic class Spi { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesLookalikes.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesLookalikes { public com.snoworca.naruserve.proxy.internals.Marker m;"
                        + " public com.snoworca.naruserve.proxy.spider.Spi s; }\n");
        BuildResult failed = runner(":NaruServe-proxy:checkClassReferences").buildAndFail();
        assertEquals(TaskOutcome.FAILED, failed.task(":NaruServe-proxy:checkClassReferences").getOutcome());
        String out = failed.getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/proxy/probe/UsesAuthInternal -> "
                + "com/snoworca/naruserve/utils/auth/internal/Base64Url"));
        assertFalse(out, out.contains("UsesLookalikes ->"));
    }

    // CON-BUILD-020 AC-5 — NaruServe-proxy main classes referencing android/, com/google/gson/,
    // com/snoworca/tinyhttpd/ or kotlin/ fail the class-reference check, anchored at the start of the name so
    // com/snoworca/naruserve/kotlin/ is not a hit (source stubs stand in for the platform and adapter types)
    @Test
    public void con_BUILD_020_AC5_proxyMainReferencingPlatformAndAdapterTypesFails() throws IOException {
        addSource("NaruServe-proxy/src/main/java/android/util/Log.java",
                "package android.util;\npublic final class Log { }\n");
        addSource("NaruServe-proxy/src/main/java/com/google/gson/Gson.java",
                "package com.google.gson;\npublic final class Gson { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/tinyhttpd/TinyHttpd.java",
                "package com.snoworca.tinyhttpd;\npublic class TinyHttpd { }\n");
        addSource("NaruServe-proxy/src/main/java/kotlin/Unit.java",
                "package kotlin;\npublic final class Unit { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/kotlin/Marker.java",
                "package com.snoworca.naruserve.kotlin;\npublic class Marker { }\n");
        addSource("NaruServe-proxy/src/main/java/com/snoworca/naruserve/proxy/probe/UsesPlatform.java",
                "package com.snoworca.naruserve.proxy.probe;\n"
                        + "public class UsesPlatform {\n"
                        + "  public android.util.Log log;\n"
                        + "  public com.google.gson.Gson gson;\n"
                        + "  public com.snoworca.tinyhttpd.TinyHttpd engine;\n"
                        + "  public kotlin.Unit unit;\n"
                        + "  public com.snoworca.naruserve.kotlin.Marker marker;\n"
                        + "}\n");
        String out = runner(":NaruServe-proxy:checkClassReferences").buildAndFail().getOutput();
        for (String ref : Arrays.asList("android/util/Log", "com/google/gson/Gson", "com/snoworca/tinyhttpd/TinyHttpd",
                "kotlin/Unit")) {
            assertTrue(ref + "\n" + out, out.contains("com/snoworca/naruserve/proxy/probe/UsesPlatform -> " + ref));
        }
        assertFalse(out, out.contains("-> com/snoworca/naruserve/kotlin/Marker"));
    }

    // SDS-AC-9, SDS-AC-10, SDS-AC-11; CON-KT-001 AC-1, CON-KT-001 AC-2, CON-KT-001 AC-3
    @Test
    public void checkNoCoroutinesFailsOnClassAndOnArtifact() throws IOException {
        addSource("NaruServe-gson/src/main/java/kotlinx/coroutines/BuildersKt.java",
                "package kotlinx.coroutines;\n"
                        + "public final class BuildersKt { public static Object runBlocking(Object c) { return c; } }\n");
        addSource("NaruServe-gson/src/main/java/com/snoworca/naruserve/gson/probe/UsesCoroutines.java",
                "package com.snoworca.naruserve.gson.probe;\n"
                        + "public class UsesCoroutines { public Object run() { return kotlinx.coroutines.BuildersKt.runBlocking(null); } }\n");
        // A packaging-pom module has no jar, so the file repository needs nothing from the network.
        File repo = new File(work, "coroutines-repo");
        addSource("coroutines-repo/org/jetbrains/kotlinx/kotlinx-coroutines-core/1.8.1/kotlinx-coroutines-core-1.8.1.pom",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                        + "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">\n"
                        + "  <modelVersion>4.0.0</modelVersion>\n"
                        + "  <groupId>org.jetbrains.kotlinx</groupId>\n"
                        + "  <artifactId>kotlinx-coroutines-core</artifactId>\n"
                        + "  <version>1.8.1</version>\n"
                        + "  <packaging>pom</packaging>\n"
                        + "</project>\n");
        appendBuild("project(':NaruServe-slf4j') {\n"
                + "    repositories {\n"
                + "        exclusiveContent {\n"
                + "            forRepository { maven { url = uri('" + repo.toURI() + "') } }\n"
                // Only this module: the Kotlin compiler classpath needs the real kotlinx-coroutines-core-jvm.
                + "            filter { includeModule 'org.jetbrains.kotlinx', 'kotlinx-coroutines-core' }\n"
                + "        }\n"
                + "    }\n"
                + "    dependencies { implementation 'org.jetbrains.kotlinx:kotlinx-coroutines-core:1.8.1' }\n"
                + "}");
        String out = runner(":checkNoCoroutines").buildAndFail().getOutput();
        assertTrue(out, out.contains("com/snoworca/naruserve/gson/probe/UsesCoroutines -> kotlinx/coroutines/BuildersKt"));
        assertTrue(out, out.contains(":NaruServe-slf4j runtimeClasspath -> org.jetbrains.kotlinx:kotlinx-coroutines-core"));
        assertTrue(out, out.contains(":NaruServe-slf4j compileClasspath -> org.jetbrains.kotlinx:kotlinx-coroutines-core"));
    }

    // SDS-AC-12, SDS-AC-9; CON-KT-001 AC-4, CON-KT-001 AC-1
    @Test
    public void con_KT_001_AC4_pristineCopyPassesCheckNoCoroutinesAndBuildRunsIt() {
        BuildResult result = runner(":checkNoCoroutines").build();
        assertEquals(TaskOutcome.SUCCESS, result.task(":checkNoCoroutines").getOutcome());
        String dry = runner("-m", "build").build().getOutput();
        assertTrue(dry, dry.contains(":checkNoCoroutines"));
        assertTrue(dry, dry.contains(":checkDependencyRules"));
    }

    // OPS-HTTP-004 AC-1 — successor of OPS-HTTP-002 AC-1, same assertions plus useJUnit()
    @Test
    public void ops_HTTP_004_AC1_apiMainOnRootTestClasspathWithWave1ConventionsKept() throws Exception {
        for (String type : new String[] {"Request", "Response", "RestApp"}) {
            Class<?> c = Class.forName("com.snoworca.naruserve." + type);
            String location = c.getProtectionDomain().getCodeSource().getLocation().getPath();
            assertTrue(type + " from " + location, location.contains("NaruServe-api"));
        }
        String build = BuildLayoutTest.read(new File(root, "build.gradle"));
        for (String part : new String[] {"testImplementation project(':NaruServe-api')",
                "testImplementation 'junit:junit:4.13.2'", "testImplementation gradleTestKit()", "useJUnit()",
                "dependsOn checkDependencyRules", "dependsOn ':NaruServe-api:testFixturesJar'",
                "systemProperty 'naruserve.rootDir'", "systemProperty 'naruserve.testKitWorkDir'"}) {
            assertTrue("root build.gradle holds " + part, build.contains(part));
        }
    }

    // SDS-AC-6; FR-STATIC-006 AC-6 — wave-6-7 SDS: every test task turns the Java 8 canonical-path cache off
    @Test
    public void sdsAc6_FR_STATIC_006_AC6_everyTestTaskSetsCanonCachesOff() throws IOException {
        String build = BuildLayoutTest.read(new File(root, "build.gradle"));
        assertTrue(build.contains(
                "tasks.withType(Test).configureEach { systemProperty 'sun.io.useCanonCaches', 'false' }"));
        assertEquals("false", System.getProperty("sun.io.useCanonCaches"));
    }
}

