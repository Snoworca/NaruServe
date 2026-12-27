package com.snoworca.naruserve.docs;

import static com.snoworca.naruserve.docs.WaveFiveDocsTest.contains;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.doc;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/** The adapter's own TLS and Basic on named paths in the auth pages of both languages. */
// @req OPS-AUTH-034
// @req OPS-AUTH-035
public final class AuthTlsAndBasicDocsTest {

    private static final String KO = "auth.md";
    private static final String EN = "en/auth.md";

    private static String section(String page, String ko, String en) throws IOException {
        return ReleaseNotesDocsTest.section(doc(page), "## " + (page.equals(KO) ? ko : en));
    }

    /**
     * What {@code docs-statements/auth-tls-and-basic.txt} holds for each {@code <criterion> <page>}. Each is a whole line
     * of the page (for Auth.java a whole Javadoc, for {@code java} a line of the example without its comment), so that no
     * part of it changes unnoticed. A deliberate change of a page changes that file as well.
     */
    private static Map<String, List<String>> expected() throws IOException {
        Map<String, List<String>> all = new LinkedHashMap<>();
        List<String> current = null;
        for (String line : ReadmeDocsTest.read("src/test/resources/docs-statements/auth-tls-and-basic.txt").split("\n")) {
            if (line.startsWith("@ ")) {
                current = new ArrayList<>();
                all.put(line.substring(2), current);
            } else if (!line.isEmpty()) {
                current.add(line);
            }
        }
        return all;
    }

    /** Every statement of {@code criterion} stands in its page, in both languages. */
    private static void statements(String criterion) throws IOException {
        Map<String, List<String>> all = expected();
        for (String page : new String[] {KO, EN, "express-migration.md", "en/express-migration.md", "Auth.java"}) {
            List<String> lines = all.get(criterion + " " + page);
            assertTrue(criterion + " in " + page, lines != null || !page.equals(KO) && !page.equals(EN));
            for (String line : lines == null ? new ArrayList<String>() : lines) {
                boolean found = page.equals("Auth.java") ? javadocs().contains(line)
                        : ("\n" + doc(page) + "\n").contains("\n" + line + "\n");
                assertTrue(page + " lacks: " + line, found);
            }
        }
    }

    /** The one Java block of {@code example} is the code of {@code criterion}, whatever its comments say. */
    private static void javaExample(String criterion, String page, String example) throws IOException {
        List<String> blocks = ReadmeDocsTest.blocks(example, "java");
        assertEquals(page, 1, blocks.size());
        List<String> code = new ArrayList<>();
        for (String line : blocks.get(0).split("\n")) {
            String bare = line.replaceAll("\\s*// .*$", "");
            if (!bare.trim().isEmpty()) {
                code.add(bare);
            }
        }
        assertEquals(page, expected().get(criterion + " java"), code);
    }

    /** Auth.java with every Javadoc on one line. */
    private static String javadocs() throws IOException {
        return ReadmeDocsTest.read("NaruServe-api/src/main/java/com/snoworca/naruserve/utils/auth/Auth.java")
                .replaceAll("\\s+\\*(?!/) ?", " ").replaceAll("\\s+\\*/", " */");
    }

    private static String transport(String page) throws IOException {
        return section(page, "보안 연결 규칙", "The secure-transport rule");
    }

    /** The example under {@code heading} of the page's examples section, up to the next heading. */
    private static String example(String page, String ko, String en) throws IOException {
        String text = section(page, "더 많은 예제", "More examples") + "\n### ";
        int start = text.indexOf("\n### " + (page.equals(KO) ? ko : en) + "\n");
        assertTrue(page + " has the example", start >= 0);
        return text.substring(start, text.indexOf("\n### ", start + 1));
    }

    // OPS-AUTH-034 AC-3: the four ways next to the secure-transport rule, and what the page says about TLS elsewhere
    @Test
    public void OPS_AUTH_034_AC3_fourWaysNextToTheRule() throws IOException {
        statements("OPS-AUTH-034 AC-3");
    }

