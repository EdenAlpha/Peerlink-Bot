#!/usr/bin/env bash
# A compact, self-contained Android replay, including required Kotlin runtime code.
set -euo pipefail
cd "$(dirname "$0")/../../.."
build=${BUILD_DIR:-"$PWD/build/decision-core"}
input="${1:-$build/peerlink-decisions.jar}"
out="${2:-$build/replay}"
mkdir -p "$out/java" "$out/dex"
platform="$ANDROID_HOME/platforms/android-36/android.jar"
tools="$ANDROID_HOME/build-tools/35.0.0"
stdlib="$GRADLE_HOME/lib/kotlin-stdlib-2.0.20.jar"
driver=Replay
program=("$input")
if [[ -n ${3:-} ]]; then
  driver=Paired
  program+=("$3")
fi
javac --release 8 -cp "$input:$platform:$stdlib:${3:-$input}" -d "$out/java" "lab/decisions/android/$driver.java"
jar cf "$out/driver.jar" -C "$out/java" com
java -Xmx700m -cp "$tools/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 26 \
  --pg-conf lab/decisions/android/standalone.pro --lib "$platform" --output "$out/dex" \
  "$stdlib" "${program[@]}" "$out/driver.jar"
wc -c "$out/dex/classes.dex"
