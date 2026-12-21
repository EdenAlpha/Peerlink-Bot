#!/usr/bin/env bash
# Offline lab only. The selected Android emulator must already be running.
set -euo pipefail
cd "$(dirname "$0")/../../.."
build=${BUILD_DIR:-"$PWD/build/decision-core"}
adb="$ANDROID_HOME/platform-tools/adb"
: "${ANDROID_SERIAL:?Select the test emulator via ANDROID_SERIAL}"
[[ "$ANDROID_SERIAL" == emulator-* ]] || { echo 'This replay script uses a local emulator.' >&2; exit 1; }
dest=$("$adb" shell 'mktemp -d /data/local/tmp/peerlink-decisions.XXXXXX' | tr -d '\r')
[[ "$dest" =~ ^/data/local/tmp/peerlink-decisions\.[a-zA-Z0-9]+$ ]]
cleanup() {
    "$adb" shell "rm -f $dest/expected.gz $dest/test.dex && rmdir $dest"
}
trap cleanup EXIT
"$adb" push "$build/expected.gz" "$dest/expected.gz"
driver=Replay
dex="$build/replay/dex/classes.dex"
if [[ ${1:-} == paired ]]; then driver=Paired; dex="$build/paired/dex/classes.dex"; fi
"$adb" push "$dex" "$dest/test.dex"
"$adb" shell "chmod 0444 $dest/test.dex && CLASSPATH=$dest/test.dex app_process /system/bin com.peerlink.test.$driver $dest/expected.gz"
