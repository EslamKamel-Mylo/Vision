#!/usr/bin/env bash
# Runs the on-device detection benchmark against a folder of real ID photos, then removes every copy.
# Usage: ./scripts/device-benchmark.sh "/path/to/photos"
#   Detection/processing timings (vision-opencv DeviceBenchmarkTest).
set -euo pipefail
SRC="$1"
A="${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb"
MOD=vision-opencv; P=com.mylo.vision.opencv.test; CLS=com.mylo.vision.opencv.DeviceBenchmarkTest; TAG=NID_BENCH
./gradlew ":$MOD:installDebugAndroidTest" -q
"$A" shell mkdir -p /data/local/tmp/nidb
find "$SRC" -type f \( -iname '*.jpg' -o -iname '*.jpeg' -o -iname '*.png' \) ! -iname '*result*' | while read -r f; do
  name=$(echo "${f#"$SRC"/}" | tr '/ ' '__')
  "$A" push "$f" "/data/local/tmp/nidb/$name" >/dev/null
done
"$A" shell run-as $P mkdir -p files/bench
"$A" shell "for f in /data/local/tmp/nidb/*; do run-as $P cp \$f files/bench/; done"
"$A" shell rm -rf /data/local/tmp/nidb
"$A" logcat -c
"$A" shell am instrument -w ${NID_FILES:+-e nidFiles $NID_FILES} -e class "${NID_CLASS:-$CLS}" "$P/androidx.test.runner.AndroidJUnitRunner" | tail -2
"$A" logcat -d | grep -E "$TAG" | sed -E "s/.*(NID_[A-Z]+)/\1/"
"$A" uninstall $P >/dev/null   # removes the copied photos with the app data
