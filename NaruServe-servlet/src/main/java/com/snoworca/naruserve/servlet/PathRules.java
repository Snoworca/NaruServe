package com.snoworca.naruserve.servlet;

import com.snoworca.naruserve.Logger;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.servlet.FilterRegistration;
import javax.servlet.ServletContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Names the path rules a web application puts in front of the app. The container matches them with their case, while
 * the routes of the app ignore case by default, so a rule on part of the app covers fewer paths than its route.
 */
// @req SEC-SVL-002
final class PathRules {

    private static final String DESCRIPTOR = "/WEB-INF/web.xml";

    private PathRules() {
    }

    /** Logs one WARN when a security constraint of web.xml or a filter is mapped to a part of the app's paths. */
    static void warn(ServletContext ctx, String appPrefix, Logger log) {
        Set<String> patterns = new LinkedHashSet<>();
        try {
            fromDescriptor(ctx, patterns);
        } catch (IOException | SAXException | ParserConfigurationException e) {
            log.warn("the path rules of " + DESCRIPTOR + " could not be read: " + e);
        }
        // The mappings made in code; Jetty 9.4 does not list the ones of the descriptor here.
        for (FilterRegistration filter : ctx.getFilterRegistrations().values()) {
            patterns.addAll(filter.getUrlPatternMappings());
        }
        patterns.removeIf(p -> !coversPart(p, appPrefix));
        if (!patterns.isEmpty()) {
            log.warn("path rules of the web application " + patterns + " match a path with its case, but routes ignore"
                    + " case by default: if a rule protects routes, call app.routerPolicy(RouterPolicy.strict()) and"
                    + " create Routers with caseSensitive=true, or check access in the app");
        }
    }

    /** False for a rule on every path of the app and for one that no path of the app reaches. */
    private static boolean coversPart(String pattern, String appPrefix) {
        if (pattern.startsWith("*.")) {
            return true;
        }
        String base = pattern.endsWith("/*") ? pattern.substring(0, pattern.length() - 2) : pattern;
        return base.length() > 1 && base.startsWith(appPrefix + "/");
    }

    /** The url-patterns of the security constraints and filter mappings, in the order of the file. */
    private static void fromDescriptor(ServletContext ctx, Set<String> into)
            throws IOException, SAXException, ParserConfigurationException {
        try (InputStream in = ctx.getResourceAsStream(DESCRIPTOR)) {
            if (in == null) {
                return;
            }
            DocumentBuilder parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            // An old descriptor names a DTD: nothing is fetched for it.
            parser.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            NodeList urls = parser.parse(in).getElementsByTagName("url-pattern");
            for (int i = 0; i < urls.getLength(); i++) {
                // A security-constraint holds the url-pattern in a web-resource-collection; a servlet-mapping is no rule.
                String owner = urls.item(i).getParentNode().getNodeName();
                if (owner.equals("web-resource-collection") || owner.equals("filter-mapping")) {
                    into.add(urls.item(i).getTextContent().trim());
                }
            }
        }
    }
}
