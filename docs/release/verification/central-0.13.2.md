# Maven Central 0.13.2 verification

Status: **PUBLISHED_AND_PUBLICLY_VERIFIED**. Central published deployment `bed81510-d26f-409d-8053-2e185a32d57e`; [the status receipt](0.13.2/central-published-status.json) preserves that observation, without one warning about the monthly file quota of the account.

| Item | Evidence and result |
|---|---|
| Release source | `b3e235b80884fc254503bca7391ce74d6455e747`, the merge commit on `main`, annotated tag `v0.13.2` (tag object `205b2027f2acd479dd84aa69e42b99886454f4ac`), both pushed to `origin` before the upload. The commits after the tested commit `27d6581c` change only tests, release records and SRS documents, none of them a build input of a published artifact. |
| Tests | Java 17 and actual Java 8 (Zulu 8u504) full builds at `27d6581c`, 5,647 tests each, zero failures, errors or skips, and the 11 long-running tests ([test results](../0.13.2-test-results.md)). |
| Staging | `checkCentralStaging` staged eleven modules: `naruserve`, `naruserve-android`, `naruserve-api`, `naruserve-filelog`, `naruserve-gson`, `naruserve-kotlin`, `naruserve-logcat`, `naruserve-proxy`, `naruserve-servlet`, `naruserve-slf4j`, `naruserve-tinyhttpd`. |
| Pre-upload absence | All eleven 0.13.2 POMs answered HTTP 404 on `repo1.maven.org` on 2026-12-31 at 12:18 KST, immediately before the upload. |
| Signed bundle | `naruserve-0.13.2.zip`, 4,064,761 bytes, SHA-256 `ae0d102b59f0af9fe973964eb684be41d094b2e8b4313952b5272cbb506fbbb7`: 55 primary artifacts, 55 detached signatures and 110 checksums (220 entries). The checksums are the MD5 and SHA-1 files that Central requires; the optional SHA-256 and SHA-512 files of earlier releases are left out. Every signature was self-verified after signing; the [signed manifest](0.13.2/signed-manifest.json) records the SHA-256 and size of each primary artifact and the SHA-256 of its signature. |
| POM edges | Every POM equals the one of 0.13.1 apart from the version, so no dependency changed; `naruserve-tinyhttpd` still depends on TinyHttpd 3.2.0. |
| Upload | One authenticated upload with automatic publication; the upload log showed `VALIDATING`, `PUBLISHING`, then `PUBLISHED`, and the status receipt preserves the last state. |
| Public bytes | Checked 2026-12-31: all 110 public files (55 primaries and their 55 signatures) on `repo1.maven.org` are byte-identical to the signed manifest, and the published `.sha1` and `.md5` of every primary (another 110 files) match its bytes. |

The signing key is the one of 0.10.0 to 0.13.1 (fingerprint ending `F5B75792328DC16B`, [committed public certificate](0.10.0/public-signing-key.asc)). No private key, passphrase or credential is part of this record.

## After publication

| Check | Evidence and result |
|---|---|
| Fresh public consumers | [Java 8, Kotlin and Android minSdk 21 consumers](0.13.2/public-consumers/) built with separate new, empty Gradle homes, `-PpublicConsumer=true --refresh-dependencies`, with no mavenLocal or staging repository in public mode. Java and Kotlin ran on actual Java 8u504 and passed 15 and 16 runtime checks. The checks are those of 0.13.1: they show that an app written for 0.13.1 compiles and runs on 0.13.2, and they do not test the changes of 0.13.2, which the test results cover. The release APK of the Android consumer passed the manifest, service-provider, R8 and notice inspection. All 18 resolved NaruServe artifacts (5, 6 and 7) equal the signed manifest, and all three resolved TinyHttpd 3.2.0. The stored logs do not name the repository; the reviewer read in the Gradle homes that every NaruServe and TinyHttpd file came from `repo.maven.apache.org`. In the stored logs and reports, `<run>` and `<home>` stand for the local run and home directories; the project files keep a default path of the local Java 8. |
| Independent publication review | One reviewer, read-only, 2026-12-31: PASS, no blocking defect and no false sentence in this record. It downloaded the 55 primaries and their signatures, `.sha1` and `.md5` again (220 files, 0 mismatches), verified all 55 signatures against the [committed public certificate](0.10.0/public-signing-key.asc) with Bouncy Castle and saw every one-bit change rejected (55 of 55), found all 429 published source files identical to the tag, recompiled the 727 Java classes of the nine Java modules byte for byte, and found that the classes of `naruserve-api` alone differ from 0.13.1, in the four source files that the tag changes. It also checked the tag on `origin`, the POMs, the class file version 52, the absence of key material, credentials and test resources, the bundle, the 24 GitHub release assets with the 23 `SHA256SUMS` lines and the links of the notes, the 18 consumer artifacts and the changed documents. It could not repeat the 404 answers before the upload, and it did not repeat the test runs, the three Kotlin classes, the APK inspection or the consumer runs. |
| GitHub release | [v0.13.2](https://github.com/Snoworca/NaruServe/releases/tag/v0.13.2) on the pushed tag, with the eleven main artifacts (ten JARs and the AAR), their signatures, `SHA256SUMS` and `LICENSE` (24 assets). Downloaded again: all 11 artifacts and 11 signatures equal the signed manifest, every `SHA256SUMS` line matches, and `LICENSE` equals the one of the tag. |

Not done: any Android device or emulator run, and rendered Kotlin or Android API documentation.

Public coordinates: `com.snoworca.naruserve:naruserve:0.13.2`; [POM](https://repo.maven.apache.org/maven2/com/snoworca/naruserve/naruserve/0.13.2/naruserve-0.13.2.pom).
