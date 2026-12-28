package com.snoworca.naruserve.utils.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.testing.InMemoryHttpAdapter.ClientResponse;
import com.snoworca.naruserve.testing.RecordingLogger;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Test;

/** The insecure_transport WARN names four ways out, the adapter's own TLS among them (OPS-AUTH-034). */
public class TlsWayOutTest {

    private static final Pattern HEADER_NAME = Pattern.compile("\"([A-Z][A-Za-z]*(?:-[A-Za-z]+)*)\"");
    private static final String REMOTE = "203.0.113.9";

    private W8 f = new W8();

    @After
    public void stop() {
        f.stop();
    }

    private void start(String peer, boolean secure, UnaryOperator<Auth.Builder> config) {
        f.stop();
        f = new W8();
        f.start(peer, secure, config);
    }

    /** A login whose query, headers and body each hold a secret. */
    private void login() {
        f.post("/auth/login?access_token=SECRET-QUERY-XYZ", W8.login("alice", "SECRET-PW-XYZ"), "Authorization", "Bearer SECRET-TOKEN-XYZ", "Cookie",
                "naru_at=SECRET-COOKIE-XYZ", "User-Agent", "SECRET-AGENT-XYZ");
    }

    /** A secret in every header that servers commonly read and in every capitalized word that the auth sources quote. */
    private static String[] secretHeaders() throws Exception {
        Set<String> names = new TreeSet<>(Arrays.asList("Authorization", "Cookie", "User-Agent", "Host", "Origin",
                "Referer", "Accept", "Accept-Language", "X-Forwarded-For", "X-Real-IP", "X-Request-Id"));
        File sources = new File(System.getProperty("user.dir"), "src/main/java/com/snoworca/naruserve/utils/auth");
        for (File source : sources.listFiles((dir, name) -> name.endsWith(".java"))) {
            Matcher name = HEADER_NAME.matcher(text(source));
            while (name.find()) {
                names.add(name.group(1));
            }
        }
        assertTrue(names.toString(), names.contains("X-API-Key") && names.contains("Forwarded"));
        names.removeAll(Arrays.asList("Content-Length", "Transfer-Encoding")); // framing: not free text
        List<String> headers = new ArrayList<>();
        for (String name : names) {
            headers.add(name);
            headers.add("SECRET-" + name);
        }
        return headers.toArray(new String[0]);
    }

    private static String text(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private List<String> warns() {
        return RecordingLogger.matching(f.logger.lines, "(?s)WARN .*insecure_transport.*");
    }

    // OPS-AUTH-034 AC-1: three refused logins, one WARN that names the request and the four ways out
    @Test
    public void OPS_AUTH_034_AC1_oneWarnNamesFourWaysOut() {
        start(REMOTE, false, b -> b.mode(AuthMode.PROD));
        for (int i = 0; i < 3; i++) {
            ClientResponse r = f.post("/auth/login", W8.login("alice", W8.PW));
            assertEquals(r.text(), 403, r.status());
            assertEquals("insecure_transport", W8.code(r));
        }
        for (String path : new String[] {"/other", "/api/x"}) {
            assertEquals(403, f.get(path).status());
        }
        assertEquals("once, not once per path: " + f.logger.lines, 1, warns().size());
        String w = warns().get(0);
        int last = -1;
        for (String part : new String[] {"POST /auth/login", "new TinyHttpdAdapter(TlsConfig)", "app.trustProxyHops(",
            "app.trustProxyCidrs(", ".allowInsecureTransport(", "AuthMode.DEV", "Logged once"}) {
            assertTrue(part + " in order in " + w, w.indexOf(part) > last);
            last = w.indexOf(part);
        }
    }

    // OPS-AUTH-034 AC-2: the WARN stays away from every request that is served, and holds nothing of the request but
    // its method and path
    @Test
    public void OPS_AUTH_034_AC2_conditionsAndContentOfTheWarn() throws Exception {
        start("127.0.0.1", false, b -> b);
        login();
        assertEquals(401, f.get("/api/x").status());
        assertEquals("local", 0, warns().size());
        start(REMOTE, true, b -> b);
        login();
        assertEquals("secure", 0, warns().size());
        start(REMOTE, false, b -> b.mode(AuthMode.DEV));
        login();
        assertEquals("DEV", 0, warns().size());
        start(REMOTE, false, b -> b.allowInsecureTransport("LAN demo without TLS"));
        login();
        assertEquals("allowed", 0, warns().size());
        start(REMOTE, false, b -> b.permit("/health"));
        assertEquals(200, f.get("/health").status());
        assertEquals("public path", 0, warns().size());
        f.post("/auth/login?access_token=SECRET-QUERY-XYZ", W8.login("alice", "SECRET-PW-XYZ"), secretHeaders());
        assertEquals("refused", 1, warns().size());
        assertFalse(f.logger.lines.toString(), f.logger.lines.toString().contains("SECRET-"));
    }

    // OPS-AUTH-034 AC-2: the adapter is named in the text only; no class of NaruServe-api refers to a TinyHttpd type
    @Test
    public void OPS_AUTH_034_AC2_apiRefersToNoTinyHttpdType() throws Exception {
        String jar = System.getProperty("naruserve.apiJar");
        List<String> hits = new ArrayList<>();
        int classes = 0;
        try (JarFile api = new JarFile(jar)) {
            for (Enumeration<JarEntry> all = api.entries(); all.hasMoreElements(); ) {
                JarEntry e = all.nextElement();
                if (e.getName().endsWith(".class")) {
                    classes++;
                    String constants = latin1(api.getInputStream(e));
                    if (constants.contains("snoworca/tinyhttpd/") || constants.contains("naruserve/tinyhttpd/")) {
                        hits.add(e.getName());
                    }
                }
            }
        }
        assertTrue("classes read: " + classes, classes > 100);
        assertEquals(new ArrayList<String>(), hits);
    }

    private static String latin1(InputStream in) throws Exception {
        try (InputStream source = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] block = new byte[8192];
            for (int n; (n = source.read(block)) >= 0; ) {
                out.write(block, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }

    // OPS-AUTH-034 AC-3: both auth pages quote the WARN exactly as it is logged for POST /auth/login
    @Test
    public void OPS_AUTH_034_AC3_bothPagesQuoteTheWarnAsLogged() throws Exception {
        start(REMOTE, false, b -> b);
        login();
        String quoted = "`" + warns().get(0).substring("WARN ".length()) + "`";
        File docs = new File(new File(System.getProperty("user.dir")).getParentFile(), "docs/api");
        for (String page : new String[] {"auth.md", "en/auth.md"}) {
            assertTrue(page + " lacks " + quoted, text(new File(docs, page)).contains(quoted));
        }
    }
}
