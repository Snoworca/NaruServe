package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The naruserve artifact that holds seven source modules, and what becomes of its six former coordinates. */
public class MergedArtifactTest {

    /** The six modules whose classes the naruserve jar holds beside the bootstrap's own. */
    static final List<String> BUNDLED = Collections.unmodifiableList(Arrays.asList("NaruServe-api", "NaruServe-gson",
            "NaruServe-tinyhttpd", "NaruServe-logcat", "NaruServe-filelog", "NaruServe-proxy"));
    /** The version since which naruserve holds the six; no former artifact exists at it or later. */
    private static final String BUNDLED_SINCE = "0.14.0";
    private static final String GROUP_PATH = "com/snoworca/naruserve/";

    private static final File ROOT = new File(BuildLayoutTest.property("naruserve.rootDir"));

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    private static String version() throws IOException {
        return BuildLayoutTest.buildVersion(BuildLayoutTest.read(new File(ROOT, "build.gradle")));
    }

    private static File staged(String artifactId, String suffix) throws IOException {
        return new File(BuildLayoutTest.property("naruserve.centralStaging"),
                GROUP_PATH + artifactId + "/" + version() + "/" + artifactId + "-" + version() + suffix);
    }

    /** The file entries of {@code jar} in order, read as a stream so that a duplicated path shows up twice. */
    private static List<String> files(File jar) throws IOException {
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(jar.toPath()))) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (!e.isDirectory()) {
                    names.add(e.getName());
                }
            }
        }
        return names;
    }

    private static void collect(File dir, String prefix, Set<String> into) {
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    collect(child, prefix + child.getName() + "/", into);
                } else {
                    into.add(prefix + child.getName());
                }
            }
        }
    }

    private static List<String> sourceModules() {
        List<String> modules = new ArrayList<>(BUNDLED);
        modules.add("NaruServe");
        return modules;
    }

    // CON-BUILD-025 AC-1, FR-REL-009 AC-1
    @Test
    public void con_BUILD_025_AC1_theJarHoldsEveryClassAndResourceOfTheSevenModulesOnce() throws IOException {
        Set<String> expected = new TreeSet<>();
        for (String module : sourceModules()) {
            collect(new File(ROOT, module + "/build/classes/java/main"), "", expected);
            collect(new File(ROOT, module + "/build/resources/main"), "", expected);
        }
        assertTrue(expected.contains("com/snoworca/naruserve/proxy/Proxy.class"));
        List<String> found = files(staged("naruserve", ".jar"));
        Set<String> distinct = new TreeSet<>(found);
        assertEquals("no path twice", distinct.size(), found.size());
        distinct.remove("META-INF/MANIFEST.MF");
        assertEquals(expected, distinct);
        for (String resource : new String[] {"META-INF/proguard/naruserve-api.pro", "META-INF/proguard/naruserve-proxy.pro",
            "META-INF/proguard/naruserve-bootstrap.pro", "META-INF/services/com.snoworca.naruserve.spi.AppFactory"}) {
            assertTrue(resource, distinct.contains(resource));
        }
        for (String name : distinct) {
            assertFalse(name, name.matches("com/snoworca/naruserve/(servlet|slf4j|kotlin|testing)/.*"));
        }
        assertTrue("a path two modules bring fails the build",
                BuildLayoutTest.read(new File(ROOT, "build.gradle")).contains("duplicatesStrategy = DuplicatesStrategy.FAIL"));
    }

    // CON-BUILD-025 AC-2
    @Test
    public void con_BUILD_025_AC2_sourcesAndJavadocCoverTheSevenModules() throws IOException {
        Set<String> sources = new HashSet<>(files(staged("naruserve", "-sources.jar")));
        for (String module : sourceModules()) {
            Set<String> own = new TreeSet<>();
            collect(new File(ROOT, module + "/src/main/java"), "", own);
            assertFalse(module, own.isEmpty());
            assertTrue(module + " sources", sources.containsAll(own));
        }
        Set<String> javadoc = new HashSet<>(files(staged("naruserve", "-javadoc.jar")));
        for (String page : new String[] {"index.html", GROUP_PATH + "RestApp.html", GROUP_PATH + "gson/GsonJsonCodec.html",
            GROUP_PATH + "tinyhttpd/TinyHttpdAdapter.html", GROUP_PATH + "logcat/LogcatLogger.html",
            GROUP_PATH + "filelog/RotatingFileLogger.html", GROUP_PATH + "proxy/Proxy.html"}) {
            assertTrue(page, javadoc.contains(page));
        }
    }

    // CON-BUILD-025 AC-4: NaruServe-kotlin declares NaruServe alone, and its main classes use API types
    @Test
    public void con_BUILD_025_AC4_aDependentModuleCompilesAgainstTheMergedJarAlone() throws IOException {
        for (String module : new String[] {"NaruServe-kotlin", "NaruServe-servlet", "NaruServe-slf4j"}) {
            for (String classpath : new String[] {"compileClasspath", "runtimeClasspath"}) {
                Set<String> components = BuildLayoutTest.components(module, classpath);
                assertTrue(module + " " + components, components.contains("com.snoworca.naruserve:NaruServe"));
                for (String bundled : BUNDLED) {
                    assertFalse(module + " " + components, components.contains("com.snoworca.naruserve:" + bundled));
                }
            }
        }
    }

    // CON-BUILD-025 AC-6: the staged jar with its three external dependencies and no other NaruServe artifact
    @Test
    public void con_BUILD_025_AC6_restAppRunsOnTheMergedJarAloneAndPicksTheLogcatLoggerOnAndroid() throws Exception {
        File sources = folder.newFolder("app");
        File probe = new File(sources, "Probe.java");
        Files.write(probe.toPath(), ("import com.snoworca.naruserve.*;\n"
                + "import java.io.*; import java.net.*; import java.util.*;\n"
                + "public class Probe {\n"
                + "  public static void main(String[] args) throws Exception {\n"
                + "    RestApp app = RestApp.create();\n"
                + "    System.out.println(\"logger=\" + app.logger().getClass().getName());\n"
                + "    app.get(\"/hi\", (req, res) -> res.json(Collections.singletonMap(\"ok\", true)));\n"
                + "    ServerHandle handle = app.listen(0);\n"
                + "    URL url = new URL(\"http://127.0.0.1:\" + handle.port() + \"/hi\");\n"
                + "    HttpURLConnection c = (HttpURLConnection) url.openConnection();\n"
                + "    BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), \"UTF-8\"));\n"
                + "    System.out.println(\"answer=\" + c.getResponseCode() + \" \" + r.readLine());\n"
                + "    System.exit(0);\n"
                + "  }\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        List<String> classpath = new ArrayList<>();
        classpath.add(staged("naruserve", ".jar").getPath());
        for (Class<?> external : new Class<?>[] {com.google.gson.Gson.class,
            Class.forName("com.snoworca.tinyhttpd.TlsConfig"),
            Class.forName("com.snoworca.tinyhttpd.websocket.WebSocketAdapter", false, getClass().getClassLoader())}) {
            classpath.add(new File(external.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath());
        }
        File onJvm = folder.newFolder("jvm");
        compile(onJvm, classpath, probe);
        String out = run(onJvm, classpath);
        assertTrue(out, out.contains("logger=com.snoworca.naruserve.ConsoleLogger"));
        assertTrue(out, out.contains("answer=200 {\"ok\":true}"));

        File onAndroid = folder.newFolder("android");
        compile(onAndroid, classpath, probe, new File(ROOT, "NaruServe-logcat/src/test/java/android/util/Log.java"));
        out = run(onAndroid, classpath);
        assertTrue(out, out.contains("logger=com.snoworca.naruserve.logcat.LogcatLogger"));
        assertTrue(out, out.contains("answer=200 {\"ok\":true}"));
    }

    private static void compile(File to, List<String> classpath, File... sources) {
        List<String> args = new ArrayList<>(Arrays.asList("-nowarn", "-d", to.getPath(), "-cp",
                String.join(File.pathSeparator, classpath)));
        for (File source : sources) {
            args.add(source.getPath());
        }
        assertEquals("javac", 0, ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(new String[0])));
    }

    private static String run(File classes, List<String> classpath) throws Exception {
        Process process = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/java").getPath(), "-cp",
                classes + File.pathSeparator + String.join(File.pathSeparator, classpath), "Probe")
                .redirectErrorStream(true).start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line = r.readLine(); line != null; line = r.readLine()) {
                out.append(line).append('\n');
            }
        }
        assertTrue("the probe ends", process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(out.toString(), 0, process.exitValue());
        return out.toString();
    }

    // MIG-REL-001 AC-1, FR-REL-009 AC-1
    @Test
    public void mig_REL_001_AC1_noFormerCoordinateIsStaged() throws IOException {
        for (String module : BUNDLED) {
            File dir = new File(BuildLayoutTest.property("naruserve.centralStaging"),
                    GROUP_PATH + module.toLowerCase(java.util.Locale.ROOT));
            assertFalse("staged " + dir, dir.exists());
        }
    }

    // MIG-REL-001 AC-2
    @Test
    public void mig_REL_001_AC2_theModuleMetadataConstrainsTheSixFormerCoordinates() throws IOException {
        Set<String> expected = new TreeSet<>();
        for (String module : BUNDLED) {
            expected.add(module.toLowerCase(java.util.Locale.ROOT) + ":" + BUNDLED_SINCE);
        }
        JsonObject metadata = new JsonParser().parse(BuildLayoutTest.read(staged("naruserve", ".module"))).getAsJsonObject();
        int checked = 0;
        for (JsonElement v : metadata.getAsJsonArray("variants")) {
            JsonObject variant = v.getAsJsonObject();
            String name = variant.get("name").getAsString();
            if (!name.equals("apiElements") && !name.equals("runtimeElements")) {
                continue;
            }
            Set<String> found = new TreeSet<>();
            assertTrue(name + " has constraints", variant.has("dependencyConstraints"));
            for (JsonElement c : variant.getAsJsonArray("dependencyConstraints")) {
                JsonObject constraint = c.getAsJsonObject();
                assertEquals("com.snoworca.naruserve", constraint.get("group").getAsString());
                found.add(constraint.get("module").getAsString() + ":"
                        + constraint.getAsJsonObject("version").get("requires").getAsString());
            }
            assertEquals(name, expected, found);
            checked++;
        }
        assertEquals(2, checked);
    }

    /** One artifact of the consumer's repository: an empty jar and a POM with the given compile dependencies. */
    private static void stub(File repo, String group, String artifact, String version, String... dependencies)
            throws IOException {
        File dir = new File(repo, group.replace('.', '/') + "/" + artifact + "/" + version);
        assertTrue(dir.mkdirs());
        StringBuilder pom = new StringBuilder("<project xmlns=\"http://maven.apache.org/POM/4.0.0\">"
                + "<modelVersion>4.0.0</modelVersion><groupId>" + group + "</groupId><artifactId>" + artifact
                + "</artifactId><version>" + version + "</version><dependencies>");
        for (String d : dependencies) {
            String[] gav = d.split(":");
            pom.append("<dependency><groupId>").append(gav[0]).append("</groupId><artifactId>").append(gav[1])
                    .append("</artifactId><version>").append(gav[2]).append("</version></dependency>");
        }
        Files.write(new File(dir, artifact + "-" + version + ".pom").toPath(),
                pom.append("</dependencies></project>").toString().getBytes(StandardCharsets.UTF_8));
        try (java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(Files.newOutputStream(
                new File(dir, artifact + "-" + version + ".jar").toPath()))) {
            jar.putNextEntry(new ZipEntry("stub"));
        }
    }

    // MIG-REL-001 AC-3, MIG-REL-001 AC-4: consumers of the staging repository; stubs stand in for the externals and 0.13.2
    @Test
    public void mig_REL_001_AC3_AC4_aGradleBuildWithAFormerCoordinateFailsInsteadOfTakingASecondCopy()
            throws IOException {
        File repo = folder.newFolder("repo");
        stub(repo, "com.google.code.gson", "gson", "2.14.0");
        stub(repo, "com.snoworca", "tinyhttpd-core", "3.2.0");
        stub(repo, "com.snoworca", "tinyhttpd-websocket", "3.2.0", "com.snoworca:tinyhttpd-core:3.2.0");
        String old = "com.snoworca.naruserve:naruserve-api:0.13.2";
        Map<String, List<String>> cases = new java.util.LinkedHashMap<>();
        cases.put("alone", Collections.singletonList("com.snoworca.naruserve:naruserve:" + version()));
        for (String module : BUNDLED) {
            String id = module.toLowerCase(java.util.Locale.ROOT);
            if (id.equals("naruserve-api")) {
                stub(repo, "com.snoworca.naruserve", id, "0.13.2");
            } else {
                stub(repo, "com.snoworca.naruserve", id, "0.13.2", old);
            }
            cases.put(id.replace('-', '_'), Arrays.asList("com.snoworca.naruserve:naruserve:" + version(),
                    "com.snoworca.naruserve:" + id + ":0.13.2"));
        }
        // Another library that still brings a former artifact is caught as well, and an exclusion settles it.
        stub(repo, "org.example", "library", "1.0", old);
        cases.put("library", Arrays.asList("com.snoworca.naruserve:naruserve:" + version(), "org.example:library:1.0"));
        cases.put("excluded", cases.get("library"));

        StringBuilder build = new StringBuilder("plugins { id 'java-base' }\nrepositories {\n  maven { url = uri('"
                + new File(BuildLayoutTest.property("naruserve.centralStaging")).toURI() + "') }\n  maven { url = uri('"
                + repo.toURI() + "') }\n}\n");
        for (Map.Entry<String, List<String>> c : cases.entrySet()) {
            for (String usage : new String[] {"java-api", "java-runtime"}) {
                String name = c.getKey() + "_" + usage.replace('-', '_');
                build.append("configurations.create('").append(name).append("') { canBeConsumed = false; attributes { "
                        + "attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage, '").append(usage).append("')) } }\n");
                for (String d : c.getValue()) {
                    build.append("dependencies.add('").append(name).append("', '").append(d).append("')\n");
                }
                if (c.getKey().equals("excluded")) {
                    build.append("configurations.").append(name)
                            .append(".exclude(group: 'com.snoworca.naruserve', module: 'naruserve-api')\n");
                }
            }
        }
        build.append("def cases = configurations.names.findAll { it.contains('_java_') }\n"
                + "tasks.register('show') { doLast { cases.each { n ->\n"
                + "  def answer\n"
                + "  try { answer = configurations.getByName(n).files*.name.toSorted().join(',') }\n"
                + "  catch (Exception e) { def m = []; for (Throwable x = e; x != null; x = x.cause) { m << x.message }\n"
                + "    answer = 'FAILED ' + m.join(' ').replaceAll('\\\\s+', ' ') }\n"
                + "  println \"CASE ${n}=${answer}\" } } }\n");
        File project = folder.newFolder("consumer");
        Files.write(new File(project, "settings.gradle").toPath(), "rootProject.name = 'consumer'\n"
                .getBytes(StandardCharsets.UTF_8));
        Files.write(new File(project, "build.gradle").toPath(), build.toString().getBytes(StandardCharsets.UTF_8));
        String out = BuildChecksTest.runner("show", "-q").withProjectDir(project).build().getOutput();
        String api = "gson-2.14.0.jar,naruserve-" + version() + ".jar,tinyhttpd-core-3.2.0.jar";
        for (String c : cases.keySet()) {
            String library = c.equals("excluded") ? "library-1.0.jar," : "";
            for (String usage : new String[] {"api", "runtime"}) {
                String line = "CASE " + c + "_java_" + usage + "=";
                if (c.equals("alone") || c.equals("excluded")) {
                    String jars = api.replace("naruserve-", library + "naruserve-")
                            + (usage.equals("api") ? "" : ",tinyhttpd-websocket-3.2.0.jar");
                    assertTrue(c + "\n" + out, out.contains(line + jars + "\n"));
                } else {
                    String id = c.equals("library") ? "naruserve-api" : c.replace('_', '-');
                    String failure = out.substring(out.indexOf(line)).split("\n")[0];
                    assertTrue(c + "\n" + out, failure.startsWith(line + "FAILED ") && failure.contains(
                            "Could not find com.snoworca.naruserve:" + id + ":" + BUNDLED_SINCE));
                }
            }
        }
    }
}
