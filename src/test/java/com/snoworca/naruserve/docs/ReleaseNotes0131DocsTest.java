package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.snoworca.naruserve.ConsoleLogger;
import com.snoworca.naruserve.spi.ServerSettings;
import java.io.IOException;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;

/** The release notes of 0.13.1 in English and Korean (OPS-REL-024 AC-4). */
public class ReleaseNotes0131DocsTest {

    private static final String NOTES = "docs/release/0.13.1-release-notes.md";
    private static final String NOTES_KO = "docs/release/0.13.1-release-notes.ko.md";

    // OPS-REL-024 AC-4
    @Test
    public void OPS_REL_024_AC4_bothLanguagesLinkEachOtherAndStateTheSame() throws IOException {
        String english = ReadmeDocsTest.read(NOTES);
        String korean = ReadmeDocsTest.read(NOTES_KO);
        assertTrue(english.contains("\nEnglish | [한국어](0.13.1-release-notes.ko.md)\n"));
        assertTrue(korean.contains("\n[English](0.13.1-release-notes.md) | 한국어\n"));
        ReleaseNotesDocsTest.assertMirrored(english, korean);
        ReleaseNotesDocsTest.assertLinks(NOTES);
        ReleaseNotesDocsTest.assertLinks(NOTES_KO);
    }

    // OPS-REL-024 AC-4
    @Test
    public void OPS_REL_024_AC4_theNewPublicApiIsNamed() throws IOException {
        for (String[] page : new String[][] {{NOTES, "## New"}, {NOTES_KO, "## 새 기능"}}) {
            TreeSet<String> missing = new TreeSet<>(ReleaseNotesDocsTest.ADDED_BY_0_13_1);
            missing.removeAll(ReleaseNotesDocsTest.code(
                    ReleaseNotesDocsTest.part(ReadmeDocsTest.read(page[0]), page[1])));
            assertTrue(page[0] + " lacks " + missing, missing.isEmpty());
        }
    }

    // OPS-REL-024 AC-4
    @Test
    public void OPS_REL_024_AC4_theChangedDefaultsAreThoseOfTheCode() throws IOException {
        ServerSettings defaults = ServerSettings.builder().logger(new ConsoleLogger())
                .errorRenderer(status -> "").build();
        for (String page : new String[] {NOTES, NOTES_KO}) {
            String notes = ReadmeDocsTest.read(page);
            assertEquals(page, defaults.maxConnectionsPerAddress(), changed(notes, "maxConnectionsPerAddress"));
            assertEquals(page, defaults.minResponseRate(), changed(notes, "minResponseRate"));
            assertEquals(page, 1000, changed(notes, "app.parameterLimit"));
        }
    }

    // OPS-REL-024 AC-4
    @Test
    public void OPS_REL_024_AC4_theEngineDependencyIsNamed() throws IOException {
        for (String[] page : new String[][] {{NOTES, "## Dependencies"}, {NOTES_KO, "## 의존성"}}) {
            String part = ReleaseNotesDocsTest.part(ReadmeDocsTest.read(page[0]), page[1]);
            for (String text : new String[] {"`com.snoworca:tinyhttpd-core`", "`com.snoworca:tinyhttpd-websocket`",
                "3.1.1", "3.2.0"}) {
                assertTrue(page[0] + " lacks " + text, part.contains(text));
            }
        }
    }

    // OPS-REL-024 AC-3: OPS_REL_023_AC2 checks the notes once the version is published
    @Test
    public void OPS_REL_024_AC3_noNoteClaimsThatTheVersionIsPublished() throws IOException {
        for (String page : new String[] {NOTES, NOTES_KO}) {
            assertFalse(page, !ReadmeDocsTest.released()
                    && Pattern.compile("(?i)maven|github|sonatype").matcher(ReadmeDocsTest.read(page)).find());
        }
    }

    /** The first number in the last cell of the row of {@code setting}. */
    private static int changed(String notes, String setting) {
        Matcher row = Pattern.compile("(?m)^\\| `" + Pattern.quote(setting) + "` \\|[^|]*\\|[^|0-9]*(\\d+)").matcher(notes);
        assertTrue(setting, row.find());
        return Integer.parseInt(row.group(1));
    }
}
