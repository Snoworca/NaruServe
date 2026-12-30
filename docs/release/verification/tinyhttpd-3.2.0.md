# TinyHttpd 3.2.0 integration verification

Requirement: CON-BUILD-024. Recorded 2026-12-30.

`com.snoworca:tinyhttpd-core` and `com.snoworca:tinyhttpd-websocket` move from 3.1.1 to 3.2.0. No dependency is added, and every other version and scope is unchanged.

The TinyHttpd tag `v3.2.0` resolves to commit `f7835427e99b963cc190238d3aa6769756c74b31`, on the public repository as well as in the local checkout.

| Published artifact | SHA-256 |
|---|---|
| tinyhttpd-core-3.2.0.jar | `86b030782f18c9c5864e31bbc1b25579026df791dc39833ab40dec1f274facdf` |
| tinyhttpd-core-3.2.0.pom | `e71ca2ff6321ca4ee42096f2f257a45296544f4b10c50677193ce3282981f671` |
| tinyhttpd-websocket-3.2.0.jar | `9ef357c11e1e5e98c3198c60875328452cff898e5d685604f679d7e09cc1834a` |
| tinyhttpd-websocket-3.2.0.pom | `ce9661b13d7bdbb4bd8221a7cf534f649b2d162287decb70b644cfec3c7b87cb` |

The hashes are those of the files downloaded from `repo1.maven.org` on 2026-12-30.

| Check with the published artifacts | Result |
|---|---|
| Full build, Java 17 | 5,596 tests, zero failures, errors and skips |
| Full build, tests on actual Java 8 (Zulu 8u504) | 5,596 tests, zero failures, errors and skips |
| Origin of the loaded classes, RAW policy, cancellation (`PublishedTinyHttpdCompatibilityTest`) | passed, part of both builds |
| Android API 21 signatures (animal-sniffer) | passed, part of both builds |
| Dependency rules, licence inventory | passed; seven shipped and three provided entries |
| Vulnerability scan of the runtime dependencies | completed, no findings |

The builds ran at commit `d65968df7b8d072decd1c8bcb35830917cb42665` with `./gradlew -PtinyHttpdFromMaven=true`. No Android device or emulator run took place.
