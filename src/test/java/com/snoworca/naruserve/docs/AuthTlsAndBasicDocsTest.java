package com.snoworca.naruserve.docs;

import static com.snoworca.naruserve.docs.WaveFiveDocsTest.contains;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.doc;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.lineWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.List;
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

    private static String basic(String page) throws IOException {
        return ReleaseNotesDocsTest.section(doc(page), "### "
                + (page.equals(KO) ? "이름 붙인 경로의 Basic: basicAuth" : "Basic on named paths: basicAuth"));
    }

    // OPS-AUTH-035 AC-1: what Basic needs, what its two parts are, and where it is never read
    @Test
    public void OPS_AUTH_035_AC1_whatBasicIsAndWhere() throws IOException {
        contains(KO, basic(KO), "기본은 꺼짐이고, `.apiKeys(store)`가 있어야 합니다.",
                "사용자 이름은 키 소유자의 이름이고 비밀번호는 API 키입니다. 계정 비밀번호는 받지 않습니다(401 `invalid_api_key`).",
                "`build()`가 거부하는 접두사:", "`/`로 시작하지 않는 값", "ASCII가 아닌 문자나 공백", "`?`, `#`, `%`", "`.`·`..` 세그먼트",
                "auth 마운트(기본 `/auth`) 안의 경로", "모든 경로가 공개인 접두사(`.permitPrefix` 안이거나 `.protectOnly` 범위 밖)",
                "auth 마운트의 엔드포인트, 관리 엔드포인트, WebSocket upgrade는 접두사가 `\"/\"`여도 Basic을 받지 않습니다.");
        contains(EN, basic(EN), "It is off by default and needs `.apiKeys(store)`.",
                "The user name is the key owner's and the password is an API key. The account password is never accepted "
                        + "(401 `invalid_api_key`).",
                "`build()` refuses a prefix that", "does not start with `/`", "a space or a character outside ASCII",
                "`?`, `#` or `%`", "a `.` or `..` segment", "lies in the auth mount (default `/auth`)",
                "names only public paths (inside `.permitPrefix`, or outside every `.protectOnly` prefix)",
                "The endpoints of the auth mount, the admin endpoints and WebSocket upgrades never accept Basic, also "
                        + "under the prefix `\"/\"`.");
    }

    // OPS-AUTH-035 AC-2: the cookie rule, the challenge, the secure transport and the Origin rule
    @Test
    public void OPS_AUTH_035_AC2_rulesOfABasicRequest() throws IOException {
        String challenge = "`Basic realm=\"NaruServe\", charset=\"UTF-8\"`";
        contains(KO, lineWith(basic(KO), "**`naru_at` 쿠키와 함께:**"),
                "COOKIE·BOTH 모드에서 Basic과 `naru_at` 쿠키를 함께 보내면 400 `invalid_request`입니다.",
                "HEADER 모드는 쿠키를 읽지 않으므로 Basic만으로 판정합니다.");
        contains(KO, lineWith(basic(KO), "**챌린지:**"), challenge, "이름 붙인 경로의 401에만", "다른 경로의 401에는 붙지 않으므로");
        contains(KO, lineWith(basic(KO), "**보안 연결:**"), "PROD에서 로컬이 아닌 평문 요청은 403 `insecure_transport`이고",
                "자격 증명을 읽지 않습니다");
        contains(KO, lineWith(basic(KO), "**Origin:**"), "쓰기는 모든 전달 모드에서 출처를 검사합니다.",
                "CSRF 토큰은 필요 없습니다.",
                "GET·HEAD·OPTIONS가 아닌 요청에 `Origin`이 있으면 요청 자신의 출처이거나 `.trustedOrigins(...)`에 있어야 하고, "
                        + "아니면(`null` 포함) 403 `csrf_failed`입니다.", "`Origin`이 없는 요청은 통과합니다.");
        contains(EN, lineWith(basic(EN), "**With a `naru_at` cookie:**"),
                "In COOKIE and BOTH mode, Basic together with a `naru_at` cookie is 400 `invalid_request`.",
                "HEADER mode does not read the cookie, so Basic alone decides.");
        contains(EN, lineWith(basic(EN), "**Challenge:**"), challenge, "only on a named path",
                "A 401 on any other path does not carry it, so");
        contains(EN, lineWith(basic(EN), "**Secure transport:**"),
                "In PROD a plain-text request that is not local is 403 `insecure_transport`", "the credential is not read");
        contains(EN, lineWith(basic(EN), "**Origin:**"), "so a write checks its origin in every transport mode.",
                "No CSRF token is needed.",
                "When a request other than GET, HEAD and OPTIONS carries an `Origin`, it must be the request's own origin or "
                        + "listed in `.trustedOrigins(...)`; any other value, `null` included, is 403 `csrf_failed`.",
                "A request without an `Origin` passes.");
    }

    // OPS-AUTH-035 AC-3: the builder rows, the Origin section and the Javadoc
    @Test
    public void OPS_AUTH_035_AC3_trustedOriginsServeBasicWrites() throws IOException {
        contains(KO, lineWith(doc(KO), "| `.basicAuth(prefix...)` |"), "(#이름-붙인-경로의-basic-basicauth)");
        contains(EN, lineWith(doc(EN), "| `.basicAuth(prefix...)` |"), "(#basic-on-named-paths-basicauth)");
        contains(KO, lineWith(doc(KO), "| `.trustedOrigins(origin...)` |"), "모든 전달 모드에서 Basic 쓰기가 받아들이는 출처이기도");
        contains(EN, lineWith(doc(EN), "| `.trustedOrigins(origin...)` |"), "in every transport mode, send Basic writes");
        contains(KO, section(KO, "Origin 검사와 trustedOrigins", ""), "`.trustedOrigins(...)`는 모든 전달 모드(HEADER 포함)에서 Basic "
                + "쓰기에도 쓰입니다.");
        contains(EN, section(EN, "", "Origin check and trustedOrigins"),
                "`.trustedOrigins(...)` also serves Basic writes, in every transport mode (HEADER included).");
        String auth = ReadmeDocsTest.read(
                "NaruServe-api/src/main/java/com/snoworca/naruserve/utils/auth/Auth.java").replaceAll("\\s+\\* ?", " ");
        contains("Javadoc", auth, "every transport reads it for writes authenticated by Basic ({@link #basicAuth})");
    }

    // OPS-AUTH-035 AC-4
    @Test
    public void OPS_AUTH_035_AC4_csrfOfEveryUnsafeMethod() throws IOException {
        contains(KO, section(KO, "CSRF: 쿠키 모드의 쓰기", ""),
                "`naru_at` 쿠키로 인증한 GET·HEAD·OPTIONS가 아닌 모든 메서드의 요청", "`X-CSRF-Token`",
                "통과합니다. GET·HEAD·OPTIONS, Bearer 요청, API 키 요청, Basic 요청은 검사하지 않습니다(");
        contains(EN, section(EN, "", "CSRF: cookie-mode writes"),
                "a request of any method except GET, HEAD and OPTIONS, authenticated by the `naru_at` cookie", "`X-CSRF-Token`",
                "family. GET, HEAD and OPTIONS, Bearer requests, API-key requests and Basic requests are not checked (");
        contains(KO, lineWith(doc(KO), "| `X-CSRF-Token` |"), "쿠키로 인증한 쓰기(GET·HEAD·OPTIONS가 아닌 모든 메서드)");
        contains(EN, lineWith(doc(EN), "| `X-CSRF-Token` |"),
                "cookie-authenticated writes (every method except GET, HEAD and OPTIONS)");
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
        for (String page : new String[] {KO, EN}) {
            boolean ko = page.equals(KO);
            contains(page, lineWith(basic(page), ko ? "Express 대응: " : "Express counterpart: "), "`express-basic-auth`",
                    ko ? "(#쿠키-웹-페이지와-basic-경로)" : "(#cookie-web-pages-and-a-basic-path)");
            String example = example(page, "쿠키 웹 페이지와 Basic 경로", "Cookie web pages and a Basic path");
            for (String lang : new String[] {"java", "kotlin"}) {
                List<String> blocks = ReadmeDocsTest.blocks(example, lang);
                assertEquals(page + " " + lang, 1, blocks.size());
                contains(page, blocks.get(0), ".transport(TokenTransport.COOKIE)", ".basicAuth(\"/dav\")", "\"/api/files\"",
                        "\"/dav/*path\"");
            }
            contains("migration", lineWith(doc(ko ? "express-migration.md" : "en/express-migration.md"), "express-basic-auth"),
                    ".apiKeys(store).basicAuth(\"/dav\")`", ko ? "계정 비밀번호가 아니라 API 키" : "an API key, not the account password",
                    ko ? "(auth.md#이름-붙인-경로의-basic-basicauth)" : "(auth.md#basic-on-named-paths-basicauth)");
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
        contains(KO, lineWith(basic(KO), "**콜론이 든 사용자 이름:**"), "첫 콜론에서 나누므로",
                "이름에 `:`이 있는 소유자는 Basic을 쓸 수 없습니다.", "`Authorization: ApiKey <키>`");
        contains(EN, lineWith(basic(EN), "**A user name with a colon:**"), "is split at its first colon",
                "an owner whose user name holds a `:` cannot use Basic.", "`Authorization: ApiKey <key>`");
    }
}
