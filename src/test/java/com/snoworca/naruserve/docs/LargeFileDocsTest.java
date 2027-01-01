package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.Test;

/** TLS on the TinyHttpd adapter, raw body limits, preconditions and transfer rates in the pages of both languages. */
// @req OPS-ENGINE-003
// @req OPS-DX-012
// @req OPS-DX-014
// @req OPS-DX-015
public final class LargeFileDocsTest {

    private static final DocsStatements STATEMENTS = new DocsStatements("large-file-server.txt");

    /** Every guide page of both languages and both READMEs. */
    private static List<String> guides() {
        List<String> pages = new ArrayList<>(Arrays.asList("README.md", "README.ko.md", "docs/api/README.md", "docs/api/en/README.md"));
        for (String page : GuideConsistencyDocsTest.pages()) {
            pages.add(page);
            pages.add("en/" + page);
        }
        return pages;
    }

    private static String section(String page, String ko, String en) throws IOException {
        return ReleaseNotesDocsTest.section(DocsStatements.page(page), page.startsWith("en/") ? en : ko);
    }

    /** The one Java and the one Kotlin block of the section are those {@code criterion} has. */
    private static void examples(String criterion, String page, String ko, String en) throws IOException {
        for (String p : new String[] {page, "en/" + page}) {
            for (String language : new String[] {"java", "kotlin"}) {
                STATEMENTS.assertCode(criterion, language, p, section(p, ko, en));
            }
        }
    }

    /**
     * The other lines of the pages that speak of the limits, the status codes, the server options,
     * the conditional headers or the transfer rate, so that no second place contradicts the ones the criteria name.
     */
    @Test
    public void OPS_ENGINE_003_OPS_DX_012_OPS_DX_014_OPS_DX_015_noOtherPlaceSaysSomethingElse() throws IOException {
        new DocsStatements("large-file-server-repeated.txt").assertAllStated();
    }

