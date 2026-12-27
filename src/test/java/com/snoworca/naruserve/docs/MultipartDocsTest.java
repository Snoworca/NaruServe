package com.snoworca.naruserve.docs;

import static com.snoworca.naruserve.docs.WaveFiveDocsTest.contains;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.doc;
import static com.snoworca.naruserve.docs.WaveFiveDocsTest.lineWith;
import static org.junit.Assert.assertEquals;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** Limits, disk space and failure clean-up of large uploads in multipart.md and defaults.md, in both languages. */
// @req OPS-MULTIPART-002
public final class MultipartDocsTest {

    private static final String KO = "multipart.md";
    private static final String EN = "en/multipart.md";

    private static String large(String page) throws IOException {
        return ReleaseNotesDocsTest.section(doc(page), page.equals(KO) ? "## 큰 파일 업로드" : "## Large uploads");
    }

    private static String cleanup(String page) throws IOException {
        return ReleaseNotesDocsTest.section(doc(page), page.equals(KO) ? "## 임시 파일 정리" : "## Temporary-file cleanup");
    }

    private static String uploadFileBlock(String page) throws IOException {
        String text = doc(page);
        String block = text.substring(text.indexOf("public interface UploadFile"));
        return block.substring(0, block.indexOf("```"));
    }

    // OPS-MULTIPART-002 AC-1, OPS-MULTIPART-002 AC-7
    @Test
    public void OPS_MULTIPART_002_AC1_limitsTypesAndDefaultsInBothLanguages() throws IOException {
        for (String page : new String[] {KO, EN}) {
            boolean ko = page.equals(KO);
            String m = doc(page);
            contains(page, lineWith(m, "| `tempDirectory`"), "`java.io.tmpdir`", "Android", ko ? "캐시 폴더" : "cache directory");
            contains(page, lineWith(m, "| `maxFileSize`"), "32 MiB", "`1..1099511627776` (1 TiB)", "`413`");
            contains(page, lineWith(m, "| `maxRequestSize`"), "64 MiB", "`1..1099511627776` (1 TiB)", "`413`");
            contains(page, lineWith(m, "| `maxParts`"), "20", "`1..10000`", "`413`");
            contains(page, lineWith(m, "| `memoryThreshold`"), "64 KiB", "`1..16777216` (16 MiB)");
            contains(page, lineWith(m, ko ? "무제한 설정 허용 여부" : "Unlimited values"), "`IllegalArgumentException`",
                    ko ? "허용하지 않습니다" : "unsupported");
            contains(page, lineWith(m, ko ? "`req.parts()`는" : "`req.parts()` returns"), "`List<UploadFile>`",
                    ko ? "텍스트 필드까지 포함" : "text fields included");
            contains(page, lineWith(m, ko ? "- 텍스트 필드(" : "- Text parts without"), "formLimit", "1 MiB", "413",
                    ko ? "메모리" : "memory");
            contains(page, lineWith(m, "| `bytes()`"), "8 MiB", "`IllegalStateException`");
            contains(page, lineWith(cleanup(page), ko ? "임시 파일은 요청이 끝날 때" : "Temporary files are deleted"), "`save()`",
                    "`413`", "`shutdown`", ko ? "끊었을 때" : "disconnect", ko ? "요청이 끝날 때" : "when the request ends");
        }
        assertEquals("one UploadFile block", uploadFileBlock(KO), uploadFileBlock(EN));
        assertEquals("the block declares what the interface declares", declarations(source("UploadFile")),
                declarations(uploadFileBlock(KO)));
    }

    /** Java source without its comments, on one line. */
    private static String declarations(String java) {
        return java.replaceAll("(?s)/\\*.*?\\*/|//[^\n]*", " ").replaceAll("\\s+", " ").trim();
    }

    private static String source(String type) throws IOException {
        String text = new String(Files.readAllBytes(new File(System.getProperty("naruserve.rootDir"),
                "NaruServe-api/src/main/java/com/snoworca/naruserve/" + type + ".java").toPath()), StandardCharsets.UTF_8);
        return text.substring(text.indexOf("public interface " + type));
    }

    // OPS-MULTIPART-002 AC-2, OPS-MULTIPART-002 AC-7: WaveSixDocsTest compares the Korean rows with the code
    @Test
    public void OPS_MULTIPART_002_AC2_defaultsRowsStateOneTebibyte() throws IOException {
        contains("defaults.md", lineWith(doc("defaults.md"), "| 업로드 파일 하나 |"), "| 32 MiB | 1 TiB | `413` |");
        contains("defaults.md", lineWith(doc("defaults.md"), "| 업로드 요청 전체 |"), "| 64 MiB | 1 TiB | `413` |");
        contains("en/defaults.md", lineWith(doc("en/defaults.md"), "| One uploaded file |"), "| 32 MiB | 1 TiB | `413` |");
        contains("en/defaults.md", lineWith(doc("en/defaults.md"), "| Entire upload request |"), "| 64 MiB | 1 TiB | `413` |");
    }

