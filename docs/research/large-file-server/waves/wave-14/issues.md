# Wave-14 issues

Six rounds of loop P; round 6 kept nothing. No product defect was found. Corrected on the guide pages after the merge:

- What a progress listener hears for a body of 0 bytes, 481ed8b; that wording was too narrow for `Content-Length: 0` and for an empty `res.stream`, d260e55 states one rule.
- The migration guide names `req.bodyStream()` for a raw body, 738f544.

The other findings were page changes that no docs test noticed: 1e210fd, 2eff8cf and cd71976 pin the statements and the places that repeat them. Not counted, since no criterion of this wave asks for them on those pages: the header of the first table in `express-migration.md`, the chunked row in `request.md`, a `304` line in `response.md`.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
