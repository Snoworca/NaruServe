# Writer 1 draft — issue #67

Decisions
- Successor plan. Expire: IR-HTTP-007 AC-4, FR-ENGINE-011 AC-1/AC-5, FR-DX-012 AC-1, FR-DX-013 AC-2, FR-DX-014 AC-1, FR-APP-001 AC-1 (no other create overload), FR-ENGINE-009 AC-4 (R8 keep rule names create() only), CON-BUILD-009 AC-3/AC-4, OPS-REL-006 AC-1/AC-2, OPS-REL-002 AC-5, OPS-ENGINE-002 AC-3.
- Not expirable (last live criterion of the block, the tool refuses): CON-BUILD-016 AC-1, OPS-REL-006 AC-3. Report to the host.
- OPS-AUTH-004: every criterion stays true (the WARN gains a way), only its statement is incomplete; extends link, no expiry.

## R1 (HTTP, interface) Add-only SPI methods HttpAdapter.isSecure() and AppFactory.create(HttpAdapter)
- AC-1: `HttpAdapter` declares `default boolean isSecure()`, which returns `false`; an adapter class that does not override it compiles, links and reports `false`.
- AC-2: `AppFactory` declares `default RestApp create(HttpAdapter adapter)`, which throws `UnsupportedOperationException` unless overridden; a provider that implements only `create()` compiles, is found by the `ServiceLoader` lookup and still serves `RestApp.create()`.
- AC-3: restated IR-HTTP-007 AC-4 with the two additions.
- AC-4: isSecure() is the only TLS notion added to the public types of NaruServe-api.
- AC-5: Kotlin object implementing the SPI without the new methods compiles; Java 8 and API 21 checks pass.

## R2 (ENGINE, functional) TinyHttpdAdapter(TlsConfig)
constructors and narrow signature exception; null NPE; one TLS port; same limits; plain mode unchanged; isSecure(); TlsConfig confined to TinyHttpdAdapter; Java 8, API 21, Kotlin.

## R3 (DX, functional) https in ServerHandle.url() and the start line
https forms; http forms restated; ServerHandle members unchanged; https start line; http start line restated.

## R4 (DX, functional) RestApp.create(HttpAdapter), RestApp.start(int, HttpAdapter, Configurer)
signatures (FR-APP-001 AC-1, FR-DX-012 AC-1 restated); codec, logger, adapter instance; order and errors; no provider / no override; keep rule restated; old entry points unchanged; end to end over TLS; Kotlin.

## R5 (ENGINE, functional) HTTPS, WSS and SSE over real TLS sockets
HTTPS; WSS; SSE; proxy trust; generated key pair (D-098).

## R6 (FLOW, security) PROD auth on a TLS listener
no insecure_transport for a non-local HTTPS request; Secure on every auth cookie; trusted X-Forwarded-Proto http is refused; plain listener unchanged.

## R7 (BUILD, constraint) tinyhttpd-core as api, POM scopes, dependency rules
api/implementation split; POM scopes; naruserve keeps runtime scope; allowed and refused classpaths; class-reference check for every other module.

## R8 (BUILD, constraint) Gradle task longRunningTest
task and class-name suffix; not part of check/build; placement rule; boundary arithmetic in the default build; recorded run.

## R9 (ENGINE, operational) TLS documentation in both languages
defaults line; app.md TLS section; compiled examples; READMEs; release notes; migration; servlet sentence.

## R10 (AUTH, operational) insecure_transport WARN and auth pages name the adapter's own TLS

Links: R2->R1,R7; R3->R1; R4->R1,R2,R3; R5->R2; R6->R5; R9->R2,R4,R7; R10->R2.
The full texts are the add_requirement calls logged in writer-1.mutations.jsonl by title and id.
