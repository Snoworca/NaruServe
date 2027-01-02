package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * Text checks of the build files for the release-only script: the default build never applies, resolves or wires
 * the release plugins, which live in gradle/release.gradle alone.
 */
public class ReleaseScriptTextTest {

    private static final File ROOT = new File(BuildLayoutTest.property("naruserve.rootDir"));

    static final Pattern GUARDED_APPLY = Pattern.compile("if\\s*\\(\\s*project\\.hasProperty\\(\\s*'release'\\s*\\)"
            + "\\s*\\)\\s*\\{\\s*apply\\s*\\(?\\s*from\\s*:\\s*['\"]gradle/release\\.gradle['\"]\\s*\\)?\\s*}");

    /** The lifecycle tasks of the release script (FR-REL-001 rationale) and the plugin tasks behind them. */
    static final String RELEASE_TASK = "\\b(release(Sbom|Scan|Licenses|Check)\\b|cyclonedx\\w*|dependencyCheck\\w*)";

    private static String file(String path) throws IOException {
        return BuildLayoutTest.read(new File(ROOT, path));
    }

    // SDS-AC-3; FR-REL-001 AC-3, FR-REL-007 AC-2
    @Test
    public void fr_REL_001_AC3_buildGradleAppliesReleaseScriptOnlyUnderTheReleaseProperty() throws IOException {
        assertTrue("build.gradle holds the guarded apply", GUARDED_APPLY.matcher(file("build.gradle")).find());
    }

    // SDS-AC-3; FR-REL-001 AC-3, FR-REL-007 AC-2
    @Test
    public void fr_REL_001_AC3_releasePluginNamesOccurOnlyInReleaseScript() throws IOException {
        for (String path : new String[] {"build.gradle", "settings.gradle", "gradle.properties"}) {
            String text = file(path).toLowerCase(Locale.ROOT);
            for (String name : new String[] {"cyclonedx", "dependencycheck"}) {
                assertFalse(path + " names " + name, text.contains(name));
            }
        }
        assertTrue(file("gradle/release.gradle").toLowerCase(Locale.ROOT).contains("cyclonedx"));
    }

    // FR-REL-007 AC-2 — both plugin names, in any letter case, are absent from the scanned files and present in
    // gradle/release.gradle, so the release script is the one place that names them
    @Test
    public void fr_REL_007_AC2_bothReleasePluginNamesOccurInTheReleaseScriptAndNowhereElseScanned() throws IOException {
        String[] names = {"cyclonedx", "dependencycheck"};
        for (String path : new String[] {"build.gradle", "settings.gradle", "gradle.properties"}) {
            String text = file(path).toLowerCase(Locale.ROOT);
            for (String name : names) {
                assertFalse(path + " names " + name, text.contains(name));
            }
        }
        String release = file("gradle/release.gradle").toLowerCase(Locale.ROOT);
        for (String name : names) {
            assertTrue("gradle/release.gradle names " + name, release.contains(name));
        }
    }

    // SDS-AC-3; FR-REL-001 AC-3, FR-REL-007 AC-2
    @Test
    public void fr_REL_001_AC3_releaseScriptPinsEveryPluginVersionAsExactLiteral() throws IOException {
        Matcher m = Pattern.compile("classpath\\s*\\(?\\s*['\"]([^'\"]+)['\"]").matcher(file("gradle/release.gradle"));
        List<String> coordinates = new ArrayList<>();
        while (m.find()) {
            coordinates.add(m.group(1));
        }
        assertFalse("release.gradle declares its plugin classpath", coordinates.isEmpty());
        for (String coordinate : coordinates) {
            String[] gav = coordinate.split(":");
            assertEquals(coordinate, 3, gav.length);
            assertTrue(coordinate + " pins an exact x.y.z version", gav[2].matches("\\d+\\.\\d+\\.\\d+"));
        }
    }

    /** True when a statement wires a release task under check, build or test. */
    static boolean wiresReleaseTaskIntoDefaultBuild(String script) {
        String target = "(tasks\\.named\\(\\s*['\"](check|build|test)['\"]\\s*(,[^)]*)?\\)(\\s*\\.\\s*configure)?"
                + "|\\b(check|build|test))";
        Pattern block = Pattern.compile(target + "\\s*\\{[^}]*\\b(dependsOn|finalizedBy)\\b[^}]*" + RELEASE_TASK);
        Pattern call = Pattern.compile(target + "\\s*\\.\\s*(dependsOn|finalizedBy)\\b[^\\n]*" + RELEASE_TASK);
        return block.matcher(script).find() || call.matcher(script).find();
    }

