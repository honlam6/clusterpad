# ClusterPad v5.0 Host-Rendered + HW JPEG Cluster Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild ClusterPad on branch `feat/host-rendered-cluster` so the Android head-unit App renders a 100% original, modern, fully adjustable `1280×480` instrument cluster via `Canvas` (verified with offline `1280×480` PNG screenshots) and streams Baseline YUV420 JPEG frames to the AMT630HV100 hardware JPEG decoder (`mfc_jpegdec`) + hardware LCD video layer (`ark_lcd_*`), while decoding all E260S warning lamps, 13 door/light channels, and 4-wheel TPMS and preserving every existing ClusterPad feature (phone console, OTA extractor, SafetyGuard, disclaimers, U-disk rollback, custom car model/icons/wallpapers, Amap/PSMap AIDL nav, lyrics, trip ledger).

**Architecture:** The E260S cluster firmware (`cp_v5_firmware.c`, 2 minimal hooks, zero AWTK widget injection) pushes raw `pkt10[112] + pkt11[56]` telemetry on-change (≤50 ms) over TCP `10004` (`CPV5`) and hardware-decodes `1280×480` Baseline YUV420 JPEG frames from TCP `10006` directly onto the hardware LCD layer with 3 s watchdog / disconnect / steering-wheel triple-press / FOTA auto-fallback. The Android App decodes all signals in pure Java (`VehicleSignals`), drives a 12-widget, 2-preset (`Starlight Minimal` / `Aero Dual-Arc`) rendering engine (`ClusterRenderEngine`) shared by live head-unit preview, phone console (`/api/v5/preview.jpg`), and offline JVM visual verification.

**Tech Stack:** ARMv7 freestanding C + GNU AS (`arm-none-eabi-gcc`), Python 3 (`build_v5.py`, `repack.py`, `verify_stub.py`), Java 8 (`javac -source 1.8 -target 1.8` against `android.jar`, `minSdk 28` / `targetSdk 28`, zero Gradle, zero external dependencies), GCC ASan/UBSan/TSan host tests, JVM unit tests + Java2D offline `1280×480` PNG renderer.

**Spec:** `docs/superpowers/specs/2026-12-29-host-rendered-cluster-design.md`

## Global Constraints

- Branch: `feat/host-rendered-cluster` only; do NOT modify `main`.
- Android build: zero Gradle, zero external dependencies, strict Java 8 (`-source 1.8 -target 1.8`), `minSdk 28` / `targetSdk 28`, builds via `cd android-app && bash build_apk.sh`.
- Safety red lines: NEVER weaken `SafetyGuard` hard blocks (`|speed| > 0.5 m/s`, corrupt/zip-bomb archive, invalid UPDF container, triple CRC failure); keep disclaimer modals on first launch and before every flash/rollback; keep FAT32 U-disk rollback guide intact.
- Anti-plagiarism & originality: 100% original ClusterPad UI, code, and `CPV5` protocol; every E260S firmware address and signal bit MUST be verified directly against `analysis/app.asm` / `analysis/app_cluster.bin`, and `analysis/verify_stub.py` MUST report `suspect=0`.
- Preserve all existing `main` data/utility modules: `LanLogServer`, `OtaExtractor`, `UpdateChecker`, `UsageStats`, `VehicleIdentity`, `CarModelImporter`, `AmapJsonAidlBridge` (passive tx2, 30407 + 80189, no tx1 launch), `PsmapAidlBridge` (tx 28/29/30), `NavController` (a11y merge + planning filter), `NavNotificationService`, `LyricProviders`, `LrcCache`, `TripHistoryStore`, `VhalProbe`.
- Keep `HANDOVER.md` updated in the same commit series upon completion.

## Review Focus

- **Legacy v4.x firmware detection on TCP 10004**: When the v5.0 App connects to a cluster still running v4.x (`0x435004xx`), `Cpv5Protocol` must cleanly detect the legacy magic/frame, avoid crashing or spamming reconnects, and surface an upgrade prompt pointing to Tab ③ (tested in Task 3 & Task 6).
- **Oversized or corrupted `FRAME_JPEG` / `TELEMETRY_RAW` payloads**: Frames with `payload_len > 256 KB`, bad `CPV5` magic, bad CRC32, or truncated bytes must be rejected without buffer overflow or stuck parser state on both C firmware and Java client (tested in Task 2 & Task 3).
- **Corrupted or out-of-bounds widget layout JSON**: Manually edited or malformed JSON posted to `/api/v5/layout` or loaded from `SharedPreferences` must clamp coordinates to `0..1280` / `0..480`, enforce min width/height, and fall back gracefully to preset defaults without NPE (tested in Task 4).
- **Safety-critical alert visibility during active driving**: When doors/hood/trunk open, TPMS alarms, or critical fault lamps trigger while speed > 0 or navigation is active, `ClusterRenderEngine` must render a high-priority top safety banner above normal cards and never clip or hide critical lamps (tested in Task 3 & Task 5).
- **Firmware watchdog & FOTA auto-fallback**: When TCP `10006` stalls >3000 ms, disconnects, steering-wheel subpage key is pressed 3× within 2000 ms, `anim_done == 0`, or OEM FOTA activates, the C firmware must immediately disable the hardware video layer and release all `vbuf` slots without leaking memory (tested in Task 2).

