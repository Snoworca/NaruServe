package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/** The root README.md and the TinyHttpd instruction of README.md and docs/release/release-notes.md. */
public final class ReadmeDocsTest {

    static final String NOT_PUBLISHED_PHRASE = "TinyHttpd is not published by this repository";

    static final String FORBIDDEN_PHRASE = "publish it to mavenLocal";

    static final String INCLUDE_BUILD_SNIPPET = "includeBuild('/path/to/TinyHttpd')";

    static final String VERIFIED_COMMIT = "f783542";

    private static final String MARKER = "(미확정)";

    static File root() {
        String root = System.getProperty("naruserve.rootDir");
        assertNotNull("naruserve.rootDir system property", root);
        return new File(root);
    }

    static String read(String path) throws IOException {
        File f = new File(root(), path);
        assertTrue(path + " exists", f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** Every fenced block opened by {@code ```<lang>}, in file order. */
    static List<String> blocks(String md, String lang) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = null;
        for (String line : md.split("\n", -1)) {
            if (cur == null) {
                if (line.trim().equals("```" + lang)) {
                    cur = new StringBuilder();
                }
            } else if (line.trim().startsWith("```")) {
                out.add(cur.toString());
                cur = null;
            } else {
                cur.append(line).append('\n');
            }
        }
        return out;
    }

    /** The text of the "5분 시작" section of docs/api/README.md. */
    private static String apiQuickStart() throws IOException {
        String api = read("docs/api/README.md");
        int start = api.indexOf("\n## 5분 시작");
        assertTrue("docs/api/README.md has '## 5분 시작'", start >= 0);
        int end = api.indexOf("\n## ", start + 1);
        return api.substring(start, end < 0 ? api.length() : end);
    }

    // OPS-REL-001 AC-5: the published modules install from Maven Central; mavenLocal is for a source checkout only
    @Test
    public void ops_REL_001_AC5_readmeInstallsFromMavenCentral() throws IOException {
        String readme = read("README.md");
        int install = readme.indexOf("\n## Install");
        assertTrue("README.md has '## Install'", install >= 0);
        // OPS-REL-013 AC-2: the install line gives the release version of this checkout
        int line = readme.indexOf("implementation 'com.snoworca.naruserve:naruserve:" + RELEASE_VERSION + "'", install);
        assertTrue("install line after '## Install'", line > install);
        String before = readme.substring(install, line);
        int repos = before.lastIndexOf("repositories {");
        assertTrue("a repositories block before the install line", repos >= 0);
        String block = before.substring(repos);
        assertTrue(block, block.contains("mavenCentral()"));
        assertFalse(block, block.contains("mavenLocal()"));
        // OPS-REL-008 AC-2; OPS-REL-009 AC-1: coordinates assert only a verified publication; OPS-REL-032 AC-6
        // (OPS-REL-029 for 0.13.2): 0.14.0 is published (docs/release/verification/central-0.14.0.md), so the README
        // says so and links that record.
        assertTrue("README.md states the Maven Central coordinates", readme.contains("Maven Central coordinates"));
        String installSection = ReleaseNotesDocsTest.section(readme, "## Install");
        assertTrue("README.md states that " + PUBLISHED_VERSION + " is on Maven Central",
                installSection.contains("NaruServe " + PUBLISHED_VERSION + " is on Maven Central"));
        assertTrue("README.md links the publication record from Install",
                installSection.contains("](" + PUBLISHED_RECORD + ")"));
        for (String v : new String[] {PREVIOUS_VERSION, PUBLISHED_VERSION}) {
            assertFalse("README.md no longer treats " + v + " as unavailable", readme.contains("If " + v + " is unavailable"));
        }
        int source = readme.indexOf("### Build from a source checkout");
        assertTrue("README.md has '### Build from a source checkout'", source >= 0);
        assertTrue("publishToMavenLocal only under the source-checkout heading",
                readme.indexOf("publishToMavenLocal") > source);
        assertTrue("mavenLocal() only under the source-checkout heading", readme.indexOf("mavenLocal()") > source);
        for (String f : new String[] {"README.md", "docs/api/README.md"}) {
            String d = read(f);
            assertFalse(f, d.contains("published to the local Maven repository only"));
            assertFalse(f, d.contains("not published to Maven Central"));
        }
    }

    /**
     * The version of the latest release on Maven Central, which the READMEs name with its publication record
     * (OPS-REL-032; OPS-REL-029 for 0.13.2, OPS-REL-026 for 0.13.1, OPS-REL-023 for 0.13.0, OPS-REL-017 for 0.12.0, OPS-REL-012 for 0.11.0).
     */
    static final String PUBLISHED_VERSION = "0.14.0";

    /**
     * The release version of this checkout (OPS-REL-030): every current installation coordinate of the READMEs, the
     * guides and the examples uses it. Until its publication it differs from {@link #PUBLISHED_VERSION}.
     */
    static final String RELEASE_VERSION = "0.14.0";

    /** Whether the version of this checkout is published. */
    static boolean released() {
        return RELEASE_VERSION.equals(PUBLISHED_VERSION);
    }

    /** {@code version} with the Korean topic particle that its last digit takes when read aloud. */
    static String topic(String version) {
        return version + ("2459".indexOf(version.charAt(version.length() - 1)) >= 0 ? "는" : "은");
    }

    /** The publication record of {@link #PUBLISHED_VERSION}. */
    static final String PUBLISHED_RECORD = "docs/release/verification/central-0.14.0.md";

    /** The release before {@link #PUBLISHED_VERSION}, the previous release of the READMEs. */
    static final String PREVIOUS_VERSION = "0.13.2";

    /** The head line of the module table of {@code docs/api/README.md}. */
    static final String API_MODULE_TABLE_HEAD = "| 모듈 | 좌표 | 내용 | Android |";

    /**
     * The cells of a Markdown table line: the leading and trailing {@code |} are removed and the rest is split at every
     * {@code |} outside a backtick code span (a {@code \|} stays in its cell). A line that does not start and end with
     * {@code |} fails.
     */
    static List<String> cells(String where, String line) {
        assertTrue(where + ": a table line starts and ends with |: " + line,
                line.length() >= 2 && line.startsWith("|") && line.endsWith("|"));
        List<String> out = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean code = false;
        String inner = line.substring(1, line.length() - 1);
        for (int i = 0; i < inner.length(); i++) {
            char c = inner.charAt(i);
            if (c == '\\' && i + 1 < inner.length() && inner.charAt(i + 1) == '|') {
                cell.append("\\|");
                i++;
                continue;
            }
            if (c == '`') {
                code = !code;
            }
            if (c == '|' && !code) {
                out.add(cell.toString().trim());
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        assertFalse(where + ": a code span is left open: " + line, code);
        out.add(cell.toString().trim());
        return out;
    }

    /**
     * The rows of the one table of {@code text} whose head line is {@code head}, as cells: every line after the
     * delimiter line ({@code |---}) up to the first line that does not start with {@code |} is a row, and each row has
     * as many cells as the head.
     */
    static List<List<String>> tableRows(String where, String text, String head) {
        String[] lines = text.split("\n", -1);
        int at = -1;
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].equals(head)) {
                assertTrue(where + ": one table is headed " + head, at < 0);
                at = i;
            }
        }
        assertTrue(where + ": a table is headed " + head, at >= 0);
        assertTrue(where + ": the line after " + head + " is the delimiter line",
                at + 1 < lines.length && lines[at + 1].startsWith("|---"));
        int width = cells(where, head).size();
        List<List<String>> rows = new ArrayList<>();
        for (int i = at + 2; i < lines.length && lines[i].startsWith("|"); i++) {
            List<String> c = cells(where, lines[i]);
            assertEquals(where + ": cells of the table row " + lines[i], width, c.size());
            rows.add(c);
        }
        return rows;
    }

    /**
     * Every row of the module table of {@code docs/api/README.md}, in order, as {@code {module name, group:artifactId}}.
     * The module cell must be exactly one backticked module name and the coordinate cell exactly
     * {@code `com.snoworca.naruserve:<module name in lower case>`}, so a row in any other form fails here.
     */
    static List<String[]> apiModuleRows(String path) throws IOException {
        List<String[]> rows = new ArrayList<>();
        for (List<String> row : tableRows(path, read(path), API_MODULE_TABLE_HEAD)) {
            String cell = row.get(0);
            assertTrue(path + ": the module cell is one backticked module name: " + row,
                    cell.matches("`NaruServe(-[A-Za-z0-9]+)?`"));
            String module = cell.substring(1, cell.length() - 1);
            String coordinate = "com.snoworca.naruserve:" + module.toLowerCase(Locale.ROOT);
            assertEquals(path + ": the coordinate cell of the module " + module, "`" + coordinate + "`", row.get(1));
            rows.add(new String[] {module, coordinate});
        }
        return rows;
    }

    // OPS-REL-030 AC-2; SDS-AC-9; OPS-REL-001 AC-1: the module table of docs/api/README.md holds the published artifacts
    // and nothing else, and README.md lists each of their coordinates, and no other one, at the release version of this
    // checkout, plus the install lines
    @Test
    public void OPS_REL_030_AC2_readmeListsTheFiveCoordinatesOfTheApiModuleTableAndTheInstallLines()
            throws IOException {
        // Every line of the table block is a row: a row in another form fails in apiModuleRows.
        List<String> modules = new ArrayList<>();
        Set<String> table = new TreeSet<>();
        for (String[] r : apiModuleRows("docs/api/README.md")) {
            modules.add(r[0]);
            table.add(r[1] + ":" + RELEASE_VERSION);
        }
        assertEquals(Arrays.asList("NaruServe", "NaruServe-kotlin", "NaruServe-android", "NaruServe-slf4j",
                "NaruServe-servlet"), modules);
        for (String f : new String[] {"README.md", "README.ko.md"}) {
            String readme = read(f);
            Set<String> listed = new TreeSet<>();
            Matcher any = Pattern.compile("com\\.snoworca\\.naruserve:[\\w-]+:[0-9]+\\.[0-9]+\\.[0-9]+").matcher(readme);
            while (any.find()) {
                listed.add(any.group());
            }
            assertEquals(f, table, listed);
            for (String part : new String[] {"publishToMavenLocal", "mavenLocal()",
                    "implementation 'com.snoworca.naruserve:naruserve:" + RELEASE_VERSION + "'"}) {
                assertTrue(f + " holds " + part, readme.contains(part));
            }
        }
    }

    /** The source modules that became part of the naruserve artifact in 0.14.0. */
    static final List<String> MERGED_MODULES = Arrays.asList("NaruServe-api", "NaruServe-gson", "NaruServe-tinyhttpd",
            "NaruServe-logcat", "NaruServe-filelog", "NaruServe-proxy");

    /** Their former coordinates. */
    private static final Pattern FORMER_COORDINATE =
            Pattern.compile("com\\.snoworca\\.naruserve:naruserve-(api|gson|tinyhttpd|logcat|filelog|proxy)\\b");

    // OPS-REL-030 AC-2: outside the upgrade sections no current guide, README or example names a former coordinate
    @Test
    public void OPS_REL_030_AC2_noGuideTellsAReaderToAddAFormerCoordinate() throws IOException {
        List<String> files = new ArrayList<>(Arrays.asList("README.md", "README.ko.md", "examples/README.md",
                "examples/README.ko.md", "examples/java/build.gradle", "examples/kotlin/build.gradle"));
        for (String dir : new String[] {"docs/api", "docs/api/en"}) {
            for (String name : new File(root(), dir).list()) {
                if (name.endsWith(".md")) {
                    files.add(dir + "/" + name);
                }
            }
        }
        assertTrue(files.toString(), files.size() > 30);
        for (String f : files) {
            String text = read(f);
            for (String heading : new String[] {UPGRADE_KO, UPGRADE_EN}) {
                if (text.contains("\n" + heading + "\n")) {
                    text = text.replace(ReleaseNotesDocsTest.section(text, heading), "");
                }
            }
            Matcher m = FORMER_COORDINATE.matcher(text);
            assertFalse(f + " names a former coordinate", m.find());
        }
    }

    static final String UPGRADE_KO = "## 0.13.2 이하에서 올리기";
    static final String UPGRADE_EN = "## Upgrading from 0.13.2 or earlier";

    /** The table rows that lead each former coordinate to naruserve. */
    static void assertUpgradeTable(String where, String text) {
        for (String former : new String[] {"api", "gson", "tinyhttpd", "logcat", "filelog", "proxy"}) {
            String line = "| `com.snoworca.naruserve:naruserve-" + former + "` | `com.snoworca.naruserve:naruserve` |";
            assertTrue(where + " lacks " + line, text.contains("\n" + line + "\n"));
        }
    }

    // OPS-REL-030 AC-7: both site navigations link the Javadoc of naruserve, the address check_site.py asks for
    @Test
    public void OPS_REL_030_AC7_bothSiteNavigationsLinkTheJavadocThatTheSiteCheckRequires() throws IOException {
        Pattern link = Pattern.compile("https://javadoc\\.io/doc/[\\w./-]+");
        for (String f : new String[] {"mkdocs.yml", "mkdocs.en.yml", "tools/docs-site/check_site.py"}) {
            Set<String> links = new TreeSet<>();
            Matcher m = link.matcher(read(f));
            while (m.find()) {
                links.add(m.group());
            }
            assertEquals(f, new TreeSet<>(Arrays.asList("https://javadoc.io/doc/com.snoworca.naruserve/naruserve")), links);
        }
    }

    // OPS-REL-030 AC-3, MIG-REL-001 AC-5
    @Test
    public void OPS_REL_030_AC3_theApiIndexesHaveTheUpgradeTableAndTheMavenAdvice() throws IOException {
        String[][] cases = {
            {"docs/api/README.md", UPGRADE_KO, "패키지와 클래스 이름은 그대로", "`pom.xml`에서 옛 여섯 의존성을 지우고",
                "옛 좌표는 0.13.2가 마지막입니다", "직접 바꾸세요", "`Could not find`"},
            {"docs/api/en/README.md", UPGRADE_EN, "Packages and class names are unchanged",
                "Remove the six former dependencies from `pom.xml`", "The former coordinates end with 0.13.2",
                "Change them yourself", "`Could not find`"}};
        for (String[] c : cases) {
            String section = ReleaseNotesDocsTest.section(read(c[0]), c[1]);
            assertUpgradeTable(c[0], section);
            for (int i = 2; i < c.length; i++) {
                assertTrue(c[0] + " lacks " + c[i], section.contains(c[i]));
            }
        }
    }

    /** The backticked module names ({@code NaruServe} or {@code NaruServe-x}) of a line. */
    static Set<String> moduleNames(String line) {
        Set<String> out = new TreeSet<>();
        Matcher m = Pattern.compile("`(NaruServe(?:-[\\w]+)?)`").matcher(line);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    /** The one line of {@code text} that starts with {@code prefix}. */
    static String row(String where, String text, String prefix) {
        String found = null;
        for (String l : text.split("\n")) {
            if (l.startsWith(prefix)) {
                assertTrue(where + ": one line starts with " + prefix, found == null);
                found = l;
            }
        }
        assertNotNull(where + ": a line starts with " + prefix, found);
        return found;
    }

    // OPS-REL-030 AC-2: both API indexes and both READMEs name the six source modules that naruserve holds, and count ten
    // JAR source modules built without an Android SDK
    @Test
    public void OPS_REL_030_AC2_theIndexesSayWhatNaruserveHoldsAndCountTheSourceModules() throws IOException {
        String[][] cases = {
            {"docs/api/README.md", "나머지 소스 모듈 열 개를 빌드합니다"},
            {"docs/api/en/README.md", "builds the other ten source modules"},
            {"README.md", "the ten JAR source modules still build"},
            {"README.ko.md", "JAR 소스 모듈 열 개를 빌드합니다"}};
        for (String[] c : cases) {
            String doc = read(c[0]);
            assertTrue(c[0] + " counts the source modules", doc.contains(c[1]));
            if (c[0].startsWith("README")) {
                String line = row(c[0], doc, c[0].equals("README.md") ? "`naruserve` holds the source modules"
                        : "`naruserve`에는 소스 모듈");
                assertEquals(c[0], new TreeSet<>(MERGED_MODULES), moduleNames(line));
            } else {
                for (String module : MERGED_MODULES) {
                    row(c[0], doc, "| `" + module + "` | `com.snoworca.naruserve");
                }
                String proxy = row(c[0], doc, "| `NaruServe-proxy` |");
                assertTrue(proxy, proxy.contains("](proxy.md)"));
            }
        }
    }

    // SDS-AC-10; OPS-REL-001 AC-2
    @Test
    public void ops_REL_001_AC2_quickStartBlocksEqualTheApiReadmeBlocks() throws IOException {
        String readme = read("README.md");
        String api = apiQuickStart();
        for (String lang : new String[] {"java", "kotlin"}) {
            List<String> apiBlocks = blocks(api, lang);
            List<String> readmeBlocks = blocks(ReleaseNotesDocsTest.section(readme, "## Quick start"), lang);
            assertEquals("one ```" + lang + " block under '5분 시작'", 1, apiBlocks.size());
            assertEquals("one ```" + lang + " block under README.md Quick start", 1, readmeBlocks.size());
            assertEquals(lang + " quick start", apiBlocks.get(0), readmeBlocks.get(0));
        }
        assertTrue("quick start contains an executable entrypoint", readme.contains("public static void main(String[] args)"));
        assertTrue("quick start contains imports", readme.contains("import com.snoworca.naruserve.RestApp;"));
        assertFalse("quick start no longer needs a placeholder service", readme.contains("userService"));
    }

    // SDS-AC-11; OPS-REL-001 AC-3
    @Test
    public void ops_REL_001_AC3_readmeStatesTheAndroidScopeAndApi21BasisAndLinksTheDocuments() throws IOException {
        String readme = read("README.md");
        String scope = WaveFiveDocsTest.lineWith(readme, "not part of v1");
        assertTrue(scope, scope.contains("Android sample") && scope.contains("API 21 device or emulator verification"));
        String basis = WaveFiveDocsTest.lineWith(readme, "android-api-level-21");
        assertTrue(basis, basis.contains("--release 8") && basis.contains("animal-sniffer"));
        for (String link : new String[] {"docs/api/README.md", "docs/release/release-notes.md",
                "docs/release/test-results.md", "THIRD-PARTY-LICENSES.md"}) {
            assertTrue("README.md links " + link, readme.contains("](" + link + ")"));
        }
        for (String present : new String[] {"docs/api/README.md", "docs/release/release-notes.md",
                "THIRD-PARTY-LICENSES.md"}) {
            assertTrue(present + " exists", new File(root(), present).isFile());
        }
        // shortcut: reported as skipped while test-results.md is absent; the OPS-REL-003 fragment writes it.
        assumeTrue("docs/release/test-results.md is written by the OPS-REL-003 fragment",
                new File(root(), "docs/release/test-results.md").isFile());
    }

    // SDS-AC-12; OPS-REL-001 AC-4
    @Test
    public void ops_REL_001_AC4_readmeHasNoMarkerAndTheTinyHttpdSection() throws IOException {
        String readme = read("README.md");
        assertFalse(readme.contains(MARKER));
        assertTrue("README.md has a TinyHttpd section", Pattern.compile("(?m)^## .*TinyHttpd").matcher(readme).find());
        assertTrue(readme.contains(NOT_PUBLISHED_PHRASE));
    }

    // OPS-REL-008 AC-1 AC-2; CON-BUILD-024 AC-2: current instructions supersede the historical engine pin.
    @Test
    public void ops_REL_005_AC1_readmeAndReleaseNotesHoldTheTinyHttpdInstruction() throws IOException {
        for (String path : new String[] {"README.md", "README.ko.md", "docs/release/release-notes.md"}) {
            String doc = read(path);
            assertTrue(path, doc.contains(path.equals("README.ko.md")
                    ? "이 저장소는 TinyHttpd를 게시하지 않습니다" : NOT_PUBLISHED_PHRASE));
            for (String part : new String[] {INCLUDE_BUILD_SNIPPET,
                    "com.snoworca:tinyhttpd-core:3.2.0",
                    "com.snoworca:tinyhttpd-websocket:3.2.0", "-PtinyHttpdFromMaven=true", VERIFIED_COMMIT}) {
                assertTrue(path + " holds " + part, doc.contains(part));
            }
        }
    }

    // SDS-AC-14; OPS-REL-005 AC-2
    @Test
    public void ops_REL_005_AC2_releaseNotesRecordTheConsumerRun() throws IOException {
        String notes = read("docs/release/release-notes.md");
        int start = notes.indexOf("\n## TinyHttpd for consumers");
        assertTrue("release-notes.md has '## TinyHttpd for consumers'", start >= 0);
        int end = notes.indexOf("\n## ", start + 1);
        String section = notes.substring(start, end < 0 ? notes.length() : end);
        Matcher run = Pattern.compile("(?m)^- consumer run: command=(.+?); date=(\\d{4}-\\d{2}-\\d{2}); "
                + "with includeBuild=(.+?); without includeBuild=(.+)$").matcher(section);
        assertTrue("one '- consumer run: command=...; date=...; with includeBuild=...; without includeBuild=...' line",
                run.find());
        assertTrue(run.group(1), run.group(1).contains("gradlew"));
        assertTrue(run.group(3), run.group(3).startsWith("resolved") && run.group(3).contains("tinyhttpd-core"));
        assertTrue(run.group(4), run.group(4).startsWith("resolved") && run.group(4).contains("tinyhttpd-core"));
        assertTrue("the consumer depends on NaruServe-tinyhttpd from mavenLocal()",
                section.contains("com.snoworca.naruserve:NaruServe-tinyhttpd:0.1.0-SNAPSHOT")
                        && section.contains("mavenLocal()"));
    }

    // OPS-REL-008 AC-1 AC-2; FR-ENGINE-012: current RAW policy boundary, not an obsolete 3.0 API gap.
    @Test
    public void ops_REL_008_AC1_documentsExplainPublished311RawPolicyBoundary() throws IOException {
        for (String path : new String[] {"README.md", "README.ko.md", "docs/release/release-notes.md"}) {
            String doc = read(path);
            assertTrue(path, doc.contains("3.1.1") && doc.contains("RequestTargetPolicy.RAW")
                    && doc.contains("3.1.0") && doc.contains("Host"));
        }
        List<String> paths = new ArrayList<>(Arrays.asList("README.md", "README.ko.md", "docs/release/release-notes.md"));
        File[] api = new File(root(), "docs/api").listFiles((d, n) -> n.endsWith(".md"));
        assertNotNull(api);
        for (File f : api) {
            paths.add("docs/api/" + f.getName());
        }
        File[] english = new File(root(), "docs/api/en").listFiles((d, n) -> n.endsWith(".md"));
        assertNotNull(english);
        for (File f : english) paths.add("docs/api/en/" + f.getName());
        for (String path : paths) {
            assertFalse(path + " says '" + FORBIDDEN_PHRASE + "'",
                    read(path).toLowerCase(Locale.ROOT).contains(FORBIDDEN_PHRASE.toLowerCase(Locale.ROOT)));
        }
    }

    // OPS-REL-027 AC-2, OPS-REL-020 AC-2 (OPS-REL-010 AC-2, OPS-REL-013 AC-2): every installation coordinate of the READMEs and both guide
    // directories is the version of this checkout; the earlier releases are never a coordinate
    @Test
    public void OPS_REL_010_AC2_everyCurrentCoordinateIsTheReleaseVersion() throws IOException {
        List<String> paths = new ArrayList<>(Arrays.asList("README.md", "README.ko.md"));
        for (String dir : new String[] {"docs/api", "docs/api/en"}) {
            File[] pages = new File(root(), dir).listFiles((d, n) -> n.endsWith(".md"));
            assertNotNull(dir, pages);
            for (File page : pages) {
                paths.add(dir + "/" + page.getName());
            }
        }
        Pattern coordinate = Pattern.compile("com\\.snoworca\\.naruserve:[a-z-]+:([0-9][^'\"\\s)`]*)");
        int found = 0;
        for (String path : paths) {
            String text = read(path);
            Matcher m = coordinate.matcher(text);
            while (m.find()) {
                assertEquals(path + " " + m.group(), RELEASE_VERSION, m.group(1));
                found++;
            }
            for (String old : new String[] {"0.10.0", "0.11.0", "0.12.0"}) {
                assertFalse(path + " has a Maven version element of " + old, text.contains("<version>" + old + "</version>"));
            }
        }
        assertTrue("coordinates found: " + found, found > 0);
    }

    // OPS-REL-027 AC-2, OPS-REL-020 AC-2, OPS-REL-013 AC-2: the version banner of both READMEs and every version-scope banner of both guide
    // directories names the version of this checkout (auth.md keeps its status line, the auth/RBAC v1 contract introduced in 0.11.0)
    @Test
    public void OPS_REL_013_AC2_versionBannersNameTheReleaseVersion() throws IOException {
        for (String f : new String[] {"README.md", "README.ko.md"}) {
            String banner = null;
            for (String l : read(f).split("\n")) {
                if (l.startsWith("> ")) {
                    banner = l;
                    break;
                }
            }
            assertNotNull(f + " has a version banner", banner);
            assertTrue(f + " banner names NaruServe " + RELEASE_VERSION + ": " + banner,
                    banner.contains("NaruServe " + RELEASE_VERSION));
        }
        String[] prefixes = {"> **버전 범위:**", "> **Version scope:**", "> **문서 버전:**", "> **Documentation version:**",
            "> **문서 상태:**", "> **Documentation status:**"};
        int banners = 0;
        for (String dir : new String[] {"docs/api", "docs/api/en"}) {
            File[] pages = new File(root(), dir).listFiles((d, n) -> n.endsWith(".md") && !n.equals("auth.md"));
            assertNotNull(dir, pages);
            for (File page : pages) {
                for (String l : read(dir + "/" + page.getName()).split("\n")) {
                    for (String prefix : prefixes) {
                        if (l.startsWith(prefix)) {
                            assertTrue(dir + "/" + page.getName() + " banner names " + RELEASE_VERSION + ": " + l,
                                    l.contains(RELEASE_VERSION));
                            banners++;
                        }
                    }
                }
            }
        }
        assertTrue("version banners found: " + banners, banners >= 10);
    }

    // OPS-REL-020 AC-3 (OPS-REL-013 AC-3 for 0.12.0): until the version of this checkout is published, no README and no
    // API index claims that it is; the Install sections say so and name the release that is on Maven Central
    @Test
    public void OPS_REL_020_AC3_theDocsDoNotClaimAnUnreleasedVersionIsPublished() throws IOException {
        if (released()) {
            return; // ReleasedReadmeDocsTest checks the READMEs of a published version
        }
        String v = RELEASE_VERSION;
        String[] claims = {v + " is on Maven Central", v + " is published", "published " + v, "the released " + v,
            topic(v) + " Maven Central에 게시되어", topic(v) + " Maven Central에 있", topic(v) + " Maven Central에 공개", "릴리스된 " + v,
            "releases/tag/v" + v, "central-" + v + ".md", v + " (latest", v + "(최신", "Maven Central의 " + v};
        for (String f : new String[] {"README.md", "README.ko.md", "docs/api/README.md", "docs/api/en/README.md"}) {
            String doc = read(f);
            for (String claim : claims) {
                assertFalse(f + " claims " + v + " is published: " + claim, doc.contains(claim));
            }
        }
        String[][] installs = {{"README.md", "## Install", v + " has not been released yet",
            "NaruServe " + PUBLISHED_VERSION + " is on Maven Central"},
            {"README.ko.md", "## 설치", topic(v) + " 아직 릴리스되지 않았",
                "NaruServe " + topic(PUBLISHED_VERSION) + " Maven Central에 게시되어 있"}};
        for (String[] c : installs) {
            String install = ReleaseNotesDocsTest.section(read(c[0]), c[1]);
            assertTrue(c[0] + " Install says " + v + " is not released yet", install.contains(c[2]));
            assertTrue(c[0] + " Install names the published " + PUBLISHED_VERSION, install.contains(c[3]));
        }
    }
}
