package com.snoworca.naruserve.docs;

import static com.snoworca.naruserve.docs.WaveFiveDocsTest.contains;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.doc;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.lineWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
import org.junit.Test;

/** The adapter's own TLS and Basic on named paths in the auth pages of both languages. */
// @req OPS-AUTH-034
public final class AuthTlsAndBasicDocsTest {

    private static final String KO = "auth.md";
    private static final String EN = "en/auth.md";

    private static String section(String page, String ko, String en) throws IOException {
        return ReleaseNotesDocsTest.section(doc(page), "## " + (page.equals(KO) ? ko : en));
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

    // OPS-AUTH-034 AC-3: the four ways stand, numbered, in the paragraph of the secure-transport rule
    @Test
    public void OPS_AUTH_034_AC3_fourWaysNextToTheRule() throws IOException {
        contains(KO, lineWith(transport(KO), "**LAN이나 기기에서 부를 때:**"),
                "TinyHttpd 엔진은 `TlsConfig`를 주지 않으면 평문 HTTP로 서비스하므로", "방법은 넷입니다.",
                "① 어댑터 자체에서 HTTPS로 서비스합니다: `new TinyHttpdAdapter(TlsConfig)`",
                "② TLS를 끝내는 리버스 프록시(nginx 등)를 앞에 두고 `app.trustProxyHops(1)`(또는 `app.trustProxyCidrs(...)`)을 켭니다.",
                "③ TLS가 없는 LAN·기기 서버라면 빌더에 `.allowInsecureTransport(",
                "④ 내 PC에서만 시험한다면 `.mode(AuthMode.DEV)`");
        contains(EN, lineWith(transport(EN), "**Calling it from a LAN or a device:**"),
                "the TinyHttpd engine serves plain HTTP unless it gets a `TlsConfig`", "There are four ways out.",
                "1. Serve HTTPS on the adapter itself: `new TinyHttpdAdapter(TlsConfig)`",
                "2. Put a TLS-terminating reverse proxy (nginx or similar) in front and call `app.trustProxyHops(1)` "
                        + "(or `app.trustProxyCidrs(...)`).",
                "3. For a LAN or device server without TLS, give the builder `.allowInsecureTransport(",
                "4. For tests on your own machine, `.mode(AuthMode.DEV)`");
    }

    // OPS-AUTH-034 AC-3: a PROD auth app on the TLS adapter, with no way around the rule; DocsExamplesCompileTest
    // compiles the block
    @Test
    public void OPS_AUTH_034_AC3_aProdAppOnTheTlsAdapter() throws IOException {
        for (String page : new String[] {KO, EN}) {
            String example = example(page, "어댑터 자체 TLS로 PROD auth", "PROD auth over the adapter's own TLS");
            contains(page, transport(page),
                    page.equals(KO) ? "[예제](#어댑터-자체-tls로-prod-auth)" : "[example](#prod-auth-over-the-adapters-own-tls)");
            List<String> java = ReadmeDocsTest.blocks(example, "java");
            assertEquals(page, 1, java.size());
            contains(page, java.get(0), "TlsConfig.builder().keyStore(", "RestApp.create(new TinyHttpdAdapter(tls))",
                    "app.use(auth);", "Auth.builder(System.getenv(\"JWT_SECRET\")).build()", "app.listen(");
            for (String other : new String[] {"AuthMode.DEV", "allowInsecureTransport", "trustProxy"}) {
                assertFalse(page + " needs no " + other, java.get(0).contains(other));
            }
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
        contains(KO, lineWith(section(KO, "평문 전송 허용: allowInsecureTransport", ""), "유일한 스위치"),
                "가능하면 HTTPS로 서비스하고", "`new TinyHttpdAdapter(TlsConfig)`", "(#보안-연결-규칙)");
        contains(EN, lineWith(section(EN, "", "Plain-text transport: allowInsecureTransport"), "the only switch"),
                "Serve HTTPS instead when you can", "`new TinyHttpdAdapter(TlsConfig)`", "(#the-secure-transport-rule)");
    }
}
