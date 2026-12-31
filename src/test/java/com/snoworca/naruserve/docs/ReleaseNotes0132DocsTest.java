package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.regex.Pattern;
import org.junit.Test;

/** The release notes of 0.13.2 in English and Korean (OPS-REL-027). */
public class ReleaseNotes0132DocsTest {

    private static final String NOTES = "docs/release/0.13.2-release-notes.md";
    private static final String NOTES_KO = "docs/release/0.13.2-release-notes.ko.md";

    // OPS-REL-027 AC-4
    @Test
    public void OPS_REL_027_AC4_bothLanguagesLinkEachOtherAndStateTheSame() throws IOException {
        String english = ReadmeDocsTest.read(NOTES);
        String korean = ReadmeDocsTest.read(NOTES_KO);
        assertTrue(english.contains("\nEnglish | [한국어](0.13.2-release-notes.ko.md)\n"));
        assertTrue(korean.contains("\n[English](0.13.2-release-notes.md) | 한국어\n"));
        ReleaseNotesDocsTest.assertMirrored(english, korean);
        ReleaseNotesDocsTest.assertLinks(NOTES);
        ReleaseNotesDocsTest.assertLinks(NOTES_KO);
    }

    // OPS-REL-027 AC-4
    @Test
    public void OPS_REL_027_AC4_theBehaviourChangesAndTheUnchangedApiAndDependenciesAreStated() throws IOException {
        String[][] pages = {
            {NOTES, "The public API and the defaults are those of 0.13.1.", "## Behaviour changes", "No dependency changed"},
            {NOTES_KO, "공개 API와 기본값은 0.13.1과 같습니다.", "## 동작 변경", "바뀐 의존성은 없습니다"}};
        for (String[] page : pages) {
            String notes = ReadmeDocsTest.read(page[0]);
            assertTrue(page[0], notes.contains(page[1]) && notes.contains(page[3]) && notes.contains("3.2.0"));
            assertTrue(page[0], ReleaseNotesDocsTest.code(ReleaseNotesDocsTest.part(notes, page[2])).contains("400"));
        }
    }

    // OPS-REL-027 AC-3: OPS_REL_023_AC2 checks the notes once the version is published
    @Test
    public void OPS_REL_027_AC3_noNoteClaimsThatTheVersionIsPublished() throws IOException {
        for (String page : new String[] {NOTES, NOTES_KO}) {
            assertFalse(page, !ReadmeDocsTest.released()
                    && Pattern.compile("(?i)maven|github|sonatype").matcher(ReadmeDocsTest.read(page)).find());
        }
    }
}
