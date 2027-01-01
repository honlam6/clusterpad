#!/usr/bin/env bash
# Host JVM tests for pure-Java + security/protocol + v6 render modules (no Android device required).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="${TMPDIR:-/tmp}/clusterpad-tests"
rm -rf "$OUT" && mkdir -p "$OUT"
if [ -z "${JAVA_HOME:-}" ] && [ -d /opt/homebrew/opt/openjdk@17 ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17
  export PATH="$JAVA_HOME/bin:$PATH"
fi

# 0. WP7 native JPEG core host test (optional: requires a C compiler)
CC_BIN=""
for c in cc clang gcc; do if command -v "$c" >/dev/null 2>&1; then CC_BIN="$c"; break; fi; done
if [ -n "$CC_BIN" ]; then
  "$CC_BIN" -O2 -o "$OUT/test_cp_jpeg" "$ROOT/native/test_cp_jpeg.c" "$ROOT/native/cp_jpeg_core.c" -lm
  "$OUT/test_cp_jpeg" "$OUT/cp_422.jpg" "$OUT/cp_444.jpg" 92
  python3 - "$OUT/cp_422.jpg" "$OUT/cp_444.jpg" <<'PY'
import sys
try:
    from PIL import Image
except ImportError:
    Image = None
for p in sys.argv[1:3]:
    d = open(p, 'rb').read()
    assert d[:2] == b'\xff\xd8' and d[-2:] == b'\xff\xd9', p + ' SOI/EOI'
    assert len(d) > 50000, p + ' too small'
    if Image is not None:
        im = Image.open(p).convert('RGB')
        assert im.size == (1280, 480), p + ' size ' + str(im.size)
        r1, g1, b1 = im.getpixel((64, 64))
        assert r1 > 200 and g1 < 60 and b1 < 60, f'{p} red patch mismatch: {(r1, g1, b1)}'
        r2, g2, b2 = im.getpixel((160, 64))
        assert b2 > 200 and g2 < 60 and r2 < 60, f'{p} blue patch mismatch: {(r2, g2, b2)}'
print('native JPEG core OK (4:2:2 + 4:4:4 + RGBA channel check)')
PY
else
  echo "WARN: no C compiler, skipped native JPEG core host test"
fi

# 1. Zero-Android pure-module + render-engine tests
SRC="$ROOT/src/com/clusterpad"
javac -d "$OUT" -encoding UTF-8 \
  "$SRC/PngCodec.java" \
  "$SRC/PixelOps.java" \
  "$SRC/ScreenFrameConverter.java" \
  "$SRC/ScreencapRaw.java" \
  "$SRC/VideoEncoderV3.java" \
  "$SRC/QrCode.java" \
  "$SRC/Cpv5Protocol.java" \
  "$SRC/VehicleSignals.java" \
  "$SRC/DriverAssistState.java" \
  "$SRC/JpegBudget.java" \
  "$SRC/TripComputer.java" \
  "$SRC/ClusterWidgetId.java" \
  "$SRC/WidgetRect.java" \
  "$SRC/ClusterLayoutConfig.java" \
  "$SRC/ClusterImage.java" \
  "$SRC/ClusterShader.java" \
  "$SRC/ClusterPaint.java" \
  "$SRC/ClusterPath.java" \
  "$SRC/ClusterCanvas.java" \
  "$SRC/ClusterTypography.java" \
  "$SRC/ClusterPalette.java" \
  "$SRC/ClusterSceneState.java" \
  "$SRC/ClusterStyle.java" \
  "$SRC/ClusterStyleRegistry.java" \
  "$SRC/ShaderCache.java" \
  "$SRC/RenderCtx.java" \
  "$SRC/ClusterBackend.java" \
  "$SRC/WallpaperOptics.java" \
  "$SRC/CommonWidgetDrawers.java" \
  "$SRC/CarStageDrawer.java" \
  "$SRC/MediaDrawer.java" \
  "$SRC/DialDrawer.java" \
  "$SRC/StyleHorizonPro.java" \
  "$SRC/StyleTaycanChrono.java" \
  "$SRC/StyleAuroraWing.java" \
  "$SRC/StyleVinylStage.java" \
  "$SRC/StyleCyberTrack.java" \
  "$SRC/StyleMinimalistZen.java" \
  "$SRC/StyleAeroHud.java" \
  "$SRC/StyleRetroPixel.java" \
  "$SRC/ClusterRenderEngine.java" \
  "$SRC/SceneFingerprint.java" \
  "$HERE/com/clusterpad/AwtClusterCanvas.java" \
  "$HERE/com/clusterpad/AwtClusterBackend.java" \
  "$HERE/com/clusterpad/RenderPreviewHost.java" \
  "$HERE/com/clusterpad/TestPureModules.java"
java -Djava.awt.headless=true -cp "$OUT" com.clusterpad.TestPureModules
java -Djava.awt.headless=true -cp "$OUT" com.clusterpad.RenderPreviewHost "$OUT/previews"

# 2. Full Security, FOTA, Protocol, Nav, v6 render & LRC JVM tests (against android.jar on classpath)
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
    "$HERE/com/clusterpad/AwtClusterCanvas.java" \
    "$HERE/com/clusterpad/AwtClusterBackend.java" \
    "$HERE/com/clusterpad/RenderPreviewHost.java" \
    "$HERE/com/clusterpad/TestSecurityAndProtocol.java"
  (cd "$ROOT/.." && java -Djava.awt.headless=true -cp "$OUT2:$AJ" com.clusterpad.TestSecurityAndProtocol)
else
  echo "WARN: android.jar not found, skipped TestSecurityAndProtocol"
fi

# 3. Worker syntax check (optional)
if command -v node >/dev/null 2>&1; then
  node --check "$ROOT/../worker/src/index.js" && echo "worker index.js syntax OK"
fi
