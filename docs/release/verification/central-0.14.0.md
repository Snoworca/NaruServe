# Maven Central 0.14.0 verification

Status: **PUBLISHED_AND_PUBLICLY_VERIFIED**. Central published deployment `edd04ea6-3ce3-4e1e-8e65-9c9be11a8cfc`; [the status receipt](0.14.0/central-published-status.json) preserves that observation, without errors or warnings.

| Item | Evidence and result |
|---|---|
| Release source | `d240e2231afa9a5993dc3e7b260ce7610f3c7533`, the merge commit on `main`, annotated tag `v0.14.0` (tag object `4c0004ed3cae98a93e89d5146c62a77aec301460`), both pushed to `origin` before the upload. A first tag object of that name, `aceb76fd`, pointed at the previous `main` by mistake; it was replaced about 20 seconds after its push and before the bundle was signed, and no release or upload used it. The commits after the tested commit `274986a2` change only tests, release records and SRS documents, none of them a build input of a published artifact. |
| Tests | Java 17 and actual Java 8 (Zulu 8u504) full builds at `274986a2`, 5,652 tests each, zero failures, errors or skips, and the 11 long-running tests ([test results](../0.14.0-test-results.md)). |
| Staging | `checkCentralStaging` staged five modules: `naruserve`, `naruserve-android`, `naruserve-kotlin`, `naruserve-servlet`, `naruserve-slf4j`. Nothing is staged under the six former coordinates. |
| Pre-upload absence | All five 0.14.0 POMs answered HTTP 404 on `repo1.maven.org` on 2027-01-02 at 19:02 KST, immediately before the upload. |
| Signed bundle | `naruserve-0.14.0.zip`, 3,561,637 bytes, SHA-256 `a21b349b895e9096b891ad428365d3eb08fd47871fa45c02a53069288c4335f6`: 25 primary artifacts, 25 detached signatures and 50 checksums (MD5 and SHA-1), 100 files. Before the upload all 25 signatures were verified with the committed public certificate alone, and a one-bit change of each file was rejected. The [signed manifest](0.14.0/signed-manifest.json) records the SHA-256 and size of each primary artifact and the SHA-256 of its signature. |
| Public bytes | On 2027-01-02, all 50 public files (25 primaries and 25 signatures) on `repo1.maven.org` equal the signed manifest, and the 50 public MD5 and SHA-1 files match the primaries. The six former artifactIds answer HTTP 404 at 0.14.0, as intended. |

The signing key is the one of 0.10.0 to 0.13.2 (fingerprint ending `F5B75792328DC16B`, [committed public certificate](0.10.0/public-signing-key.asc)). No private key, passphrase or credential is part of this record.

## After publication

| Check | Evidence and result |
|---|---|
| Fresh public consumers | [Java 8, Kotlin and Android minSdk 21 consumers](0.14.0/public-consumers/) built with separate new, empty Gradle homes, `-PpublicConsumer=true --refresh-dependencies`, with no mavenLocal or staging repository in public mode. They declare `naruserve`, `naruserve-kotlin` and `naruserve-android` alone and use HTTPS, the proxy and the JSON codec from them. Java and Kotlin ran on actual Java 8u504 and passed 15 and 16 runtime checks. The release APK of the Android consumer passed the manifest, service-provider, R8 and notice inspection. All 7 resolved NaruServe artifacts equal the signed manifest (the Java 8 project also resolves `naruserve-servlet` and `naruserve-slf4j`, without running them), and all three resolved TinyHttpd 3.2.0. |
| Former coordinate | The Java 8 consumer with `naruserve-gson:0.13.2` added beside `naruserve:0.14.0` stops with `Could not find com.snoworca.naruserve:naruserve-gson:0.14.0` ([log](0.14.0/public-consumers/java8/former-coordinate.log)), as the release notes say. |
| Independent publication review | One reviewer, read-only, 2027-01-02: PASS, no blocking defect. It corrected one sentence of this record (how long the mistaken tag stood). It downloaded the 100 public files again (0 mismatches), verified all 25 signatures against the [committed public certificate](0.10.0/public-signing-key.asc) and saw every one-bit change rejected, found all 429 published source files identical to the tag, no class twice in `naruserve` and all seven modules in it, class file version 52 for all 730 classes, and no key material, credential or test resource. Compared with 0.13.2 no class was added or removed, and only `AppStarter` changed, in an error message. It also checked the tag on `origin`, the POMs and `.module` files, the GitHub release, the consumer artifacts, whose Gradle homes show `repo.maven.apache.org` as the source of every NaruServe and TinyHttpd file, and the changed documents. It could not repeat the 404 answers before the upload, and it did not repeat the builds, the test runs, the consumer runs, the APK inspection or the scan, and ran no Maven build. |
| GitHub release | [v0.14.0](https://github.com/Snoworca/NaruServe/releases/tag/v0.14.0) on the pushed tag, with the five main artifacts (four JARs and the AAR), their signatures, `SHA256SUMS` and `LICENSE` (12 assets). Downloaded again: every asset equals the uploaded file, every `SHA256SUMS` line matches, and the artifacts come from the signed files of the manifest. |

In the stored logs and reports, `<run>` and `<home>` stand for local directories; the project files keep a default path of the local Java 8.

Not done: any Android device or emulator run, a Maven (not Gradle) consumer, and rendered Kotlin or Android API documentation.

Public coordinates: `com.snoworca.naruserve:naruserve:0.14.0`; [POM](https://repo.maven.apache.org/maven2/com/snoworca/naruserve/naruserve/0.14.0/naruserve-0.14.0.pom).
