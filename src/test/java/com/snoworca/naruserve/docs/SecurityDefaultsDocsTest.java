package com.snoworca.naruserve.docs;

import org.junit.Test;

/** The security rules of 0.13.1 and 0.13.2 stand in the pages of both languages. */
// @req SEC-ENGINE-004
// @req SEC-ENGINE-013
// @req SEC-ROUTE-001
// @req SEC-ROUTE-002
// @req SEC-WS-001
public final class SecurityDefaultsDocsTest {

    private static final DocsStatements STATEMENTS = new DocsStatements("security-0.13.1.txt");

    // SEC-ENGINE-004 AC-4
    @Test
    public void theAddressLimitAndItsReverseProxyCaseAreStated() throws Exception {
        STATEMENTS.assertStated("SEC-ENGINE-004 AC-4", "defaults.md", "en/defaults.md", "app.md", "en/app.md");
    }

    // SEC-ENGINE-013 AC-5
    @Test
    public void theResponseRateAndTheWebSocketLimitOfAnAddressAreStated() throws Exception {
        STATEMENTS.assertStated("SEC-ENGINE-013 AC-5", "defaults.md", "en/defaults.md", "app.md", "en/app.md", "websocket.md", "en/websocket.md", "servlet.md", "en/servlet.md");
    }

    // SEC-ROUTE-001 AC-8
    @Test
    public void whatPathMountedMiddlewareCoversIsStated() throws Exception {
        STATEMENTS.assertStated("SEC-ROUTE-001 AC-8", "middleware.md", "en/middleware.md", "routing.md", "en/routing.md", "static.md", "en/static.md", "express-migration.md", "en/express-migration.md", "proxy.md", "en/proxy.md");
    }

    // SEC-ROUTE-002 AC-6; SEC-ROUTE-002 AC-12
    @Test
    public void whatMiddlewareInANestedRouterReadsIsStated() throws Exception {
        new DocsStatements("security-0.13.2.txt").assertStated("SEC-ROUTE-002 AC-6", "middleware.md", "en/middleware.md");
    }

    // SEC-WS-001 AC-7
    @Test
    public void theMiddlewareOfAnUpgradeIsStated() throws Exception {
        STATEMENTS.assertStated("SEC-WS-001 AC-7", "websocket.md", "en/websocket.md", "middleware.md", "en/middleware.md", "routing.md", "en/routing.md");
    }
}
