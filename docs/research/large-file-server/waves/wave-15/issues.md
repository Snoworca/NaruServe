# Wave-15 issues

Three rounds of loop P; round 3 kept nothing. No product defect was found. Corrected after the merge:

- The notes and the servlet guide did not name that an error answer of the app is cut behind a head that a filter sent, da4f441, da6938b.
- The notes named `minBodyRate` only for bodies that the app reads itself; it applies to every request body, da6938b.
- The notes did not name how `If-None-Match` reads a comma or `*` inside a quoted tag, da6938b.
- The check of the release runs took a later 0 for the exit status, da4f441.

The release runs of OPS-REL-019 passed at da6938b. The first `longRunningTest` run stopped one test for want of free disk space; the first trial of the vulnerability scan ended `pending` after a failed download, with exit status 0, so the status in the report has to be read.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
