# Wave-12 issues

Round 1 found one product defect, fixed: after `req.bodyStream(0)` was refused, `req.throttle` and `req.onProgress` still worked (IR-HTTP-018 AC-8). The other findings of rounds 1 and 2 were test gaps, each closed with a test. Round 3 kept nothing; it named one uncounted gap, the setters during a running commit, and a test covers it since 385755f.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
