package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.AdapterInUseException;
import com.snoworca.naruserve.ContentSource;
import com.snoworca.naruserve.ProgressListener;
import com.snoworca.naruserve.Request;
import com.snoworca.naruserve.Response;
import com.snoworca.naruserve.release.LicenseCheck;
import com.snoworca.naruserve.release.ReleaseMain;
import com.snoworca.naruserve.release.ThirdPartyLicenses;
import com.snoworca.naruserve.spi.AppFactory;
import com.snoworca.naruserve.spi.HttpAdapter;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * What the default build can tell about the release after 0.12.0: the added API is compatible and used from Kotlin, and
 * the requirements of 0.13.0 have their evidence. The runs of OPS-REL-019 AC-1 to AC-8 are evidence of that requirement.
 */
public class ReleaseReadinessTest {

    private static final Class<?>[] GROWN = {Request.class, Response.class, HttpAdapter.class, AppFactory.class};

    private static final List<String> METHODS_OF_013 = Arrays.asList("HttpAdapter.isSecure()",
            "AppFactory.create(HttpAdapter)", "Response.file(ContentSource, String)",
            "Response.download(ContentSource, String)", "Response.throttle(long)", "Response.onProgress(ProgressListener)",
            "Request.throttle(long)", "Request.onProgress(ProgressListener)", "Request.checkPreconditions(String, long)",
            "Request.checkPreconditions(File)");

    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static Map<String, PublicApi.Type> classes(Collection<Map<String, PublicApi.Type>> modules) {
        Map<String, PublicApi.Type> all = new LinkedHashMap<>();
        for (Map<String, PublicApi.Type> module : modules) {
            all.putAll(module);
        }
        return all;
    }

