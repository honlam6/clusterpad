#!/usr/bin/env bash
# Build ClusterPad.apk offline (auto-detects Linux /opt/android-sdk or macOS brew)
# Usage:
#   bash build_apk.sh                           # local debug build (debug.keystore)
#   BUILD_MODE=release RELEASE_KEYSTORE=/path/to/rel.jks \
#     RELEASE_STORE_PASS=... RELEASE_KEY_PASS=... RELEASE_KEY_ALIAS=... \
#     bash build_apk.sh                         # hardened release build
set -euo pipefail

if [ -z "${JAVA_HOME:-}" ]; then
  if [ -d /opt/homebrew/opt/openjdk@17 ]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi
if [ -z "${SDK:-}" ]; then
  if [ -d /opt/android-sdk ]; then
    SDK=/opt/android-sdk
  else
    SDK=/opt/homebrew/share/android-commandlinetools
  fi
fi
if [ -z "${BT:-}" ]; then
  if [ -d "$SDK/build-tools/35.0.0" ]; then
    BT="$SDK/build-tools/35.0.0"
  else
    BT="$SDK/build-tools/34.0.0"
  fi
fi
if [ -z "${AJ:-}" ]; then
  if [ -f "$SDK/platforms/android-33/android.jar" ]; then
    AJ="$SDK/platforms/android-33/android.jar"
  else
    AJ="$SDK/platforms/android-34/android.jar"
  fi
fi

BUILD_MODE="${BUILD_MODE:-debug}"
if [ ! -f assets/firmware_manifest.properties ]; then
  echo "ERROR: assets/firmware_manifest.properties missing! Run: python3 ../firmware/build_dynamic.py --mode=all" >&2
  exit 1
fi

rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk --manifest AndroidManifest.xml -I "$AJ" -A assets -R build/res.zip --auto-add-overlay
javac -source 1.8 -target 1.8 -encoding UTF-8 -classpath "$AJ" -d build/classes src/com/clusterpad/*.java
"$BT/d8" --lib "$AJ" --output build/dex $(find build/classes -name '*.class' | sort) 2>/dev/null
(cd build/dex && zip -q ../base.apk classes.dex)
# WP7 optional native JPEG encoder (libcp_jpeg.so) — prebuilt per-ABI shared libraries
if [ -d lib ]; then
  zip -q -r build/base.apk lib
fi
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk

if [ "$BUILD_MODE" = "release" ]; then
  if [ -z "${RELEASE_KEYSTORE:-}" ] || [ ! -f "$RELEASE_KEYSTORE" ]; then
    echo "ERROR: BUILD_MODE=release requires a private RELEASE_KEYSTORE (refusing public debug.keystore!)" >&2
    exit 1
  fi
  : "${RELEASE_STORE_PASS:?RELEASE_STORE_PASS is required for release builds}"
  : "${RELEASE_KEY_PASS:=$RELEASE_STORE_PASS}"
  KS="$RELEASE_KEYSTORE"
  EXTRA_ALIAS=()
  if [ -n "${RELEASE_KEY_ALIAS:-}" ]; then
    EXTRA_ALIAS=(--ks-key-alias "$RELEASE_KEY_ALIAS")
  fi
  "$BT/apksigner" sign \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --ks "$KS" \
    "${EXTRA_ALIAS[@]}" \
    --ks-pass "env:RELEASE_STORE_PASS" \
    --key-pass "env:RELEASE_KEY_PASS" \
    --out ClusterPad.apk build/aligned.apk
else
  KS=debug.keystore
  [ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias clusterpad \
    -storepass clusterpad -keypass clusterpad -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ClusterPad Debug"
  "$BT/apksigner" sign \
    --v2-signing-enabled true \
    --v3-signing-enabled true \
    --ks "$KS" \
    --ks-pass pass:clusterpad \
    --key-pass pass:clusterpad \
    --out ClusterPad.apk build/aligned.apk
fi

"$BT/apksigner" verify --verbose --print-certs ClusterPad.apk | grep -E "Verified|Signer #1 certificate SHA-256"
echo "built ($BUILD_MODE): $(pwd)/ClusterPad.apk"
