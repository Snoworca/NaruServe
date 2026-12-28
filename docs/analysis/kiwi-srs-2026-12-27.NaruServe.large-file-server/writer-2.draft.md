# Writer 2 draft — issues #68, #69, #70

All: target 0.13.0, status planned, stability evolving. Criteria are listed with their basis.

## A. IR / APP / #68 — rawBodyLimit accepts up to 1 TiB while jsonLimit and formLimit keep 1 GiB (D-019, D-020)
- AC-1 (PRD-12): rawBodyLimit 1, 1073741824, 1073741825, 1099511627776 accepted, returns the receiver.
- AC-2 (PRD-12, PRD-14): 0, -1, Long.MIN_VALUE, 1099511627777, Long.MAX_VALUE throw IllegalArgumentException, message `rawBodyLimit must be in 1..1099511627776 bytes: <n>`, earlier limit kept.
- AC-3 (PRD-13): jsonLimit and formLimit accept 1073741824, refuse 1073741825 with 1..1073741824 in the message.
- AC-4 (PRD-13): defaults of all three stay 1048576.
- Successor of IR-APP-009 AC-3.

## B. FR / HTTP / #68 — bodyStream limit range and streaming beyond 1 GiB and 4 GiB (D-019, D-022, D-023, D-096)
- AC-1 (PRD-12, PRD-14): bodyStream(maxBytes) range 1..1099511627776.
- AC-2 (PRD-19): declared 5368709121 over a 5368709120 limit: HttpException 413 before any byte is read, both forms.
- AC-3 (PRD-19): chunked over a 1073741826 limit: exactly the limit is returned, then BodyTooLargeException; unwrapped gives 413.
- AC-4 (PRD-16, PRD-17): Content-Length 1073741825 and 4294967297 read to the end over a socket, exact long count and checksum.
- AC-5 (PRD-16, PRD-17): the same two lengths chunked.
- AC-6 (PRD-18, fills measure): -Xmx64m JVM.
- AC-7 (PRD-17): access log in=4294967297.
- AC-8 (fills PRD-60): bytes generated and discarded.
- AC-9 (PRD-57): Java 8 bytecode, API 21.
- Successor of FR-HTTP-031 AC-3.

## C. FR / PROXY / #68 — Proxy.bodyLimit range and relay beyond 1 GiB (D-021, I-005, D-096)
- AC-1 range (fills PRD-15); AC-2 maxConcurrent restated; AC-3 defaults unchanged; AC-4 declared and chunked relay of 1073741825 bytes; AC-5 inherited raised rawBodyLimit; AC-6 -Xmx64m; AC-7 413 without backend connection; AC-8 API 21.
- Successor of FR-PROXY-002 AC-3.

## D. IR / HTTP / #69 — ContentSource and Response.file/download overloads (D-025, D-026, D-027)
- Exact five members; two void default methods; content type and disposition rules; null and invalid arguments; no Android type; surface test; Kotlin test; API 21.

## E. FR / STATIC / #69 — Range and conditional processing shared by File and ContentSource (D-028, D-029, D-031, D-032, D-036, D-041)
- Parity table; 206/416/200; 304; open(offset); open at most once; offsets beyond 4 GiB; long body; File unchanged; no new static mount or resolver surface.

## F. FR / STATIC / #69 — Unknown, invalid and weak source metadata (D-030, D-037, D-038, D-039, D-040 without If-Match)
- Read once; time -1; null tag; length -1; invalid tag; values below -1; weak tag.

## G. REL / STATIC / #69 — Close exactly once and length mismatch (D-033, D-034, D-035)
- Normal end; abort; stream failure; bodyless; refused call; failing open; handler failure; failing close; short and long stream.

## H. IR / MULTIPART / #70 — maxFileSize and maxRequestSize up to 1 TiB (D-042)
- Range and message; other ranges restated; defaults unchanged. Successor of IR-MULTIPART-001 AC-3.

## I. FR / MULTIPART / #70 — Parts beyond 4 GiB and clean-up on failure (D-043, D-044, D-045, D-046, D-096)
- 4294967297-byte part; heap; 413 with clean-up; spool write failure 500 with clean-up; failed save with a new and an existing destination; temp file after a failed save; API 21.

## J. OPS / DX / #68 — Raw body and proxy limit documentation (D-024)
- Successor of OPS-DX-008 AC-1 and AC-5; defaults.md; proxy.md with totalTimeout; reset after 413; mirrors and compiled examples.

## K. OPS / DX / #69 — ContentSource documentation (D-027 and the documented side of D-025..D-041)
- Members, open contract, close contract, range rules, SAF as application example, static mounts, mirrors and compiled examples.

## L. OPS / MULTIPART / #70 — Multipart limit documentation (D-047)
- Successor of OPS-MULTIPART-001 AC-1 (it names the ranges of the expired IR-MULTIPART-001 AC-3); defaults.md; disk space; tempDirectory; overhead; bodyStream; save failure; mirrors and compiled examples.

## Expiries
IR-APP-009 AC-3 -> A; FR-HTTP-031 AC-3 -> B; FR-PROXY-002 AC-3 -> C; IR-MULTIPART-001 AC-3 -> H; OPS-DX-008 AC-1, AC-5 -> J; OPS-MULTIPART-001 AC-1 -> L.
IR-STATIC-001 and IR-HTTP-014: no criterion is stale.