---

### Task 1: Verify E260S Hardware Decoder, LCD Layer & Full Signal Map from `analysis/app.asm`

**Files:**
- Create: `analysis/verify_e260s_v5_symbols.py`
- Create: `firmware/e260s_v5_syms.h`
- Create: `docs/e260s_signal_map.md`

**Interfaces:**
- Consumes: `analysis/app.asm`, `analysis/app_cluster.bin`, `firmware/update.bin`
- Produces:
  - `firmware/e260s_v5_syms.h` with verified `#define` addresses for `FN_MFC_INIT`, `FN_MFC_JPEGDEC`, `FN_MFC_UNINIT`, `FN_DCACHE_CLEAN`, `FN_LCD_SET_SYNC`, `FN_LCD_SET_SIZE`, `FN_LCD_SET_FMT`, `FN_LCD_ENABLE`, `FN_LCD_SET_POS`, `FN_LCD_SET_YADDR`, `FN_LCD_SET_UADDR`, `FN_LCD_SET_VADDR`, `FN_LCD_SET_YUV420_MODE`, `FN_LCD_WAIT_VSYNC`, `FN_VBUF_LOCK`, `FN_VBUF_UNLOCK`, `FN_VBUF_GET_FREE`, `FN_VBUF_SET_DISPLAY`, `FN_VBUF_RELEASE`, `VEH_PKT10_ADDR`, `VEH_PKT11_ADDR`, `REG_ANIM_DONE`, `OEM_UPG_STATE_ADDR`, `HOOK_SCHED_VA`, `HOOK_SUBPAGE_VA`
  - `docs/e260s_signal_map.md` documenting every verified byte/bit offset in E260S `pkt10[112]` and `pkt11[56]` (gear, READY, drive mode, speed, power `+102.0 kW`, SOC, range, voltage, current, ODO, trip, charging, day/night, 13 door/light channels, 4-wheel TPMS, all warning lamps)

- [ ] **Step 1: Write `analysis/verify_e260s_v5_symbols.py` to locate and fingerprint every E260S hardware/LCD/vbuf/telemetry symbol**

Use opcode/string/callee pattern matching against `analysis/app_cluster.bin` and `analysis/app.asm` so every address is proven by instruction bytes (not copied blindly from another vehicle). Fail with non-zero exit if any symbol is missing or ambiguous.

- [ ] **Step 2: Run the verification script and inspect disassembly of every matched function**

Run: `python3 analysis/verify_e260s_v5_symbols.py --dump-header firmware/e260s_v5_syms.h`
Expected: `ALL SYMBOLS VERIFIED (0 missing, 0 ambiguous)` and `firmware/e260s_v5_syms.h` generated.

- [ ] **Step 3: Disassemble E260S `driving_page` lamp/door/TPMS handlers in `analysis/app.asm` and document `docs/e260s_signal_map.md`**

Extract every reference to `0x2207df78` (`pkt10`) and `pkt11` in `analysis/app.asm` to verify exact byte offsets and bitmasks for gear, READY, drive mode, 13 door/light states, 4-wheel TPMS, and all warning lamps; write the verified table into `docs/e260s_signal_map.md`.

- [ ] **Step 4: Commit**

```bash
git add analysis/verify_e260s_v5_symbols.py firmware/e260s_v5_syms.h docs/e260s_signal_map.md
git commit -m "analysis: verify E260S HW JPEG/LCD symbols and full pkt10/pkt11 signal map"
```

---

### Task 2: Build & Test E260S v5.0 Hardware-Decoded Display & Telemetry Firmware

**Files:**
- Create: `firmware/cp_v5_firmware.c`
- Create: `firmware/cp_v5_trampoline.s`
- Create: `firmware/build_v5.py`
- Create: `firmware/test_v5_host.c`
- Modify: `firmware/link_stub.py` (only if needed to accept source path flag cleanly without breaking v4 scripts)

