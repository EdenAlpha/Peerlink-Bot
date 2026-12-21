#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
B=app/paused/main/java/com/peerlink/app/bot
BT=app/paused/test/java/com/peerlink/app/bot
M=lab/decisions
build=${BUILD_DIR:-"$PWD/build/decision-core"}
mkdir -p "$build"
lib="${GRADLE_HOME:?Set GRADLE_HOME to Gradle 8.11.1}/lib"
kotlin="$lib/kotlin-stdlib-2.0.20.jar"
junit="$lib/junit-4.13.2.jar:$lib/hamcrest-core-1.3.jar"
compiler() {
  java -Xmx512m -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 1.8 "$@"
}
jar="$build/peerlink-decisions.jar"
compiler -classpath "$kotlin" "$B/BotPlay.kt" "$M/src/DecisionCore.kt" -d "$jar"
if [[ -n "${ANDROID_HOME:-}" ]]; then
  mkdir -p "$build/dex"
  "$ANDROID_HOME/build-tools/35.0.0/d8" --release --min-api 26 --classpath "$kotlin" \
      --lib "$ANDROID_HOME/platforms/android-36/android.jar" --output "$build/dex" "$jar"
  wc -c "$jar" "$build/dex/classes.dex"
fi
if [[ ${1:-} == build ]]; then exit 0; fi
if [[ -f reference/BotPlay.kt ]]; then
  sed 's/^package com.peerlink.app.bot$/package reference/' reference/BotPlay.kt > "$build/Original.kt"
else
  git show "90e25876dd724c283483dc55c24cd05114fff579:$B/BotPlay.kt" | sed 's/^package com.peerlink.app.bot$/package reference/' > "$build/Original.kt"
fi
compiler -Xfriend-paths="$jar" -classpath "$kotlin:$jar:$junit" \
  "$BT/BotPlayTest.kt" "$M"/test/*.kt "$build/Original.kt" -d "$build/checks.jar"
export DECISION_FIXTURE="${DECISION_FIXTURE:-$build/expected.gz}"
run=(java -Xms48m -Xmx160m -cp "$jar:$kotlin:$build/checks.jar:$junit")
"${run[@]}" org.junit.runner.JUnitCore com.peerlink.app.bot.BotPlayTest com.peerlink.app.bot.DecisionCoreTest
"${run[@]}" com.peerlink.app.bot.MeasureKt "$@"
