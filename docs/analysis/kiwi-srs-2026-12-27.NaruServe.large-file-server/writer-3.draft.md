# Writer 3 draft: issue #71

Common: target 0.13.0, planned, evolving, issue #71. K = a live API key in the documented nk_ format, issued for user `kim`; "Basic kim:K" = `Authorization: Basic ` + base64 of `kim:K`.

## R1 -> IR-APIKEY-006 IR APIKEY: Auth.Builder.basicAuth(prefixes) names the paths that accept HTTP Basic (D-048, D-049, D-005)
1. Signature `Auth.Builder basicAuth(String... prefixes)`, returns the builder; not called = Basic accepted nowhere, 0.12.0 answers unchanged.
2. Prefix covers itself and all below; repeated calls add.
3. Violations: without .apiKeys(store); empty call. Aggregated AuthConfigException.
4. Violations: null, not starting with /, non-ASCII, `?`, `#`, dot segment, `%` escape.
5. Violations: equal to or below auth mount or admin path. `/` accepted.
6. Violations: every path public (permitPrefix; protectOnly).
7. Partly public accepted.

## R2 -> SEC-APIKEY-012 SEC APIKEY: where Basic is and is not a credential (D-050, D-051, D-059)
Path forms accepted; outside ignored; dot segment or bad escape; mount, admin, upgrades; cookie outside; successor of OPS-AUTH-008 AC-3.

## R3 -> SEC-APIKEY-013 SEC APIKEY: decoding, key procedure, owner name, uniform 401 (D-052, D-053, D-054, D-056)
Successor of OPS-AUTH-024 AC-9 and OPS-AUTH-028 AC-4 (their messages stay for the key scheme; a Basic failure has one body).

## R4 -> SEC-FLOW-016 SEC FLOW: Basic with other credentials and on public paths (D-057, D-058, D-060)

## R5 -> IR-FLOW-004 IR FLOW: challenge on named paths (D-061, D-062)
Successor of IR-FLOW-001 AC-3, AC-4. IR-APIKEY-005 AC-1 is its last live criterion, so it is only extended.

## R6 -> SEC-FLOW-019 SEC FLOW: Origin rule for Basic writes (D-063, D-064, D-065)
Successor of SEC-FLOW-006 AC-6. Order: credential first (FR-FLOW-001), then Origin.

## R7 -> SEC-FLOW-018 SEC FLOW: cookie CSRF covers every method but GET, HEAD, OPTIONS (D-099)

## R8 -> FR-AUTH-011 FR AUTH: extension methods pass through app.use(auth) (D-055)

## R9 -> FR-FLOW-010 FR FLOW: one app, cookie web pages and a Basic path, TLS upload (I-003, I-006)
Host links needed: TLS constructor (#67), raised body limit (#68).

## R10 -> OPS-AUTH-035 OPS AUTH: docs in both languages, compiled Java and Kotlin examples, API 21 (D-091, D-094 for #71)

Not expired because still true: all criteria of SEC-APIKEY-001, SEC-APIKEY-004, SEC-FLOW-004, SEC-FLOW-007 (only their requirement sentences are extended).