    /** The methods of {@code type} that 0.12.0 did not have, as reflection sees them. */
    private static List<Method> addedTo(Class<?> type) throws IOException {
        TreeSet<String> added = new TreeSet<>();
        for (String part : PublicApi.addedSince012(ReadmeDocsTest.root())) {
            added.add(PublicApi.written(part));
        }
        List<Method> methods = new ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            if (added.contains(written(method))) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static String written(Method method) {
        List<String> parameters = new ArrayList<>();
        for (Class<?> parameter : method.getParameterTypes()) {
            parameters.add(parameter.getSimpleName().replace("[]", "..."));
        }
        return method.getDeclaringClass().getSimpleName() + "." + method.getName() + "(" + String.join(", ", parameters)
                + ")";
    }

    // OPS-REL-019 AC-9
    @Test
    public void OPS_REL_019_AC9_everyAddedMethodIsADefaultMethod() throws IOException {
        TreeSet<String> found = new TreeSet<>();
        for (Class<?> type : GROWN) {
            for (Method method : addedTo(type)) {
                assertTrue(method.toString(), method.isDefault());
                found.add(written(method));
            }
        }
        assertTrue(found.toString(), found.containsAll(METHODS_OF_013));
    }

    // OPS-REL-019 AC-9: a class that implements only the abstract methods, which 0.12.0 has all, compiles and runs
    @Test
    public void OPS_REL_019_AC9_aClassWithoutTheNewMethodsCompilesAndRuns() throws Exception {
        List<String> files = new ArrayList<>();
        for (Class<?> type : GROWN) {
            File file = tmp.newFile(type.getSimpleName() + "Of012.java");
            Files.write(file.toPath(), double012(type).getBytes(StandardCharsets.UTF_8));
            files.add(file.getPath());
        }
        List<String> arguments = new ArrayList<>(Arrays.asList("-proc:none", "-nowarn", "-classpath",
                System.getProperty("java.class.path"), "-d", tmp.getRoot().getPath()));
        arguments.addAll(files);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(new String[0])));
        try (URLClassLoader loader = new URLClassLoader(new URL[] {tmp.getRoot().toURI().toURL()},
                getClass().getClassLoader())) {
            for (Class<?> type : GROWN) {
                Object made = loader.loadClass(type.getSimpleName() + "Of012").getConstructor().newInstance();
                for (Method method : addedTo(type)) {
                    if (METHODS_OF_013.contains(written(method))) {
                        assertDefault(made, method);
                    }
                }
            }
        }
    }

    private static void assertDefault(Object made, Method method) throws IllegalAccessException {
        Object[] arguments = new Object[method.getParameterCount()];
        for (int i = 0; i < arguments.length; i++) {
            arguments[i] = method.getParameterTypes()[i] == long.class ? 1L : null;
        }
        try {
            Object result = method.invoke(made, arguments);
            assertEquals(method.toString(), "isSecure", method.getName());
            assertEquals(false, result);
        } catch (InvocationTargetException e) {
            assertEquals(method.toString(), UnsupportedOperationException.class, e.getCause().getClass());
        }
    }

    /** A class that implements the abstract methods of {@code type}, each of which 0.12.0 must have had. */
    private static String double012(Class<?> type) throws IOException {
        List<Method> added = addedTo(type);
        StringBuilder source = new StringBuilder("@SuppressWarnings({\"unchecked\", \"rawtypes\"})\npublic class ")
                .append(type.getSimpleName()).append("Of012 implements ").append(type.getName()).append(" {\n");
        for (Method method : type.getMethods()) {
            if (Modifier.isAbstract(method.getModifiers())) {
                assertFalse(method + " is new and abstract", added.contains(method));
                source.append("public ").append(method.getReturnType().getCanonicalName()).append(' ')
                        .append(method.getName()).append('(');
                for (int i = 0; i < method.getParameterCount(); i++) {
                    source.append(i == 0 ? "" : ", ").append(method.getParameterTypes()[i].getCanonicalName())
                            .append(" p").append(i);
                }
                source.append(") { throw new AssertionError(); }\n");
            }
        }
        return source.append("}\n").toString();
    }

    // OPS-REL-019 AC-10: read from the compiled Kotlin tests, which the build runs
    @Test
    public void OPS_REL_019_AC10_aKotlinTestOfItsModuleUsesEveryAddedApi() throws IOException {
        Map<String, Map<String, PublicApi.Type>> modules = PublicApi.modules(ReadmeDocsTest.root());
        Map<String, PublicApi.Type> all = classes(modules.values());
        TreeSet<String> added = PublicApi.addedSince012(ReadmeDocsTest.root());
        for (Class<?> type : new Class<?>[] {ContentSource.class, ProgressListener.class, AdapterInUseException.class}) {
            assertTrue(type.getName(), added.contains(type.getName().replace('.', '/')));
        }
        TreeSet<String> unused = new TreeSet<>();
        for (Map.Entry<String, Map<String, PublicApi.Type>> module : modules.entrySet()) {
            Map<String, PublicApi.Type> tests = PublicApi.read(new File(ReadmeDocsTest.root(),
                    module.getKey() + "/build/classes/kotlin/test"));
            Map<String, PublicApi.Type> known = classes(Arrays.asList(all, tests));
            for (String part : added) {
                String owner = part.indexOf('.') < 0 ? part : part.substring(0, part.indexOf('.'));
                if (module.getValue().containsKey(owner) && !PublicApi.isUsed(part, tests.values(), known)) {
                    unused.add(module.getKey() + ": " + PublicApi.written(part));
                }
            }
        }
        assertEquals("no Kotlin test uses", new TreeSet<String>(), unused);
    }

    /** One requirement of the SRS, by the parts of its block that the checks read. */
    private static final class Requirement {
        final String id;
        final String status;
        final TreeSet<String> criteria = new TreeSet<>();
        /** The cells of each evidence row: id, type, reference, covers, notes. */
        final List<String[]> evidence = new ArrayList<>();

        Requirement(String id, String block) {
            this.id = id;
            Matcher field = Pattern.compile("(?m)^\\| Status \\| (\\w+) \\|$").matcher(block);
            assertTrue(id, field.find());
            status = field.group(1);
            Matcher criterion = Pattern.compile("(?m)^- \\[[ x]] (AC-\\d+): (?!~~)").matcher(block);
            while (criterion.find()) {
                criteria.add(criterion.group(1));
            }
            Matcher row = Pattern.compile("(?m)^\\| (VE-\\d+ \\|.*)\\|$").matcher(block);
            while (row.find()) {
                evidence.add(row.group(1).split(" *(?<!\\\\)\\| *", 5));
            }
        }

        boolean isDone() {
            return status.equals("implemented") || status.equals("verified");
        }

        /** The live criteria that no evidence row covers. */
        TreeSet<String> uncovered() {
            TreeSet<String> left = new TreeSet<>(criteria);
            for (String[] row : evidence) {
                left.removeAll(row[3].trim().equals("all") ? criteria : covers(row));
            }
            return left;
        }

        static TreeSet<String> covers(String[] row) {
            return new TreeSet<>(Arrays.asList(row[3].trim().split("[, ]+")));
        }
    }

    /** The requirements of target 0.13.0 by their ids. */
    private static Map<String, Requirement> requirements() throws IOException {
        Map<String, Requirement> requirements = new TreeMap<>();
        for (File file : new File(ReadmeDocsTest.root(), "docs/spec").listFiles()) {
            if (file.getName().endsWith(".srs.md")) {
                for (String block : ReadmeDocsTest.read("docs/spec/" + file.getName()).split("\n(?=### )")) {
                    Matcher heading = Pattern.compile("^### ([A-Z]+(?:-[A-Z]+)*-\\d+) ").matcher(block);
                    if (heading.find() && block.contains("\n| Target | 0.13.0 |\n")) {
                        requirements.put(heading.group(1), new Requirement(heading.group(1), block));
                    }
                }
            }
        }
        return requirements;
    }

    // OPS-REL-019 AC-11: a requirement counts once it is implemented
    @Test
    public void OPS_REL_019_AC11_everyOtherRequirementHasEvidenceForEachCriterion() throws IOException {
        int done = 0;
        List<String> gaps = new ArrayList<>();
        for (Requirement requirement : requirements().values()) {
            if (requirement.isDone() && !requirement.id.equals("OPS-REL-019")) {
                done++;
                assertFalse(requirement.id, requirement.criteria.isEmpty());
                if (!requirement.uncovered().isEmpty()) {
                    gaps.add(requirement.id + " " + requirement.uncovered());
                }
            }
        }
        assertEquals(Collections.<String>emptyList(), gaps);
        assertTrue(done + " requirements", done >= 40);
    }

    private static final TreeSet<String> RUNS = new TreeSet<>(Arrays.asList("AC-1", "AC-2", "AC-3", "AC-4", "AC-5",
            "AC-6", "AC-7", "AC-8"));

    /** What the evidence of the runs of {@code requirement} lacks. */
    private static List<String> runProblems(Requirement requirement) {
        List<String> problems = new ArrayList<>();
        TreeSet<String> covered = new TreeSet<>();
        TreeSet<String> commits = new TreeSet<>();
        for (String[] row : requirement.evidence) {
            String text = row[2] + " " + row[4];
            Matcher commit = Pattern.compile("\\b[0-9a-f]{40}\\b").matcher(text);
            TreeSet<String> runs = Requirement.covers(row);
            runs.retainAll(RUNS);
            if (runs.isEmpty() || !commit.find()) {
                continue; // a row of a test, not of a run
            }
            commits.add(commit.group());
            covered.addAll(runs);
            boolean tests = runs.contains("AC-1") || runs.contains("AC-3") || runs.contains("AC-4");
            for (String needed : new String[] {"\\./gradlew ", "\\b20\\d\\d-\\d\\d-\\d\\d\\b", "\\bexit(?: status| code)?[ :=]*0\\b",
                tests ? "\\d+ tests" : ""}) {
                if (!Pattern.compile(needed).matcher(text).find()) {
                    problems.add(row[0].trim() + " lacks " + needed);
                }
            }
        }
        if (commits.size() > 1) {
            problems.add("runs at " + commits);
        }
        if (requirement.status.equals("verified") && !covered.equals(RUNS)) {
            problems.add("runs only for " + covered);
        }
        return problems;
    }

    // OPS-REL-019 AC-12: the rows of the runs, once they exist
    @Test
    public void OPS_REL_019_AC12_theEvidenceOfTheRuns() throws IOException {
        Requirement readiness = requirements().get("OPS-REL-019");
        assertNotNull(readiness);
        assertEquals(Collections.<String>emptyList(), runProblems(readiness));
        for (String[] row : readiness.evidence) {
            assertFalse(row[0], SECRET.matcher(String.join(" ", row)).find());
        }
    }

    private static final Pattern SECRET = Pattern.compile(
            "(?i)PRIVATE KEY|(password|passphrase|token|secret|credential)s? *[=:] *\\S|\\bnk_\\w{8}");

    // OPS-REL-019 AC-12: the check itself
    @Test
    public void OPS_REL_019_AC12_theCheckFindsWhatARunLacks() {
        String commit = "0123456789abcdef0123456789abcdef01234567";
        String run = "./gradlew build, 2026-12-29, exit 0, 5400 tests, " + commit;
        assertEquals(Collections.<String>emptyList(), runProblems(readiness("implemented", run)));
        assertEquals(1, runProblems(readiness("verified", run)).size());
        assertEquals(1, runProblems(readiness("implemented", run.replace("exit 0", "exit 1"))).size());
        assertEquals(1, runProblems(readiness("implemented", run.replace("exit 0", "exit status 1") + ", 0 failed")).size());
        assertEquals(Collections.<String>emptyList(),
                runProblems(readiness("implemented", run.replace("exit 0", "exit status 0") + ", 0 failed")));
        assertEquals(1, runProblems(readiness("implemented", run.replace("2026-12-29", ""))).size());
        assertEquals(1, runProblems(readiness("implemented", run.replace("5400 tests", ""))).size());
        assertEquals(1, runProblems(readiness("implemented", run, run.replace("0123", "3210"))).size());
        assertTrue(SECRET.matcher("password=x").find());
        assertFalse(SECRET.matcher(run).find());
    }

    private static Requirement readiness(String status, String... notes) {
        StringBuilder block = new StringBuilder("| Status | " + status + " |\n- [ ] AC-1: a\n");
        for (int i = 0; i < notes.length; i++) {
            block.append("| VE-").append(i + 1).append(" | test | build | AC-1 | ").append(notes[i]).append(" |\n");
        }
        return new Requirement("OPS-REL-019", block.toString());
    }

    // OPS-REL-019 AC-6: what the SBOM of the module is made from
    @Test
    public void OPS_REL_019_AC6_theTinyHttpdModuleShipsCoreAndWebSocket() throws IOException {
        List<String> shipped = new ArrayList<>();
        for (String line : ReleaseMain.graphLines(new File(System.getProperty("naruserve.depReport")))) {
            if (line.startsWith(":NaruServe-tinyhttpd|runtimeClasspath|com.snoworca:tinyhttpd-")) {
                shipped.add(line.split(":")[2]);
            }
        }
        Collections.sort(shipped);
        assertEquals(Arrays.asList("tinyhttpd-core", "tinyhttpd-websocket"), shipped);
    }

    // OPS-REL-019 AC-7: ThirdPartyLicensesTest compares the rows with the dependencies of the modules
    @Test
    public void OPS_REL_019_AC7_noShippedDependencyHasAGplOrUnknownLicense() throws IOException {
        String file = ReadmeDocsTest.read("THIRD-PARTY-LICENSES.md");
        int rows = 0;
        for (String line : file.substring(0, file.indexOf(ThirdPartyLicenses.PROVIDED_HEADING)).split("\n")) {
            if (line.matches("\\| [\\w.-]+:.*")) {
                String[] cells = line.split(" *\\| *");
                assertTrue(line, LicenseCheck.verdict(Collections.singletonList(
                        new LicenseCheck.License(cells[2], cells[3]))).pass);
                rows++;
            }
        }
        assertTrue(rows + " rows", rows >= 7);
    }
}
