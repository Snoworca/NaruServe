# Duplication audit — wave-8 (stage 2)

Method: compared the method signatures added in the diff windows of the four waves of the stage. The shared signatures are overrides of `InputStream`, test teardown methods and two unrelated private `parse(String)` methods (a Basic header and a test certificate).

Wave-8 changed Basic credentials, their challenge and Origin rule. Of all files, wave-4 and wave-5 share only `ProxyDocsKotlinTest.kt`.

| symbol_or_block | lanes | paths | verdict |
|---|---|---|---|

No candidates found.