    // SDS-AC-3; FR-REL-001 AC-3, FR-REL-007 AC-2
    @Test
    public void fr_REL_001_AC3_noReleaseTaskIsWiredIntoCheckBuildOrTest() throws IOException {
        assertTrue(wiresReleaseTaskIntoDefaultBuild("tasks.named('check') { dependsOn releaseSbom }"));
        assertTrue(wiresReleaseTaskIntoDefaultBuild("build.finalizedBy releaseScan"));
        assertTrue(wiresReleaseTaskIntoDefaultBuild("p.tasks.named('check').configure { dependsOn 'cyclonedxDirectBom' }"));
        assertTrue(wiresReleaseTaskIntoDefaultBuild("tasks.named('test', Test) { finalizedBy dependencyCheckAggregate }"));
        assertFalse(wiresReleaseTaskIntoDefaultBuild("tasks.named('check') { dependsOn checkNoCoroutines }"));
        for (String path : new String[] {"build.gradle", "gradle/release.gradle"}) {
            assertFalse(path + " wires a release task into check, build or test",
                    wiresReleaseTaskIntoDefaultBuild(file(path)));
        }
    }

    /** The body of the {@code tasks.register('<name>' ...) { ... }} block, up to the next top-level line. */
    private static String taskBlock(String script, String name) {
        int start = script.indexOf("tasks.register('" + name + "'");
        assertTrue("release.gradle registers " + name, start >= 0);
        int end = script.indexOf("\n}", start);
        return script.substring(start, end < 0 ? script.length() : end);
    }

    // SDS-AC-5; FR-REL-002 AC-5
    @Test
    public void fr_REL_002_AC5_releaseScanRunsChildGradleWithIgnoreExitValueThenWritesTheReport() throws IOException {
        String script = file("gradle/release.gradle");
        assertTrue(Pattern.compile("ignoreExitValue\\s*=\\s*true").matcher(script).find());
        assertTrue(script.contains("'-PreleaseScanChild'") && script.contains("'dependencyCheckAggregate'"));
        assertTrue("OWASP plugin applied by class", script.contains("org.owasp.dependencycheck.gradle.DependencyCheckPlugin"));
        assertTrue("only in the child", Pattern.compile("if\\s*\\(\\s*project\\.hasProperty\\(\\s*'releaseScanChild'")
                .matcher(script).find());
        String scan = taskBlock(script, "releaseScan");
        assertTrue(scan, scan.contains("compileReleaseTools"));
        assertTrue(scan, scan.contains("'scan-report'"));
        assertTrue(script.contains("reports/naruserve/vulnerability-scan.md"));
        String compile = taskBlock(script, "compileReleaseTools");
        assertTrue(compile, compile.contains("JavaCompile") && compile.contains("gradle/release-tools"));
        assertTrue(compile, Pattern.compile("options\\.release\\s*=\\s*8").matcher(compile).find());
        assertTrue("build.gradle compiles the tools in the root test source set",
                Pattern.compile("sourceSets\\.test\\.java\\.srcDir\\s*\\(?\\s*'gradle/release-tools'")
                        .matcher(file("build.gradle")).find());
    }

    // FR-REL-002 AC-5 — the scan child sees the parent's command-line properties, so -PtinyHttpdDir is not lost
    @Test
    public void fr_REL_002_AC5_scanChildForwardsTheParentCommandLineProperties() throws IOException {
        String script = file("gradle/release.gradle");
        assertTrue(script.contains("gradle.startParameter.projectProperties"));
        assertTrue(script.contains("gradle.startParameter.systemPropertiesArgs"));
    }

    // SDS-AC-10; FR-REL-003 AC-5
    @Test
    public void fr_REL_003_AC5_releaseCheckDependsOnScanAndLicensesAndReadsTheScanReport() throws IOException {
        String script = file("gradle/release.gradle");
        String check = taskBlock(script, "releaseCheck");
        assertTrue(check, Pattern.compile("dependsOn[^\\n]*'releaseScan'").matcher(check).find());
        assertTrue(check, Pattern.compile("dependsOn[^\\n]*'releaseLicenses'").matcher(check).find());
        assertTrue(check, check.contains("'gate'"));
        assertTrue(check, check.contains("scanReport") || check.contains("reports/naruserve/vulnerability-scan.md"));
        assertTrue(check, check.contains("docs/release/vulnerability-exceptions.md"));
        assertFalse("releaseScan never depends on releaseCheck",
                taskBlock(script, "releaseScan").contains("releaseCheck"));
        for (String path : new String[] {"build.gradle", "gradle/release.gradle"}) {
            assertFalse(path, wiresReleaseTaskIntoDefaultBuild(file(path)));
        }
    }

    // SDS-AC-1; FR-REL-001 AC-1
    @Test
    public void fr_REL_001_AC1_releaseSbomWritesOneCycloneDxJsonPerModuleFromRuntimeClasspath() throws IOException {
        String script = file("gradle/release.gradle");
        assertTrue(script.contains("tasks.register('releaseSbom'"));
        assertTrue("applied by class", script.contains("org.cyclonedx.gradle.CyclonedxPlugin"));
        assertFalse("never applied by id", Pattern.compile("(id|plugin:|apply)\\s*\\(?\\s*['\"]org\\.cyclonedx")
                .matcher(script).find());
        assertTrue(script.contains("reports/naruserve/sbom"));
        assertTrue(script.contains(".cdx.json"));
        assertTrue(script.contains("runtimeClasspath"));
        // FR-REL-001 AC-1: the AAR has no runtimeClasspath; its dependencies are on the release variant's.
        assertTrue(script, script.contains(
                "includeConfigs = [p.path == ':NaruServe-android' ? 'releaseRuntimeClasspath' : 'runtimeClasspath']"));
    }