**Interfaces:**
- Consumes: `firmware/e260s_v5_syms.h`, `firmware/repack.py`, `firmware/update.bin`
- Produces:
  - `firmware/update_v5.bin` (UPDF v3 triple-CRC verified, 2 hooks only, zero ROMA/AWTK widget changes)
  - `firmware/cluster_ICsystem_v5.zip` + `android-app/assets/base_v5_update.bin` + updated `android-app/assets/firmware_manifest.properties`
  - `CPV5` wire protocol on TCP `10004` (`0x01 TELEMETRY_RAW`, `0x10 DISPLAY_CTRL`, `0x12 KEEPALIVE`, `0x81 ACK`) and TCP `10006` (`0x21 FRAME_JPEG`)

- [ ] **Step 1: Write failing host test suite `firmware/test_v5_host.c`**

Cover:
1. `test_cpv5_header_crc_reject`: rejects bad magic, bad CRC32, `payload_len > 256*1024`, truncated frame.
2. `test_telemetry_push_on_change`: changing 1 byte in `pkt10` triggers `TELEMETRY_RAW (0x01)` within 50 ms; steady state sends 1 Hz heartbeat; payload carries `CP_FW_VER = 0x43500500U`, `1280×480`, `pkt10[112]`, `pkt11[56]`, `day_night`, `subpage_seq`.
3. `test_hw_jpeg_decode_and_vbuf_swap`: valid `FRAME_JPEG (0x21)` calls `dcache_clean` → `mfc_jpegdec` → `vbuf_set_display` → `ark_lcd` enable and releases previous `vbuf` cleanly (0 leaked buffers).
4. `test_watchdog_3s_auto_restore`: advancing tick by 3001 ms without `FRAME_JPEG` or `KEEPALIVE` disables hardware video layer and restores OEM LCD state.
5. `test_disconnect_and_fota_restore`: TCP `10006` disconnect, `anim_done == 0`, or `OEM_UPG_STATE_ADDR != 0` immediately disables video layer and ignores frames.
6. `test_steering_wheel_triple_press_toggle`: 3 subpage changes within 2000 ms toggles `user_override_oem` and restores OEM layer immediately.

- [ ] **Step 2: Run host test to verify it fails before implementation**

Run: `gcc -DHOST_TEST -fsanitize=address,undefined -Wall -Wextra -Werror firmware/test_v5_host.c -o /tmp/test_v5_host`
Expected: FAIL (missing `cp_v5_firmware.c` symbols).

- [ ] **Step 3: Implement `firmware/cp_v5_firmware.c` and `firmware/cp_v5_trampoline.s`**

Implement freestanding ARMv7 C engine (zero libc/libgcc/float dependencies, custom CRC32/memcpy/memset) with:
- Task 1 (`cp5_ctrl`): TCP `10004` client to `192.168.2.99`, 50 ms poll, `TELEMETRY_RAW` on-change / 1 Hz heartbeat, `DISPLAY_CTRL`, `KEEPALIVE`, `ACK`.
- Task 2 (`cp5_vid`): TCP `10006` client to `192.168.2.99`, receives `FRAME_JPEG (0x21)` (≤256 KB), calls `mfc_init(JPEG)` lazily, `dcache_clean`, `mfc_jpegdec`, double-buffered `vbuf` swap + `ark_lcd` enable/sync, 3 s watchdog + disconnect/FOTA/triple-press restore.
- Hook #1 (`HOOK_SCHED_VA`): starts `cp5_ctrl` and `cp5_vid` after boot.
- Hook #2 (`HOOK_SUBPAGE_VA`): observes subpage index transitions and passes through to OEM renderer untouched.

- [ ] **Step 4: Run GCC ASan/UBSan + TSan host tests**

Run:
```bash
gcc -DHOST_TEST -O1 -g -fsanitize=address,undefined -Wall -Wextra -Werror firmware/test_v5_host.c firmware/cp_v5_firmware.c -o /tmp/test_v5_host && /tmp/test_v5_host
gcc -DHOST_TEST -O1 -g -fsanitize=thread -Wall -Wextra -Werror firmware/test_v5_host.c firmware/cp_v5_firmware.c -pthread -o /tmp/test_v5_tsan && /tmp/test_v5_tsan
```
Expected: `ALL TESTS PASSED` with 0 sanitizer findings.

- [ ] **Step 5: Implement `firmware/build_v5.py`, build ARMv7 binary, and verify with `analysis/verify_stub.py`**

Install `gcc-arm-none-eabi` and `python3-capstone` if absent (`sudo apt-get update && sudo apt-get install -y gcc-arm-none-eabi python3-capstone`), then run:
```bash
python3 firmware/build_v5.py
python3 analysis/verify_stub.py --bin firmware/update_v5.bin
```
Expected: `update_v5.bin` built with valid UPDF v3 triple CRC, `suspect=0`, and `android-app/assets/base_v5_update.bin` + `firmware_manifest.properties` updated.

