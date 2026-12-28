package com.snoworca.naruserve.docs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a file of {@code src/test/resources/docs-statements/} holds for each {@code <criterion> <page>}: whole lines of
 * the page, so that no part of them changes unnoticed. A deliberate change of a page changes that file as well.
 * {@code <criterion> <language> <page>} holds the code lines of an example instead.
 */
class DocsStatements {

    private static final List<String> LANGUAGES = Arrays.asList("java", "kotlin");

    private final String file;

    DocsStatements(String file) {
        this.file = "src/test/resources/docs-statements/" + file;
    }

    /** A page of docs/api by its name there, or a file such as {@code README.md} or {@code docs/release/x.md}. */
    static String page(String page) throws IOException {
        return page.startsWith("README") || page.startsWith("docs/") ? ReadmeDocsTest.read(page) : WaveFiveDocsTest.doc(page);
    }

    private Map<String, List<String>> sections() throws IOException {
        Map<String, List<String>> all = new LinkedHashMap<>();
        List<String> current = null;
        for (String line : ReadmeDocsTest.read(file).split("\n")) {
            if (line.startsWith("@ ")) {
                current = new ArrayList<>();
                assertEquals("one section " + line, null, all.put(line.substring(2), current));
            } else if (!line.isEmpty()) {
                current.add(line);
            }
        }
        return all;
    }

    /** Whether {@code line} stands in {@code page} as a whole line. */
    boolean holds(String page, String line) throws IOException {
        return ("\n" + page(page) + "\n").contains("\n" + line + "\n");
    }

    /** Every statement of {@code criterion} stands in its page; each of {@code pages} has at least one. */
    final void assertStated(String criterion, String... pages) throws IOException {
        Map<String, List<String>> all = sections();
        for (String page : pages) {
            List<String> lines = all.get(criterion + " " + page);
            assertFalse(criterion + " in " + page, lines == null || lines.isEmpty());
        }
        for (Map.Entry<String, List<String>> section : all.entrySet()) {
            String page = section.getKey().substring(section.getKey().lastIndexOf(' ') + 1);
            if (section.getKey().equals(criterion + " " + page)) {
                for (String line : section.getValue()) {
                    assertTrue(page + " lacks: " + line, holds(page, line));
                }
            }
        }
    }

    /** Every line of the file stands in its page, at least as often as in its section. */
    final void assertAllStated() throws IOException {
        for (Map.Entry<String, List<String>> section : sections().entrySet()) {
            String page = section.getKey().substring(section.getKey().lastIndexOf(' ') + 1);
            assertFalse(section.getKey(), section.getValue().isEmpty());
            for (String line : section.getValue()) {
                assertTrue(page + " lacks: " + line, Collections.frequency(section.getValue(), line)
                        <= Collections.frequency(Arrays.asList(page(page).split("\n")), line));
            }
        }
    }

    /** Criteria 1 to {@code criteria} of {@code requirement} hold as many lines for each guide page as for its English one. */
    final void assertMirrored(String requirement, int criteria) throws IOException {
        Map<String, List<String>> all = sections();
        for (int i = 1; i <= criteria; i++) {
            String criterion = requirement + " AC-" + i + " ";
            int pairs = 0;
            for (Map.Entry<String, List<String>> section : all.entrySet()) {
                if (section.getKey().startsWith(criterion) && !section.getKey().contains(" en/")) {
                    int page = section.getKey().lastIndexOf(' ') + 1;
                    String mirror = section.getKey().substring(0, page) + "en/" + section.getKey().substring(page);
                    assertTrue(mirror, all.containsKey(mirror));
                    assertEquals(mirror, section.getValue().size(), all.get(mirror).size());
                    pairs++;
                }
            }
            assertTrue(criterion + "has a pair of pages", pairs > 0);
        }
    }

    /** The one block of {@code language} in {@code example} is the code that {@code criterion} has for {@code page}. */
    final String assertCode(String criterion, String language, String page, String example) throws IOException {
        assertTrue(language, LANGUAGES.contains(language));
        List<String> blocks = ReadmeDocsTest.blocks(example, language);
        assertEquals(page + " " + language + " blocks", 1, blocks.size());
        assertEquals(page, sections().get(criterion + " " + language + " " + page), lines(blocks.get(0)));
        return blocks.get(0);
    }

    /** {@code section} of {@code page} is what {@code criterion} has for the page: every line, in its order. */
    final void assertWhole(String criterion, String page, String section) throws IOException {
        assertEquals(page, sections().get(criterion + " " + page), lines(section));
    }

    private static List<String> lines(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.trim().isEmpty()) {
                lines.add(line);
            }
        }
        return lines;
    }
}
