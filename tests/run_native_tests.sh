#!/usr/bin/env bash
set -eu
test_root="$(cd "$(dirname "$0")/.." && pwd)"
test_build="$(mktemp -d "${TMPDIR:-/tmp}/peerlink-native-tests.XXXXXX")"
g++ -std=c++17 -O1 -g -fsanitize=address,undefined -fno-omit-frame-pointer -pthread \
  -I"$test_root/tests/shim" "$test_root/tests/native_regression.cpp" \
  -o "$test_build/native_regression"
ASAN_OPTIONS=detect_leaks=0 "$test_build/native_regression"
g++ -std=c++17 -Wall -Wextra -Werror -pthread \
  -I"$test_root/app/src/main/jni/game" "$test_root/tests/native/game_work_mailbox_test.cpp" \
  -o "$test_build/game_work_mailbox_test"
"$test_build/game_work_mailbox_test"
for test in hidden_video hidden_pitch frame_rest; do
  g++ -std=c++17 -O2 -Wall -Wextra -Werror -fsanitize=undefined \
    -I"$test_root/app/src/main/jni/game" \
    "$test_root/tests/native/${test}_test.cpp" -o "$test_build/$test"
  "$test_build/$test"
done
