package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * The maven-publish POMs the outer build generated (generatePomFileForMavenPublication), read through
 * naruserve.pomFiles without a nested build, and the publishing text of build.gradle and release.gradle.
 * Every artifactId is the project name in lower case (central-0.9.0).
 */
// @req CON-BUILD-024 AC-1 AC-2 AC-3
public class PublishedPomTest {

    // OPS-REL-013 AC-1 (was OPS-REL-010 AC-1 for 0.11.0, OPS-REL-009 AC-1 for 0.10.0): assert the new publication,
    // including every generated internal edge.
    private static final String VERSION = "0.14.0";
    /** The version of the included TinyHttpd build (group com.snoworca since TinyHttpd 3.0.0). */
    private static final String TINYHTTPD_VERSION = "3.2.0";

    /** One parsed dependency: version and scope. */
    static final class Dep {
        final String version;
        final String scope;

        Dep(String version, String scope) {
            this.version = version;
            this.scope = scope;
        }

        @Override
        public String toString() {
            return version + "/" + scope;
        }
    }

    static String text(Element parent, String child) {
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element && child.equals(n.getLocalName() != null ? n.getLocalName() : n.getNodeName())) {
                return n.getTextContent().trim();
            }
        }
        return "";
    }

    /** The root element of one POM. */
    static Element parse(File pom) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document doc = factory.newDocumentBuilder().parse(pom);
        return doc.getDocumentElement();
    }

    /** artifactId → root element of each POM named by naruserve.pomFiles. */
    static Map<String, Element> poms() throws Exception {
        String files = System.getProperty("naruserve.pomFiles");
        assertNotNull("naruserve.pomFiles system property", files);
        Map<String, Element> poms = new TreeMap<>();
        for (String path : files.split(",")) {
            File f = new File(path);
            assertTrue("generated POM " + f, f.isFile());
            Element project = parse(f);
            poms.put(text(project, "artifactId"), project);
        }
        return poms;
    }

    /** {@code group:artifact} → dependency of one POM; the version constraints of dependencyManagement are none. */
    static Map<String, Dep> deps(Element project) {
        Map<String, Dep> deps = new LinkedHashMap<>();
        NodeList list = project.getElementsByTagNameNS("*", "dependency");
        for (int i = 0; i < list.getLength(); i++) {
            Element d = (Element) list.item(i);
            if ("dependencyManagement".equals(d.getParentNode().getParentNode().getLocalName())) {
                continue;
            }
            String scope = text(d, "scope");
            deps.put(text(d, "groupId") + ":" + text(d, "artifactId"),
                    new Dep(text(d, "version"), scope.isEmpty() ? "compile" : scope));
        }
        return deps;
    }

    private static String file(String path) throws IOException {
        return BuildLayoutTest.read(new File(BuildLayoutTest.property("naruserve.rootDir"), path));
    }

    /** The published libraries: each included project name in lower case, without the modules naruserve ships. */
    static java.util.Set<String> artifactIds() {
        java.util.Set<String> ids = new java.util.TreeSet<>();
        for (String module : BuildLayoutTest.MODULES) {
            if (!MergedArtifactTest.BUNDLED.contains(module)) {
                ids.add(module.toLowerCase(java.util.Locale.ROOT));
            }
        }
        if (BuildLayoutTest.androidIncluded()) {
            ids.add(BuildLayoutTest.ANDROID_MODULE.toLowerCase(java.util.Locale.ROOT));
        }
        return ids;
    }

    // SDS-AC-5; FR-REL-008 AC-1
    @Test
    public void fr_REL_008_AC1_generatedPomsOfTheFourJarLibrariesAndTheAndroidAar() throws Exception {
        Map<String, Element> poms = poms();
        assertEquals(artifactIds(), poms.keySet());
        for (Element project : poms.values()) {
            assertEquals("com.snoworca.naruserve", text(project, "groupId"));
            assertEquals(VERSION, text(project, "version"));
        }
    }

    /** {@code group:artifact:version/scope} of each dependency in {@code deps}. */
    private static java.util.Set<String> lines(Map<String, Dep> deps) {
        java.util.Set<String> lines = new java.util.TreeSet<>();
        for (Map.Entry<String, Dep> e : deps.entrySet()) {
            lines.add(e.getKey() + ":" + e.getValue());
        }
        return lines;
    }

    private static java.util.Set<String> set(String... items) {
        return new java.util.TreeSet<>(java.util.Arrays.asList(items));
    }

    // FR-REL-008 AC-2, CON-BUILD-025 AC-3, CON-BUILD-024 AC-1 AC-2; SDS-AC-6: every POM names exactly these dependencies
    // with their resolved versions, so none names a relocated module, a Servlet API or an artifact without a version
    @Test
    public void fr_REL_008_AC2_dependenciesCarryResolvedVersionsAndScopes() throws Exception {
        String naruserve = "com.snoworca.naruserve:naruserve:" + VERSION + "/compile";
        Map<String, java.util.Set<String>> expected = new TreeMap<>();
        expected.put("naruserve", set("com.google.code.gson:gson:2.14.0/compile",
                "com.snoworca:tinyhttpd-core:" + TINYHTTPD_VERSION + "/compile",
                "com.snoworca:tinyhttpd-websocket:" + TINYHTTPD_VERSION + "/runtime"));
        expected.put("naruserve-servlet", set(naruserve));
        expected.put("naruserve-kotlin", set(naruserve, "org.jetbrains.kotlin:kotlin-stdlib:2.2.0/compile"));
        expected.put("naruserve-slf4j", set(naruserve, "org.slf4j:slf4j-api:1.7.36/compile"));
        Map<String, Element> poms = poms();
        if (BuildLayoutTest.androidIncluded()) {
            expected.put("naruserve-android", set(naruserve));
            assertEquals("aar", text(poms.get("naruserve-android"), "packaging"));
        }
        Map<String, java.util.Set<String>> found = new TreeMap<>();
        for (Map.Entry<String, Element> pom : poms.entrySet()) {
            found.put(pom.getKey(), lines(deps(pom.getValue())));
        }
        assertEquals(expected, found);
    }

    /** The {@code publishing { ... }} block of build.gradle at or after {@code from}, braces balanced. */
    static String publishingBlock(String build) {
        return publishingBlock(build, 0);
    }

    static String publishingBlock(String build, int from) {
        int start = build.indexOf("publishing {", from);
        assertTrue("build.gradle has a publishing block", start >= 0);
        int depth = 0;
        for (int i = build.indexOf('{', start); i < build.length(); i++) {
            char c = build.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return build.substring(start, i + 1);
            }
        }
        throw new AssertionError("unbalanced publishing block");
    }

    // SDS-AC-7; FR-REL-005 AC-3
    @Test
    public void fr_REL_005_AC3_onlyTheLocalStagingRepositoryAndPinnedTinyHttpd() throws IOException {
        String build = file("build.gradle");
        String publishing = publishingBlock(build);
        // One repository declaration, a file repository under the root build directory, shared by every module.
        assertEquals("one centralStaging declaration", 1, count(build, "name = 'centralStaging'"));
        assertTrue(build, build.contains("rootProject.layout.buildDirectory.dir('central-staging')"));
        // No publishing block, the AAR's included, names a URL or declares its own repository.
        for (int at = build.indexOf("publishing {"); at >= 0; at = build.indexOf("publishing {", at + 1)) {
            String block = publishingBlock(build, at);
            assertFalse(block, block.contains("http"));
            assertFalse(block, block.contains("maven {"));
        }
        for (String remote : new String[] {"sonatype", "repo.maven.apache.org", "repo1.maven.org"}) {
            assertFalse("no remote repository URL: " + remote, build.contains(remote));
        }
        assertTrue(publishing, Pattern.compile("from\\s+(p\\.)?components\\.java").matcher(publishing).find());
        assertTrue(publishing, Pattern.compile("versionMapping\\s*\\{\\s*allVariants\\s*\\{\\s*fromResolutionResult\\(\\)")
                .matcher(publishing).find());
        assertTrue(build.contains("'com.snoworca:tinyhttpd-core:3.2.0'"));
        assertTrue(build.contains("'com.snoworca:tinyhttpd-websocket:3.2.0'"));
    }

    private static int count(String text, String part) {
        int n = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + 1)) {
            n++;
        }
        return n;
    }

    // FR-REL-005 AC-5
    @Test
    public void fr_REL_005_AC5_everyPomCarriesTheCentralMetadata() throws Exception {
        for (Map.Entry<String, Element> e : poms().entrySet()) {
            assertCentralMetadata(e.getKey(), e.getValue());
        }
    }

    /** The POM {@code project} of {@code id} carries the coordinates and metadata FR-REL-005 AC-5 requires. */
    static void assertCentralMetadata(String id, Element project) {
        assertEquals(id, "com.snoworca.naruserve", text(project, "groupId"));
        assertEquals(id, VERSION, text(project, "version"));
        assertEquals(id, id, text(project, "name"));
        assertFalse(id + " description", text(project, "description").isEmpty());
        assertEquals(id, "https://github.com/Snoworca/NaruServe", text(project, "url"));
        NodeList licenses = project.getElementsByTagNameNS("*", "license");
        assertEquals(id + " licenses", 1, licenses.getLength());
        assertEquals(id, "BSD 3-Clause License", text((Element) licenses.item(0), "name"));
        assertEquals(id, "https://github.com/Snoworca/NaruServe/blob/main/LICENSE",
                text((Element) licenses.item(0), "url"));
        NodeList developers = project.getElementsByTagNameNS("*", "developer");
        assertEquals(id + " developers", 1, developers.getLength());
        assertEquals(id, "ice3x2", text((Element) developers.item(0), "id"));
        Element scm = (Element) project.getElementsByTagNameNS("*", "scm").item(0);
        assertNotNull(id + " scm", scm);
        assertEquals(id, "scm:git:https://github.com/Snoworca/NaruServe.git", text(scm, "connection"));
        assertEquals(id, "scm:git:ssh://git@github.com/Snoworca/NaruServe.git", text(scm, "developerConnection"));
        assertEquals(id, "https://github.com/Snoworca/NaruServe", text(scm, "url"));
        assertFalse(id + " names no NanoHttpd license", project.getTextContent().contains("NanoHttpd"));
    }

    // SDS-AC-8; FR-REL-005 AC-4
    @Test
    public void fr_REL_005_AC4_mavenPublishAppliedInBuildGradleNotInReleaseGradle() throws IOException {
        assertTrue(file("build.gradle").contains("apply plugin: 'maven-publish'"));
        assertFalse(file("gradle/release.gradle").contains("maven-publish"));
    }
}