    /** The line of release.gradle that leaves the modules shipped inside naruserve out. */
    private static final String PUBLISHED_MODULES =
            "def publishedModules = subprojects.findAll { !(it.path in bundledModules) } as List<Project>";

    // FR-REL-008 AC-4 (default-build part): releaseSbom writes one file for each published module, and that of naruserve
    // lists the runtimeClasspath, which holds its external dependencies; the -Prelease run itself is not part of the
    // default build (CON-BUILD-017).
    @Test
    public void fr_REL_008_AC4_releaseSbomCoversThePublishedModulesAndTheirExternalDependencies() throws IOException {
        String script = file("gradle/release.gradle");
        assertTrue(script, script.contains(PUBLISHED_MODULES));
        assertTrue(script, Pattern.compile("publishedModules\\.each\\s*\\{\\s*Project p ->").matcher(script).find());
        assertTrue(script, script.contains("jsonOutput = sbomDir.map { it.file(\"${p.name}.cdx.json\") }"));
        assertTrue(script, Pattern.compile(
                "dependsOn publishedModules\\.collect\\s*\\{\\s*it\\.tasks\\.named\\('cyclonedxDirectBom'\\)").matcher(script).find());
        assertFalse("release.gradle counts no module set in words",
                Pattern.compile("(?i)\\b(five|nine|ten|eleven)\\b").matcher(script).find());
        assertEquals(new java.util.TreeSet<>(java.util.Arrays.asList("com.google.code.gson:gson:2.14.0",
                "com.google.errorprone:error_prone_annotations:2.48.0", "com.snoworca:tinyhttpd-core:3.2.0",
                "com.snoworca:tinyhttpd-websocket:3.2.0")), BuildLayoutTest.components("NaruServe", "runtimeClasspath"));
    }

    /** The raw text between the brackets of {@code def naruModules = [...]} in build.gradle. */
    static String naruModulesList(String build) {
        Matcher list = Pattern.compile("def\\s+naruModules\\s*=\\s*\\[([^\\]]*)]").matcher(build);
        assertTrue("build.gradle defines naruModules", list.find());
        return list.group(1);
    }

    /** The entries of {@code def naruModules = [...]} in build.gradle, without the leading colon. */
    static List<String> naruModulesEntries(String build) {
        Matcher entry = Pattern.compile("['\"]:([\\w-]+)['\"]").matcher(naruModulesList(build));
        List<String> entries = new ArrayList<>();
        while (entry.find()) {
            entries.add(entry.group(1));
        }
        return entries;
    }

    // FR-REL-009 AC-2; FR-REL-008 AC-4 (default-build part: the module files the releaseSbom run writes and its record lists) —
    // the SBOM loop covers the subprojects outside bundledModules, which are the published entries of naruModules plus
    // NaruServe-android when settings.gradle includes it; the -Prelease run and its record are the release step's
    @Test
    public void fr_REL_008_AC4_sbomModulesAreThePublishedNaruModulesEntriesPlusTheOptionalAar() throws IOException {
        List<String> entries = naruModulesEntries(file("build.gradle"));
        assertEquals("naruModules lists the JAR modules of BuildLayoutTest", BuildLayoutTest.MODULES, entries);
        assertTrue("naruModules holds " + BuildLayoutTest.PROXY_MODULE, entries.contains(BuildLayoutTest.PROXY_MODULE));
        Matcher include = Pattern.compile("(?m)^\\s*include\\s*\\(?\\s*['\"]:([\\w-]+)['\"]").matcher(file("settings.gradle"));
        java.util.Set<String> included = new java.util.TreeSet<>();
        while (include.find()) {
            included.add(include.group(1));
        }
        java.util.Set<String> expected = new java.util.TreeSet<>(entries);
        expected.add(BuildLayoutTest.ANDROID_MODULE);
        assertEquals("settings.gradle includes the naruModules entries and the optional AAR only", expected, included);
        String script = file("gradle/release.gradle");
        assertTrue(script, script.contains(PUBLISHED_MODULES));
        Matcher bundled = Pattern.compile("def bundledModules = \\[([^\\]]*)]").matcher(file("build.gradle"));
        assertTrue("build.gradle defines bundledModules", bundled.find());
        List<String> bundledNames = new ArrayList<>();
        for (String entry : bundled.group(1).split(",")) {
            bundledNames.add(entry.trim().replace("'", "").substring(1));
        }
        assertEquals(MergedArtifactTest.BUNDLED, bundledNames);
        assertTrue(script, script.contains("jsonOutput = sbomDir.map { it.file(\"${p.name}.cdx.json\") }"));
    }
}
