package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.regex.Pattern;
import org.junit.Test;

/** The release notes of 0.14.0 in English and Korean (OPS-REL-030). */
public class ReleaseNotes0140DocsTest {

    private static final String NOTES = "docs/release/0.14.0-release-notes.md";
    private static final String NOTES_KO = "docs/release/0.14.0-release-notes.ko.md";

    // OPS-REL-030 AC-5
    @Test
    public void OPS_REL_030_AC5_bothLanguagesLinkEachOtherAndStateTheSame() throws IOException {
        String english = ReadmeDocsTest.read(NOTES);
        String korean = ReadmeDocsTest.read(NOTES_KO);
        assertTrue(english.contains("\nEnglish | [한국어](0.14.0-release-notes.ko.md)\n"));
        assertTrue(korean.contains("\n[English](0.14.0-release-notes.md) | 한국어\n"));
        ReleaseNotesDocsTest.assertMirrored(english, korean);
        ReleaseNotesDocsTest.assertLinks(NOTES);
        ReleaseNotesDocsTest.assertLinks(NOTES_KO);
    }

    // OPS-REL-030 AC-5, MIG-REL-001 AC-5
    @Test
    public void OPS_REL_030_AC5_theCoordinateChangeAndItsEffectsAreStated() throws IOException {
        String[][] pages = {
            {NOTES, "The public API, the defaults, the packages and the class names are those of 0.13.2",
                "An Android app with `naruserve` alone logs to Logcat", "Remove the six former dependencies from `pom.xml`",
                "**Change the coordinates yourself.** The six former artifacts end with 0.13.2",
                "`Could not find com.snoworca.naruserve:naruserve-gson:0.14.0`"},
            {NOTES_KO, "공개 API, 기본값, 패키지, 클래스 이름은 0.13.2와 같으므로", "Android 앱이 `naruserve`만 넣어도 로그가 Logcat에 남습니다",
                "`pom.xml`에서 옛 여섯 의존성을 지우고", "**좌표는 직접 바꿔야 합니다.** 옛 여섯 아티팩트는 0.13.2가 마지막입니다",
                "`Could not find com.snoworca.naruserve:naruserve-gson:0.14.0`"}};
        for (String[] page : pages) {
            String notes = ReadmeDocsTest.read(page[0]);
            ReadmeDocsTest.assertUpgradeTable(page[0], notes);
            for (int i = 1; i < page.length; i++) {
                assertTrue(page[0] + " lacks " + page[i], notes.contains(page[i]));
            }
        }
    }

    // OPS-REL-030 AC-4: OPS_REL_023_AC2 checks the notes once the version is published
    @Test
    public void OPS_REL_030_AC4_noNoteClaimsThatTheVersionIsPublished() throws IOException {
        for (String page : new String[] {NOTES, NOTES_KO}) {
            assertFalse(page, !ReadmeDocsTest.released() && Pattern.compile("(?i)maven central|github\\.com|sonatype")
                    .matcher(ReadmeDocsTest.read(page)).find());
        }
    }
}
