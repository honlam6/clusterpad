#!/usr/bin/env bash
# Build ClusterPad.apk offline (auto-detects Linux /opt/android-sdk or macOS brew)
set -e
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
rm -rf build && mkdir -p build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk --manifest AndroidManifest.xml -I "$AJ" -A assets -R build/res.zip --auto-add-overlay
javac -source 1.8 -target 1.8 -encoding UTF-8 -classpath "$AJ" -d build/classes src/com/clusterpad/*.java
"$BT/d8" --lib "$AJ" --output build/dex $(find build/classes -name '*.class' | tr '\n' ' ') 2>/dev/null
(cd build/dex && zip -q ../base.apk classes.dex)
"$BT/zipalign" -f 4 build/base.apk build/aligned.apk
KS=debug.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias clusterpad \
  -storepass clusterpad -keypass clusterpad -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ClusterPad"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:clusterpad --key-pass pass:clusterpad \
  --out ClusterPad.apk build/aligned.apk
echo "built: $(pwd)/ClusterPad.apk"
