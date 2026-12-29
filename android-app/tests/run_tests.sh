#!/usr/bin/env bash
# Host JVM tests for pure-Java + security/protocol modules (no Android device required).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="${TMPDIR:-/tmp}/clusterpad-tests"
rm -rf "$OUT" && mkdir -p "$OUT"
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# 1. Zero-Android pure-module tests
javac -d "$OUT" \
  "$ROOT/src/com/clusterpad/PngCodec.java" \
  "$ROOT/src/com/clusterpad/PixelOps.java" \
  "$ROOT/src/com/clusterpad/ScreenFrameConverter.java" \
  "$ROOT/src/com/clusterpad/ScreencapRaw.java" \
  "$ROOT/src/com/clusterpad/VideoEncoderV3.java" \
  "$ROOT/src/com/clusterpad/QrCode.java" \
  "$ROOT/src/com/clusterpad/Cpv5Protocol.java" \
  "$ROOT/src/com/clusterpad/VehicleSignals.java" \
  "$ROOT/src/com/clusterpad/TripComputer.java" \
  "$ROOT/src/com/clusterpad/ClusterWidgetId.java" \
  "$ROOT/src/com/clusterpad/WidgetRect.java" \
  "$ROOT/src/com/clusterpad/ClusterLayoutConfig.java" \
  "$HERE/com/clusterpad/TestPureModules.java"
java -cp "$OUT" com.clusterpad.TestPureModules

# 2. Full Security, FOTA, Protocol, Nav & LRC JVM tests (against android.jar on classpath)
SDK="${SDK:-}"
if [ -z "$SDK" ]; then
  if [ -d /opt/android-sdk ]; then SDK=/opt/android-sdk
  elif [ -n "${ANDROID_HOME:-}" ]; then SDK="$ANDROID_HOME"
  else SDK=/opt/homebrew/share/android-commandlinetools; fi
fi
AJ="${AJ:-}"
if [ -z "$AJ" ]; then
  for p in "$SDK/platforms/android-34/android.jar" "$SDK/platforms/android-33/android.jar" "$SDK/platforms/android-35/android.jar"; do
    if [ -f "$p" ]; then AJ="$p"; break; fi
  done
fi
if [ -n "$AJ" ] && [ -f "$AJ" ]; then
  OUT2="${TMPDIR:-/tmp}/clusterpad-sec-tests"
  rm -rf "$OUT2" && mkdir -p "$OUT2"
  javac -source 1.8 -target 1.8 -encoding UTF-8 -classpath "$AJ" -d "$OUT2" \
    "$ROOT"/src/com/clusterpad/*.java \
    "$HERE/com/clusterpad/TestSecurityAndProtocol.java"
  (cd "$ROOT/.." && java -cp "$OUT2:$AJ" com.clusterpad.TestSecurityAndProtocol)
else
  echo "WARN: android.jar not found, skipped TestSecurityAndProtocol"
fi
