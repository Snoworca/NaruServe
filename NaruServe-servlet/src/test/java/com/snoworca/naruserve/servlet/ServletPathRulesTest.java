package com.snoworca.naruserve.servlet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.RestApp;
import com.snoworca.naruserve.routing.RouterPolicy;
import com.snoworca.naruserve.testing.RecordingLogger;
import com.snoworca.naruserve.testing.StubJsonCodec;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.FilterRegistration;
import javax.servlet.ServletContext;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import org.jspecify.annotations.Nullable;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Path rules of the web application in front of routes that ignore the case of a path. */
public class ServletPathRulesTest {

    @Rule
    public final ContainerRule container = new ContainerRule();
    @Rule
    public final TemporaryFolder root = new TemporaryFolder();

    private static volatile RecordingLogger log = new RecordingLogger();

    /** One route under {@code /admin} with the default routing. */
    public static class Default implements ServletConfigurer {
        @Override
        public RestApp configure(RestApp.Builder builder) {
            RestApp app = builder.jsonCodec(new StubJsonCodec()).logger(log).build();
            app.get("/admin/data", (req, res) -> res.send("data"));
            app.get("/api/admin/data", (req, res) -> res.send("data"));
            return app;
        }
    }

    /** The same routes, matched with their case. */
    public static final class CaseSensitive extends Default {
        @Override
        public RestApp configure(RestApp.Builder builder) {
            return super.configure(builder).routerPolicy(RouterPolicy.strict());
        }
    }

    @Before
    public void newLog() {
        log = new RecordingLogger();
    }

    /** Starts the app behind a constraint that refuses everybody, on each of {@code patterns}. */
    private void start(Class<?> configurer, String mapping, @Nullable String filterPattern, String... patterns)
            throws Exception {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\" version=\"3.1\">");
        for (String p : patterns) {
            xml.append("<security-constraint><web-resource-collection><web-resource-name>r</web-resource-name>")
                    .append("<url-pattern>").append(p).append("</url-pattern></web-resource-collection>")
                    .append("<auth-constraint/></security-constraint>");
        }
        if (filterPattern != null) {
            xml.append("<filter><filter-name>pass</filter-name><filter-class>").append(PassFilter.class.getName())
                    .append("</filter-class><async-supported>true</async-supported></filter>")
                    .append("<filter-mapping><filter-name>pass</filter-name><url-pattern>").append(filterPattern)
                    .append("</url-pattern></filter-mapping>");
        }
        File webInf = new File(root.getRoot(), "WEB-INF");
        assertTrue(webInf.isDirectory() || webInf.mkdir());
        Files.write(new File(webInf, "web.xml").toPath(),
                xml.append("</web-app>").toString().getBytes(StandardCharsets.UTF_8));
        // Jetty serves no resource below a symbolic link, which the temporary folder of macOS is.
        String base = root.getRoot().getCanonicalPath();
        container.webApp(ServletConfigurerTest.params(configurer, "naruserve.urlPattern", mapping),
                ctx -> ctx.setResourceBase(base));
    }

    /** Lets every request through. */
    public static final class PassFilter implements Filter {
        @Override
        public void init(FilterConfig config) {
        }

        @Override
        public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            chain.doFilter(req, res);
        }

        @Override
        public void destroy() {
        }
    }

    private int status(String path) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + container.port() + path)
                .openConnection();
        try {
            return c.getResponseCode();
        } finally {
            c.disconnect();
        }
    }

    private static List<String> warnings() {
        List<String> found = new ArrayList<>();
        for (String line : new ArrayList<>(log.lines)) {
            if (line.contains("path rules of the web application")) {
                found.add(line);
            }
        }
        return found;
    }

    // SEC-SVL-002 AC-1
    @Test
    public void SEC_SVL_002_AC1_aConstraintOnAPathIsNamedInOneWarning() throws Exception {
        start(Default.class, "/*", null, "/admin/*", "/admin/*", "*.secret");
        assertEquals(log.lines.toString(), 1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("[/admin/*, *.secret]"));
        assertTrue(warnings().get(0), warnings().get(0).contains("routerPolicy"));
    }

    // SEC-SVL-002 AC-2
    @Test
    public void SEC_SVL_002_AC2_aFilterOnAPathIsNamedToo() throws Exception {
        start(Default.class, "/*", "/admin/*");
        assertEquals(log.lines.toString(), 1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("[/admin/*]"));
    }

    // SEC-SVL-002 AC-2
    @Test
    public void SEC_SVL_002_AC2_aFilterMappedInCodeIsNamedToo() {
        Object filter = stub(FilterRegistration.class, "getUrlPatternMappings", Collections.singleton("/admin/*"));
        PathRules.warn(stub(ServletContext.class, "getFilterRegistrations", Collections.singletonMap("f", filter)),
                "", log);
        assertEquals(1, warnings().size());
        assertTrue(warnings().get(0), warnings().get(0).contains("[/admin/*]"));
    }

    /** A {@code type} whose {@code method} answers {@code value} and every other method null. */
    private static <T> T stub(Class<T> type, String method, Object value) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, m, args) -> m.getName().equals(method) ? value : null));
    }

    // SEC-SVL-002 AC-3
    @Test
    public void SEC_SVL_002_AC3_rulesThatCoverEveryPathOfTheAppOrNoneOfItLogNothing() throws Exception {
        start(Default.class, "/*", "/*", "/*");
        assertEquals(Collections.emptyList(), warnings());
        start(Default.class, "/api/*", null, "/*", "/api/*", "/other/*");
        assertEquals(Collections.emptyList(), warnings());
        start(Default.class, "/api/*", null, "/api/admin/*");
        assertEquals(log.lines.toString(), 1, warnings().size());
    }

    // SEC-SVL-002 AC-4
    @Test
    public void SEC_SVL_002_AC4_withTheStrictPolicyAPathOfAnotherCaseIsNoRoute() throws Exception {
        start(CaseSensitive.class, "/*", null, "/admin/*");
        assertEquals(403, status("/admin/data"));
        assertEquals(404, status("/ADMIN/data"));
        assertEquals(404, status("/admin/data/".replace("admin", "Admin")));
    }
}
