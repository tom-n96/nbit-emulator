#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build/main build/test
javac --release 17 -encoding UTF-8 -d build/main src/*.java
javac --release 17 -encoding UTF-8 -cp build/main -d build/test test/*.java
java -Djava.awt.headless=true -cp build/main:build/test Tests
jar --create --file nbit.jar --main-class Main -C build/main .
