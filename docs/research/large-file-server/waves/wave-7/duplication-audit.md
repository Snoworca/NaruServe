# Duplication audit — wave-7 (stage 2)

Method: compared the method signatures added in the diff windows of the four waves of the stage. The shared signatures are overrides of `InputStream`, test teardown methods and two unrelated private `parse(String)` methods (a Basic header and a test certificate).

Wave-7 changed ContentSource, FileResponder and their tests, later the Servlet adapter's end of aborted answers. Of all files, wave-4 and wave-5 share only `ProxyDocsKotlinTest.kt`.

| symbol_or_block | lanes | paths | verdict |
|---|---|---|---|

No candidates found.