- [ ] **Step 6: Commit**

```bash
git add firmware/cp_v5_firmware.c firmware/cp_v5_trampoline.s firmware/build_v5.py firmware/test_v5_host.c firmware/update_v5.bin firmware/cluster_ICsystem_v5.zip android-app/assets/base_v5_update.bin android-app/assets/firmware_manifest.properties
git commit -m "feat(firmware): add ClusterPad v5.0 HW JPEG display & full telemetry engine"
```

---

### Task 3: Pure-Java CPV5 Protocol, Full E260S Signal/Lamp Decoder & Trip Computer

**Files:**
- Create: `android-app/src/com/clusterpad/Cpv5Protocol.java`
- Create: `android-app/src/com/clusterpad/VehicleSignals.java`
- Create: `android-app/src/com/clusterpad/TripComputer.java`
- Modify: `android-app/tests/com/clusterpad/TestPureModules.java`
- Modify: `android-app/tests/run_tests.sh`

**Interfaces:**
- Consumes: `docs/e260s_signal_map.md`
- Produces:
  - `Cpv5Protocol`: `MAGIC = 0x35565043`, `HDR_BYTES = 20`, `MSG_TELEMETRY_RAW = 0x01`, `MSG_DISPLAY_CTRL = 0x10`, `MSG_KEEPALIVE = 0x12`, `MSG_FRAME_JPEG = 0x21`, `MSG_ACK = 0x81`, `encodeFrame(int type, int flags, int seq, byte[] payload, int len)`, `decodeHeader(byte[] hdr)`, `isLegacyV4Header(byte[] hdr)`, `verifyCrc32(byte[] payload, int off, int len, int expectedCrc)`
  - `VehicleSignals`: `parse(byte[] pkt10, byte[] pkt11, int dayNight, int subpageSeq)` returning immutable snapshot with speed, gear, ready, driveMode, powerKw, powerValid, voltageV, currentA, motorRpm, socPct, rangeKm, odoKm, tripKm, charging, chargeRemainMin, isNight, outsideTempC, clockHour, clockMin, doorMask (6 bits), lightMask (7 bits), `TpmsWheel[4]` (pressureKpa, tempC, lowAlarm, highTempAlarm, sensorFault), `long lampMask` (all verified tell-tales), `List<SafetyAlert> activeAlerts()`
  - `TripComputer`: `update(VehicleSignals s, long nowMs)` with 64-bit integer trapezoidal integration (`+102.0 kW` offset & `<= 150 kW` positive-only peak power guard), `snapshot()`, `reset()`

- [ ] **Step 1: Add failing unit tests in `android-app/tests/com/clusterpad/TestPureModules.java`**

Add tests:
1. `testCpv5FramingAndLegacyDetection`: round-trip encode/decode, CRC mismatch rejection, oversize rejection (`> 256 KB`), and `isLegacyV4Header` returns `true` for v4.x `0x72` frame header.
2. `testVehicleSignalsDecodeAll`: constructs synthetic E260S `pkt10[112] + pkt11[56]` matching `docs/e260s_signal_map.md` and asserts speed, gear `D`, `powerKw = +17.5` (`pwr_raw = 1195`), `powerKw = -8.2` (`pwr_raw = 938`), bit15 invalid fallback, SOC, range, all 6 doors + 7 lights, 4-wheel TPMS pressure/temp/alarms, turn/beam/seatbelt/ABS/EPB/battery lamps, and prioritized `activeAlerts()`.
3. `testTripComputerPowerOffsetAndPeakGuard`: verifies net kWh, regen kWh, and that negative regen never underflows `peakPowerKw` (preserving v4.3 regression test).

- [ ] **Step 2: Run pure-module JVM tests to confirm failure**

Run: `bash android-app/tests/run_tests.sh`
Expected: FAIL (new classes not yet created).

- [ ] **Step 3: Implement `Cpv5Protocol.java`, `VehicleSignals.java`, and `TripComputer.java`**

Implement with zero Android imports (`java.util.*`, `java.util.zip.CRC32` only) so they run identically in JVM tests and on Android 9. Add them to `run_tests.sh` pure-module compile list.

- [ ] **Step 4: Run tests to verify pass**

Run: `bash android-app/tests/run_tests.sh`
Expected: PASS (all existing + new pure-module tests pass).

- [ ] **Step 5: Commit**

