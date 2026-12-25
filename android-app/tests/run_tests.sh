#!/usr/bin/env bash
# Host JVM tests for pure-Java modules (no Android device required).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="${TMPDIR:-/tmp}/clusterpad-tests"
rm -rf "$OUT" && mkdir -p "$OUT"
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
  export PATH="$JAVA_HOME/bin:$PATH"
fi
javac -d "$OUT" \
  "$ROOT/src/com/clusterpad/PngCodec.java" \
  "$ROOT/src/com/clusterpad/PixelOps.java" \
  "$ROOT/src/com/clusterpad/ScreenFrameConverter.java" \
  "$ROOT/src/com/clusterpad/ScreencapRaw.java" \
  "$ROOT/src/com/clusterpad/VideoEncoderV3.java" \
  "$HERE/com/clusterpad/TestPureModules.java"
java -cp "$OUT" com.clusterpad.TestPureModules