    // OPS-MULTIPART-002 AC-3, OPS-MULTIPART-002 AC-7
    @Test
    public void OPS_MULTIPART_002_AC3_diskSpaceOfLargeUploads() throws IOException {
        contains(KO, lineWith(large(KO), "**디스크 공간**"), "`memoryThreshold`를 넘는 파일 파트", "`tempDirectory`",
                "요청이 끝나거나 `save`가 성공할 때까지", "복사", "동시에", "동시 업로드", "더해집니다");
        contains(EN, lineWith(large(EN), "**Disk space**"), "file part above `memoryThreshold`", "`tempDirectory`",
                "until the request ends or `save` succeeds", "copies", "at the same time", "Concurrent uploads add up");
    }

    // OPS-MULTIPART-002 AC-4, OPS-MULTIPART-002 AC-7: the example sets a directory and leaves room for the overhead
    @Test
    public void OPS_MULTIPART_002_AC4_tempDirectoryAndRoomForTheOverhead() throws IOException {
        contains(KO, lineWith(large(KO), "**임시 폴더**"), "작거나", "메모리", "`tempDirectory`");
        contains(EN, lineWith(large(EN), "**Temporary directory**"), "small", "memory", "`tempDirectory`");
        contains(KO, lineWith(large(KO), "**요청 한도**"), "`maxRequestSize`", "`maxFileSize`보다", "구분자", "파트 헤더",
                "다른 파트", "같은 값이면", "들어가지 않습니다");
        contains(EN, lineWith(large(EN), "**Request limit**"), "`maxRequestSize`", "larger than `maxFileSize`",
                "delimiters", "part headers", "other parts", "equal limits", "does not fit");
        for (String page : new String[] {KO, EN}) {
            for (String lang : new String[] {"java", "kotlin"}) {
                List<String> examples = new ArrayList<>(ReadmeDocsTest.blocks(large(page), lang));
                assertEquals(page + " " + lang, 1, examples.size());
                contains(page + " " + lang, examples.get(0), "app.multipart", "maxFileSize(10L * 1024 * 1024 * 1024)",
                        "maxRequestSize(10L * 1024 * 1024 * 1024 + 2L * 1024 * 1024)", "tempDirectory(spoolDir)");
            }
        }
    }

    // OPS-MULTIPART-002 AC-5, OPS-MULTIPART-002 AC-7: the linked sections exist
    @Test
    public void OPS_MULTIPART_002_AC5_bodyStreamNeedsNoTemporaryCopy() throws IOException {
        contains(KO, lineWith(large(KO), "`req.bodyStream(maxBytes)`"), "임시 복사본 없이", "요청 본문 그대로",
                "(request.md#원시-본문-스트림)");
        contains("request.md", doc("request.md"), "\n## 원시 본문 스트림\n");
        contains(EN, lineWith(large(EN), "`req.bodyStream(maxBytes)`"), "without a temporary copy", "raw request body",
                "(request.md#raw-body-stream)");
        contains("en/request.md", doc("en/request.md"), "\n## Raw body stream\n");
    }

    // OPS-MULTIPART-002 AC-6, OPS-MULTIPART-002 AC-7
    @Test
    public void OPS_MULTIPART_002_AC6_whatAFailureLeavesBehind() throws IOException {
        contains(KO, lineWith(cleanup(KO), "디스크가 가득 차"), "`500`", "그 요청의 임시 파일을 모두 지웁니다");
        contains(EN, lineWith(cleanup(EN), "a full disk"), "`500`", "every temporary file of the request is deleted");
        contains(KO, lineWith(cleanup(KO), "복사하다 실패하면"), "`save(dest)`", "예외를 그대로 다시 던집니다",
                "호출 전에 없던 `dest`는 지우고", "이미 있던 `dest`는 복사가 멈춘 상태 그대로");
        contains(EN, lineWith(cleanup(EN), "fails while copying"), "`save(dest)`", "rethrows the exception",
                "deletes `dest` if it did not exist before the call", "as the copy left it");
        contains(KO, lineWith(cleanup(KO), "같은 `dest`에"), "동시에 저장하지 마세요");
        contains(EN, lineWith(cleanup(EN), "to the same `dest`"), "at the same time");
    }
}
