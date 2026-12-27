# Writer 4 draft — issues #72, #73, epic #66

Decisions
- Expire only the two exact method-set criteria: IR-HTTP-013 AC-4 (Request) and IR-HTTP-014 AC-3 (Response), successor R5. Check first whether writer 2 already expired IR-HTTP-014 AC-3.
- FR-STATIC-009 and FR-STATIC-010 stay unexpired: every criterion remains true for a request without the two headers (D-070 relies on them). R2 extends them.
- 412 of a file response is HttpException(412) with ETag and Last-Modified through withHeader, so it takes the ordinary error flow.
- Release readiness runs are recorded as verification evidence, not as docs/release/0.13.0-test-results.md (that record belongs to the later release run).

## R1 (HTTP, functional) precondition evaluator: strong If-Match, quote-aware lists, If-Unmodified-Since (D-068, D-069, D-040)
## R2 (STATIC, functional) file, static and ContentSource responses: order, 412 before open, unchanged otherwise (D-066, D-067, D-070, I-002) <- R1, writer 2 ContentSource
## R3 (HTTP, interface) Request.checkPreconditions(String,long) and (File) (D-071..D-074) <- R1
## R4 (DX, operational) docs of #72 (D-075, D-091) <- R2, R3
## R5 (HTTP, interface) ProgressListener, throttle and onProgress; full 0.13.0 method sets (D-076..D-080) <- R3, writer 2 ContentSource
## R6 (HTTP, functional) coverage, untouched default path, combined cases (D-081..D-083, I-001, I-004) <- R5, writers 1/2
## R7 (HTTP, performance) average rate and burst (D-084) <- R5
## R8 (HTTP, functional) progress frequency, counting, listener failure (D-085..D-087) <- R5
## R9 (HTTP, reliability) waits: locks, minBodyRate, write timeout, abort, shutdown (D-088..D-090) <- R7
## R10 (DX, operational) docs of #73 (D-091) <- R6..R9
## R11 (REL, operational) migration notes and servlet statement (D-092, D-095) <- all writers
## R12 (REL, operational) release readiness (D-093, D-094, PRD-60, PRD-61, PRD-64) <- all writers, writer 1 longRunningTest
