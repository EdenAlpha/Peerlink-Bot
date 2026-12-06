#!/usr/bin/env bash
# Isolated Android file-proxy feasibility test; this does not build PeerLink.
set -euo pipefail
if [ "$#" -ne 3 ]; then
  echo 'Usage: build.sh OUTPUT_DIRECTORY ANDROID_SDK_DIRECTORY JDK_DIRECTORY' >&2
  exit 2
fi
source_dir=$(cd "$(dirname "$0")" && pwd)
output_dir=$1
sdk_dir=$2
jdk_dir=$3
build_tools="$sdk_dir/build-tools/35.0.0"
android_jar="$sdk_dir/platforms/android-36/android.jar"
mkdir -p "$output_dir"
output_dir=$(cd "$output_dir" && pwd)
mkdir -p "$output_dir/classes" "$output_dir/dex"
"$build_tools/aapt" package -f -M "$source_dir/AndroidManifest.xml" -I "$android_jar" -F "$output_dir/unsigned.apk"
"$jdk_dir/bin/javac" -source 8 -target 8 -bootclasspath "$android_jar" -d "$output_dir/classes" \
  "$source_dir/src/com/peerlink/proxypoc/ProxyTest.java"
mapfile -t classes < <(find "$output_dir/classes" -name '*.class' -type f | sort)
"$build_tools/d8" --min-api 26 --lib "$android_jar" --output "$output_dir/dex" "${classes[@]}"
(cd "$output_dir/dex" && zip -q "$output_dir/unsigned.apk" classes.dex)
"$build_tools/zipalign" -f 4 "$output_dir/unsigned.apk" "$output_dir/aligned.apk"
if [ ! -f "$output_dir/test.keystore" ]; then
  "$jdk_dir/bin/keytool" -genkeypair -keystore "$output_dir/test.keystore" -storepass android -keypass android \
    -alias proxy-test -dname 'CN=Local Android Proxy Test' -keyalg RSA -keysize 2048 -validity 7 >/dev/null 2>&1
fi
"$build_tools/apksigner" sign --ks "$output_dir/test.keystore" --ks-key-alias proxy-test --ks-pass pass:android \
  --out "$output_dir/proxy-test.apk" "$output_dir/aligned.apk"
"$build_tools/apksigner" verify "$output_dir/proxy-test.apk"
sha256sum "$output_dir/proxy-test.apk"
