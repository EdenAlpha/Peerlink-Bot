#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
build=${BUILD_DIR:-"$PWD/build/decision-core"}
lib="$GRADLE_HOME/lib"
B=lab/decisions
sed 's/^package com.peerlink.app.bot$/package reference/' "$B/src/DecisionCore.kt" > "$build/ReferenceCore.kt"
java -Xmx512m -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
    -jvm-target 1.8 -classpath "$lib/kotlin-stdlib-2.0.20.jar" "$build/Original.kt" "$build/ReferenceCore.kt" -d "$build/reference.jar"
bash "$B/android/build.sh" "$build/peerlink-decisions.jar" "$build/paired" "$build/reference.jar"
