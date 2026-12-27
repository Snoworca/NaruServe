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

    /** {@code expected} is a whole paragraph of the Basic section, so that no statement of it changes unnoticed. */
    private static void paragraph(String page, String expected) throws IOException {
        assertTrue(page + " lacks the paragraph: " + expected, ("\n" + basic(page) + "\n").contains("\n" + expected + "\n"));
    }

    // OPS-AUTH-035 AC-1: what Basic needs, what its two parts are, and where it is never read
    @Test
    public void OPS_AUTH_035_AC1_whatBasicIsAndWhere() throws IOException {
        paragraph(KO,
                "`.basicAuth(prefix...)`는 각 접두사와 그 아래 전부에서 `Authorization: Basic`을 받습니다. 사용자 이름과 비밀번호만 아는 "
                        + "클라이언트(WebDAV 클라이언트, 파일 관리자)를 위한 것입니다. 기본은 꺼짐이고, `.apiKeys(store)`가 있어야 합니다. 사용자 이름은 키 "
                        + "소유자의 이름이고 비밀번호는 API 키입니다. 계정 비밀번호는 받지 않습니다(401 `invalid_api_key`). 그 뒤로 키는 키 스킴과 똑같이 "
                        + "동작합니다. 만료, 스코프, IP 제한이 같습니다([API 키 인증](#api-키-인증)).");
        paragraph(KO,
                "**받는 곳:** `build()`가 거부하는 접두사: `/`로 시작하지 않는 값, ASCII가 아닌 문자나 공백이 든 값, `?`, `#`, `%`가 든 값, "
                        + "`.`·`..` 세그먼트가 든 값, auth 마운트(기본 `/auth`) 안의 경로, 모든 경로가 공개인 접두사(`.permitPrefix` 안이거나 "
                        + "`.protectOnly` 범위 밖). auth 마운트의 엔드포인트, 관리 엔드포인트, WebSocket upgrade는 접두사가 `\"/\"`여도 Basic을 "
                        + "받지 않습니다. 그 밖의 경로에서 Basic 헤더는 자격 증명이 아닙니다.");
        paragraph(EN,
                "`.basicAuth(prefix...)` accepts `Authorization: Basic` at each prefix and everything "
                        + "below it, for clients that know only a user name and a password (a WebDAV client, a file "
                        + "manager). It is off by default and needs `.apiKeys(store)`. The user name is the key "
                        + "owner's and the password is an API key. The account password is never accepted (401 "
                        + "`invalid_api_key`). The key then works as in the key scheme: the same expiry, scopes and "
                        + "per-IP limit ([API key authentication](#api-key-authentication)).");
        paragraph(EN,
                "**Where:** `build()` refuses a prefix that does not start with `/`, holds a space or a "
                        + "character outside ASCII, holds `?`, `#` or `%`, holds a `.` or `..` segment, lies in the "
                        + "auth mount (default `/auth`) or names only public paths (inside `.permitPrefix`, or "
                        + "outside every `.protectOnly` prefix). The endpoints of the auth mount, the admin "
                        + "endpoints and WebSocket upgrades never accept Basic, also under the prefix `\"/\"`. On "
                        + "every other path a Basic header is no credential.");
    }

    // OPS-AUTH-035 AC-2: the cookie rule, the challenge, the secure transport and the Origin rule
    @Test
    public void OPS_AUTH_035_AC2_rulesOfABasicRequest() throws IOException {
        paragraph(KO,
                "**`naru_at` 쿠키와 함께:** COOKIE·BOTH 모드에서 Basic과 `naru_at` 쿠키를 함께 보내면 400 "
                        + "`invalid_request`입니다. HEADER 모드는 쿠키를 읽지 않으므로 Basic만으로 판정합니다. (공개 경로에서는 400 대신 익명 요청이 "
                        + "됩니다.) 클라이언트마다 둘 가운데 하나만 보내므로, 한 앱이 쿠키 웹 페이지와 Basic 경로를 함께 서비스할 수 있습니다.");
        paragraph(KO,
                "**챌린지:** 이름 붙인 경로의 401에만 `WWW-Authenticate`의 다른 스킴 앞에 `Basic realm=\"NaruServe\", "
                        + "charset=\"UTF-8\"`이 붙습니다. 다른 경로의 401에는 붙지 않으므로 앱의 웹 페이지에서 브라우저의 비밀번호 창이 뜨지 않습니다.");
        paragraph(KO,
                "**보안 연결:** PROD에서 로컬이 아닌 평문 요청은 403 `insecure_transport`이고, 자격 증명을 읽지 않습니다. 챌린지도 없습니다. "
                        + "HTTPS로 서비스하세요([보안 연결 규칙](#보안-연결-규칙)).");
        paragraph(KO,
                "**Origin:** 브라우저는 Basic을 스스로 다시 보내므로, 쓰기는 모든 전달 모드에서 출처를 검사합니다. CSRF 토큰은 필요 없습니다. "
                        + "GET·HEAD·OPTIONS가 아닌 요청에 `Origin`이 있으면 요청 자신의 출처이거나 `.trustedOrigins(...)`에 있어야 하고, "
                        + "아니면(`null` 포함) 403 `csrf_failed`입니다. `Origin`이 없는 요청은 통과합니다.");
        paragraph(EN,
                "**With a `naru_at` cookie:** In COOKIE and BOTH mode, Basic together with a `naru_at` "
                        + "cookie is 400 `invalid_request`. HEADER mode does not read the cookie, so Basic alone "
                        + "decides. (On a public path the 400 becomes an anonymous request.) One app can still serve "
                        + "cookie pages and a Basic path, because each client sends only one of the two.");
        paragraph(EN,
                "**Challenge:** a 401 carries `Basic realm=\"NaruServe\", charset=\"UTF-8\"` in "
                        + "`WWW-Authenticate`, before the other schemes, only on a named path. A 401 on any other "
                        + "path does not carry it, so the browser opens no password prompt over the pages of the app.");
        paragraph(EN,
                "**Secure transport:** In PROD a plain-text request that is not local is 403 "
                        + "`insecure_transport`; the credential is not read, and there is no challenge. Serve HTTPS "
                        + "([The secure-transport rule](#the-secure-transport-rule)).");
        paragraph(EN,
                "**Origin:** browsers resend Basic by themselves, so a write checks its origin in every "
                        + "transport mode. No CSRF token is needed. When a request other than GET, HEAD and OPTIONS "
                        + "carries an `Origin`, it must be the request's own origin or listed in "
                        + "`.trustedOrigins(...)`; any other value, `null` included, is 403 `csrf_failed`. A request "
                        + "without an `Origin` passes.");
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
                "`naru_at` 쿠키로 인증한 GET·HEAD·OPTIONS가 아닌 모든 메서드의 요청(",
                "는 `X-CSRF-Token` 헤더가 `naru_csrf` 쿠키 값과 상수 시간으로 같고 그 값의 HMAC이 제시한 access 토큰의 `sub`·`fam`과 맞을 때만 "
                        + "통과합니다. 아니면 403 `csrf_failed`입니다.",
                "통과합니다. GET·HEAD·OPTIONS, Bearer 요청, API 키 요청, Basic 요청은 검사하지 않습니다(");
        contains(EN, section(EN, "", "CSRF: cookie-mode writes"),
                "a request of any method except GET, HEAD and OPTIONS, authenticated by the `naru_at` cookie (",
                ") passes only when the `X-CSRF-Token` header equals, in constant time, a `naru_csrf` cookie value whose HMAC "
                        + "matches the `sub` and `fam` of the presented access token; otherwise it is 403 `csrf_failed`.",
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
        paragraph(KO,
                "**콜론이 든 사용자 이름:** 자격 증명을 첫 콜론에서 나누므로(RFC 7617) 이름에 `:`이 있는 소유자는 Basic을 쓸 수 없습니다. 이런 소유자는 "
                        + "키를 API 키 스킴으로 보냅니다: `Authorization: ApiKey <키>`.");
        paragraph(EN,
                "**A user name with a colon:** the credential is split at its first colon (RFC 7617), so "
                        + "an owner whose user name holds a `:` cannot use Basic. Such an owner sends the key in the "
                        + "API-key scheme instead: `Authorization: ApiKey <key>`.");
    }
}
