#!/bin/sh
# Compila y corre las pruebas del núcleo (solo necesita Java).
set -e
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
javac -d "$OUT" app/src/main/java/com/loop/core/*.java tests/com/loop/core/CoreTests.java
java -cp "$OUT" com.loop.core.CoreTests
