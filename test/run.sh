#!/bin/bash
set -e
cd "$(dirname "$0")/.."
O=$(mktemp -d)
S=app/src/main/java/com/matan/hakrana
javac -encoding UTF-8 -d "$O" $S/MediaServer.java $S/Tv.java $S/Names.java test/FakeTvTest.java
java -Dfile.encoding=UTF-8 -cp "$O" FakeTvTest
