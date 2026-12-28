package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.common.ExampleCodeTokens;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Every ```java block of docs/api compiles against NaruServe-api, or sits on {@link #SKIPS} with a reason. */
// @req OPS-HTTP-004
// @req OPS-APP-002
// @req OPS-JSON-001
// @req OPS-COOKIE-001
// @req OPS-MULTIPART-001
// @req OPS-STATIC-001
// @req OPS-WS-001
// @req OPS-SVL-001
// @req OPS-REL-008 AC-1 AC-2 AC-3
public final class DocsExamplesCompileTest {

    /** One skipped block: its file, a selector ({@code #n} ordinal or the block's first line) and one reason. */
    static final class Skip {
        final String file;
        final String block;
        final String reason;

        Skip(String file, String block, String reason) {
            this.file = file;
            this.block = block;
            this.reason = reason;
        }

        boolean matches(int ordinal, String body) {
            return block.startsWith("#") ? block.equals("#" + ordinal) : block.equals(firstLine(body));
        }

        @Override
        public String toString() {
            return file + " " + block + " (" + reason + ")";
        }
    }

    private static Skip skip(String file, String block, String reason) {
        return new Skip(file, block, reason);
    }

    // @req OPS-HTTP-004
    // @req OPS-APP-002
    static final List<Skip> SKIPS = Collections.unmodifiableList(Arrays.asList(
            skip("app.md", "#10", "app-defined type `Database` and `UserService`"),
            skip("express-migration.md", "// Express: let count = 0; 은 안전하지만 Java에서는 아닙니다.",
                    "absent type `AtomicLong` (java.util.concurrent.atomic is not among the fixed imports)"),
            skip("express-migration.md", "User user = req.body(User.class);                         // 객체",
                    "app-defined type `User`"),
            skip("express-migration.md", "app.onStart(ctx -> ctx.register(UserService.class, new UserService()));",
                    "app-defined type `UserService`"),
            skip("express-migration.md", "RestApp app = RestApp.create();", "app-defined type `TodoService` and `Todo`"),
            skip("json.md", "User user = req.body(User.class);                          // request to object",
                    "app-defined type `User`"),
            skip("json.md", "public class User {", "absent type `SerializedName` (Gson)"),
            skip("json.md", "Gson gson = new GsonBuilder()", "absent type `Gson`"),
            skip("json.md", "public interface JsonCodec {",
                    "illustrative copy of `JsonCodec` (its `Type` is java.lang.reflect.Type, not imported)"),
            skip("lifecycle.md", "RestApp app = RestApp.create();", "app-defined type `Database` and `UserService`"),
            skip("lifecycle.md", "public interface ServiceRegistry {",
                    "illustrative copy of `ServiceRegistry` and `ApplicationContext` (two public types in one unit)"),
            skip("lifecycle.md", "JdbcUserService impl = new JdbcUserService(db);", "app-defined type `JdbcUserService`"),
            skip("lifecycle.md", "ctx.registerExternal(ConnectionPool.class, sharedPool);   // Not closed on shutdown",
                    "app-defined type `ConnectionPool`"),
            skip("lifecycle.md", "public class ServerService extends Service {", "absent type `android.app.Service`"),
            skip("logging.md", "RotatingFileLogger logger = RotatingFileLogger.builder()",
                    "absent type `RotatingFileLogger` (NaruServe-filelog, not on the root test classpath)"),
            skip("middleware.md", "#1", "illustrative copy of `Middleware` and `Next` (two public types in one unit)"),
            skip("middleware.md", "#3",
                    "app-defined type `User` (the block also calls the app's `auth.isAuthorized` and `admin`)"),
            skip("middleware.md", "app.get(\"/users/:id\", (req, res) -> {",
                    "app-defined type `User` and `NotFoundException` (the block calls the app's `users.find`)"),
            skip("request.md", "// GET /users/42/posts?page=2&tag=a&tag=b",
                    "app-defined variable `postService` (the block calls the app's `postService.find`)"),
            skip("request.md", "User user = req.body(User.class);", "app-defined type `User`"),
            skip("request.md", "User user = req.body(User.class);   // 한 번 읽고",
                    "app-defined type `User` (the block also calls the app's `service`)"),
            skip("request.md", "app.use((req, res, next) -> {",
                    "app-defined type `User` and app-defined variable `sessions`"),
            skip("request.md", "app.get(\"/users\", (req, res) -> {", "app-defined type `UserService`"),
            skip("response.md", "res.status(201).header(\"X-Request-ID\", id).json(created);",
                    "app-defined variables `id` and `created` (the block sends the app's `created` value)"),
            skip("response.md", "res.json(user);                                        // POJO",
                    "app-defined variables `user`, `user1` and `user2` (the block sends the app's values)"),
            skip("response.md", "import android.content.ContentResolver;",
                    "absent type `Uri` (application code that uses android.* types)"),
            skip("routing.md", "app.route(Method.get().post().delete(), \"/users/:id\", (req, res) -> {",
                    "app-defined methods `find`, `create` and `remove` (the block calls them on the app)"),
            skip("servlet.md", "// Same application configuration as with the embedded engine",
                    "app-defined type `UserService` (the block is a method declaration, not statements)"),
            skip("sse.md", "app.get(\"/api/progress\", (req, res) -> {", "app-defined type `ProgressService`"),
            skip("sse.md", "client.send(SseEvent.event(\"progress\")", "app-defined variable `client`"),
            skip("sse.md", "#6", "app-defined type `Event` and app-defined variable `eventStore`"),
            skip("websocket.md", "app.ws(\"/chat\", (req, ws) -> {", "app-defined type `ChatService` and `ChatMessage`"),
            skip("websocket.md", "app.use(\"/ws\", (req, res, next) -> {",
                    "app-defined type `Auth` (the block calls `auth.isAuthorized(req)`)")));

    private static final Pattern REASON =
            Pattern.compile("(later-wave method|illustrative copy of|absent type|app-defined type"
                    + "|app-defined variables?|app-defined methods) `[^`]+`.*");
    private static final Pattern TYPE_DECL = Pattern.compile(
            "^(@\\w+(\\([^)]*\\))?\\s+)*((public|protected|private|abstract|final|static|sealed)\\s+)*"
                    + "(class|interface|enum|@interface)\\s+(\\w+).*");
    private static final Pattern ONLY_ANNOTATION = Pattern.compile("^@\\w+(\\([^)]*\\))?$");
    private static final Pattern JS_LINE = Pattern.compile(
            ".*=>.*|^\\s*(const|let|var|function)\\s.*|(.*[^.\\w])?require\\(.*|.*'[^'\\\\]{2,}'.*");

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static Map<String, List<String>> docs;
    private static Map<String, Integer> compiledPerFile;
    private static List<String> docsDiagnostics;
    private static List<String> skippedThatCompile;

    private static File docsDir() {
        String root = System.getProperty("naruserve.rootDir");
        assertNotNull("naruserve.rootDir system property", root);
        return new File(root, "docs/api");
    }

    private static String read(File f) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[8192];
            for (int n = in.read(buf); n > 0; n = in.read(buf)) {
                out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String firstLine(String block) {
        for (String l : block.split("\n")) {
            if (!l.trim().isEmpty()) {
                return l;
            }
        }
        return "";
    }

    /** Every fenced block opened by a {@code java} info string, in file order. */
    // @req OPS-HTTP-004
    static List<String> extractJavaBlocks(File md) throws IOException {
        return ReadmeDocsTest.blocks(read(md), "java");
    }

    /** True when the first line that is not blank, an import, a comment or a lone annotation declares a type. */
    // @req OPS-HTTP-004
    static boolean isTopLevelType(String block) {
        for (String raw : block.split("\n")) {
            String l = raw.trim();
            if (l.isEmpty() || l.startsWith("import ") || l.startsWith("//") || l.startsWith("/*")
                    || l.startsWith("*") || ONLY_ANNOTATION.matcher(l).matches()) {
                continue;
            }
            return TYPE_DECL.matcher(l).matches();
        }
        return false;
    }

    private static final String IMPORTS = "import com.snoworca.naruserve.*;\n"
            + "import com.snoworca.naruserve.routing.*;\n"
            + "import com.snoworca.naruserve.spi.*;\n"
            + "import java.util.*;\n"
            + "import java.util.concurrent.*;\n"
            + "import java.io.*;\n"
            // the auth guide (auth.md): its types are in the utils.auth packages (CON-AUTH-001)
            + "import com.snoworca.naruserve.utils.auth.*;\n"
            + "import com.snoworca.naruserve.utils.auth.user.*;\n"
            + "import com.snoworca.naruserve.utils.auth.group.*;\n"
            + "import com.snoworca.naruserve.utils.auth.rbac.*;\n"
            + "import com.snoworca.naruserve.utils.auth.spi.*;\n"
            + "import com.snoworca.naruserve.utils.auth.jwt.*;\n"
            + "import com.snoworca.naruserve.utils.auth.password.*;\n"
            + "import com.snoworca.naruserve.utils.auth.audit.*;\n"
            + "import com.snoworca.naruserve.utils.auth.apikey.*;\n"
            + "import com.snoworca.naruserve.utils.*;\n";

    /** A block that is not a type, placed in {@code DocExample<ordinal>.example()} with the docs' stub names. */
    // @req OPS-HTTP-004
    static String wrap(String block, int ordinal) {
        // a fragment may open with the imports a reader needs (OPS-AUTH-011 AC-9); they go above the class, unchanged
        StringBuilder imports = new StringBuilder();
        String[] lines = block.split("\n", -1);
        int body = 0;
        while (body < lines.length && (lines[body].trim().startsWith("import ") || lines[body].trim().isEmpty())) {
            if (!lines[body].trim().isEmpty()) {
                imports.append(lines[body].trim()).append('\n');
            }
            body++;
        }
        if (imports.length() > 0) {
            block = String.join("\n", java.util.Arrays.asList(lines).subList(body, lines.length));
        }
        return "package docexample.u" + ordinal + ";\n"
                + IMPORTS
                + imports
                + "@SuppressWarnings(\"unused\")\n"
                + "class DocExample" + ordinal + " {\n"
                + "    RestApp app;\n"
                + "    Request req;\n"
                + "    Response res;\n"
                + "    RouteHandler getUser, getMe, updateUser, deleteUser, list, h, h1, h2;\n"
                + "    String id, token;\n"
                + "    Object user;\n"
                + "    ApplicationContext ctx;\n"
                + "    Middleware auth;\n"
                + "    Middleware checkAuth;\n"
                + "    HttpAdapter myAdapter;\n"
                + "    JsonCodec myCodec;\n"
                + "    void example() throws Exception {\n"
                + block
                + "    }\n"
                + "}\n";
    }

    /** A top-level type block as its own compilation unit in its own package. */
    private static String unit(String block, int ordinal) {
        return "package docexample.u" + ordinal + ";\n" + IMPORTS + block;
    }

    private static String unitFileName(String source) {
        for (String l : source.split("\n")) {
            Matcher m = TYPE_DECL.matcher(l.trim());
            if (m.matches()) {
                return m.group(6) + ".java";
            }
        }
        throw new IllegalArgumentException("no type declaration in\n" + source);
    }

    /**
     * Compiles the units in process with Java 8 language/platform rules against the test JVM's
     * {@code java.class.path}; returns one entry per error, prefixed by the unit's label. Fails with no compiler.
     */
    // @req OPS-HTTP-004
    static List<String> compile(Map<String, String> units) throws IOException {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull("no system Java compiler; run the tests on a JDK", javac);
        File dir = java.nio.file.Files.createTempDirectory("docexamples").toFile();
        try {
            File src = new File(dir, "src");
            File out = new File(dir, "classes");
            assertTrue(out.mkdirs());
            Map<String, String> labelByPath = new LinkedHashMap<>();
            List<File> files = new ArrayList<>();
            int i = 0;
            for (Map.Entry<String, String> e : units.entrySet()) {
                File pkg = new File(src, "s" + (i++));
                assertTrue(pkg.mkdirs());
                File f = new File(pkg, unitFileName(e.getValue()));
                try (OutputStream o = new FileOutputStream(f)) {
                    o.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                }
                files.add(f);
                labelByPath.put(f.getAbsolutePath(), e.getKey());
            }
            DiagnosticCollector<JavaFileObject> diags = new DiagnosticCollector<>();
            List<String> errors = new ArrayList<>();
            try (StandardJavaFileManager fm = javac.getStandardFileManager(diags, Locale.ROOT, StandardCharsets.UTF_8)) {
                List<String> options = new ArrayList<>(languageOptions(javac));
                options.addAll(Arrays.asList("-proc:none", "-encoding", "UTF-8",
                        "-classpath", System.getProperty("java.class.path"), "-d", out.getAbsolutePath()));
                Boolean ok = javac.getTask(null, fm, diags, options, null, fm.getJavaFileObjectsFromFiles(files)).call();
                for (Diagnostic<? extends JavaFileObject> d : diags.getDiagnostics()) {
                    if (d.getKind() != Diagnostic.Kind.ERROR) {
                        continue;
                    }
                    String label = d.getSource() == null ? "(no source)"
                            : labelByPath.get(new File(d.getSource().toUri()).getAbsolutePath());
                    errors.add(label + " line " + d.getLineNumber() + ": " + d.getMessage(Locale.ROOT));
                }
                if (!ok && errors.isEmpty()) {
                    errors.add("javac failed without an error diagnostic");
                }
            }
            return errors;
        } finally {
            delete(dir);
        }
    }

    // @req OPS-HTTP-004 AC-3
    static List<String> languageOptions(JavaCompiler compiler) {
        if (compiler.isSupportedOption("--release") >= 0) {
            return Arrays.asList("--release", "8");
        }
        if (!"1.8".equals(System.getProperty("java.specification.version"))) {
            throw new IllegalStateException("Java 8 compilation requires --release support or a Java 8 JDK");
        }
        return Arrays.asList("-source", "8", "-target", "8");
    }

    private static void delete(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                delete(k);
            }
        }
        f.delete();
    }

    private static synchronized Map<String, List<String>> docs() throws IOException {
        if (docs == null) {
            Map<String, List<String>> m = new TreeMap<>();
            for (String prefix : new String[] {"", "en/"}) {
                File[] mds = new File(docsDir(), prefix).listFiles((d, n) -> n.endsWith(".md"));
                assertNotNull("guide directory " + prefix, mds);
                for (File md : mds) m.put(prefix + md.getName(), extractJavaBlocks(md));
            }
            docs = m;
        }
        return docs;
    }

    private static Skip skipFor(String file, int ordinal, String body) {
        if (file.startsWith("en/")) {
            String paired = file.substring(3);
            try {
                List<String> blocks = docs().get(paired);
                if (blocks == null || ordinal < 1 || ordinal > blocks.size()) return null;
                String original = blocks.get(ordinal - 1);
                if (!ExampleCodeTokens.javaTokens(original).equals(ExampleCodeTokens.javaTokens(body))) return null;
                return skipFor(paired, ordinal, original);
            } catch (IOException e) { throw new IllegalStateException("cannot read paired guide " + paired, e); }
        }
        for (Skip s : SKIPS) {
            if (s.file.equals(file) && s.matches(ordinal, body)) {
                return s;
            }
        }
        return null;
    }

    /** Entries that match no block of their file, or a first-line selector matching more than one block. */
    static List<String> staleSkips(List<Skip> skips, Map<String, List<String>> blocksByFile) {
        List<String> stale = new ArrayList<>();
        for (Skip s : skips) {
            List<String> blocks = blocksByFile.get(s.file);
            int hits = 0;
            if (blocks != null) {
                for (int i = 0; i < blocks.size(); i++) {
                    if (s.matches(i + 1, blocks.get(i))) {
                        hits++;
                    }
                }
            }
            if (hits == 0) {
                stale.add("stale skip, matches no block: " + s);
            } else if (hits > 1) {
                stale.add("ambiguous skip, use an ordinal: " + s);
            }
        }
        return stale;
    }

    /** Compiles every non-skipped docs block once; per-file compiled counts are kept for SDS-AC-11. */
    private static synchronized List<String> docsDiagnostics() throws IOException {
        if (docsDiagnostics == null) {
            Map<String, String> units = new LinkedHashMap<>();
            Map<String, String> skipped = new LinkedHashMap<>();
            Map<String, Integer> counts = new TreeMap<>();
            int unitNo = 0;
            for (Map.Entry<String, List<String>> e : docs().entrySet()) {
                List<String> blocks = e.getValue();
                for (int i = 0; i < blocks.size(); i++) {
                    String body = blocks.get(i);
                    unitNo++;
                    String label = e.getKey() + " #" + (i + 1) + " (" + firstLine(body).trim() + ")";
                    String source = isTopLevelType(body) ? unit(body, unitNo) : wrap(body, unitNo);
                    Skip skip = skipFor(e.getKey(), i + 1, body);
                    if (skip != null) {
                        skipped.put(label + " skip entry " + skip, source);
                        continue;
                    }
                    units.put(label, source);
                    Integer c = counts.get(e.getKey());
                    counts.put(e.getKey(), c == null ? 1 : c + 1);
                }
            }
            docsDiagnostics = compile(units);
            compiledPerFile = counts;
            // A skip whose block now compiles has an untrue reason (the later-wave method arrived). One javac run
            // per block: javac stops attributing every file once an earlier phase reports an error in any file.
            List<String> clean = new ArrayList<>();
            for (Map.Entry<String, String> e : skipped.entrySet()) {
                if (compile(Collections.singletonMap(e.getKey(), e.getValue())).isEmpty()) {
                    clean.add(e.getKey());
                }
            }
            skippedThatCompile = clean;
        }
        return docsDiagnostics;
    }

    private File md(String content) throws IOException {
        File f = tmp.newFile("sample.md");
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    // OPS-REL-008 AC-3; OPS-DX-003 AC-3; OPS-DX-007 AC-5: no guide/fence may disappear from compiler accounting.
    @Test
    public void OPS_REL_008_AC3_bothLanguageJavaCorporaAreDiscoveredAndCompiled() throws IOException {
        Map<String, List<String>> expected = new TreeMap<>();
        for (String prefix : new String[] {"", "en/"}) {
            File[] files = new File(docsDir(), prefix).listFiles((dir, name) -> name.endsWith(".md"));
            assertNotNull("guide directory " + prefix, files);
            for (File file : files) expected.put(prefix + file.getName(), extractJavaBlocks(file));
        }
        assertTrue("English guides are present", expected.keySet().stream().anyMatch(name -> name.startsWith("en/")));
        assertEquals("every actual guide is compiler input", expected, docs());
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        for (Map.Entry<String, List<String>> entry : expected.entrySet()) {
            String paired = entry.getKey().startsWith("en/") ? entry.getKey().substring(3) : "en/" + entry.getKey();
            assertNotNull("paired guide " + paired, expected.get(paired));
            assertEquals("paired Java fence count " + entry.getKey(), entry.getValue().size(), expected.get(paired).size());
            for (int i = 0; i < entry.getValue().size(); i++) {
                assertEquals("paired Java executable code " + entry.getKey() + "#" + (i + 1),
                        ExampleCodeTokens.javaTokens(entry.getValue().get(i)),
                        ExampleCodeTokens.javaTokens(expected.get(paired).get(i)));
            }
            int skipped = 0;
            for (int i = 0; i < entry.getValue().size(); i++) {
                if (skipFor(entry.getKey(), i + 1, entry.getValue().get(i)) != null) skipped++;
            }
            assertEquals("all fences compile or have a named existing reason: " + entry.getKey(),
                    entry.getValue().size() - skipped, compiledPerFile.getOrDefault(entry.getKey(), 0).intValue());
        }
    }

    // OPS-ENGINE-003 AC-3: every block on TlsConfig is compiled, none is skipped
    @Test
    public void OPS_ENGINE_003_AC3_theTlsBlocksCompileWithoutASkipEntry() throws Exception {
        Class.forName("com.snoworca.tinyhttpd.TlsConfig");
        List<String> compiled = new ArrayList<>();
        for (Map.Entry<String, List<String>> page : docs().entrySet()) {
            for (int i = 0; i < page.getValue().size(); i++) {
                String block = page.getValue().get(i);
                if (block.contains("TlsConfig.builder()")) {
                    assertNull(page.getKey() + "#" + (i + 1), skipFor(page.getKey(), i + 1, block));
                    compiled.add(page.getKey());
                }
            }
        }
        assertTrue(compiled.toString(), compiled.containsAll(Arrays.asList("app.md", "en/app.md")));
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
    }

    // OPS-REL-008 AC-3: English inherits a named Korean skip only for the same ordinal
    // and executable code; translated comments are fine, changed literal/type/code is not.
    @Test
    public void OPS_REL_008_AC3_englishNamedSkipRequiresMatchingExecutablePair() throws IOException {
        List<String> korean = docs().get("json.md");
        int ordinal = 0;
        for (int i = 0; i < korean.size(); i++) {
            if (korean.get(i).startsWith("User user = req.body(User.class);")) { ordinal = i + 1; break; }
        }
        assertTrue("existing User example found", ordinal > 0);
        String original = korean.get(ordinal - 1);
        Skip existing = skipFor("json.md", ordinal, original);
        assertNotNull(existing);
        String translatedComment = original.replace("request to object", "translated fixture comment");
        assertFalse("fixture actually changes a comment", original.equals(translatedComment));
        Skip inherited = skipFor("en/json.md", ordinal, translatedComment);
        assertNotNull("same code reuses its existing named reason", inherited);
        assertEquals(existing.reason, inherited.reason);
        assertNull("changed executable code cannot inherit a skip",
                skipFor("en/json.md", ordinal, translatedComment.replace("User.class", "String.class")));
        assertNull("unpaired ordinal cannot inherit a skip", skipFor("en/json.md", Integer.MAX_VALUE, original));
        assertNull("different file cannot inherit a skip", skipFor("en/cookie.md", ordinal, original));
    }

    // OPS-REL-008 AC-3: prove the compiler catches an English-labelled API typo and
    // accepts representative current APIs under Java8, rather than testing documentation keywords.
    @Test
    public void OPS_REL_008_AC3_englishCompilerLabelsRejectBrokenCurrentApiCalls() throws IOException {
        assertFalse("operator token boundaries", ExampleCodeTokens.javaTokens("a+ ++b")
                .equals(ExampleCodeTokens.javaTokens("a++ +b")));
        assertFalse("literal whitespace", ExampleCodeTokens.javaTokens("String x = \"a  b\";")
                .equals(ExampleCodeTokens.javaTokens("String x = \"a b\";")));
        String quoted = "String x = \"http://host/a /* literal */ // text\"; char c = ' ';";
        assertEquals(ExampleCodeTokens.javaTokens(quoted),
                ExampleCodeTokens.javaTokens("// translated comment\n" + quoted + " /* outside */"));
        String sample = "com.snoworca.naruserve.Router child = com.snoworca.naruserve.Router.create(true);\n"
                + "child.param(\"id\", (request, response, next, values, name) -> next.run());\n"
                + "child.route(\"/users/:id{/:tab}\").get((request, response, next) -> {\n"
                + "  java.util.List<String> values = request.paramValues(\"id\");\n"
                + "  response.send(request.originalUrl() + request.baseUrl());\n});\n"
                + "app.use(\"/api\", child);\n"
                + "app.getAsync(\"/later\", (request, response, next) -> {\n"
                + "  Deferred pending = Deferred.pending(); response.send(\"accepted\");\n"
                + "  pending.onSettled(() -> {}); return pending;\n});\n"
                + "app.use((error, request, response, next) -> next.error(error));\n"
                + "app.method(\"COPY\", \"/copy\", (request, response, next) -> next.route());\n";
        String label = "en/routing.md current-api fixture";
        assertEquals(Collections.emptyList(), compile(Collections.singletonMap(label, wrap(sample, 9001))));
        List<String> errors = compile(Collections.singletonMap(label,
                wrap(sample.replace("request.originalUrl()", "request.notAnApi()"), 9002)));
        assertFalse("bad English API call must be compiled", errors.isEmpty());
        assertTrue(errors.toString(), errors.stream().allMatch(error -> error.startsWith(label)));
    }

    // SDS-AC-11; OPS-HTTP-004 AC-2
    @Test
    public void sdsAc11_OPS_HTTP_004_AC2_everyJavaFenceOfEveryDocIsExtracted() throws IOException {
        File f = md("# t\n```java\nint a = 1;\n```\n\n```kotlin\nval b = 2\n```\n```java\nint c = 3;\nint d = 4;\n```\n");
        assertEquals(Arrays.asList("int a = 1;\n", "int c = 3;\nint d = 4;\n"), extractJavaBlocks(f));
        Map<String, List<String>> all = docs();
        assertFalse(all.isEmpty());
        for (Map.Entry<String, List<String>> e : all.entrySet()) {
            int fences = 0;
            for (String l : read(new File(docsDir(), e.getKey())).split("\n")) {
                if (l.trim().equals("```java")) {
                    fences++;
                }
            }
            assertEquals(e.getKey(), fences, e.getValue().size());
        }
    }

    // SDS-AC-11; OPS-HTTP-004 AC-3
    @Test
    public void sdsAc11_OPS_HTTP_004_AC3_nonTypeBlocksAreWrappedInTheTemplate() {
        String w = wrap("res.status(204).end();\n", 3);
        for (String part : new String[] {"import com.snoworca.naruserve.*;", "import com.snoworca.naruserve.routing.*;",
                "import com.snoworca.naruserve.spi.*;", "import java.util.*;", "import java.util.concurrent.*;",
                "import java.io.*;", "class DocExample3 {", "ApplicationContext ctx;", "Middleware auth;",
                "HttpAdapter myAdapter;", "JsonCodec myCodec;", "String id,", "Object user;", "RestApp app;", "Request req;",
                "Response res;", "RouteHandler getUser,", "void example() throws Exception {",
                "res.status(204).end();"}) {
            assertTrue(part, w.contains(part));
        }
        assertTrue(isTopLevelType("@FunctionalInterface\npublic interface RouteHandler {\n}\n"));
        assertTrue(isTopLevelType("import java.io.*;\n// c\npublic enum Method { GET }\n"));
        assertTrue(isTopLevelType("public @interface A {}\n"));
        assertTrue(isTopLevelType("class X {}\n"));
        assertFalse(isTopLevelType("res.status(204).end();\n"));
        assertFalse(isTopLevelType("static void configure(RestApp app) {\n}\n"));
        assertFalse(isTopLevelType("MethodSet set = Method.get();\n"));
    }

    // SDS-AC-11; OPS-HTTP-004 AC-5
    @Test
    public void sdsAc11_OPS_HTTP_004_AC5_noJavaScriptInJavaFences() throws IOException {
        List<String> js = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : docs().entrySet()) {
            List<String> blocks = e.getValue();
            for (int i = 0; i < blocks.size(); i++) {
                for (String l : blocks.get(i).split("\n")) {
                    if (!l.trim().startsWith("//") && JS_LINE.matcher(l).matches()) {
                        js.add(e.getKey() + " #" + (i + 1) + ": " + l);
                        break;
                    }
                }
            }
        }
        assertTrue("relabel these fences ```js: " + js, js.isEmpty());
        // JavaScript's bare require(...) is still caught; the Java guard call auth.require(...) is not (IR-AUTH-004)
        assertTrue(JS_LINE.matcher("const jwt = require(\"express-jwt\");").matches());
        assertTrue(JS_LINE.matcher("require(\"x\")").matches());
        assertFalse(JS_LINE.matcher("app.post(\"/p\", auth.require(\"posts:write\"), h);").matches());
    }

    // SDS-AC-11; OPS-HTTP-004 AC-3
    @Test
    @SuppressWarnings("unchecked")
    public void OPS_HTTP_004_AC3_languageFlagsAreSupportedByTheActualRuntimeCompiler() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull("a JDK compiler is required", compiler);
        java.lang.reflect.Method selection = DocsExamplesCompileTest.class.getDeclaredMethod(
                "languageOptions", JavaCompiler.class);
        List<String> flags = (List<String>) selection.invoke(null, compiler);
        if (compiler.isSupportedOption("--release") >= 0) {
            assertEquals(Arrays.asList("--release", "8"), flags);
        } else {
            assertEquals("fallback is only valid against a real Java 8 platform", "1.8",
                    System.getProperty("java.specification.version"));
            assertEquals(Arrays.asList("-source", "8", "-target", "8"), flags);
        }
        for (int i = 0; i < flags.size(); i += 2) {
            assertEquals(flags.get(i), 1, compiler.isSupportedOption(flags.get(i)));
        }
    }

    // SDS-AC-11; OPS-HTTP-004 AC-3
    @Test
    public void sdsAc11_OPS_HTTP_004_AC3_compilerRunsInProcessAndReportsErrors() throws IOException {
        Map<String, String> units = new LinkedHashMap<>();
        units.put("good", wrap("app.get(\"/x\", (req, res) -> res.send(\"x\"));\n", 1));
        assertEquals(Collections.emptyList(), compile(units));
        units.put("bad", wrap("res.noSuchMethod();\n", 2));
        List<String> errors = compile(units);
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.get(0), errors.get(0).startsWith("bad line "));
        // --release 8 rejects a Java 10 local `var`.
        units.remove("bad");
        units.put("java10", wrap("var x = 1;\n", 3));
        assertFalse(compile(units).isEmpty());
    }

    // SDS-AC-11; OPS-HTTP-004 AC-3; CON-HTTP-009 AC-1
    @Test
    public void sdsAc11_OPS_HTTP_004_AC3_everyNonSkippedDocsBlockCompiles() throws IOException { // OPS-DX-002 AC-4
        List<String> errors = docsDiagnostics();
        assertTrue("docs/api java blocks do not compile:\n" + String.join("\n", errors), errors.isEmpty());
    }

    // SDS-AC-12; OPS-HTTP-004 AC-4; CON-HTTP-009 AC-1
    @Test
    public void sdsAc12_OPS_HTTP_004_AC4_everySkipNamesFileBlockAndReason() {
        for (Skip s : SKIPS) {
            assertTrue("file " + s, new File(docsDir(), s.file).isFile());
            assertFalse("block selector " + s, s.block.trim().isEmpty());
            if (s.block.startsWith("#")) {
                assertTrue("ordinal " + s, s.block.matches("#[1-9][0-9]*"));
            }
            assertTrue("reason " + s, REASON.matcher(s.reason).matches());
        }
    }

    // SDS-AC-14; OPS-APP-002 AC-2
    @Test
    public void sdsAc14_OPS_APP_002_AC2_everySkippedBlockStillFailsToCompile() throws IOException {
        docsDiagnostics();
        assertTrue("these skipped blocks compile now; drop their skip entries: " + skippedThatCompile,
                skippedThatCompile.isEmpty());
    }

    // SDS-AC-12; OPS-HTTP-004 AC-6
    @Test
    public void sdsAc12_OPS_HTTP_004_AC6_noStaleSkip() throws IOException {
        Map<String, List<String>> fake = new TreeMap<>();
        fake.put("a.md", Arrays.asList("x();\n", "y();\n", "x();\n"));
        List<String> stale = staleSkips(Arrays.asList(skip("a.md", "#4", "absent type `X`"),
                skip("a.md", "z();", "absent type `X`"), skip("a.md", "x();", "absent type `X`"),
                skip("b.md", "#1", "absent type `X`"), skip("a.md", "#2", "absent type `X`")), fake);
        assertEquals(stale.toString(), 4, stale.size());
        assertTrue(stale.get(2), stale.get(2).startsWith("ambiguous"));
        assertEquals(Collections.emptyList(), staleSkips(SKIPS, docs()));
    }

    // SDS-AC-11; OPS-HTTP-004 AC-7
    @Test
    public void sdsAc11_OPS_HTTP_004_AC7_responseAndRoutingBlocksAreCompiled() throws IOException {
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        for (String f : new String[] {"response.md", "routing.md"}) {
            Integer n = compiledPerFile.get(f);
            assertTrue(f + " compiled blocks: " + n, n != null && n > 0);
        }
    }

    /** Wave 4 members: they exist now, so no skip may name one as a missing method or type. */
    private static final String[] WAVE_4_MEMBERS = {"`RestApp.builder()`", "`RestApp.create()`", "`RestApp.listen",
        "`RestApp.shutdown", "`RestApp.use", "`RestApp.onStart", "`RestApp.onStop", "`RestApp.onError",
        "`RestApp.logger", "`RestApp.accessLog", "`Request.service", "`Request.application", "`Middleware`",
        "`Logger`", "`ApplicationContext`", "`ServiceRegistry`", "`JsonCodec`", "`HttpAdapter`"};

    // SDS-AC-13; OPS-APP-002 AC-1
    @Test
    public void sdsAc13_OPS_APP_002_AC1_noSkipNamesAWave4Member() {
        for (Skip s : SKIPS) {
            if (s.reason.startsWith("illustrative copy of")) {
                continue; // a copied declaration of a wave 4 type is a true reason; only "missing" claims are stale
            }
            for (String m : WAVE_4_MEMBERS) {
                assertFalse("wave 4 member as reason: " + s, s.reason.contains(m));
            }
        }
    }

    /** Wave 5 members: they exist now, so no skip may name one as a missing method or type. */
    private static final String[] WAVE_5_MEMBERS = {"`Response.json", "`Request.body", "`TypeRef", "`RestApp.jsonCodec",
        "`RestApp.jsonLimit", "`RestApp.server", "`RestApp.trustProxy", "`ServerOptions", "`Cookie", "`SameSite",
        "`Request.cookie", "`Request.getCookies", "`Response.addCookie"};

    // SDS-AC-4; OPS-JSON-001 AC-5; OPS-APP-002 AC-2
    @Test
    public void sdsAc4_OPS_JSON_001_AC5_noSkipNamesAWave5Member() {
        for (Skip s : SKIPS) {
            if (s.reason.startsWith("illustrative copy of")) {
                continue; // a copied declaration is a true reason; only "missing" claims are stale
            }
            for (String m : WAVE_5_MEMBERS) {
                assertFalse("wave 5 member as reason: " + s, s.reason.contains(m));
            }
        }
    }

    /** Wave 6 members: they exist now, so no skip may name one as a later-wave method. */
    static final List<String> WAVE_SIX_MEMBERS = Collections.unmodifiableList(Arrays.asList("staticFiles", "multipart",
            "form", "file", "files", "parts", "cache", "download", "mimeTypes", "defaultCache", "formLimit"));

    private static final Pattern LATER_WAVE_NAMES = Pattern.compile("later-wave methods? `([^`]+)`((?: and `[^`]+`)*)");

    /** Skips whose reason names a wave 6 member (last dotted segment, argument list dropped) as a later-wave method. */
    static List<String> waveSixMemberReasons(List<Skip> skips) {
        return memberReasons(skips, LATER_WAVE_NAMES, WAVE_SIX_MEMBERS);
    }

    /** Skips whose reason names one of {@code members} in a backticked name of a {@code form} match. */
    private static List<String> memberReasons(List<Skip> skips, Pattern form, List<String> members) {
        List<String> out = new ArrayList<>();
        for (Skip s : skips) {
            Matcher m = form.matcher(s.reason);
            while (m.find()) {
                Matcher names = Pattern.compile("`([^`]+)`").matcher(m.group(0));
                while (names.find()) {
                    String name = names.group(1);
                    int paren = name.indexOf('(');
                    name = paren < 0 ? name : name.substring(0, paren);
                    name = name.substring(name.lastIndexOf('.') + 1);
                    if (members.contains(name)) {
                        out.add(s + ": `" + name + "`");
                    }
                }
            }
        }
        return out;
    }

    /** Wave 7 members and types: they exist now, so no skip may name one as a later-wave method or an absent type. */
    static final List<String> WAVE_SEVEN_MEMBERS = Collections.unmodifiableList(Arrays.asList("ws", "webSocket", "sse",
            "sendJson", "onJson", "onText", "onBinary", "WebSocketSession", "WebSocketHandler", "WebSocketOptions",
            "SseClient", "SseEvent", "SseOptions"));

    private static final Pattern LATER_WAVE_OR_ABSENT_NAMES =
            Pattern.compile("(?:later-wave methods?|absent types?) `([^`]+)`((?: and `[^`]+`)*)");

    /**
     * Skips whose reason names a wave 7 member or type (last dotted segment, argument list dropped) as a later-wave
     * method or an absent type.
     */
    // @req OPS-WS-001
    static List<String> waveSevenMemberReasons(List<Skip> skips) {
        return memberReasons(skips, LATER_WAVE_OR_ABSENT_NAMES, WAVE_SEVEN_MEMBERS);
    }

    // SDS-AC-5 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-7-8.sds.md; OPS-WS-001 AC-6
    @Test
    public void sdsAc5_OPS_WS_001_AC6_noSkipNamesAWave7MemberAsLaterWaveOrAbsentType() {
        List<String> fake = waveSevenMemberReasons(Arrays.asList(
                skip("a.md", "#1", "later-wave method `Response.sse()`"),
                skip("a.md", "#2", "absent type `SseEvent`"),
                skip("a.md", "#3", "later-wave method `RestApp.staticFiles`"),
                skip("a.md", "#4", "app-defined type `WebSocketSession`"),
                skip("a.md", "#5", "absent types `Gson` and `WebSocketOptions`")));
        assertEquals(fake.toString(), 3, fake.size());
        // SDS-AC-7 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-7-13.sds.md: no sse.md exclusion is left
        assertEquals(Collections.<String>emptyList(), waveSevenMemberReasons(SKIPS));
    }

    // SDS-AC-7 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-7-13.sds.md; OPS-SSE-001 AC-4: the sse.md skips
    // keep only singular app-defined reasons, the client block names its undeclared `client`, and every other
    // sse.md block is compiled
    @Test
    public void wave7s13SdsAc7_OPS_SSE_001_AC4_sseSkipsKeepOnlyAppDefinedReasonsAndTheRestCompile()
            throws IOException {
        List<String> reasons = new ArrayList<>();
        int sseSkips = 0;
        for (Skip s : SKIPS) {
            if (s.file.equals("sse.md")) {
                sseSkips++;
                reasons.add(s.reason);
                assertTrue(s.toString(), s.reason.startsWith("app-defined type `")
                        || s.reason.startsWith("app-defined variable `")
                        || s.reason.startsWith("illustrative copy of `"));
                assertTrue(s.toString(), REASON.matcher(s.reason).matches());
            }
        }
        assertTrue(reasons.toString(), reasons.contains("app-defined variable `client`"));
        assertTrue(reasons.toString(), reasons.contains("app-defined type `ProgressService`"));
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        assertEquals(Integer.valueOf(docs().get("sse.md").size() - sseSkips), compiledPerFile.get("sse.md"));
    }

    // SDS-AC-18 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-8-12.sds.md; OPS-HTTP-008 AC-9
    // SDS-AC-13 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-7-13.sds.md; OPS-HTTP-008 AC-9: the middleware.md
    // block throwing HttpException(503).withHeader("Retry-After", "1") is compiled, not skipped
    @Test
    public void wave7s13SdsAc13_OPS_HTTP_008_AC9_theWithHeaderBlockIsCompiled() throws IOException {
        int found = 0;
        List<String> blocks = docs().get("middleware.md");
        for (int i = 0; i < blocks.size(); i++) {
            if (blocks.get(i).contains("throw new HttpException(503).withHeader(\"Retry-After\", \"1\");")) {
                found++;
                assertNull("skipped withHeader block #" + (i + 1), skipFor("middleware.md", i + 1, blocks.get(i)));
            }
        }
        assertEquals(1, found);
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
    }

    // SDS-AC-5 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-7-8.sds.md; OPS-WS-001 AC-6: the websocket.md,
    // lifecycle.md and json.md skips keep only app-defined-type and illustrative-copy reasons, and every other
    // websocket.md block is compiled
    @Test
    public void sdsAc5_OPS_WS_001_AC6_waveSevenFilesKeepOnlyAppDefinedTypeReasons() throws IOException {
        List<String> reasons = new ArrayList<>();
        int wsSkips = 0;
        for (Skip s : SKIPS) {
            if (s.file.equals("websocket.md") || s.file.equals("lifecycle.md") || s.file.equals("json.md")) {
                reasons.add(s.file + " " + s.reason);
            }
            wsSkips += s.file.equals("websocket.md") ? 1 : 0;
        }
        assertTrue(reasons.toString(), reasons.contains("websocket.md app-defined type `ChatService` and `ChatMessage`"));
        assertTrue(reasons.toString(), reasons.contains("lifecycle.md app-defined type `Database` and `UserService`"));
        assertTrue(reasons.toString(), reasons.contains("json.md app-defined type `User`"));
        for (String r : reasons) {
            String reason = r.substring(r.indexOf(' ') + 1);
            assertTrue(r, reason.startsWith("app-defined type `") || reason.startsWith("absent type `")
                    || reason.startsWith("illustrative copy of `"));
        }
        assertEquals("only the ChatService and Auth blocks of websocket.md are skipped", 2, wsSkips);
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        assertEquals(Integer.valueOf(docs().get("websocket.md").size() - wsSkips), compiledPerFile.get("websocket.md"));
    }

    // SDS-AC-3; OPS-STATIC-001 AC-6; OPS-MULTIPART-001 AC-5
    @Test
    public void sdsAc3_OPS_STATIC_001_AC6_noSkipNamesAWave6MemberAsLaterWave() {
        List<String> fake = waveSixMemberReasons(Arrays.asList(
                skip("a.md", "#1", "later-wave method `RestApp.staticFiles` and app-defined type `X`"),
                skip("a.md", "#2", "later-wave method `Request.form(String)`"),
                skip("a.md", "#3", "later-wave method `RestApp.ws`"),
                skip("a.md", "#4", "app-defined type `UploadFile`")));
        assertEquals(fake.toString(), 2, fake.size());
        assertEquals(Collections.<String>emptyList(), waveSixMemberReasons(SKIPS));
    }

    // SDS-AC-3; OPS-MULTIPART-001 AC-5; OPS-STATIC-001 AC-6 — the multipart, form, static and cache blocks compile
    @Test
    public void sdsAc3_OPS_MULTIPART_001_AC5_waveSixBlocksAreCompiled() throws IOException {
        for (Skip s : SKIPS) {
            assertFalse("multipart.md skip: " + s, s.file.equals("multipart.md"));
            assertFalse("static.md skip: " + s, s.file.equals("static.md"));
        }
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        String[] calls = {"req.form(", "req.file(", "req.files(", "req.parts(", "app.multipart(", "app.formLimit(",
            "app.staticFiles(", "res.file(", ".download(", "app.mimeTypes(", "res.cache(", "app.defaultCache("};
        for (String call : calls) {
            int compiled = 0;
            for (String f : new String[] {"multipart.md", "request.md", "static.md", "response.md"}) {
                List<String> blocks = docs().get(f);
                for (int i = 0; i < blocks.size(); i++) {
                    if (blocks.get(i).contains(call) && skipFor(f, i + 1, blocks.get(i)) == null) {
                        compiled++;
                    }
                }
            }
            assertTrue("a compiled block calls " + call, compiled > 0);
        }
        for (String f : new String[] {"multipart.md", "static.md"}) {
            assertEquals(f, Integer.valueOf(docs().get(f).size()), compiledPerFile.get(f));
        }
    }

    // SDS-AC-3; OPS-STATIC-001 AC-6 — app.md and express-migration.md keep only app-defined-type reasons
    @Test
    public void sdsAc3_OPS_STATIC_001_AC6_appAndExpressSkipsKeepOnlyAppDefinedTypes() {
        for (Skip s : SKIPS) {
            if (s.file.equals("app.md") || s.file.equals("express-migration.md")
                    && s.block.equals("RestApp app = RestApp.create();")) {
                assertTrue(s.toString(), s.reason.startsWith("app-defined type `"));
            }
        }
    }

    // SDS-AC-4; OPS-JSON-001 AC-5; OPS-APP-002 AC-2 — a skipped block calling res.json/req.body names what still fails
    @Test
    public void sdsAc4_OPS_JSON_001_AC5_skippedJsonBlocksNameTheReasonThatStillApplies() throws IOException {
        List<String> stale = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : docs().entrySet()) {
            List<String> blocks = e.getValue();
            for (int i = 0; i < blocks.size(); i++) {
                String body = blocks.get(i);
                Skip s = skipFor(e.getKey(), i + 1, body);
                if (s != null && (body.contains(".json(") || body.contains("req.body("))
                        && (s.reason.contains("Response.json") || s.reason.contains("Request.body"))) {
                    stale.add(s.toString());
                }
                // Every backticked name of a reason (last dotted segment, without its argument list) is in the block.
                java.util.regex.Matcher named = s == null ? null : Pattern.compile("`([^`]+)`").matcher(s.reason);
                while (named != null && named.find()) {
                    String name = named.group(1);
                    int paren = name.indexOf('(');
                    name = paren < 0 ? name : name.substring(0, paren);
                    name = name.substring(name.lastIndexOf('.') + 1);
                    if (!body.contains(name)) {
                        stale.add(s + ": `" + name + "` is not in the block");
                    }
                }
            }
        }
        assertEquals(Collections.<String>emptyList(), stale);
    }

    // SDS-AC-6; OPS-COOKIE-001 AC-5
    @Test
    public void sdsAc6_OPS_COOKIE_001_AC5_cookieBlocksCompileWithoutSkips() throws IOException {
        for (Skip s : SKIPS) {
            assertFalse("cookie.md skip: " + s, s.file.equals("cookie.md"));
        }
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        Integer n = compiledPerFile.get("cookie.md");
        assertEquals(Integer.valueOf(docs().get("cookie.md").size()), n);
        assertTrue("cookie.md compiled blocks: " + n, n > 0);
    }

    // OPS-ENGINE-002 AC-6 — the blocks calling server, trustProxy or ServerOptions are compiled, not skipped
    @Test
    public void OPS_ENGINE_002_AC6_serverSettingBlocksAreCompiled() throws IOException {
        int found = 0;
        for (Map.Entry<String, List<String>> e : docs().entrySet()) {
            List<String> blocks = e.getValue();
            for (int i = 0; i < blocks.size(); i++) {
                String body = blocks.get(i);
                if (body.contains(".server(") || body.contains("trustProxy(") || body.contains("ServerOptions")) {
                    found++;
                    assertNull("skipped server-setting block " + e.getKey() + " #" + (i + 1),
                            skipFor(e.getKey(), i + 1, body));
                }
            }
        }
        assertTrue("docs/api has Java blocks calling server or trustProxy", found > 0);
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
    }

    // SDS-AC-9 of docs/sds/2026-10-19.naruserve.naruserve-v1-wave-8-8.sds.md; OPS-SVL-001 AC-4: the servlet.md
    // blocks naming ServletConfigurer compile against project(':NaruServe-servlet'), and its skips are app-defined
    @Test
    public void wave8s8SdsAc9_OPS_SVL_001_AC4_servletConfigurerBlocksCompile() throws IOException {
        int configurers = 0;
        List<String> blocks = docs().get("servlet.md");
        for (int i = 0; i < blocks.size(); i++) {
            Skip s = skipFor("servlet.md", i + 1, blocks.get(i));
            if (blocks.get(i).contains("ServletConfigurer")) {
                configurers++;
                assertNull("skipped ServletConfigurer block #" + (i + 1), s);
            }
            if (s != null) {
                assertTrue(s.toString(), s.reason.startsWith("app-defined type `"));
            }
        }
        assertTrue("servlet.md has a Java ServletConfigurer block", configurers > 0);
        assertTrue(String.join("\n", docsDiagnostics()), docsDiagnostics().isEmpty());
        assertEquals(Collections.emptyList(), staleSkips(SKIPS, docs()));
    }

    // SDS-AC-12; OPS-HTTP-004 AC-4
    @Test
    public void sdsAc12_OPS_HTTP_004_AC4_appDefinedTypesAreNamedReasons() {
        boolean appDefined = false;
        for (Skip s : SKIPS) {
            appDefined |= s.reason.startsWith("app-defined type `");
        }
        assertTrue("an app-defined example type such as UserService or Database is a named reason", appDefined);
        assertTrue(REASON.matcher("app-defined type `UserService`").matches());
        assertFalse(REASON.matcher("app-defined type").matches());
    }

    // CON-AUTH-005 AC-4: every Java block of auth.md and en/auth.md compiles under this check or sits on the named
    // skip list with a reason; no compile diagnostic names an auth page
    @Test
    public void CON_AUTH_005_AC4_everyAuthPageJavaBlockCompilesOrIsNamedSkip() throws IOException {
        List<String> diagnostics = docsDiagnostics();
        for (String page : new String[] {"auth.md", "en/auth.md"}) {
            List<String> blocks = docs().get(page);
            assertNotNull("auth page " + page, blocks);
            assertTrue(page + " holds Java blocks", blocks.size() > 10);
            for (String d : diagnostics) {
                assertFalse("compile diagnostic on " + page + ": " + d, d.startsWith(page + " #"));
            }
            int skipped = 0;
            for (int i = 0; i < blocks.size(); i++) {
                Skip s = skipFor(page, i + 1, blocks.get(i));
                if (s != null) {
                    skipped++;
                    assertTrue("named skip reason " + s, REASON.matcher(s.reason).matches());
                }
            }
            assertEquals("compiled plus named skips cover every Java block of " + page, blocks.size(),
                    compiledPerFile.getOrDefault(page, 0) + skipped);
        }
    }

    // OPS-DX-009 AC-6: every Java block of response.md and en/response.md that calls res.append, res.onAbort,
    // res.relay or HttpHeaderValues.isFieldValue is compiled, not skipped, and no diagnostic names either page
    @Test
    public void OPS_DX_009_AC6_rawResponseJavaBlocksOfBothPagesCompile() throws IOException {
        List<String> diagnostics = docsDiagnostics();
        String[] rawMembers = {".append(\"", ".onAbort(", ".relay(", ".isFieldValue("};
        for (String page : new String[] {"response.md", "en/response.md"}) {
            List<String> blocks = docs().get(page);
            assertNotNull("response page " + page, blocks);
            for (String d : diagnostics) {
                assertFalse("compile diagnostic on " + page + ": " + d, d.startsWith(page + " #"));
            }
            List<String> members = new ArrayList<>();
            for (int i = 0; i < blocks.size(); i++) {
                String body = blocks.get(i);
                for (String member : rawMembers) {
                    if (body.contains(member)) {
                        members.add(member);
                        assertNull("skipped raw response block " + page + " #" + (i + 1), skipFor(page, i + 1, body));
                    }
                }
            }
            for (String member : rawMembers) {
                assertTrue(page + " has a compiled Java block calling " + member, members.contains(member));
            }
        }
        assertTrue(String.join("\n", diagnostics), diagnostics.isEmpty());
    }

    // OPS-DX-013 AC-5, OPS-DX-013 AC-7: of the ContentSource blocks of both response pages only the Android one is skipped
    @Test
    public void OPS_DX_013_AC5_AC7_contentSourceJavaBlocksCompileExceptTheAndroidOne() throws IOException {
        for (String page : new String[] {"response.md", "en/response.md"}) {
            int compiled = 0;
            int android = 0;
            List<String> blocks = docs().get(page);
            for (int i = 0; i < blocks.size(); i++) {
                String body = blocks.get(i);
                if (!body.contains("implements ContentSource")) {
                    continue;
                }
                Skip skip = skipFor(page, i + 1, body);
                if (body.contains("import android.")) {
                    assertNotNull(page + " #" + (i + 1), skip);
                    assertTrue(skip.reason, skip.reason.contains("android.* types"));
                    android++;
                } else {
                    assertNull(page + " #" + (i + 1), skip);
                    compiled++;
                }
            }
            assertEquals(page + " compiled ContentSource blocks", 1, compiled);
            assertEquals(page + " Android ContentSource blocks", 1, android);
        }
        assertEquals(Collections.<String>emptyList(), docsDiagnostics());
    }

    // OPS-DX-008 AC-7: every Java block of request.md, app.md and their English mirrors that uses the raw request API
    // (req.bodyStream, BodyTooLargeException in onError, req.headerNames, req.rawHeaders, req.isFromTrustedProxy,
    // app.rawBodyLimit) is compiled, not skipped, and no diagnostic names any of the four pages
    @Test
    public void OPS_DX_008_AC7_rawRequestJavaBlocksOfTheFourPagesCompile() throws IOException {
        List<String> diagnostics = docsDiagnostics();
        Map<String, String[]> membersByPage = new TreeMap<>();
        // ".bodyStream(64L" is the per-call limit form (bodyStream(long)) of the request pages' Java blocks; a bare
        // ".bodyStream(" would already match ".bodyStream()"
        String[] requestMembers = {".bodyStream()", ".bodyStream(64L", "instanceof BodyTooLargeException", ".headerNames()",
            ".rawHeaders()", ".isFromTrustedProxy()"};
        String[] appMembers = {".rawBodyLimit(", ".bodyStream("};
        membersByPage.put("request.md", requestMembers);
        membersByPage.put("en/request.md", requestMembers);
        membersByPage.put("app.md", appMembers);
        membersByPage.put("en/app.md", appMembers);
        for (Map.Entry<String, String[]> e : membersByPage.entrySet()) {
            String page = e.getKey();
            List<String> blocks = docs().get(page);
            assertNotNull("guide page " + page, blocks);
            for (String d : diagnostics) {
                assertFalse("compile diagnostic on " + page + ": " + d, d.startsWith(page + " #"));
            }
            List<String> members = new ArrayList<>();
            for (int i = 0; i < blocks.size(); i++) {
                String body = blocks.get(i);
                for (String member : e.getValue()) {
                    if (body.contains(member)) {
                        members.add(member);
                        assertNull("skipped raw request block " + page + " #" + (i + 1), skipFor(page, i + 1, body));
                    }
                }
            }
            for (String member : e.getValue()) {
                assertTrue(page + " has a compiled Java block using " + member, members.contains(member));
            }
        }
        assertTrue(String.join("\n", diagnostics), diagnostics.isEmpty());
    }

    // OPS-DX-010 AC-12: every Java block of proxy.md and en/proxy.md compiles against NaruServe-proxy on the root test
    // classpath; none sits on the skip list and no diagnostic names either page
    @Test
    public void OPS_DX_010_AC12_proxyJavaBlocksOfBothPagesCompile() throws IOException {
        List<String> diagnostics = docsDiagnostics();
        for (String page : new String[] {"proxy.md", "en/proxy.md"}) {
            List<String> blocks = docs().get(page);
            assertNotNull("proxy page " + page, blocks);
            assertTrue(page + " holds Java blocks", blocks.size() >= 5);
            for (String d : diagnostics) {
                assertFalse("compile diagnostic on " + page + ": " + d, d.startsWith(page + " #"));
            }
            boolean importsProxy = false;
            for (int i = 0; i < blocks.size(); i++) {
                assertNull("skipped proxy block " + page + " #" + (i + 1), skipFor(page, i + 1, blocks.get(i)));
                importsProxy |= blocks.get(i).contains("import com.snoworca.naruserve.proxy.Proxy;");
            }
            assertTrue(page + " has a compiled block importing Proxy", importsProxy);
            assertEquals("every Java block of " + page + " is compiled", blocks.size(),
                    compiledPerFile.getOrDefault(page, 0).intValue());
        }
        assertTrue(String.join("\n", diagnostics), diagnostics.isEmpty());
    }
}