    // OPS-AUTH-034 AC-3: a PROD auth app on the TLS adapter, with no way around the rule; DocsExamplesCompileTest
    // compiles the block
    @Test
    public void OPS_AUTH_034_AC3_aProdAppOnTheTlsAdapter() throws IOException {
        for (String page : new String[] {KO, EN}) {
            String example = example(page, "어댑터 자체 TLS로 PROD auth", "PROD auth over the adapter's own TLS");
            contains(page, transport(page),
                    page.equals(KO) ? "[예제](#어댑터-자체-tls로-prod-auth)" : "[example](#prod-auth-over-the-adapters-own-tls)");
            javaExample("OPS-AUTH-034 AC-3", page, example);
            contains(page, example, "`https.createServer({key, cert}, app).listen(8443)`");
        }
    }

    // OPS-AUTH-034 AC-3: no statement is left that the engine has no HTTPS or that its TLS is still to come
    @Test
    public void OPS_AUTH_034_AC3_noOldStatementIsLeft() throws IOException {
        for (String page : new String[] {KO, EN}) {
            String text = doc(page);
            for (String old : new String[] {"has no HTTPS", "TLS adapter pending", "without its TLS adapter",
                "TLS adapter exists", "three ways out", "HTTPS가 없", "TLS 어댑터가 아직", "TLS 어댑터가 생기면",
                "방법은 셋"}) {
                assertFalse(page + " still says: " + old, text.contains(old));
            }
        }
    }

    // OPS-AUTH-035 AC-1: what Basic needs, what its two parts are, and where it is never read
    @Test
    public void OPS_AUTH_035_AC1_whatBasicIsAndWhere() throws IOException {
        statements("OPS-AUTH-035 AC-1");
    }

    // OPS-AUTH-035 AC-2: the cookie rule, the challenge, the secure transport and the Origin rule
    @Test
    public void OPS_AUTH_035_AC2_rulesOfABasicRequest() throws IOException {
        statements("OPS-AUTH-035 AC-2");
    }

    // OPS-AUTH-035 AC-3: the builder rows, the Origin section and the Javadoc
    @Test
    public void OPS_AUTH_035_AC3_trustedOriginsServeBasicWrites() throws IOException {
        statements("OPS-AUTH-035 AC-3");
    }

    // OPS-AUTH-035 AC-4
    @Test
    public void OPS_AUTH_035_AC4_csrfOfEveryUnsafeMethod() throws IOException {
        statements("OPS-AUTH-035 AC-4");
        for (String page : new String[] {KO, EN}) {
            for (String four : new String[] {"POST·PUT·PATCH·DELETE", "POST, PUT, PATCH or DELETE", "POST, PUT, PATCH, DELETE"}) {
                assertFalse(page + " still lists " + four, doc(page).contains(four));
            }
        }
    }

    // OPS-AUTH-035 AC-5: the Express counterpart and the two examples; DocsExamplesCompileTest compiles the Java one and
    // BasicAuthKotlinTest runs the Kotlin one
    @Test
    public void OPS_AUTH_035_AC5_expressCounterpartAndExamples() throws IOException {
        statements("OPS-AUTH-035 AC-5");
        for (String page : new String[] {KO, EN}) {
            String example = example(page, "쿠키 웹 페이지와 Basic 경로", "Cookie web pages and a Basic path");
            javaExample("OPS-AUTH-035 AC-5", page, example);
            assertEquals(page, 1, ReadmeDocsTest.blocks(example, "kotlin").size());
        }
    }

    // OPS-AUTH-035 AC-5: neither a whole API key nor an encoded Basic credential stands in a page
    @Test
    public void OPS_AUTH_035_AC5_noRealLookingKey() throws IOException {
        Pattern secret = Pattern.compile("nk_[A-Za-z0-9]{8}_[A-Za-z0-9]{8,}|Basic (?=[a-z]*[A-Z0-9])[A-Za-z0-9+/]{12,}");
        assertTrue(secret.matcher("nk_" + "Ab3dE5gH" + "_" + "0123456789abcdef").find());
        assertTrue(secret.matcher("Basic " + "a2ltOnNlY3JldA==").find());
        for (String page : new String[] {KO, EN, "express-migration.md", "en/express-migration.md"}) {
            Matcher m = secret.matcher(doc(page));
            assertFalse(page, m.find());
        }
    }

    // OPS-AUTH-035 AC-7
    @Test
    public void OPS_AUTH_035_AC7_userNameWithAColon() throws IOException {
        statements("OPS-AUTH-035 AC-7");
    }
}
