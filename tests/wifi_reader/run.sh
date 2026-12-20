#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${RELEASE_JAR:?Provide the Android release runtime classes.jar}"
: "${KOTLIN_STDLIB:?Provide the Kotlin standard library jar}"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
export CLASSPATH="$out:$RELEASE_JAR:$KOTLIN_STDLIB"
javac -d "$out" tests/wifi_reader/android/graphics/Bitmap.java tests/wifi_reader/ReplayBoards.java
java -Xmx1400m ReplayBoards "$@"