```bash
git add android-app/src/com/clusterpad/Cpv5Protocol.java android-app/src/com/clusterpad/VehicleSignals.java android-app/src/com/clusterpad/TripComputer.java android-app/tests/com/clusterpad/TestPureModules.java android-app/tests/run_tests.sh
git commit -m "feat(android): add CPV5 protocol, full E260S signal/lamp decoder, and TripComputer"
```

---

### Task 4: Modular 12-Widget Layout Model & Dual Built-in Modern Presets

**Files:**
- Create: `android-app/src/com/clusterpad/ClusterWidgetId.java`
- Create: `android-app/src/com/clusterpad/WidgetRect.java`
- Create: `android-app/src/com/clusterpad/ClusterLayoutConfig.java`
- Modify: `android-app/tests/com/clusterpad/TestPureModules.java`
- Modify: `android-app/tests/run_tests.sh`

**Interfaces:**
- Produces:
  - `ClusterWidgetId` enum: `TELLTALE_BAR`, `STATUS_BAR`, `SPEED_CLUSTER`, `GEAR_STRIP`, `POWER_GAUGE`, `BATTERY_RANGE`, `CAR_STAGE`, `NAV_CARD`, `TRAFFIC_LIMIT`, `MEDIA_LYRIC`, `TRIP_TPMS_CARD`, `BG_PIP_LAYER` (each with key, Chinese display label, default minW/minH)
  - `WidgetRect`: `x, y, w, h` (px on `1280×480`), `scale` (`0.6f..1.6f`), `alpha` (`0.15f..1.0f`), `visible` (`boolean`), `clamped()`
  - `ClusterLayoutConfig`: `PRESET_STARLIGHT_MINIMAL = "starlight_minimal"`, `PRESET_AERO_DUAL_ARC = "aero_dual_arc"`, `forPreset(String presetId)`, `get(ClusterWidgetId id)`, `set(ClusterWidgetId id, WidgetRect r)`, `hitTest(int x, int y)` (returns topmost non-background visible widget), `toJson()`, `fromJson(String json)` (never throws, clamps all bounds)

- [ ] **Step 1: Add failing unit tests in `TestPureModules.java`**

Assert:
1. Both `PRESET_STARLIGHT_MINIMAL` and `PRESET_AERO_DUAL_ARC` define all 12 widgets within `0..1280` × `0..480`.
2. In both presets, no two foreground content widgets overlap (excluding `BG_PIP_LAYER`).
3. `fromJson(toJson())` round-trips every widget field accurately.
4. `fromJson("{bad json")` and out-of-range coordinates (`x=-500, w=9999, scale=99`) recover cleanly with clamped valid geometry.

- [ ] **Step 2: Run tests to verify failure**

Run: `bash android-app/tests/run_tests.sh`
Expected: FAIL.

- [ ] **Step 3: Implement `ClusterWidgetId.java`, `WidgetRect.java`, and `ClusterLayoutConfig.java`**

Design exact, balanced `1280×480` coordinates for both presets (`Starlight Minimal` 3-column cockpit and `Aero Dual-Arc` symmetric twin-arc cockpit) with clean gutters (`≥16px` between cards) and zero foreground overlap. Implement zero-dependency JSON serialization/parsing.

- [ ] **Step 4: Run tests to verify pass**

