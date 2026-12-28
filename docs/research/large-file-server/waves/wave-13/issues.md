# Wave-13 issues

Ten rounds of loop P; round 10 kept nothing. Product defects found and fixed after the merge:

- TinyHttpd reads of 8192 bytes or more did not count for `minBodyRate` (FR-ENGINE-003 AC-5; older than 0.13.0), 473792c. That cap first slowed throttled uploads with large buffers; 8edec13 fixes it.
- A listener call could follow a failed read that the app survives, 8edec13.
- Throttled responses fell below the rate where the system delivers timers late, a1d7b92.
- A second thread that read the same throttled upload ended its limit, 24e0c66; such threads were also granted the credit twice and could run the listener at once, aef74a4.

The other findings were test gaps, each closed with a test that a mutation proves. Not counted: a listener call can still start at the same moment as an abort on another thread; at rates near 1 to 19 bytes per second late timers of a background process cost up to about a tenth.

No issue rows. Ledger: `docs/research/large-file-server/waves/issues-ledger.json` (`[]`).
