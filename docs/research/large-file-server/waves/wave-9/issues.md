# Wave-9 issues

Round 1 found that a failed save through a dangling link deleted the link and kept the partial copy (FR-MULTIPART-007 AC-11 added). Round 2 found the same outcome on Java 8 when the canonical path of the link was cached. Both fixed. The other findings of rounds 1 to 3 were test gaps, each closed with a test. Round 4 kept nothing.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
