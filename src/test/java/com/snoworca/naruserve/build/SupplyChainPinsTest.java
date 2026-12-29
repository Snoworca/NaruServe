package com.snoworca.naruserve.build;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

/** What the build downloads or includes is what was reviewed: the Gradle distribution, the docs tools and the engine. */
public class SupplyChainPinsTest {

    /** The "Binary-only (-bin) ZIP" of 8.14.3 on https://gradle.org/release-checksums/. */
    private static final String GRADLE_8_14_3_BIN = "bd71102213493060956ec229d946beee57158dbd89d0e62b91bca0fa2c5f3531";

    private static final File ROOT = new File(BuildLayoutTest.property("naruserve.rootDir"));

    @BeforeClass
    public static void copyBuild() throws IOException {
        BuildChecksTest.copyBuild();
    }

    @AfterClass
    public static void deleteCopy() throws Exception {
        BuildChecksTest.deleteCopyAndCheckTinyHttpd();
    }

    private static String file(String path) throws IOException {
        return BuildLayoutTest.read(new File(ROOT, path));
    }

    // SEC-BUILD-001 AC-1
    @Test
    public void SEC_BUILD_001_AC1_theWrapperNamesTheOfficialSha256OfItsDistribution() throws IOException {
        Properties wrapper = new Properties();
        try (InputStream in = new FileInputStream(new File(ROOT, "gradle/wrapper/gradle-wrapper.properties"))) {
            wrapper.load(in);
        }
        assertEquals("https://services.gradle.org/distributions/gradle-8.14.3-bin.zip",
                wrapper.getProperty("distributionUrl"));
        assertEquals(GRADLE_8_14_3_BIN, wrapper.getProperty("distributionSha256Sum"));
    }

    // SEC-BUILD-001 AC-2
    @Test
    public void SEC_BUILD_001_AC2_everyDocsToolIsPinnedWithHashesAndInstalledWithThemOnly() throws IOException {
        String requirements = file("tools/docs-site/requirements.txt").replaceAll("(?m)^#.*\\n", "")
                .replace("\\\n", " ");
        Pattern pinned = Pattern.compile("\\S+==\\S+(\\s+--hash=sha256:[0-9a-f]{64})+\\s*");
        List<String> names = new ArrayList<>();
        for (String line : requirements.split("\n")) {
            if (!line.trim().isEmpty()) {
                assertTrue(line, pinned.matcher(line).matches());
                names.add(line.substring(0, line.indexOf("==")));
            }
        }
        assertTrue(names.toString(), names.contains("mkdocs") && names.contains("urllib3"));
        Matcher install = Pattern.compile("pip install[^\\n]*requirements\\.txt")
                .matcher(file(".github/workflows/docs-pages.yml"));
        assertTrue(install.find());
        assertTrue(install.group(), install.group().contains("--require-hashes --only-binary=:all:"));
        assertFalse("one install step", install.find());
    }

    // SEC-BUILD-001 AC-3
    @Test
    public void SEC_BUILD_001_AC3_aReleaseBuildRefusesAnEngineCheckoutItWasNotVerifiedWith() {
        File other = new File(BuildChecksTest.work, "other-engine"); // no commit of TinyHttpd
        assertTrue(other.isDirectory() || other.mkdirs());
        String[] mode = {"help", "-PtinyHttpdFromMaven=false", "-PtinyHttpdDir=" + other.getAbsolutePath()};
        String output = BuildChecksTest.runner(mode[0], mode[1], mode[2], "-Prelease").buildAndFail().getOutput();
        assertTrue(output, output.contains("a release build needs TinyHttpd e73cd5d"));
    }

    // SEC-BUILD-001 AC-4
    @Test
    public void SEC_BUILD_001_AC4_theScanChildGetsNoSecretOnItsCommandLine() throws IOException {
        String script = file("gradle/release.gradle");
        Matcher filter = Pattern.compile("def secretName = ~/(.+)/\\n").matcher(script);
        assertTrue("release.gradle names the properties it keeps back", filter.find());
        Pattern secret = Pattern.compile(filter.group(1));
        for (String name : new String[] {"signingKey", "signing.password", "mavenCentralPassword", "ossrhToken",
            "nvdApiKey", "org.example.secret", "credentials.file"}) {
            assertTrue(name, secret.matcher(name).find());
        }
        for (String name : new String[] {"tinyHttpdDir", "tinyHttpdFromMaven", "nvdDatafeedUrl", "org.gradle.jvmargs"}) {
            assertFalse(name, secret.matcher(name).find());
        }
        assertEquals("both loops use it", 2, script.split("!\\(k =~ secretName\\)", -1).length - 1);
    }
}
