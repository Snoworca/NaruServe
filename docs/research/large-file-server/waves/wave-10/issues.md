# Wave-10 issues

Round 2 found one product defect, fixed: the error answer of a `ContentSource` that could not be opened kept a `Content-Disposition` the app had set. The other findings of rounds 1 to 5 were test gaps, each closed with a test. Round 1 also showed that Gradle skipped the module tests when only a guide changed; `docs/api`, the READMEs and the build scripts are now inputs of those tests. Round 6 kept nothing.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
