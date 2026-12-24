#!/usr/bin/env bash
# Build ClusterPad.apk offline (macOS, brew android-commandlinetools + openjdk@17)
set -e
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
export PATH=$JAVA_HOME/bin:$PATH
SDK=/opt/homebrew/share/android-commandlinetools
BT=$SDK/build-tools/34.0.0
AJ=$SDK/platforms/android-33/android.jar
rm -rf build && mkdir -p build/classes build/dex
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk --manifest AndroidManifest.xml -I $AJ -A assets -R build/res.zip --auto-add-overlay
javac -source 1.8 -target 1.8 -encoding UTF-8 -classpath $AJ -d build/classes src/com/clusterpad/*.java
$BT/d8 --lib $AJ --output build/dex $(find build/classes -name '*.class' | tr '\n' ' ') 2>/dev/null
(cd build/dex && zip -q ../base.apk classes.dex)
$BT/zipalign -f 4 build/base.apk build/aligned.apk
KS=debug.keystore
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -alias clusterpad \
  -storepass clusterpad -keypass clusterpad -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ClusterPad"
$BT/apksigner sign --ks "$KS" --ks-pass pass:clusterpad --key-pass pass:clusterpad \
  --out ClusterPad.apk build/aligned.apk
echo "built: $(pwd)/ClusterPad.apk"
