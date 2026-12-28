# usage: savepatch.sh <name>
git diff f67e9441 -- build.gradle src/test/java/com/snoworca/naruserve/build/{BuildChecksTest,BuildLayoutTest,LongRunningTestTaskTest,PublishedPomTest}.java > "$S/patches/$1"