Run: `bash android-app/tests/run_tests.sh`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add android-app/src/com/clusterpad/ClusterWidgetId.java android-app/src/com/clusterpad/WidgetRect.java android-app/src/com/clusterpad/ClusterLayoutConfig.java android-app/tests/com/clusterpad/TestPureModules.java android-app/tests/run_tests.sh
git commit -m "feat(android): add 12-widget adjustable layout model with Starlight Minimal and Aero Dual-Arc presets"
```

---

### Task 5: Original Luxury Modern Cluster Render Engine & Offline 1280×480 PNG Visual Verification

**Files:**
- Create: `android-app/src/com/clusterpad/ClusterSceneState.java`
- Create: `android-app/src/com/clusterpad/ClusterPalette.java`
- Create: `android-app/src/com/clusterpad/ClusterRenderEngine.java`
- Create: `android-app/tests/com/clusterpad/RenderPreviewHost.java`

**Interfaces:**
- Consumes: `VehicleSignals`, `TripComputer`, `ClusterLayoutConfig`, `WidgetRect`, `ClusterWidgetId`
- Produces:
  - `ClusterSceneState`: aggregates `VehicleSignals`, `TripComputer.Snapshot`, nav state (turn icon, distance, next road, remain dist/time, ETA, speed limit, lanes), traffic light state (color, countdown sec, dir), media/lyric state (title, artist, 3 lyric lines, progress 0..1000, elapsed/total text, album art bitmap), active subpage card (`0=trip, 1=tpms, 2=electrical`), optional wallpaper bitmap, optional `pipFrame` bitmap, edit-mode selected `ClusterWidgetId`
  - `ClusterPalette`: original ClusterPad Day & Night color tokens (ambient gradient, frosted card fill/border/inner highlight, primary/secondary/muted text, speed glow, discharge cyan→amber, regen emerald, danger red, warning amber)
  - `ClusterRenderEngine`: `render(Canvas c, ClusterSceneState state, ClusterLayoutConfig layout)` drawing all 12 widgets + high-priority safety alert banner + optional edit-mode selection frame & resize handle

- [ ] **Step 1: Implement `ClusterSceneState.java` and `ClusterPalette.java`**

Define pure-Java scene state and carefully tuned Day & Night luxury palettes (high contrast, zero muddy grays, crisp luminous accents on Night, clean frosted porcelain-slate on Day).

- [ ] **Step 2: Implement `ClusterRenderEngine.java` for Android `Canvas`**

Draw all 12 modular widgets with automotive-grade polish:
- Crisp vector turn signals & tell-tale icons (centered dynamic clustering — only lit lamps occupy space, turn arrows pinned left/right).
- Tabular bold speed readout (with subtle outer glow in Night, speed-limit overspeed crimson highlight, and twin luminous arc gauges in `Aero Dual-Arc`).
- Bidirectional animated power/regen bar (center-zero or arc, smooth gradient from emerald regen to cyan/amber discharge).
- ClusterPad `car_stage`: composites user custom car model or OEM `NomCar` base + active door/headlight/brake/turn overlays + subtle ground reflection glow.
- Frosted glass `nav_card` with vector turn glyph, auto-ellipsized road name, remaining distance/ETA, and lane guidance pills; `traffic_limit` with dynamic red/green countdown pill + circular speed-limit sign.
- `media_lyric` with rounded album art + 3-line luminous active lyric + slim progress bar.
- `trip_tpms_card` with 3 pages (Trip & kWh/100km, 4-wheel TPMS visual chassis diagram with bar/°C & alarm highlight, Voltage/Current/Peak kW).
- High-priority top safety alert banner when `VehicleSignals.activeAlerts()` is non-empty (door open, TPMS alarm, critical fault).

- [ ] **Step 3: Build `android-app/tests/com/clusterpad/RenderPreviewHost.java` (Java2D 1280×480 offline visual verifier) and generate 6 verification PNGs**

Render using the exact same `ClusterLayoutConfig`, `ClusterPalette`, `VehicleSignals`, and `ClusterSceneState` to `docs/previews/v5/`:
1. `v5_starlight_night_driving.png` (Night, Starlight Minimal, 68 km/h, nav + traffic light + lyrics + trip)
2. `v5_starlight_day_driving.png` (Day, Starlight Minimal, 52 km/h, nav + TPMS card)
3. `v5_dualarc_night_driving.png` (Night, Aero Dual-Arc, 96 km/h, sport discharge + nav + lyrics)
4. `v5_dualarc_day_driving.png` (Day, Aero Dual-Arc, 45 km/h, regen + TPMS)
5. `v5_alert_doors_tpms_night.png` (Night, doors open + TPMS low pressure + seatbelt/ABS lamps + top safety banner)
6. `v5_charging_night.png` (Night, DC charging 42 kW, SOC 74%, 28 min remaining)

Run:
```bash
javac -d /tmp/cp-preview android-app/src/com/clusterpad/ClusterWidgetId.java android-app/src/com/clusterpad/WidgetRect.java android-app/src/com/clusterpad/ClusterLayoutConfig.java android-app/src/com/clusterpad/ClusterPalette.java android-app/src/com/clusterpad/VehicleSignals.java android-app/src/com/clusterpad/TripComputer.java android-app/tests/com/clusterpad/RenderPreviewHost.java
java -cp /tmp/cp-preview com.clusterpad.RenderPreviewHost docs/previews/v5
```
Expected: 6 PNG files (`1280×480`) created.

- [ ] **Step 4: Visually inspect ALL 6 rendered `1280×480` PNGs via `view_file` and iterate until pixel-perfect**

Open each PNG with `view_file`, check typography hierarchy, spacing, contrast, zero overlap, zero clipping, and visual polish; refine `ClusterLayoutConfig` / `ClusterPalette` / `ClusterRenderEngine` / `RenderPreviewHost` if any imperfection is found and re-verify.

- [ ] **Step 5: Commit**

```bash
git add android-app/src/com/clusterpad/ClusterSceneState.java android-app/src/com/clusterpad/ClusterPalette.java android-app/src/com/clusterpad/ClusterRenderEngine.java android-app/tests/com/clusterpad/RenderPreviewHost.java docs/previews/v5/*.png
git commit -m "feat(ui): add original v5.0 modern ClusterRenderEngine and visually verified 1280x480 previews"
```

---

### Task 6: CPV5 Transport, Car Model Asset Loader & Service Integration

**Files:**
- Create: `android-app/src/com/clusterpad/Cpv5Transport.java`
- Create: `android-app/src/com/clusterpad/CarModelAssetLoader.java`
- Modify: `android-app/src/com/clusterpad/ClusterBridgeService.java`
- Modify: `android-app/src/com/clusterpad/NavController.java`
- Modify: `android-app/src/com/clusterpad/NavNotificationService.java`

**Interfaces:**
- Consumes: `Cpv5Protocol`, `VehicleSignals`, `TripComputer`, `ClusterRenderEngine`, `ClusterLayoutConfig`, `ClusterSceneState`, `CarModelImporter`, `AmapJsonAidlBridge`, `PsmapAidlBridge`, `TripHistoryStore`
- Produces:
  - `Cpv5Transport`: manages TCP `10004` server (accepts cluster connection, decodes `TELEMETRY_RAW`, detects legacy v4.x firmware, sends `DISPLAY_CTRL` & `KEEPALIVE`) and TCP `10006` server (adaptive 15–30 fps render loop → `Bitmap.compress(JPEG, quality)` with dynamic quality floor `Q=68..84` keeping frame ≤120 KB → `FRAME_JPEG`, plus exposes latest `byte[] lastJpegFrame()` for phone console `/api/v5/preview.jpg`)
  - `CarModelAssetLoader`: loads user-imported custom car model from `CarModelImporter` (or extracts OEM `NomCar*.png` layers from `assets/base_stock_update.bin` once into app cache) so `car_stage` displays the user's real car with 13-channel doors & lights

- [ ] **Step 1: Implement `CarModelAssetLoader.java`**

Load custom car layers from `CarModelImporter` directory when configured, falling back to OEM `NomCar` layers cached from `base_stock_update.bin` (read-only UPDF/ROMA extraction via existing `FirmwarePacker` helper).

- [ ] **Step 2: Implement `Cpv5Transport.java`**

Implement dual-port TCP `10004` + `10006` server sockets with clean lifecycle, dirty-flag adaptive frame pacing (up to 30 fps on active changes, 1 Hz `KEEPALIVE` when idle), legacy v4.x detection callback, and thread-safe `lastJpegFrame()` snapshot.

- [ ] **Step 3: Wire `ClusterBridgeService.java`, `NavController.java`, and `NavNotificationService.java` to feed `ClusterSceneState`**

Preserve all existing `AmapJsonAidlBridge` (30407 + 80189), `PsmapAidlBridge` (tx 28/29/30), `NavAccessibilityService` (fragment merge + planning filter), `NavNotificationService` (`LyricProviders` + `LrcCache` + AVRCP filter), `TripHistoryStore`, `VhalProbe`, and `UsageStats` — routing their live outputs directly into `ClusterSceneState` and marking the render engine dirty.

- [ ] **Step 4: Run JVM test suite**

Run: `bash android-app/tests/run_tests.sh`
Expected: PASS (all pure + security/protocol/nav tests compile and pass against `android.jar`).

- [ ] **Step 5: Commit**

```bash
git add android-app/src/com/clusterpad/Cpv5Transport.java android-app/src/com/clusterpad/CarModelAssetLoader.java android-app/src/com/clusterpad/ClusterBridgeService.java android-app/src/com/clusterpad/NavController.java android-app/src/com/clusterpad/NavNotificationService.java
git commit -m "feat(android): wire CPV5 dual-port transport, car model loader, and nav/lyric/trip bridges"
```

---

### Task 7: WYSIWYG Touch Layout Editor, Phone Console v5 API & Tab ③ Flashing Center

**Files:**
- Modify: `android-app/src/com/clusterpad/ClusterPreviewView.java`
- Modify: `android-app/src/com/clusterpad/MainActivity.java`
- Modify: `android-app/src/com/clusterpad/LanLogServer.java`
- Modify: `android-app/src/com/clusterpad/SafetyGuard.java`
- Modify: `android-app/src/com/clusterpad/FirmwarePacker.java`
- Modify: `android-app/src/com/clusterpad/AppConfig.java`
- Modify: `android-app/tests/com/clusterpad/TestSecurityAndProtocol.java`

**Interfaces:**
- Consumes: `ClusterRenderEngine`, `ClusterLayoutConfig`, `Cpv5Transport`, `SafetyGuard`, `OtaExtractor`, `UpdateChecker`, `CarModelImporter`
- Produces:
  - 1:1 WYSIWYG `ClusterPreviewView` with interactive edit mode (tap widget to select, drag to move, bottom-right handle to resize, live sync to `ClusterLayoutConfig` + `Cpv5Transport`)
  - Phone console endpoints `/api/v5/preview.jpg` (live `1280×480` JPEG) and `/api/v5/layout` (GET/POST JSON), alongside preserved OTA extraction (`/api/ota/*`), diagnostics, car model/wallpaper/icon upload, and update endpoints
  - `SafetyGuard` updated for v5.0 2-hook manifest verification while keeping ALL 4 hard blocks + disclaimer modals + FAT32 U-disk rollback intact

- [ ] **Step 1: Update `SafetyGuard.java` and `TestSecurityAndProtocol.java` for v5.0 2-hook manifest**

Add v5.0 manifest mode check (`v5_hook1`, `v5_hook2`, `v5_sha256`) while keeping all hard blocks (`|speed| > 0.5 m/s`, zip bomb/corrupt, invalid UPDF, triple CRC) untouched; add/update unit tests in `TestSecurityAndProtocol.java`.

- [ ] **Step 2: Upgrade `ClusterPreviewView.java` to 1:1 `ClusterRenderEngine` WYSIWYG + touch widget editor**

Render live `ClusterRenderEngine` bitmap directly; when `editMode == true`, handle touch down (`hitTest`), drag (`x, y`), resize handle (`w, h`), and notify listener on change.

- [ ] **Step 3: Update `MainActivity.java` and `LanLogServer.java`**

- Tab ①「联动」: live 1:1 preview + v5.0 connection/FPS/telemetry status + legacy v4.x upgrade banner + 1-click toggle「开启/恢复原厂仪表」+ nav/lyric/VHAL probe controls.
- Tab ②「外观与布局」: preset switcher（「星际极简」/「御风双弧」）,「编辑布局」toggle, 12-widget quick strip (visible/scale/alpha/reset), plus preserved wallpaper/car model (`CarModelImporter`)/icon pickers (instant live effect, zero reflashing!).
- Tab ③「刷写」: streamlined 5-step progress bar for「一键刷入 v5.0 硬解引擎」+「一键刷回官方原厂」+ FAT32 U-disk rescue guide + preserved disclaimers & `SafetyGuard`.
- Tab ④「手机控台」: preserved QR code, `OtaExtractor`, `UpdateChecker`, disclaimers, and new live preview + widget layout editor in `LanLogServer` HTML/API.
- Bump `AppConfig` to `v5.0` (`versionCode = 51`, `BUNDLED_FW_VERSION = "5.0"`).

- [ ] **Step 4: Run full JVM test suite and build signed APK**

Run:
```bash
bash android-app/tests/run_tests.sh
cd android-app && bash build_apk.sh
```
Expected: All tests PASS and `ClusterPad.apk` builds cleanly with zero warnings/errors.

- [ ] **Step 5: Commit**

```bash
git add android-app/src/com/clusterpad/ android-app/tests/com/clusterpad/TestSecurityAndProtocol.java
git commit -m "feat(android): add WYSIWYG 12-widget editor, v5 phone console, and v5.0 flashing center"
```

---

### Task 8: Final Full-Stack Verification & `HANDOVER.md` Update

**Files:**
- Modify: `HANDOVER.md`

- [ ] **Step 1: Run every verification suite from scratch**

Run:
```bash
gcc -DHOST_TEST -O1 -g -fsanitize=address,undefined -Wall -Wextra -Werror firmware/test_v5_host.c firmware/cp_v5_firmware.c -o /tmp/test_v5_host && /tmp/test_v5_host
gcc -DHOST_TEST -O1 -g -fsanitize=thread -Wall -Wextra -Werror firmware/test_v5_host.c firmware/cp_v5_firmware.c -pthread -o /tmp/test_v5_tsan && /tmp/test_v5_tsan
python3 firmware/build_v5.py
python3 analysis/verify_stub.py --bin firmware/update_v5.bin
bash android-app/tests/run_tests.sh
cd android-app && bash build_apk.sh
```
Expected: Every check passes with 0 errors and `suspect=0`.

- [ ] **Step 2: Update `HANDOVER.md` for `feat/host-rendered-cluster` (v5.0)**

Document the v5.0 architecture, verified E260S hardware JPEG/LCD symbols, `CPV5` protocol, 12-widget engine, offline visual verification previews, firmware/APK SHA-256, and real-car test checklist.

- [ ] **Step 3: Commit**

```bash
git add HANDOVER.md
git commit -m "docs: update HANDOVER.md for ClusterPad v5.0 host-rendered architecture"
```
