package com.snoworca.naruserve.docs;

import java.io.IOException;
import org.junit.Test;

/** What the guides of both languages say about files, uploads and default errors since 0.13.1. */
public final class FileHardeningDocsTest {

    private static final DocsStatements STATEMENTS = new DocsStatements("file-hardening.txt");

    private static void stated(String criterion, String... pages) throws IOException {
        for (String page : pages) {
            STATEMENTS.assertStated(criterion, page, "en/" + page);
        }
    }

    @Test
    public void everyStatementStands() throws IOException {
        STATEMENTS.assertAllStated();
    }

    // SEC-MULTIPART-001 AC-3
    @Test
    public void SEC_MULTIPART_001_AC3_leftoversOfAKilledProcess() throws IOException {
        stated("SEC-MULTIPART-001 AC-3", "multipart.md");
    }

    // IR-STATIC-003 AC-4
    @Test
    public void IR_STATIC_003_AC4_filesTheRequestNames() throws IOException {
        stated("IR-STATIC-003 AC-4", "response.md");
    }

    // SEC-STATIC-002 AC-5
    @Test
    public void SEC_STATIC_002_AC5_filesUploadedByUsers() throws IOException {
        stated("SEC-STATIC-002 AC-5", "static.md", "multipart.md");
    }

    // FR-STATIC-009 AC-5
    @Test
    public void FR_STATIC_009_AC5_whatTheFileTagCannotTell() throws IOException {
        stated("FR-STATIC-009 AC-5", "static.md");
    }

    // SEC-APP-031 AC-6; FR-APP-024 AC-3
    @Test
    public void SEC_APP_031_AC6_theDefaultErrorPageShowsTheStatusOnly() throws IOException {
        stated("SEC-APP-031 AC-6", "defaults.md", "middleware.md", "express-migration.md", "app.md");
    }
}
