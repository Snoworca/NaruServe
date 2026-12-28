# Duplication audit — wave-13 (stage 5)

Method: the stage has one wave, so no two lanes can hold the same symbol. The files changed in the diff window and the commits after the merge were compared with the Transfer* classes of wave-12.

Pacing, counting and the wait list each have one class (`TransferThrottle`, `TransferProgress`, `ThrottleWaits`), which responses and uploads share through `TransferMeter`. The tests share `TransferHarness` and `FakeTransferTime`; the socket tests of both adapters share `ThrottleCases`.

| symbol_or_block | lanes | paths | verdict |
|---|---|---|---|

No candidates found.
