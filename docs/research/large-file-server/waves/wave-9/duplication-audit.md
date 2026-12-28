# Duplication audit — wave-9 (stage 3)

Method: compared the changed files and the method signatures added in the diff windows of the three waves of the stage. The waves share no file, and the only shared signature is the override `close()` of a test stream.

Wave-9 changed the multipart spooling and `UploadFile.save`. Its long test repeated the generated content of `LargeBodyLongRunningTest` of stage 2; both use `GeneratedBody` since 6abe180.

| symbol_or_block | lanes | paths | verdict |
|---|---|---|---|

No candidates found.
