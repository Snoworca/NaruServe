#!/usr/bin/env python3
"""Writes waves/expected-files.json: requirement ID -> paths the wave is expected to touch. New files are marked by checking the disk."""
import json, os
B = 'src/main/java/com/snoworca/naruserve/'; T = 'src/test/java/com/snoworca/naruserve/'; K = 'src/test/kotlin/com/snoworca/naruserve/'
A, AT, AK = 'NaruServe-api/' + B, 'NaruServe-api/' + T, 'NaruServe-api/' + K
H, HT = 'NaruServe-tinyhttpd/' + B + 'tinyhttpd/', 'NaruServe-tinyhttpd/' + T + 'tinyhttpd/'
P, PT, PK = 'NaruServe-proxy/' + B + 'proxy/', 'NaruServe-proxy/' + T + 'proxy/', 'NaruServe-proxy/' + K + 'proxy/'
U, UT, UK = A + 'utils/auth/', AT + 'utils/auth/', AK + 'utils/auth/'
SURF, KSURF = AT + 'HttpApiSurfaceTest.java', AK + 'HttpApiKotlinTest.kt'
DOCT = [T + 'docs/DocsExamplesCompileTest.java', AT + 'KotlinDocsMarkersTest.java']
def d(*names): return [p + n + '.md' for n in names for p in ('docs/api/', 'docs/api/en/')]
M = {
 'CON-BUILD-022': ['build.gradle', T+'build/BuildLayoutTest.java', T+'build/BuildChecksTest.java', T+'build/PublishedPomTest.java'],
 'CON-BUILD-023': ['build.gradle', T+'build/BuildChecksTest.java', T+'build/LongRunningTestTaskTest.java'],
 'IR-HTTP-015': [A+'spi/HttpAdapter.java', A+'spi/AppFactory.java', AT+'spi/HttpAdapterSpiTest.java'],
 'FR-ENGINE-015': [H+'TinyHttpdAdapter.java', HT+'AdapterSurfaceTest.java', HT+'TlsAdapterTest.java'],
 'FR-ENGINE-016': [HT+'TlsSocketTest.java', HT+'TestCertificates.java'],
 'SEC-FLOW-017': [HT+'TlsAuthSocketTest.java'],
 'FR-DX-015': [A+'internal/ServerUrls.java', A+'internal/AppStarter.java', A+'internal/DefaultRestApp.java', AT+'internal/AppStarterTest.java', AT+'internal/ServerUrlsTest.java'],
 'FR-DX-016': [A+'RestApp.java', A+'internal/AppFactoryLoader.java', A+'internal/AppStarter.java', 'NaruServe/'+B+'bootstrap/DefaultAppFactory.java', 'NaruServe/src/main/resources/META-INF/proguard/naruserve-bootstrap.pro', SURF, AT+'StartApiTest.java', AT+'ConsumerRulesTest.java', AT+'internal/AppFactoryLoaderTest.java', AK+'StartKotlinTest.kt', 'NaruServe/'+T+'bootstrap/DefaultAppFactoryTest.java'],
 'OPS-ENGINE-003': d('defaults', 'app', 'servlet') + ['README.md', 'README.ko.md', 'build.gradle', 'docs/release/release-notes.md', 'docs/release/0.13.0-release-notes.md', 'docs/release/0.13.0-release-notes.ko.md', AT+'HttpDocsTest.java'] + DOCT,
 'OPS-AUTH-034': [U+'Auth.java'] + d('auth') + [UT+'TlsWayOutTest.java'],
 'IR-APP-010': [A+'internal/LimitedInputStream.java', A+'internal/DefaultRestApp.java', A+'RestApp.java', AT+'RawBodyLimitTest.java', AT+'JsonApiTest.java', AK+'RawBodyLimitKotlinTest.kt'],
 'FR-HTTP-038': [A+'internal/DefaultRequest.java', A+'internal/LimitedInputStream.java', A+'Request.java', AT+'RequestBodyStreamLimitsTest.java', HT+'LargeBodyLongRunningTest.java'],
 'FR-PROXY-023': [P+'Proxy.java', PT+'ProxyOptionsTest.java', PT+'ProxyRequestBodyTest.java', PT+'ProxyLargeBodyLongRunningTest.java'],
 'OPS-DX-012': d('request', 'app', 'defaults', 'proxy') + [AK+'RawRequestDocsKotlinTest.kt', PK+'ProxyDocsKotlinTest.kt'] + DOCT,
 'IR-MULTIPART-003': [A+'internal/MultipartSettings.java', A+'MultipartOptions.java', AT+'MultipartApiTest.java'],
 'FR-MULTIPART-007': [A+'internal/DefaultUploadFile.java', A+'internal/MultipartParser.java', A+'internal/SpoolingBuffer.java', A+'UploadFile.java', AT+'internal/MultipartParserTest.java', AT+'internal/MultipartFailureCleanupTest.java', AT+'internal/MultipartLongRunningTest.java'],
 'OPS-MULTIPART-002': d('multipart', 'defaults'),
 'FR-HTTP-039': [A+'internal/Preconditions.java', A+'internal/FileResponder.java', AT+'internal/PreconditionsTest.java'],
 'IR-HTTP-016': [A+'ContentSource.java', A+'Response.java', A+'internal/DefaultResponse.java', SURF, KSURF, AT+'ContentSourceApiTest.java'],
 'FR-STATIC-013': [A+'internal/FileResponder.java', A+'internal/DefaultResponse.java', AT+'ContentSourceRangeTest.java', HT+'ContentSourceLongRunningTest.java'],
 'FR-STATIC-014': [A+'internal/FileResponder.java', AT+'ContentSourceMetadataTest.java'],
 'REL-STATIC-001': [A+'internal/FileResponder.java', A+'internal/DefaultResponse.java', AT+'ContentSourceCloseTest.java'],
 'OPS-DX-013': d('response') + DOCT,
 'FR-STATIC-012': [A+'internal/FileResponder.java', A+'internal/DefaultResponse.java', AT+'StaticPreconditionTest.java', HT+'PreconditionSocketTest.java'],
 'IR-HTTP-017': [A+'Request.java', A+'internal/DefaultRequest.java', SURF, KSURF, AT+'CheckPreconditionsTest.java'],
 'OPS-DX-014': d('static', 'request', 'response', 'express-migration') + DOCT,
 'IR-HTTP-018': [A+'ProgressListener.java', A+'Request.java', A+'Response.java', A+'internal/DefaultRequest.java', A+'internal/DefaultResponse.java', SURF, KSURF],
 'FR-HTTP-040': [A+'internal/DefaultResponse.java', A+'internal/DefaultRequest.java', AT+'TransferCoverageTest.java'],
 'PERF-HTTP-001': [A+'internal/TransferThrottle.java', A+'internal/DefaultResponse.java', AT+'internal/TransferThrottleTest.java'],
 'FR-HTTP-041': [A+'internal/TransferProgress.java', A+'internal/DefaultResponse.java', A+'internal/DefaultRequest.java', AT+'internal/TransferProgressTest.java'],
 'REL-HTTP-001': [A+'internal/TransferThrottle.java', A+'internal/DefaultResponse.java', A+'internal/DefaultRestApp.java', HT+'ThrottleSocketTest.java'],
 'OPS-DX-015': d('response', 'request', 'express-migration') + DOCT,
 'FR-AUTH-011': [U+'Auth.java', UT+'ExtensionMethodAuthTest.java'],
 'IR-APIKEY-006': [U+'Auth.java', U+'BasicPaths.java', UT+'BasicAuthOptionTest.java'],
 'SEC-APIKEY-012': [U+'Auth.java', U+'BasicPaths.java', UT+'BasicPathsTest.java'],
 'SEC-APIKEY-013': [U+'ApiKeyCredentials.java', U+'BasicCredentials.java', U+'Auth.java', UT+'BasicCredentialsTest.java'],
 'SEC-FLOW-016': [U+'BasicCredentials.java', U+'Auth.java', U+'internal/TransportCredentials.java', UT+'BasicCombinationTest.java'],
 'IR-FLOW-004': [U+'Auth.java', U+'BasicPaths.java', UT+'BasicChallengeTest.java'],
 'SEC-FLOW-018': [U+'Auth.java', UT+'Wave7CsrfTest.java', UT+'CookieCsrfMethodsTest.java'],
 'SEC-FLOW-019': [U+'internal/Origins.java', U+'Auth.java', UT+'BasicOriginTest.java'],
 'FR-FLOW-010': [U+'Auth.java', HT+'CookieAndBasicAppTest.java'],
 'OPS-AUTH-035': d('auth', 'express-migration') + [UK+'BasicAuthKotlinTest.kt'] + DOCT,
 'OPS-REL-018': d('servlet') + ['docs/release/0.13.0-release-notes.md', 'docs/release/0.13.0-release-notes.ko.md', T+'docs/ReleaseNotesDocsTest.java', 'NaruServe-servlet/'+T+'servlet/LargeFileFeaturesServletTest.java'],
 'OPS-REL-019': [T+'docs/ReleaseReadinessTest.java', 'THIRD-PARTY-LICENSES.md'],
}
def entry(p): return p if os.path.exists(p) else {'path': p, 'new': True}
json.dump({k: [entry(p) for p in dict.fromkeys(v)] for k, v in M.items()}, open('docs/research/large-file-server/waves/expected-files.json', 'w'), indent=1)
print(len(M), sorted({p for v in M.values() for p in v if not os.path.exists(p)}))