    // OPS-ENGINE-003 AC-1
    @Test
    public void OPS_ENGINE_003_AC1_whatTheAdapterServesAndWhatStaysTheSame() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-1", "defaults.md", "en/defaults.md", "app.md", "en/app.md");
    }

    // OPS-ENGINE-003 AC-2
    @Test
    public void OPS_ENGINE_003_AC2_oneListenerRedirectAndCertificate() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-2", "app.md", "en/app.md");
    }

    // OPS-ENGINE-003 AC-3: the Java block compiles in DocsExamplesCompileTest, TlsDocsKotlinTest runs the Kotlin block
    @Test
    public void OPS_ENGINE_003_AC3_aTlsAppInJavaAndKotlinNextToExpress() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-3", "app.md", "en/app.md", "express-migration.md", "en/express-migration.md");
        examples("OPS-ENGINE-003 AC-3", "app.md", "## TLS로 서비스하기", "## Serving over TLS");
    }

    // OPS-REL-030 AC-2 (replaces OPS-ENGINE-003 AC-4): naruserve holds the adapter since 0.14.0
    @Test
    public void OPS_REL_030_AC2_aTlsAppNeedsNaruserveOnly() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-4", "app.md", "en/app.md", "README.md", "README.ko.md");
    }

    /** Wording that denies TLS on the adapter or puts it after v1. */
    private static final Pattern NO_TLS = Pattern.compile("(?i)(TLS|WSS|HTTPS).*(post-v1|v1 이후|v1 범위 밖|not supported|지원하지 않)"
            + "|(post-v1|v1 이후).*(TLS|WSS|HTTPS)|(adapter|engine) has no (v1 |own )?(TLS|HTTPS|WSS)|TLS 리스너를 열지|(TLS|HTTPS|WSS) 리스너가 없");

    // OPS-ENGINE-003 AC-5: ApiMarkersDocsTest checks the entries the post-v1 list still has
    @Test
    public void OPS_ENGINE_003_AC5_noPageDeniesTlsOnTheAdapter() throws IOException {
        for (String old : new String[] {"- **TLS**: v1에서 TLS 리스너를 열지 않습니다.", "the TinyHttpd adapter has no v1 TLS listener.",
            "TinyHttpd TLS/WSS is post-v1 because", "TinyHttpd 어댑터의 TLS/WSS는 v1 이후 항목이며"}) {
            assertTrue(old, NO_TLS.matcher(old).find());
        }
        List<String> found = new ArrayList<>();
        for (String page : guides()) {
            for (String line : DocsStatements.page(page).split("\n")) {
                if (NO_TLS.matcher(line).find()) {
                    found.add(page + ": " + line);
                }
            }
        }
        assertEquals(Collections.<String>emptyList(), found);
        String postV1 = ReleaseNotesDocsTest.section(DocsStatements.page("docs/release/release-notes.md"), "## Post-v1 items");
        assertFalse(postV1, Pattern.compile("TLS|WSS|HTTPS").matcher(postV1).find());
    }

    // OPS-ENGINE-003 AC-6
    @Test
    public void OPS_ENGINE_003_AC6_aServletAppConfiguresTlsInItsContainer() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-6", "servlet.md", "en/servlet.md");
    }

    // OPS-ENGINE-003 AC-7
    @Test
    public void OPS_ENGINE_003_AC7_migrationNotes() throws IOException {
        STATEMENTS.assertStated("OPS-ENGINE-003 AC-7", "docs/release/0.13.0-release-notes.md", "docs/release/0.13.0-release-notes.ko.md");
    }

    // OPS-DX-012 AC-1: DocsExamplesCompileTest compiles the Java block, RawRequestDocsKotlinTest runs the Kotlin one
    @Test
    public void OPS_DX_012_AC1_theRawBodyStream() throws IOException {
        STATEMENTS.assertStated("OPS-DX-012 AC-1", "request.md", "en/request.md", "express-migration.md",
                "en/express-migration.md");
        examples("OPS-DX-012 AC-1", "request.md", "## 원시 본문 스트림", "## Raw body stream");
    }

    // OPS-DX-012 AC-2
    @Test
    public void OPS_DX_012_AC2_theRawBodyLimitNextToTheLimitsInMemory() throws IOException {
        STATEMENTS.assertStated("OPS-DX-012 AC-2", "app.md", "en/app.md");
        examples("OPS-DX-012 AC-2", "app.md", "## 원시 본문 한도", "## Raw body limit");
    }

    // OPS-DX-012 AC-3
    @Test
    public void OPS_DX_012_AC3_theBodyRowsOfTheDefaults() throws IOException {
        STATEMENTS.assertStated("OPS-DX-012 AC-3", "defaults.md", "en/defaults.md");
    }

    // OPS-DX-012 AC-4: LargeTransferProxyDocsKotlinTest runs the Kotlin block
    @Test
    public void OPS_DX_012_AC4_aProxyMountForLargeTransfers() throws IOException {
        STATEMENTS.assertStated("OPS-DX-012 AC-4", "proxy.md", "en/proxy.md");
        examples("OPS-DX-012 AC-4", "proxy.md", "## 큰 파일을 주고받는 마운트", "## Mounts for large transfers");
    }

    // OPS-DX-012 AC-5
    @Test
    public void OPS_DX_012_AC5_theResetAfterA413() throws IOException {
        STATEMENTS.assertStated("OPS-DX-012 AC-5", "request.md", "en/request.md");
    }

    // OPS-DX-012 AC-6: DocsExamplesCompileTest and KotlinDocsMarkersTest hold the rules for the blocks
    @Test
    public void OPS_DX_012_AC6_theEnglishPagesStateTheSameFacts() throws IOException {
        STATEMENTS.assertMirrored("OPS-DX-012", 5);
        for (String page : guides()) {
            for (String line : DocsStatements.page(page).split("\n")) {
                assertFalse(page + " still gives the former maximum: " + line, line.contains("1073741824")
                        && (line.contains("rawBodyLimit") || line.contains("bodyStream") || line.contains("bodyLimit")));
            }
        }
    }

    // OPS-DX-014 AC-1
    @Test
    public void OPS_DX_014_AC1_theConditionalRequestTable() throws IOException {
        for (String page : new String[] {"static.md", "en/static.md"}) { // the order of the rows is that of the evaluation
            STATEMENTS.assertWhole("OPS-DX-014 AC-1", page,
                    section(page, "## Range와 조건부 요청", "## Range and conditional requests"));
        }
    }

    // OPS-DX-014 AC-2
    @Test
    public void OPS_DX_014_AC2_theFailedPreconditionOfAFileAnswer() throws IOException {
        STATEMENTS.assertStated("OPS-DX-014 AC-2", "response.md", "en/response.md");
    }

    // OPS-DX-014 AC-3
    @Test
    public void OPS_DX_014_AC3_whatCheckPreconditionsCompares() throws IOException {
        STATEMENTS.assertStated("OPS-DX-014 AC-3", "request.md", "en/request.md");
    }

    // OPS-DX-014 AC-4: LargeFileDocsKotlinTest runs the Kotlin block
    @Test
    public void OPS_DX_014_AC4_putAndDeleteUnderTheLockOfTheApp() throws IOException {
        STATEMENTS.assertStated("OPS-DX-014 AC-4", "request.md", "en/request.md");
        examples("OPS-DX-014 AC-4", "request.md", "## 바꾸기 전에 조건 확인", "## Checking preconditions before a change");
    }

    // OPS-DX-014 AC-5
    @Test
    public void OPS_DX_014_AC5_expressHasNoMethodForPreconditions() throws IOException {
        STATEMENTS.assertStated("OPS-DX-014 AC-5", "express-migration.md", "en/express-migration.md");
    }

    // OPS-DX-014 AC-6: DocsExamplesCompileTest and KotlinDocsMarkersTest hold the rules for the blocks
    @Test
    public void OPS_DX_014_AC6_theEnglishPagesStateTheSameFacts() throws IOException {
        STATEMENTS.assertMirrored("OPS-DX-014", 5);
    }

    // OPS-DX-015 AC-1
    @Test
    public void OPS_DX_015_AC1_whatTheResponseMethodsCover() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-1", "response.md", "en/response.md");
    }

    // OPS-DX-015 AC-2
    @Test
    public void OPS_DX_015_AC2_whatTheRequestMethodsCover() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-2", "request.md", "en/request.md");
    }

    // OPS-DX-015 AC-3
    @Test
    public void OPS_DX_015_AC3_theAccuracyAndTheTimeLimits() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-3", "response.md", "en/response.md", "request.md", "en/request.md");
    }

    // OPS-DX-015 AC-4
    @Test
    public void OPS_DX_015_AC4_whenTheListenerIsCalled() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-4", "response.md", "en/response.md", "request.md", "en/request.md");
    }

    // OPS-DX-015 AC-5
    @Test
    public void OPS_DX_015_AC5_whatAThrottledResponseCosts() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-5", "response.md", "en/response.md");
    }

    // OPS-DX-015 AC-6
    @Test
    public void OPS_DX_015_AC6_expressHasNoMethodsForThem() throws IOException {
        STATEMENTS.assertStated("OPS-DX-015 AC-6", "express-migration.md", "en/express-migration.md");
    }

    // OPS-DX-015 AC-7: DocsExamplesCompileTest compiles the Java blocks, LargeFileDocsKotlinTest runs the Kotlin ones
    @Test
    public void OPS_DX_015_AC7_bothPairsHaveExamplesInBothLanguages() throws IOException {
        STATEMENTS.assertMirrored("OPS-DX-015", 6);
        examples("OPS-DX-015 AC-1", "response.md", "## 전송 속도와 진행 상황", "## Transfer rate and progress");
        examples("OPS-DX-015 AC-2", "request.md", "## 업로드 속도와 진행 상황", "## Upload rate and progress");
    }
}
