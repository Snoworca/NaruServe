package com.snoworca.naruserve.docs;

import org.junit.Test;

/** The security rules of 0.13.1 stand in the pages of both languages. */
// @req SEC-ENGINE-004
public final class SecurityDefaultsDocsTest {

    private static final DocsStatements STATEMENTS = new DocsStatements("security-0.13.1.txt");

    // SEC-ENGINE-004 AC-4
    @Test
    public void theAddressLimitAndItsReverseProxyCaseAreStated() throws Exception {
        STATEMENTS.assertStated("SEC-ENGINE-004 AC-4", "defaults.md", "en/defaults.md", "app.md", "en/app.md");
    }
}
