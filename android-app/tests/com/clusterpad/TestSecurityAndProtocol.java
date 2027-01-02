package com.clusterpad;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * Comprehensive JVM regression test suite verifying every P0/P1/P2 Java fix:
 *  - P1-1 SafetyGuard code-region SHA-256 verification (blocks tampered hook3/.text with recomputed CRC)
 *  - P1-3 VehicleState.evaluate (gear, handbrake, negative reverse speed, NaN, missing sensors)
 *  - P1   Protocol.Sender.frameKey (streamControl/reverseEnable coalescing) & packAtomicBatches
 *  - P1   NavController priority arbiter (prevents SRC_OTHER stealing SRC_AMAP) & roundabout icon
 *  - P1   NavNotificationService multi-timestamp LRC parsing
 *  - P1   FirmwareUpdater non-consecutive retry recovery & immediate abort on DeviceException BREAK
 *  - P2   PngCodec strict IHDR + IDAT validation (rejects interlace=99 / no-IDAT PNGs)
 *  - P2   LyricProviders SSRF URL filter
 *  - NEW  QrCode pure-Java ISO/IEC 18004 encoder verification
 */
public class TestSecurityAndProtocol {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new RuntimeException("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        testPngStrictValidation();
        testSafetyGuardCodeHash();
        testVehicleStatePolicy();
        testProtocolKeysAndBatches();
        testNavArbiterAndIcons();
        testA11yNavParser();
        testMultiTimestampLrc();
        testLyricDriftAndMatching();
        testNavArbitrationAndGuidance();
        testFirmwareUpdaterMockServer();
        testQrCodeEncoder();
        testSsrfFilter();
        testLyricLayoutZeroOverlap();
        testSongTitleTruncation();
        testBoxResamplerAndStreamRect();
        testSafetyGuardHwidMismatch();
        testV38Helpers();
        testV6WallpaperStatsAndNav();
        testSlimApkAssetsAndCarModel();
        testOnDemandFirmwareCache();
        testLocalAdbSyncAndOtaHelpers();
        testRollbackUdiskDetection();
        System.out.println("ALL SECURITY & PROTOCOL JVM TESTS PASSED!");
    }

    private static void putBe32(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24); b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8); b[p + 3] = (byte) v;
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) throws Exception {
        byte[] hdr = new byte[8];
        putBe32(hdr, 0, data.length);
        byte[] t = type.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(t, 0, hdr, 4, 4);
        out.write(hdr);
        out.write(data);
        CRC32 crc = new CRC32();
        crc.update(t);
        crc.update(data);
        byte[] c = new byte[4];
        putBe32(c, 0, (int) crc.getValue());
        out.write(c);
    }

    private static void testPngStrictValidation() throws Exception {
        // Construct malformed PNG with valid CRCs: interlace=99, comp=99, filter=99, NO IDAT
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        byte[] ihdr = new byte[13];
        putBe32(ihdr, 0, 16);
        putBe32(ihdr, 4, 16);
        ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 99; ihdr[11] = 99; ihdr[12] = 99;
        writeChunk(bos, "IHDR", ihdr);
        writeChunk(bos, "IEND", new byte[0]);
        PngCodec.Info info = PngCodec.inspect(bos.toByteArray());
        check(!info.ok() && !info.isRgba8(), "malformed IHDR + missing IDAT must be rejected");

        // Valid IHDR but NO IDAT
        bos.reset();
        bos.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
        writeChunk(bos, "IHDR", ihdr);
        writeChunk(bos, "IEND", new byte[0]);
        info = PngCodec.inspect(bos.toByteArray());
        check(!info.ok() && !info.isRgba8(), "missing IDAT must be rejected");
        System.out.println("[PASS] PngCodec strict IHDR + IDAT validation");
    }

    private static void testSafetyGuardCodeHash() throws Exception {
        File manifestFile = new File("android-app/assets/firmware_manifest.properties");
        if (!manifestFile.isFile()) manifestFile = new File("assets/firmware_manifest.properties");
        check(manifestFile.isFile(), "firmware_manifest.properties missing");

        SafetyGuard.Manifest manifest;
        try (FileInputStream fis = new FileInputStream(manifestFile)) {
            manifest = SafetyGuard.Manifest.parse(fis);
        }

        File fwDir = new File("firmware");
        if (!fwDir.isDirectory()) fwDir = new File("../firmware");

        // 1. Official full, recovery, assets-only must all pass with exact mode
        SafetyGuard.Report rf = new SafetyGuard.Report();
        SafetyGuard.inspectFirmwareFile(new File(fwDir, "update_final.bin"), manifest, rf);
        check(rf.structureOk && rf.crcOk && rf.boundaryOk && "full".equals(rf.detectedMode),
                "official full must pass: " + rf.summary());

        SafetyGuard.Report rr = new SafetyGuard.Report();
        SafetyGuard.inspectFirmwareFile(new File(fwDir, "update_recovery.bin"), manifest, rr);
        check(rr.structureOk && rr.crcOk && rr.boundaryOk && "recovery".equals(rr.detectedMode),
                "official recovery must pass: " + rr.summary());

        SafetyGuard.Report ra = new SafetyGuard.Report();
        SafetyGuard.inspectFirmwareFile(new File(fwDir, "update_assets.bin"), manifest, ra);
        check(ra.structureOk && ra.crcOk && ra.boundaryOk && "assets-only".equals(ra.detectedMode),
                "official assets-only must pass: " + ra.summary());

        // 2. Tamper hook3 + 1 byte of .text and recompute UPDF CRC -> MUST FAIL!
        byte[] stock = java.nio.file.Files.readAllBytes(new File(fwDir, "update_assets.bin").toPath());
        int hook3Off = (int) SafetyGuard.HOOK3_FILE_OFF;
        stock[hook3Off] = 0x00; stock[hook3Off + 1] = 0x01; stock[hook3Off + 2] = 0x00; stock[hook3Off + 3] = (byte) 0xEB;
        stock[0x40100] ^= 0x55;
        // Recompute header CRC
        stock[0x0C] = stock[0x0D] = stock[0x0E] = stock[0x0F] = 0;
        int newCrc = FirmwarePacker.crcMpeg2(stock, 0, stock.length, 0xFFFFFFFF);
        stock[0x0C] = (byte) newCrc; stock[0x0D] = (byte) (newCrc >>> 8);
        stock[0x0E] = (byte) (newCrc >>> 16); stock[0x0F] = (byte) (newCrc >>> 24);

        File tampered = File.createTempFile("tampered_fw_", ".bin");
        try {
            try (FileOutputStream fos = new FileOutputStream(tampered)) { fos.write(stock); }
            String stockErr = SafetyGuard.validateStockUpdateFile(tampered, manifest);
            check(stockErr != null, "tampered firmware MUST NOT validate as stock!");
            SafetyGuard.Report rt = new SafetyGuard.Report();
            SafetyGuard.inspectFirmwareFile(tampered, manifest, rt);
            check(rt.structureOk && rt.crcOk && !rt.boundaryOk && "tampered".equals(rt.detectedMode),
                    "tampered firmware must fail code hash gate: " + rt.summary());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tampered.delete();
        }
        System.out.println("[PASS] SafetyGuard code-region SHA-256 verification & tamper rejection");
    }

    private static void testVehicleStatePolicy() {
        check(VehicleState.evaluate(4, true, 0.0f).state == VehicleState.State.SAFE, "P+brake+0=SAFE");
        check(VehicleState.evaluate(1, true, 0.0f).state == VehicleState.State.UNKNOWN, "Wuling P gear=1 must allow manual confirm");
        check(VehicleState.evaluate(3, false, 0.0f).state == VehicleState.State.UNKNOWN, "OEM gear=3 parked must allow manual confirm");
        check(VehicleState.evaluate(4, null, 0.0f).state == VehicleState.State.UNKNOWN, "missing brake=UNKNOWN");
        check(VehicleState.evaluate(4, true, -1.5f).state == VehicleState.State.UNSAFE, "reverse moving speed=UNSAFE");
        check(VehicleState.evaluate(4, true, 2.0f).state == VehicleState.State.UNSAFE, "forward moving speed=UNSAFE");
        check(VehicleState.evaluate(4, true, Float.NaN).state == VehicleState.State.UNKNOWN, "NaN speed=UNKNOWN");
        check(NavController.isIgnoredStatusNotification("“高德地图SGMW”正在运行 点按即可了解详情或停止应用。"),
                "foreground service banner must be ignored");
        check(!NavController.isIgnoredStatusNotification("前方200米左转进入深南大道"),
                "real turn-by-turn nav notification must be allowed");
        System.out.println("[PASS] VehicleState safety policy (Wuling gear=1/3 manual confirm + moving block) & nav banner filter");
    }

    private static void testProtocolKeysAndBatches() {
        long k0 = Protocol.Sender.frameKey(Protocol.streamControl(0));
        long k1 = Protocol.Sender.frameKey(Protocol.streamControl(1));
        long k2 = Protocol.Sender.frameKey(Protocol.streamControl(2));
        check(k0 == k1 && k1 == k2, "streamControl(0/1/2) must share identical coalescing key");

        long r0 = Protocol.Sender.frameKey(Protocol.reverseEnable(false));
        long r1 = Protocol.Sender.frameKey(Protocol.reverseEnable(true));
        check(r0 == r1, "reverseEnable(false/true) must share identical coalescing key");

        long t1 = Protocol.Sender.frameKey(Protocol.setText(1, "A"));
        long t2 = Protocol.Sender.frameKey(Protocol.setText(2, "B"));
        check(t1 != t2, "distinct widgets must have distinct keys");

        List<byte[]> mixed = Arrays.asList(
                Protocol.setText(Protocol.ID_NAV_TURN, "200m"),
                Protocol.setColor(Protocol.ID_NAV_TURN, "#FFFFFF"),
                Protocol.albumArt(new byte[]{96, 0, 96, 0, (byte) 0xFF, (byte) 0xD8}),
                Protocol.setVisible(Protocol.ID_NAV_CARD, true)
        );
        List<byte[]> packed = Protocol.packAtomicBatches(mixed);
        check(packed.size() == 3, "expected [batch(2), albumArt, visible], got " + packed.size());
        check((packed.get(0)[8] & 0xFF) == 22, "first entry must be atomic batch (sub 22)");
        check((packed.get(1)[8] & 0xFF) == 23, "second entry must be albumArt (sub 23)");
        check((packed.get(2)[8] & 0xFF) == 2, "third entry must be setVisible (sub 2)");
        System.out.println("[PASS] Protocol.Sender semantic frameKey & packAtomicBatches");
    }

    private static void testNavArbiterAndIcons() {
        NavController.resetArbiterForTest();
        long t = 10_000L;
        check(NavController.acceptSource(NavController.SRC_AMAP, t), "AMAP initial acquire");
        check(!NavController.acceptSource(NavController.SRC_OTHER, t + 1000), "OTHER must NOT steal active AMAP");
        check(NavController.SRC_AMAP.equals(NavController.currentDisplayedSource()), "AMAP remains displayed");
        check(NavController.acceptSource(NavController.SRC_AMAP, t + 2000), "AMAP continues updating");
        // After AMAP expires (>120s), OTHER can take over, then AMAP can reclaim immediately!
        check(NavController.acceptSource(NavController.SRC_OTHER, t + 200_000L), "OTHER acquires after expiry");
        check(NavController.acceptSource(NavController.SRC_AMAP, t + 201_000L), "AMAP reclaims immediately over OTHER");
        check(!"NavTurn_Uturn".equals(NavController.iconName(-1, 100, "进入环岛第2出口")),
                "roundabout must not map to U-turn");
        System.out.println("[PASS] NavController priority arbiter & icon mapping");
    }

    private static void testA11yNavParser() {
        // Fragmented nodes as real map apps expose them via accessibility
        List<String> merged = NavController.mergeAccessibilityFragments(Arrays.asList(
                "100", "米", "后右转", "进入", "深南大道", "剩余", "1.2公里", "·", "4分钟"));
        check(merged.contains("100米后右转"), "fragments must merge 100+米+后右转: " + merged);
        check(merged.contains("进入深南大道"), "fragments must merge 进入+深南大道: " + merged);
        check(merged.contains("剩余1.2公里·4分钟"), "fragments must merge 剩余+1.2公里+·+4分钟: " + merged);

        NavController.A11yParse p = NavController.parseAccessibilityTexts(Arrays.asList(
                "100", "米", "后右转", "进入", "深南大道", "剩余", "1.2公里", "·", "4分钟"));
        check(p != null, "turn-by-turn fragments must parse");
        check("NavTurn_Right".equals(p.icon), "icon must be Right, got " + p.icon);
        check(p.segDis == 100, "segDis must be 100, got " + p.segDis);
        check(p.routeDis == 1200, "routeDis must be 1200, got " + p.routeDis);
        check(p.routeTime == 240, "routeTime must be 240, got " + p.routeTime);
        check("深南大道".equals(p.road), "road must be 深南大道, got " + p.road);

        // ETA split across nodes ("18:29" + "到")
        NavController.A11yParse p2 = NavController.parseAccessibilityTexts(Arrays.asList(
                "200米", "右转", "进入", "科技园路", "18:29", "到"));
        check(p2 != null, "ETA fragments must parse");
        check("NavTurn_Right".equals(p2.icon) && p2.segDis == 200, "adjacent turn/distance mismatch: " + p2.icon + "/" + p2.segDis);
        check("科技园路".equals(p2.road), "road must be 科技园路, got " + p2.road);
        check("18:29到达".equals(p2.eta), "eta must be 18:29到达, got " + p2.eta);

        // Search/planning pages must NOT be treated as navigation HUD
        check(NavController.parseAccessibilityTexts(Arrays.asList(
                "开始导航", "路线规划", "附近", "加油站", "停车场", "200米")) == null,
                "planning/search page must be filtered out");

        // Turn word adjacent to distance wins over an earlier unrelated word
        NavController.A11yParse p3 = NavController.parseAccessibilityTexts(Arrays.asList(
                "左转", "沿科技园路直行", "500米", "右转", "剩余3公里", "10分钟"));
        check(p3 != null && "NavTurn_Right".equals(p3.icon),
                "icon near 500米 must be Right, got " + (p3 == null ? "null" : p3.icon));
        System.out.println("[PASS] NavController a11y fragment merge, planning-page filter & distance-adjacent icon");
    }

    private static void testMultiTimestampLrc() {
        String sample = "[00:12.00][00:45.50]副歌第一句\n[00:20.10]主歌第二句\n[00:05.00]作词：某某\n";
        NavNotificationService.LrcData d = NavNotificationService.parseLrc(sample);
        check(d.lines.length == 3, "expected 3 parsed lines, got " + d.lines.length);
        check(d.times[0] == 12000L && "副歌第一句".equals(d.lines[0]), "line 0 mismatch: " + d.lines[0]);
        check(d.times[1] == 20100L && "主歌第二句".equals(d.lines[1]), "line 1 mismatch: " + d.lines[1]);
        check(d.times[2] == 45500L && "副歌第一句".equals(d.lines[2]), "line 2 mismatch: " + d.lines[2]);
        System.out.println("[PASS] Multi-timestamp LRC parser");
    }

    private static void sendFotaReply(OutputStream out, int cmd, int sub, boolean isBreak, int extraWord) throws Exception {
        byte[] HEAD = {(byte) 0xFF, 0x5A, (byte) 0xFF, (byte) 0xA5};
        byte[] TAIL = {(byte) 0xFF, (byte) 0xA5, (byte) 0xFF, 0x5A};
        out.write(HEAD);
        out.write(FirmwareUpdater.le(cmd));
        out.write(FirmwareUpdater.le(sub));
        out.write(FirmwareUpdater.le(isBreak ? 0 : 1));
        out.write(FirmwareUpdater.le(4));
        out.write(FirmwareUpdater.le(extraWord));
        out.write(TAIL);
        out.flush();
    }

    private static int readFotaFrameCmd(DataInputStream in) throws Exception {
        byte[] w = new byte[4];
        in.readFully(w); // HEAD
        in.readFully(w); int cmd = (w[0] & 0xFF) | ((w[1] & 0xFF) << 8);
        in.readFully(w); // sub
        in.readFully(w); int arg = (w[0] & 0xFF) | ((w[1] & 0xFF) << 8) | ((w[2] & 0xFF) << 16) | ((w[3] & 0xFF) << 24);
        if (arg > 0) {
            byte[] skip = new byte[arg];
            in.readFully(skip);
        }
        in.readFully(w); // TAIL
        return cmd;
    }

    private static void testLyricDriftAndMatching() {
        String sample = "[offset:500]\n[00:01.00]第一句\n[00:02.5]第二句\n[00:03.125]第三句\n[00:04:25]<b>第四句</b>\n[00:99.00]坏行\n";
        NavNotificationService.LrcData d = NavNotificationService.parseLrc(sample);
        check(d.lines.length == 4, "offset lrc lines=" + d.lines.length);
        check(d.times[0] == 500L && "第一句".equals(d.lines[0]), "offset 500ms: " + d.times[0]);
        check(d.times[1] == 2000L && "第二句".equals(d.lines[1]), "1-digit fraction: " + d.times[1]);
        check(d.times[2] == 2625L && "第三句".equals(d.lines[2]), "3-digit fraction: " + d.times[2]);
        check(d.times[3] == 3750L && "第四句".equals(d.lines[3]), "colon fraction/html strip: " + d.times[3] + "/" + d.lines[3]);
        // Wrong-version / live / artist-mismatch lyrics must be rejected to prevent timing drift.
        check(LyricProviders.score("晴天", "周杰伦", 269000, "晴天", "周杰伦", 268000) > 0, "exact match accepted");
        check(LyricProviders.score("晴天", "周杰伦", 269000, "晴天 (Live)", "周杰伦", 269000) == 0, "live variant rejected");
        check(LyricProviders.score("晴天", "周杰伦", 269000, "晴天", "周杰伦", 300000) == 0, "duration mismatch rejected");
        check(LyricProviders.score("晴天", "周杰伦", 269000, "晴天", "翻唱歌手", 269000) == 0, "artist mismatch rejected");
        check(LyricProviders.score("晴天 (Live)", "周杰伦", 269000, "晴天 (Live)", "周杰伦", 269000) > 0, "explicit live accepted");
        check(LyricProviders.score("說好的幸福呢", "周杰倫", 269000, "说好的幸福呢", "周杰伦", 269000) > 0, "traditional/simplified fold");
        System.out.println("[PASS] LRC [offset]/fraction/html parsing + strict lyric matching (anti-drift)");
    }

    private static void testNavArbitrationAndGuidance() throws Exception {
        final long[] fakeNow = {1000L};
        NavController.setClockForTest(() -> fakeNow[0]);
        NavController.resetArbiterForTest();
        long t = 1000L;
        check(NavController.acceptSource(NavController.SRC_AMAP, t), "AMAP acquire");
        check(!NavController.acceptSource(NavController.SRC_PSMAP, t + 1000L), "fresh equal priority keeps current");
        check(!NavController.acceptSource(NavController.SRC_OTHER, t + 5000L), "lower priority cannot steal stale higher priority");
        check(NavController.acceptSource(NavController.SRC_PSMAP, t + 5000L), "stale AMAP yields to equal-priority psmap");
        check(NavController.SRC_PSMAP.equals(NavController.currentDisplayedSource()), "psmap displayed");
        // clearSource falls back to another still-active source instead of hiding the card.
        NavController.resetArbiterForTest();
        check(NavController.acceptSource(NavController.SRC_AMAP, 20000L), "AMAP acquire 2");
        check(!NavController.acceptSource(NavController.SRC_PSMAP, 21000L), "psmap recorded but not displayed");
        NavController.clearSource(null, NavController.SRC_AMAP, "test end");
        check(NavController.SRC_PSMAP.equals(NavController.currentDisplayedSource()), "fallback to psmap: " + NavController.currentDisplayedSource());
        // Lane JSON from psmap widget callback
        fakeNow[0] = 60000L;
        NavController.handlePsmapLane(null, "{\"trafficLaneEnabled\":1,\"amapBackLane\":[21,21,25,23],\"amapFrontLane\":[255,255,21,255],\"frontLaneType\":[1,1,2,3]}");
        check(NavController.isLaneActive() && NavController.lastLaneIcons().length == 4, "lane json parsed");
        check(NavController.lastLaneRecommended() == 2 && NavController.lastLaneTypes()[2] == 2, "lane recommended/type");
        fakeNow[0] = 60000L;
        NavController.handlePsmapLane(null, "{\"trafficLaneEnabled\":0}");
        check(!NavController.isLaneActive(), "lane disable clears");
        NavController.handlePsmapLaneCodes(null, new int[]{15, 16, 30});
        check(NavController.isLaneActive() && NavController.lastLaneRecommended() == 0, "lane codes advised");
        check(NavController.lastLaneIcons()[0] == 0 && NavController.lastLaneIcons()[1] == 1 && NavController.lastLaneIcons()[2] == 2, "lane codes normalize");
        check(NavController.lastLaneTypes()[0] == 1 && NavController.lastLaneTypes()[1] == 2 && NavController.lastLaneTypes()[2] == 4,
                "lane codes map to straight/left/straight+left: " + Arrays.toString(NavController.lastLaneTypes()));
        // Real Amap/psmap regression: attribute field (frontLaneType/trafficLaneType = 1) must NOT overwrite turn/U-turn arrows!
        NavController.handlePsmapLane(null, "{\"trafficLaneEnabled\":1,\"amapBackLane\":[5,1,2,0,4,3],\"amapFrontLane\":[5,255,255,255,255,255],\"frontLaneType\":[1,1,1,1,1,1]}");
        check(Arrays.equals(NavController.lastLaneTypes(), new int[]{6, 2, 4, 1, 5, 3}),
                "psmap lane types ignore attribute=1: " + Arrays.toString(NavController.lastLaneTypes()));
        NavController.applyAmapLanes("{\"trafficLaneInfos\":[{\"trafficLaneIcon\":5,\"trafficLaneType\":1},{\"trafficLaneIcon\":1,\"trafficLaneType\":1},{\"trafficLaneIcon\":3,\"trafficLaneType\":1},{\"trafficLaneIcon\":6,\"trafficLaneType\":1},{\"trafficLaneIcon\":7,\"trafficLaneType\":1},{\"trafficLaneIcon\":8,\"trafficLaneType\":1},{\"trafficLaneIcon\":9,\"trafficLaneType\":1}]}");
        check(Arrays.equals(NavController.lastLaneTypes(), new int[]{6, 2, 3, 7, 8, 9, 10}),
                "amap lane types ignore trafficLaneType=1: " + Arrays.toString(NavController.lastLaneTypes()));
        // Ensure NavController.defaultLaneType matches CommonWidgetDrawers.laneTypeForIcon for all 0..25 & 255
        for (int ic = 0; ic <= 25; ic++) {
            check(NavController.defaultLaneType(ic) == CommonWidgetDrawers.laneTypeForIcon(ic), "laneType sync for icon " + ic);
        }
        check(NavController.defaultLaneType(255) == 0 && CommonWidgetDrawers.laneTypeForIcon(255) == 0, "laneType 255=0");
        // Camera / interval speed
        NavController.applyAmapCamera("{\"cameraType\":9,\"cameraDist\":300,\"intervalDistance\":1000,\"cameraSpeed\":80}", true);
        check(NavController.isCameraActive() && NavController.lastCameraText().contains("区间测速")
                && NavController.lastCameraText().contains("300") && NavController.lastCameraLimit() == 80, "interval camera: " + NavController.lastCameraText());
        NavController.applyAmapCamera("{\"cameraType\":1,\"cameraDist\":200,\"cameraSpeed\":60,\"cameraName\":\"闯红灯拍照\"}", true);
        check(NavController.lastCameraText().contains("200") && NavController.lastCameraLimit() == 60, "camera: " + NavController.lastCameraText());
        // TMC segments
        NavController.applyAmapTmc("{\"tmcEnabled\":1,\"tmcInfoList\":[{\"status\":1,\"percent\":30},{\"status\":2,\"percent\":10}]}");
        check(NavController.isTmcActive() && NavController.lastTmcStatus().length == 2, "tmc parsed");
        check(Math.abs(NavController.lastTmcFrac()[0] - 0.75f) < 0.001f, "tmc normalized " + NavController.lastTmcFrac()[0]);
        NavController.applyAmapTmc("{\"tmcEnabled\":0}");
        check(!NavController.isTmcActive(), "tmc clear");
        // Amap 9.5 traffic light raw statuses
        int[] d = TrafficLights.decodeRawStatus(1, 23, 0);
        check(d[0] == 1 && d[1] == 23, "red status");
        d = TrafficLights.decodeRawStatus(4, 45, 3);
        check(d[0] == 2 && d[1] == 45, "green countdown in red field: " + d[0] + "/" + d[1]);
        d = TrafficLights.decodeRawStatus(4, 0, 2);
        check(d[0] == 3, "green tail -> yellow");
        d = TrafficLights.decodeRawStatus(-1, 5, 0);
        check(d[0] == 3, "transition -> yellow");
        d = TrafficLights.decodeRawStatus(0, 0, 0);
        check(d[0] == 0, "off");
        java.util.List<TrafficLights.DirLight> ls = TrafficLights.parse("[{\"dir\":1,\"trafficLightStatus\":4,\"redLightCountDownSeconds\":31,\"greenLightLastSecond\":3}]");
        check(ls.size() == 1 && ls.get(0).state == 2 && ls.get(0).countdownS == 31, "embedded 80189 light parse");
        // Legacy broadcast enum (no 9.5 keys): 2 must remain green, not yellow.
        java.util.List<TrafficLights.DirLight> legacy = TrafficLights.parse("{\"dir\":1,\"status\":2,\"countdown\":12}");
        check(legacy.size() == 1 && legacy.get(0).state == 2 && legacy.get(0).countdownS == 12,
                "legacy numeric 2=green: " + (legacy.isEmpty() ? "none" : legacy.get(0).state + "/" + legacy.get(0).countdownS));
        // Modern 9.5 enum without countdown keys: status 2 is the yellow family.
        java.util.List<TrafficLights.DirLight> modernY = TrafficLights.parse("{\"dir\":1,\"trafficLightStatus\":2}");
        check(modernY.size() == 1 && modernY.get(0).state == 3, "modern status 2=yellow");
        NavController.resetArbiterForTest();
        NavController.setClockForTest(null);
        System.out.println("[PASS] Nav stale-source stealing, fallback, lanes/camera/TMC & Amap 9.5 lights");
    }

    private static void testFirmwareUpdaterMockServer() throws Exception {
        // Create a 4.5 MB dummy zip (5 chunks of 1,024,000 B)
        File dummy = File.createTempFile("fota_test_", ".zip");
        byte[] data = new byte[4_500_000];
        Arrays.fill(data, (byte) 0x5A);
        try (FileOutputStream fos = new FileOutputStream(dummy)) { fos.write(data); }

        // Case A: 4 NON-CONSECUTIVE socket drops across 5 chunks -> MUST SUCCEED (reconnectCount resets!)
        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            AtomicInteger acceptedBytes = new AtomicInteger(0);
            AtomicInteger dropCounter = new AtomicInteger(0);
            final String[] seenRemoteName = { "" };
            Thread srv = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = ss.accept();
                        try (DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                             OutputStream out = s.getOutputStream()) {
                            while (true) {
                                byte[] h = new byte[4];
                                in.readFully(h);
                                byte[] cw = new byte[4]; in.readFully(cw);
                                byte[] sw = new byte[4]; in.readFully(sw);
                                byte[] aw = new byte[4]; in.readFully(aw);
                                int cmd = (cw[0] & 0xFF) | ((cw[1] & 0xFF) << 8);
                                int sub = (sw[0] & 0xFF) | ((sw[1] & 0xFF) << 8);
                                int arg = (aw[0] & 0xFF) | ((aw[1] & 0xFF) << 8)
                                        | ((aw[2] & 0xFF) << 16) | ((aw[3] & 0xFF) << 24);
                                byte[] pay = new byte[Math.max(0, arg)];
                                if (arg > 0) in.readFully(pay);
                                byte[] t = new byte[4]; in.readFully(t);
                                if (cmd == 112) {
                                    sendFotaReply(out, 112, 1, false, 0);
                                } else if (cmd == 113 && sub == 1) {
                                    int z = 0;
                                    while (z < Math.min(128, pay.length) && pay[z] != 0) z++;
                                    seenRemoteName[0] = new String(pay, 0, z, StandardCharsets.UTF_8);
                                    sendFotaReply(out, 113, 1, false, acceptedBytes.get());
                                } else if (cmd == 113 && sub == 2) {
                                    int chunkDataLen = arg - 140;
                                    // Drop connection on first try of chunks 1,2,3,4 (4 non-consecutive drops!)
                                    if (dropCounter.getAndIncrement() % 2 == 0 && dropCounter.get() <= 8) {
                                        s.close();
                                        break;
                                    }
                                    acceptedBytes.addAndGet(chunkDataLen);
                                    sendFotaReply(out, 113, 2, false, acceptedBytes.get());
                                } else if (cmd == 113 && (sub == 3 || sub == 4)) {
                                    sendFotaReply(out, 113, sub, false, 0);
                                } else if (cmd == 115) {
                                    sendFotaReply(out, 115, 1, false, 0);
                                } else if (cmd == 116) {
                                    sendFotaReply(out, 116, 1, false, 0);
                                    s.close();
                                    return;
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            });
            srv.setDaemon(true);
            srv.start();

            FirmwareUpdater u = new FirmwareUpdater("127.0.0.1", port, "", null);
            u.upgrade(dummy);
            check(acceptedBytes.get() == data.length, "expected full transfer, got " + acceptedBytes.get());
            check(FirmwareUpdater.REMOTE_FILENAME.equals(seenRemoteName[0]),
                    "expected canonical remote filename instrument.zip, got " + seenRemoteName[0]);
        }

        // Case B: Device BREAK error code 42 -> MUST fail immediately with DeviceException (0 retries!)
        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            AtomicInteger tries = new AtomicInteger(0);
            Thread srv = new Thread(() -> {
                try (Socket s = ss.accept();
                     DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                     OutputStream out = s.getOutputStream()) {
                    while (true) {
                        int cmd = readFotaFrameCmd(in);
                        if (cmd == 112) sendFotaReply(out, 112, 1, false, 0);
                        else if (cmd == 113) {
                            int t = tries.incrementAndGet();
                            if (t == 1) sendFotaReply(out, 113, 1, false, 0);
                            else {
                                sendFotaReply(out, 113, 2, true, 42); // Explicit BREAK errorCode=42
                                return;
                            }
                        }
                    }
                } catch (Exception ignored) {}
            });
            srv.setDaemon(true);
            srv.start();

            FirmwareUpdater u = new FirmwareUpdater("127.0.0.1", port, "", null);
            boolean gotDeviceEx = false;
            try {
                u.upgrade(dummy);
            } catch (FirmwareUpdater.DeviceException de) {
                gotDeviceEx = (de.errorCode == 42);
            }
            check(gotDeviceEx && tries.get() == 2, "DeviceException must abort immediately without retry");
        }

        // Case C: Error 7121 (0x1BD1 /sd full) on 113/2 -> triggers 4x 113/1 cleanup probes (7111), then succeeds!
        try (ServerSocket ss = new ServerSocket(0)) {
            int port = ss.getLocalPort();
            AtomicInteger cleanProbes = new AtomicInteger(0);
            AtomicInteger acceptedBytes = new AtomicInteger(0);
            final boolean[] sdFormatted = { false };
            Thread srv = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = ss.accept();
                        try (DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                             OutputStream out = s.getOutputStream()) {
                            while (true) {
                                byte[] h = new byte[4]; in.readFully(h);
                                byte[] cw = new byte[4]; in.readFully(cw);
                                byte[] sw = new byte[4]; in.readFully(sw);
                                byte[] aw = new byte[4]; in.readFully(aw);
                                int cmd = (cw[0] & 0xFF) | ((cw[1] & 0xFF) << 8);
                                int sub = (sw[0] & 0xFF) | ((sw[1] & 0xFF) << 8);
                                int arg = (aw[0] & 0xFF) | ((aw[1] & 0xFF) << 8)
                                        | ((aw[2] & 0xFF) << 16) | ((aw[3] & 0xFF) << 24);
                                byte[] pay = new byte[Math.max(0, arg)];
                                if (arg > 0) in.readFully(pay);
                                byte[] t = new byte[4]; in.readFully(t);
                                if (cmd == 112) {
                                    sendFotaReply(out, 112, 1, false, 0);
                                } else if (cmd == 113 && sub == 1) {
                                    int z = 0;
                                    while (z < Math.min(128, pay.length) && pay[z] != 0) z++;
                                    String fn = new String(pay, 0, z, StandardCharsets.UTF_8);
                                    if (fn.contains("/") && FirmwareUpdater.SD_FORMAT_TRIGGER_NAME.equals(fn)) {
                                        if (cleanProbes.incrementAndGet() >= 4) {
                                            sdFormatted[0] = true;
                                            acceptedBytes.set(0);
                                        }
                                        sendFotaReply(out, 113, 1, true, FirmwareUpdater.ERR_SD_MD5_CREATE_FAIL);
                                    } else {
                                        sendFotaReply(out, 113, 1, false, acceptedBytes.get());
                                    }
                                } else if (cmd == 113 && sub == 2) {
                                    if (!sdFormatted[0]) {
                                        sendFotaReply(out, 113, 2, true, FirmwareUpdater.ERR_SD_WRITE_FAIL);
                                    } else {
                                        acceptedBytes.addAndGet(arg - 140);
                                        sendFotaReply(out, 113, 2, false, acceptedBytes.get());
                                    }
                                } else if (cmd == 113 && (sub == 3 || sub == 4)) {
                                    sendFotaReply(out, 113, sub, false, 0);
                                } else if (cmd == 115) {
                                    sendFotaReply(out, 115, 1, false, 0);
                                } else if (cmd == 116) {
                                    sendFotaReply(out, 116, 1, false, 0);
                                    s.close();
                                    return;
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                } catch (Exception ignored) {}
            });
            srv.setDaemon(true);
            srv.start();

            FirmwareUpdater u = new FirmwareUpdater("127.0.0.1", port, "", null);
            u.setSdFormatWaitMsForTest(10L);
            u.upgrade(dummy);
            check(cleanProbes.get() == 4 && sdFormatted[0], "7121 must trigger 4x /sd cleanup probes");
            check(acceptedBytes.get() == data.length, "7121 recovery must complete full transfer");
            check(FirmwareUpdater.describeErrorCode(7121).contains("/sd"), "describeErrorCode(7121)");
            check(FirmwareUpdater.describeErrorCode(7301).contains("车速"), "describeErrorCode(7301)");
            check(FirmwareUpdater.describeErrorCode(7302).contains("P 档"), "describeErrorCode(7302)");
        } finally {
            //noinspection ResultOfMethodCallIgnored
            dummy.delete();
        }
        System.out.println("[PASS] FirmwareUpdater mock FOTA server (instrument.zip + 7121 /sd recovery + DeviceException abort)");
    }

    private static void testQrCodeEncoder() {
        QrCode qr = QrCode.encodeText("http://172.20.10.6:18080/?t=abcd1234");
        check(qr.size == 29, "expected Version 3 (29x29), got " + qr.size);
        // Check top-left 7x7 finder center & outer ring
        check(qr.get(0, 0) && qr.get(6, 0) && qr.get(0, 6) && qr.get(6, 6), "TL finder outer");
        check(!qr.get(1, 1) && qr.get(3, 3), "TL finder ring & center");
        // Dark module at (8, size - 8)
        check(qr.get(8, qr.size - 8), "dark module missing");
        // Timing pattern
        check(qr.get(8, 6) && !qr.get(9, 6) && qr.get(10, 6), "timing pattern");
        int dark = 0;
        for (int y = 0; y < qr.size; y++) for (int x = 0; x < qr.size; x++) if (qr.get(x, y)) dark++;
        check(dark > 200 && dark < 650, "QR dark ratio sane: " + dark);
        System.out.println("[PASS] QrCode pure-Java encoder (v3 29x29, dark=" + dark + ")");
    }

    private static void testSsrfFilter() {
        check(!LyricProviders.isAllowedCoverUrl("http://p1.music.126.net/a.jpg"), "HTTP rejected");
        check(!LyricProviders.isAllowedCoverUrl("https://127.0.0.1/a.jpg"), "loopback rejected");
        check(!LyricProviders.isAllowedCoverUrl("https://192.168.2.100/a.jpg"), "private 192.168 rejected");
        check(!LyricProviders.isAllowedCoverUrl("https://10.0.0.1/a.jpg"), "private 10.x rejected");
        check(LyricProviders.isAllowedCoverUrl("https://p1.music.126.net/cover.jpg"), "HTTPS CDN allowed");
        System.out.println("[PASS] LyricProviders cover URL SSRF guard");
    }

    private static void testLyricLayoutZeroOverlap() {
        String[] presets = {UiStyle.PRESET_SKY_BALANCED, UiStyle.PRESET_FUSION_PRO, UiStyle.PRESET_LYRIC_CINEMA};
        int checked = 0;
        for (String p : presets) {
            for (boolean album : new boolean[]{true, false}) {
                for (boolean five : new boolean[]{false, true}) {
                    for (int cur = 18; cur <= 44; cur += 2) {
                        int side = Math.max(14, Math.min(24, Math.round(cur * 0.63f)));
                        int far = Math.max(12, Math.min(18, Math.round(cur * 0.48f)));
                        int[] box = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC_BOX);
                        int[] alb = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_ALBUM_ART);
                        int[] tit = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_SONG_TITLE);
                        int[] art = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_SONG_ARTIST);
                        int[] l4 = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC4);
                        int[] l1 = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC1);
                        int[] l2 = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC2);
                        int[] l3 = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC3);
                        int[] l5 = UiStyle.computeLyricLayout(p, album, cur, side, far, five, null, Protocol.ID_LYRIC5);
                        if (album) {
                            int headerEnd = Math.max(alb[1] + alb[3], art[1] + art[3]);
                            int topLyric = five ? l4[1] : l1[1];
                            check(topLyric >= headerEnd,
                                    "album header overlaps lyric in " + p + " font=" + cur + " five=" + five
                                            + " headerEnd=" + headerEnd + " topLyric=" + topLyric);
                            check(tit[1] + tit[3] <= art[1] + 2, "title overlaps artist in " + p);
                        }
                        if (five) {
                            check(l4[1] + l4[3] <= l1[1], "l4 overlaps l1 in " + p);
                            check(l3[1] + l3[3] <= l5[1], "l3 overlaps l5 in " + p);
                            check(l5[1] + l5[3] <= box[3], "l5 exceeds boxH in " + p);
                        } else {
                            check(l3[1] + l3[3] <= box[3], "l3 exceeds boxH in " + p);
                        }
                        check(l1[1] + l1[3] <= l2[1], "l1 overlaps l2 in " + p);
                        check(l2[1] + l2[3] <= l3[1], "l2 overlaps l3 in " + p);
                        checked++;
                    }
                }
            }
        }
        System.out.println("[PASS] UiStyle lyric layout zero-overlap verified across " + checked + " combinations");
    }

    private static void testSongTitleTruncation() {
        String s1 = NavNotificationService.formatDisplayTitle("Without You(DZ&PS￥.P)[Prod.Breezy]");
        check(!s1.contains("Prod.Breezy") && s1.length() <= 24, "stripped prod tag & bounded: " + s1);
        String s2 = NavNotificationService.formatDisplayTitle("江浙沪JiangZheHood (江浙HOOD) - KIV/THOME/艾志恒Asen/DIGI GHETTO");
        check(s2.endsWith("…") && s2.length() <= 18, "long CJK+EN title truncated cleanly: " + s2);
        String a1 = NavNotificationService.formatDisplayArtist("KIV/THOME/艾志恒Asen/DIGI GHETTO/Mula Sakee");
        check(a1.endsWith("…") && a1.length() <= 22, "long artist truncated cleanly: " + a1);
        String shortOk = NavNotificationService.formatDisplayTitle("七里香");
        check("七里香".equals(shortOk), "short title untouched: " + shortOk);
        System.out.println("[PASS] NavNotificationService long title/artist truncation (" + s1 + " | " + s2 + ")");
    }

    private static void testBoxResamplerAndStreamRect() {
        // 1. Explicit-rect streamControl (9-byte payload)
        byte[] f = Protocol.streamControl(1, 368, 108, 544, 300);
        check(f.length == 20 + 9, "streamControl rect length");
        check(f[8] == 21 && f[16] == 1, "streamControl subtype & mode");
        int rx = (f[17] & 0xFF) | ((f[18] & 0xFF) << 8);
        int ry = (f[19] & 0xFF) | ((f[20] & 0xFF) << 8);
        int rw = (f[21] & 0xFF) | ((f[22] & 0xFF) << 8);
        int rh = (f[23] & 0xFF) | ((f[24] & 0xFF) << 8);
        check(rx == 368 && ry == 108 && rw == 544 && rh == 300, "streamControl rect coords");
        check(Protocol.Sender.frameKey(f) == Protocol.Sender.frameKey(Protocol.streamControl(0)),
                "streamControl rect coalesces with mode-only frameKey");

        // 2. 2x2 Box resampling & cover/contain aspect preservation (16:9 src -> 8:3 fullscreen)
        int sw = 160, sh = 90;
        byte[] rgba = new byte[sw * sh * 4];
        for (int i = 0; i < sw * sh; i++) {
            rgba[i * 4]     = (byte) 0xFF; // R=255
            rgba[i * 4 + 1] = (byte) 0x80; // G=128
            rgba[i * 4 + 2] = (byte) 0x00; // B=0
            rgba[i * 4 + 3] = (byte) 0xFF;
        }
        int ow = 64, oh = 36;
        short[] dstCover = new short[ow * oh];
        StreamingController.resampleBoxRgb565(java.nio.ByteBuffer.wrap(rgba), 0, sw, sh, sw * 4, 4,
                0f, 0f, 1f, 1f, 1280, 480, true, false, false, dstCover, ow, oh);
        // Cover fills every pixel with non-zero orange (no black bars!)
        check(dstCover[0] != 0 && dstCover[ow * oh - 1] != 0, "cover mode fills edge-to-edge without black bars");

        short[] dstContain = new short[ow * oh];
        StreamingController.resampleBoxRgb565(java.nio.ByteBuffer.wrap(rgba), 0, sw, sh, sw * 4, 4,
                0f, 0f, 1f, 1f, 1280, 480, false, false, false, dstContain, ow, oh);
        // Contain 16:9 inside 8:3 -> pillarboxed left/right, center filled!
        check(dstContain[0] == 0 && dstContain[(oh / 2) * ow + (ow / 2)] != 0,
                "contain mode preserves aspect with symmetric pillarbox");
        System.out.println("[PASS] StreamingController 2x2 box resampler (cover/contain) + explicit-rect streamControl");
    }

    private static void testSafetyGuardHwidMismatch() throws Exception {
        File manifestFile = new File("android-app/assets/firmware_manifest.properties");
        if (!manifestFile.isFile()) manifestFile = new File("assets/firmware_manifest.properties");
        SafetyGuard.Manifest manifest;
        try (FileInputStream fis = new FileInputStream(manifestFile)) {
            manifest = SafetyGuard.Manifest.parse(fis);
        }
        File fwDir = new File("firmware");
        if (!fwDir.isDirectory()) fwDir = new File("../firmware");
        byte[] stock = java.nio.file.Files.readAllBytes(new File(fwDir, "update_assets.bin").toPath());
        // Change HWID bytes [16..23] from HV10260P -> HV99999X and recompute UPDF header CRC
        byte[] fakeHwid = "HV99999X".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(fakeHwid, 0, stock, 16, 8);
        stock[0x0C] = stock[0x0D] = stock[0x0E] = stock[0x0F] = 0;
        int newCrc = FirmwarePacker.crcMpeg2(stock, 0, stock.length, 0xFFFFFFFF);
        stock[0x0C] = (byte) newCrc; stock[0x0D] = (byte) (newCrc >>> 8);
        stock[0x0E] = (byte) (newCrc >>> 16); stock[0x0F] = (byte) (newCrc >>> 24);

        File mismatched = File.createTempFile("hwid_mismatch_", ".bin");
        try {
            try (FileOutputStream fos = new FileOutputStream(mismatched)) { fos.write(stock); }
            SafetyGuard.Report r = new SafetyGuard.Report();
            SafetyGuard.inspectFirmwareFile(mismatched, manifest, r);
            check(r.structureOk && r.crcOk && !r.modelOk && "HV99999X".equals(r.pkgHwid),
                    "HWID mismatch must keep container valid while setting modelOk=false: " + r.summary());
            check(SafetyGuard.validateStockUpdateFile(mismatched, manifest) != null,
                    "HWID-mismatched firmware must fail validateStockUpdateFile");
        } finally {
            //noinspection ResultOfMethodCallIgnored
            mismatched.delete();
        }
        System.out.println("[PASS] SafetyGuard HWID mismatch layered gate");
    }

    private static void deleteRecursive(File f) {
        if (f == null) return;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static void testSlimApkAssetsAndCarModel() throws Exception {
        File assets = new File("android-app/assets");
        if (!assets.isDirectory()) assets = new File("assets");
        check(!new File(assets, "base_v5_update.bin").exists(), "base_v5_update.bin must be removed from APK assets");
        check(!new File(assets, "base_full_update.bin").exists(), "base_full_update.bin must be removed");
        check(!new File(assets, "base_stock_update.bin").exists(), "base_stock_update.bin must be removed");
        check(!new File(assets, "base_assets_update.bin").exists(), "base_assets_update.bin must be removed");
        check(!new File(assets, "preview").exists(), "assets/preview must be removed");
        check(new File(assets, "firmware_manifest.properties").isFile(), "firmware_manifest.properties kept");
        check(new File(assets, "mcuapp.bin").isFile(), "mcuapp.bin kept");
        check(new File(assets, "nomcar_default/NomCar.png").isFile(), "nomcar_default kept");
        check(new File(assets, "fonts/ClusterPadDigits.ttf").isFile(), "fonts kept");

        Map<String, int[]> dims = AssetSpec.nomcarDimensions();
        check(dims.size() == 30, "AssetSpec nomcar dims count=" + dims.size());
        check(FirmwarePacker.NOMCAR_NAMES.length == 30, "30 NomCar names");
        for (String name : FirmwarePacker.NOMCAR_NAMES) {
            int[] wh = dims.get(name);
            check(wh != null && wh[0] > 0 && wh[1] > 0, "missing dims " + name);
            File png = new File(assets, "nomcar_default/" + name);
            check(png.isFile(), "bundled nomcar asset missing " + name);
            byte[] raw = java.nio.file.Files.readAllBytes(png.toPath());
            PngCodec.Info info = PngCodec.inspect(raw);
            check(info.ok() && info.width == wh[0] && info.height == wh[1],
                    "dims mismatch " + name + " " + info + " vs " + wh[0] + "x" + wh[1]);
        }
        File nomCar = new File(assets, "nomcar_default/NomCar.png");
        check(CarModelImporter.checkLayerFast(nomCar, 109, 108) == null, "valid NomCar layer accepted");
        check(CarModelImporter.checkLayerFast(nomCar, 110, 108) != null, "wrong dims rejected");

        File srcDir = new File(System.getProperty("java.io.tmpdir"), "cp-nomcar-src-" + System.nanoTime());
        File dstDir = new File(System.getProperty("java.io.tmpdir"), "cp-nomcar-dst-" + System.nanoTime());
        check(srcDir.mkdirs() && dstDir.mkdirs(), "temp dirs");
        java.nio.file.Files.copy(nomCar.toPath(), new File(srcDir, "NomCar.png").toPath());
        java.nio.file.Files.copy(new File(assets, "nomcar_default/NomCarLowBeam.png").toPath(),
                new File(srcDir, "NomCarLowBeam.png").toPath());
        CarModelImporter.Result r = CarModelImporter.importFrom(srcDir, dstDir, null);
        check(!r.ok, "incomplete car model set rejected");
        check(r.missing.size() == 28, "missing 28 layers, got " + r.missing.size());
        check(r.message.contains("缺少 28"), "missing message: " + r.message);
        check(!r.message.contains("内置固件未就绪"), "must not depend on base firmware: " + r.message);
        deleteRecursive(srcDir);
        deleteRecursive(dstDir);
        System.out.println("[PASS] Slim APK assets + CarModelImporter no-base AssetSpec validation");
    }

    private static void testOnDemandFirmwareCache() throws Exception {
        File dir = new File(System.getProperty("java.io.tmpdir"), "cp-fw-test-" + System.nanoTime());
        check(dir.mkdirs(), "fw temp dir");
        File inner = new File(dir, "instrument.zip");
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new FileOutputStream(inner))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("update.bin"));
            zos.write(new byte[4096]);
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("mcuapp.bin"));
            zos.write(new byte[2048]);
            zos.closeEntry();
        }
        File rollback = new File(dir, "udisk_rollback_V1.13.zip");
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(new FileOutputStream(rollback))) {
            zos.putNextEntry(new java.util.zip.ZipEntry("update/instrument.zip"));
            zos.write(java.nio.file.Files.readAllBytes(inner.toPath()));
            zos.closeEntry();
            zos.putNextEntry(new java.util.zip.ZipEntry("update/md5.txt"));
            zos.write("ABC\n".getBytes());
            zos.closeEntry();
        }
        check(!FirmwareRepository.isRollbackPackage(inner), "flat zip is not rollback package");
        check(FirmwareRepository.isRollbackPackage(rollback), "rollback package detected");
        try (java.util.zip.ZipFile zf = new java.util.zip.ZipFile(rollback)) {
            check("update/instrument.zip".equals(FirmwareRepository.findInstrumentZipEntry(zf)), "find instrument.zip entry");
        }
        File extracted = FirmwareRepository.extractInstrumentZipFromRollback(rollback, dir);
        check(extracted != null && extracted.isFile(), "extract instrument.zip");
        check(BackupManager.sha256(extracted).equals(BackupManager.sha256(inner)), "extracted bytes match");
        String sha = BackupManager.sha256(rollback);
        check(FirmwareRepository.verifySha256(rollback, sha), "verifySha256 ok");
        check(FirmwareRepository.verifySha256(rollback, sha.toUpperCase(Locale.US)), "verifySha256 case-insensitive");
        check(!FirmwareRepository.verifySha256(rollback, "0000000000000000000000000000000000000000000000000000000000000000"),
                "verifySha256 mismatch");
        String sums = sha + "  udisk_rollback_V1.13.zip\n"
                + "1111111111111111111111111111111111111111111111111111111111111111  cluster_ICsystem_v5.zip\n";
        check(sha.equals(FirmwareRepository.expectedSha(sums, "udisk_rollback_V1.13.zip")), "expectedSha rollback");
        check(FirmwareRepository.expectedSha(sums, "cluster_ICsystem_v5.zip").startsWith("1111"), "expectedSha v5");
        check(FirmwareRepository.expectedSha(sums, "missing.zip").isEmpty(), "expectedSha missing");

        SafetyGuard.Report rep = new SafetyGuard.Report();
        rep.structureOk = true; rep.crcOk = true; rep.boundaryOk = true; rep.modeOk = true;
        rep.detectedMode = "v5"; rep.pkgHwid = "HV10260P";
        check(FirmwareRepository.isV5IntegrityOk(rep), "v5 integrity ok");
        check(!FirmwareRepository.isStockIntegrityOk(rep), "v5 is not stock");
        rep.detectedMode = "assets-only";
        check(FirmwareRepository.isStockIntegrityOk(rep), "stock integrity ok");
        check(!FirmwareRepository.isV5IntegrityOk(rep), "stock is not v5");
        rep.boundaryOk = false;
        check(!FirmwareRepository.isStockIntegrityOk(rep), "tampered boundary rejected");

        String gitee = "{\"tag_name\":\"v6.2\",\"assets\":["
                + "{\"name\":\"ClusterPad_v6.2_release.apk\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.2/ClusterPad_v6.2_release.apk\"},"
                + "{\"name\":\"cluster_ICsystem_v5.zip\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.2/cluster_ICsystem_v5.zip\"},"
                + "{\"name\":\"udisk_rollback_V1.13.zip\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.2/udisk_rollback_V1.13.zip\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.2/SHA256SUMS.txt\"}]}";
        Map<String, String> urls = UpdateChecker.parseAssetUrls(gitee);
        check(urls.size() == 4, "parseAssetUrls size " + urls.size());
        check(urls.get("cluster_ICsystem_v5.zip").endsWith("cluster_ICsystem_v5.zip"), "v5 asset url");
        check(urls.get("udisk_rollback_V1.13.zip").endsWith("udisk_rollback_V1.13.zip"), "rollback asset url");
        check(urls.containsKey("SHA256SUMS.txt"), "sums asset url");

        File wf = new File(".github/workflows/release.yml");
        if (!wf.isFile()) wf = new File("../.github/workflows/release.yml");
        check(wf.isFile(), "release.yml present");
        String yml = new String(java.nio.file.Files.readAllBytes(wf.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        check(yml.contains("dist/cluster_ICsystem_v5.zip") && yml.contains("dist/udisk_rollback_V1.13.zip"),
                "workflow uploads firmware assets");
        check(yml.contains("EXTRA_FILES"), "workflow passes EXTRA_FILES to Gitee uploader");
        deleteRecursive(dir);
        System.out.println("[PASS] On-demand firmware cache / rollback package / Gitee asset verification");
    }

    private static void testV6WallpaperStatsAndNav() throws Exception {
        // WallpaperManager strict slot resolution (never cross-slot / legacy fallback)
        File dir = new File(System.getProperty("java.io.tmpdir"), "cp-wp-test-" + System.nanoTime());
        check(dir.mkdirs(), "mk wp dir");
        check(WallpaperManager.resolveWallpaperFile(dir, true, false) == null, "empty dir -> null wallpaper");
        java.nio.file.Files.write(new File(dir, "night.png").toPath(), new byte[]{1, 2, 3});
        check(WallpaperManager.resolveWallpaperFile(dir, true, false) != null, "night resolves night.png");
        check(WallpaperManager.resolveWallpaperFile(dir, false, false) == null, "day must NOT fall back to night.png");
        check(WallpaperManager.resolveWallpaperFile(dir, false, true) == null, "sync without common.png -> null");
        java.nio.file.Files.write(new File(dir, "common.png").toPath(), new byte[]{4, 5, 6});
        check(WallpaperManager.resolveWallpaperFile(dir, false, true) != null, "sync resolves common.png");
        java.nio.file.Files.write(new File(dir, "day.png").toPath(), new byte[]{7});
        java.nio.file.Files.write(new File(dir, "day_src").toPath(), new byte[]{8});
        check(WallpaperManager.deleteSlotFiles(dir, "day") == 2, "deleteSlotFiles removes png + src");
        check(!new File(dir, "day.png").exists(), "day.png deleted");
        check(WallpaperManager.deleteAllFiles(dir) == 2, "deleteAllFiles removes remaining night + common");
        check(WallpaperManager.resolveWallpaperFile(dir, true, false) == null
                && WallpaperManager.resolveWallpaperFile(dir, false, true) == null, "reset all clean");
        // Clamp helpers
        check(WallpaperManager.clampDim(-5) == 0 && WallpaperManager.clampDim(99) == 80, "clampDim");
        check(WallpaperManager.clampBlur(99) == 16, "clampBlur");
        check(WallpaperManager.clampCardOpacity(1) == 40 && WallpaperManager.clampCardOpacity(99) == 95, "clampCardOpacity");
        // UsageStats URL + backoff helpers
        String url = UsageStats.buildPingUrl("https://x.test/ping", "11111111-2222-4333-8444-555555555555",
                "6.0", 60, "horizon_pro", "50000", true);
        check(url.contains("id=11111111-2222-4333-8444-555555555555") && url.contains("&v=6.0") && url.contains("&c=60")
                && url.contains("&s=horizon_pro") && url.contains("&fw=50000") && url.contains("&cast=1"), "ping url dims: " + url);
        check(UsageStats.backoffMs(0) == 0 && UsageStats.backoffMs(1) == 30000 && UsageStats.backoffMs(2) == 120000
                && UsageStats.backoffMs(3) == 600000 && UsageStats.backoffMs(9) == 1800000, "stats backoff schedule");
        // Nav turn code mapping (8 glyphs)
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Straight") == 0, "turn straight");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Left") == 1, "turn left");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Right") == 2, "turn right");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_SlightLeft") == 3, "turn slight left");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_SlightRight") == 4, "turn slight right");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Uturn") == 5, "turn uturn");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Roundabout") == 6, "turn roundabout");
        check(Cpv5Transport.turnCodeForIcon("NavTurn_Arrive") == 7, "turn arrive");
        // Render engine smoke test (AWT backend, all 8 styles day/night) — single source of truth
        for (ClusterStyle st : ClusterStyleRegistry.all()) {
            for (boolean night : new boolean[]{ true, false }) {
                ClusterSceneState scene = RenderPreviewHost.buildScene(night, false);
                java.awt.image.BufferedImage img = RenderPreviewHost.renderStyle(st.id(), night, scene);
                check(img.getWidth() == 1280 && img.getHeight() == 480, "render size " + st.id());
                // non-blank: sample some pixels differ
                int p0 = img.getRGB(10, 10), p1 = img.getRGB(640, 240);
                check(p0 != 0 || p1 != 0, "render not blank " + st.id());
            }
        }
        // v6.1 Gitee / Worker / GitHub release JSON pure parser (host-testable, no org.json)
        String giteeJson = "{\"id\":123,\"tag_name\":\"v6.1\",\"name\":\"ClusterPad v6.1\","
                + "\"body\":\"## 新功能\\n- 驾驶模式修复\\n- Gitee 更新\",\"html_url\":\"https://gitee.com/honlam6/clusterpad/releases/tag/v6.1\","
                + "\"assets\":[{\"name\":\"ClusterPad_v6.1_release.apk\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.1/ClusterPad_v6.1_release.apk\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"browser_download_url\":\"https://gitee.com/honlam6/clusterpad/releases/download/v6.1/SHA256SUMS.txt\"}]}";
        UpdateChecker.ReleaseInfo g = UpdateChecker.parseReleaseJsonPure(giteeJson, "6.0", "Gitee");
        check(g != null && "v6.1".equals(g.tag) && "6.1".equals(g.version), "gitee tag/version");
        check(g.hasUpdate, "gitee v6.1 > 6.0 hasUpdate");
        check("ClusterPad_v6.1_release.apk".equals(g.apkName) && g.apkUrl.contains("gitee.com"), "gitee apk asset");
        check(g.sumsUrl.endsWith("SHA256SUMS.txt"), "gitee sums asset");
        check(g.notes.contains("驾驶模式修复") && g.notes.contains("\n"), "gitee notes unescaped");
        check(!UpdateChecker.parseReleaseJsonPure(giteeJson, "6.1", "Gitee").hasUpdate, "same version no update");
        String workerJson = "{\"tag_name\":\"v6.2\",\"name\":\"v6.2\",\"body\":\"notes\",\"html_url\":\"\","
                + "\"assets\":[{\"name\":\"ClusterPad-v6.2-full.apk\",\"browser_download_url\":\"https://clusterpad-stats.honlam627.workers.dev/update/download/ClusterPad-v6.2-full.apk\"}]}";
        UpdateChecker.ReleaseInfo w = UpdateChecker.parseReleaseJsonPure(workerJson, "6.1", "Cloudflare Worker");
        check(w != null && w.hasUpdate && "ClusterPad-v6.2-full.apk".equals(w.apkName), "worker release json parse");
        check("honlam6/clusterpad".equals(AppConfig.DEFAULT_GITEE_REPO), "gitee repo constant");
        check(UpdateChecker.parseReleaseJsonPure("not json", "6.0", "x") == null, "invalid json -> null");
        // v6.6: multi-source pickBestRelease (Worker v6.5 overrides lagging Gitee v6.4; equal keeps Gitee)
        UpdateChecker.ReleaseInfo bestNewer = UpdateChecker.pickBestRelease(g, w);
        check(bestNewer == w && "Cloudflare Worker".equals(bestNewer.sourceUsed), "newer Worker must beat lagging Gitee");
        UpdateChecker.ReleaseInfo g62 = UpdateChecker.parseReleaseJsonPure(
                giteeJson.replace("v6.1", "v6.2"), "6.1", "Gitee");
        UpdateChecker.ReleaseInfo bestEq = UpdateChecker.pickBestRelease(g62, w);
        check(bestEq == g62 && "Gitee".equals(bestEq.sourceUsed), "equal version keeps faster domestic Gitee");
        // v6.6: nested GitHub API asset object with uploader:{} before browser_download_url
        String ghNestedJson = "{\"tag_name\":\"v6.6\",\"name\":\"v6.6\",\"body\":\"ok\",\"html_url\":\"https://github.com/honlam6/clusterpad/releases/tag/v6.6\","
                + "\"assets\":[{\"name\":\"ClusterPad-v6.6-full.apk\",\"uploader\":{\"login\":\"bot\",\"id\":1},"
                + "\"browser_download_url\":\"https://github.com/honlam6/clusterpad/releases/download/v6.6/ClusterPad-v6.6-full.apk\"},"
                + "{\"name\":\"SHA256SUMS.txt\",\"uploader\":{\"login\":\"bot\"},"
                + "\"browser_download_url\":\"https://github.com/honlam6/clusterpad/releases/download/v6.6/SHA256SUMS.txt\"}]}";
        UpdateChecker.ReleaseInfo ghParsed = UpdateChecker.parseReleaseJsonPure(ghNestedJson, "6.5", "GitHub API");
        check(ghParsed != null && ghParsed.hasUpdate
                && "ClusterPad-v6.6-full.apk".equals(ghParsed.apkName)
                && ghParsed.apkUrl.endsWith("ClusterPad-v6.6-full.apk")
                && ghParsed.sumsUrl.endsWith("SHA256SUMS.txt"), "nested GitHub uploader JSON parse");
        Map<String, String> ghMap = UpdateChecker.parseAssetUrls(ghNestedJson);
        check(ghMap.containsKey("ClusterPad-v6.6-full.apk") && ghMap.containsKey("SHA256SUMS.txt"),
                "parseAssetUrls handles nested uploader objects");
        System.out.println("v6.1 Gitee/Worker release JSON parser OK");
        System.out.println("v6 wallpaper/stats/nav/render tests OK");
    }

    private static void testV38Helpers() {
        // VehicleIdentity
        VehicleIdentity.MatchResult mrOk = VehicleIdentity.evaluateModelMatch("E260S", "sgmw_e260s", "HV10260P V1.13", "HV10260P");
        check(mrOk.severity == VehicleIdentity.Severity.MATCH, "expected MATCH, got " + mrOk.severity);
        VehicleIdentity.MatchResult mrUnk = VehicleIdentity.evaluateModelMatch("MT6771", "alps", "", "HV10260P");
        check(mrUnk.severity == VehicleIdentity.Severity.WARN_UNKNOWN, "empty cmd112 must be WARN_UNKNOWN");
        VehicleIdentity.MatchResult mrBadPkg = VehicleIdentity.evaluateModelMatch("E260S", "sgmw", "HV10260P V1.13", "HV10299Z");
        check(mrBadPkg.severity == VehicleIdentity.Severity.MISMATCH, "mismatched pkg HWID must be MISMATCH");
        VehicleIdentity.MatchResult mrBad112 = VehicleIdentity.evaluateModelMatch("E260S", "sgmw", "HV20001A V2.0", "HV10260P");
        check(mrBad112.severity == VehicleIdentity.Severity.MISMATCH, "mismatched cmd112 HV* must be MISMATCH");
        VehicleIdentity.MatchResult mrBadHu = VehicleIdentity.evaluateModelMatch("F510C", "sgmw_f510", "HV10260P", "HV10260P");
        check(mrBadHu.severity == VehicleIdentity.Severity.MISMATCH, "other SGMW model code must be MISMATCH");
        byte[] sampleRaw = new byte[]{0x00, 'H', 'V', '1', 0x0D, 'O', 'K', (byte) 0xFF};
        check("HV1 OK".equals(VehicleIdentity.extractPrintableAscii(sampleRaw)), "extractPrintableAscii mismatch");
        check("004856310d4f4bff".equals(VehicleIdentity.toHex(sampleRaw)), "toHex mismatch");

        // UpdateChecker (pure-Java helpers; skip parseReleaseJson which uses stub org.json on host JVM)
        check(UpdateChecker.compareVersions("v3.8", "3.7") > 0, "3.8 > 3.7");
        check(UpdateChecker.compareVersions("3.8.0", "v3.8") == 0, "3.8.0 == v3.8");
        check(UpdateChecker.compareVersions("3.7.9", "3.8") < 0, "3.7.9 < 3.8");
        String fakeHash = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String sums = fakeHash + "  ClusterPad-v3.8-full.apk\n"
                + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa *other.zip\n";
        check(fakeHash.equals(UpdateChecker.parseSha256Sums(sums, "ClusterPad-v3.8-full.apk")), "parseSha256Sums match");
        check("".equals(UpdateChecker.parseSha256Sums(sums, "missing.apk")), "parseSha256Sums miss");
        List<String> cands = UpdateChecker.buildCandidateUrls(
                "https://github.com/a/b/releases/download/v3.8/x.apk",
                Arrays.asList("https://ghfast.top", "https://gh-proxy.com/"));
        check(cands.size() == 3
                        && cands.get(0).equals("https://ghfast.top/https://github.com/a/b/releases/download/v3.8/x.apk")
                        && cands.get(1).equals("https://gh-proxy.com/https://github.com/a/b/releases/download/v3.8/x.apk")
                        && cands.get(2).equals("https://github.com/a/b/releases/download/v3.8/x.apk"),
                "buildCandidateUrls ordering");
        List<String> workerCands = UpdateChecker.buildCandidateUrls(
                "https://clusterpad-stats.honlam627.workers.dev/update/download/ClusterPad.apk",
                Arrays.asList("https://ghfast.top", "https://gh-proxy.com/"));
        check(workerCands.size() == 1
                        && workerCands.get(0).equals("https://clusterpad-stats.honlam627.workers.dev/update/download/ClusterPad.apk"),
                "non-GitHub worker URL must not be mirror-prefixed");

        // OtaExtractor
        check(OtaExtractor.isInterestingName("/cache/update/instrument.zip"), "instrument.zip interesting");
        check(OtaExtractor.isInterestingName("/data/ota/49def1b56610b7224544cd183f6e46d5.zip"), "md5 zip interesting");
        check(OtaExtractor.isInterestingName("/otadata/49def1b56610b7224544cd183f6e46d5"), "bare md5 /otadata name interesting");
        check(OtaExtractor.isMd5Named("/otadata/49def1b56610b7224544cd183f6e46d5"), "isMd5Named bare");
        check(OtaExtractor.isMd5Named("/otadata/49DEF1B56610B7224544CD183F6E46D5.ZIP"), "isMd5Named upper zip");
        check(!OtaExtractor.isInterestingName("/otadata/readme.txt"), "non-md5 /otadata file not interesting");
        check(OtaExtractor.isInterestingName("/sdcard/update_config.txt"), "update_config.txt interesting");
        check(!OtaExtractor.isInterestingName("/sdcard/DCIM/photo.jpg"), "photo.jpg not interesting");
        String redacted = OtaExtractor.redactText("[ro.serialno]: [ABC123456]\nMAC AA:BB:CC:DD:EE:FF VIN LZWADAGA1RB123456");
        check(!redacted.contains("ABC123456") && !redacted.contains("AA:BB:CC:DD:EE:FF")
                && !redacted.contains("LZWADAGA1RB123456"), "redactText must mask serial/MAC/VIN: " + redacted);

        // PsmapAidlBridge JSON extraction (must skip callback class name string!)
        String extracted = PsmapAidlBridge.extractJsonObject(
                "com.sgmw.navigation.NaviWidgetInfoCallback",
                "{\"guideInfo\":{\"remainDis\":200}}");
        check("{\"guideInfo\":{\"remainDis\":200}}".equals(extracted), "extractJsonObject skipped class name");
        check(PsmapAidlBridge.extractJsonObject("com.sgmw.navigation.NaviWidgetInfoCallback", "plain") == null,
                "extractJsonObject returns null when no JSON object");

        // AppConfig & AssetOptions
        check("owner/repo".equals(AppConfig.normalizeRepo("https://github.com/owner/repo.git")), "normalizeRepo URL");
        check("honlam6/clusterpad".equals(AppConfig.normalizeRepo("honlam6/clusterpad")), "normalizeRepo plain");
        List<String> mirrors = AppConfig.parseMirrors("https://ghfast.top/, , https://gh-proxy.com");
        check(mirrors.size() == 2, "parseMirrors trims empties");
        check(AssetOptions.SRC_BUILTIN.equals(AssetOptions.normalizeSource("bogus")), "normalizeSource fallback");
        check(AssetOptions.SRC_STOCK.equals(AssetOptions.normalizeSource("stock")), "normalizeSource stock");
        check("原厂".equals(AssetOptions.labelOf(AssetOptions.SRC_STOCK)), "labelOf stock");
        check("我的自选".equals(AssetOptions.labelOf(AssetOptions.SRC_CUSTOM)), "labelOf custom");

        // v3.9 Protocol sub 26 live wallpaper frames (must NOT batch, exact op/len)
        byte[] wpBeg = Protocol.liveWpBegin(7, 1280, 480, 5000, 0x12345678);
        check((wpBeg[8] & 0xFF) == 26 && wpBeg[16] == 0 && wpBeg.length == 20 + 15, "liveWpBegin framing");
        byte[] wpChk = Protocol.liveWpChunk(0, new byte[]{1, 2, 3, 4}, 0, 4);
        check((wpChk[8] & 0xFF) == 26 && wpChk[16] == 1 && wpChk.length == 20 + 9, "liveWpChunk framing");
        byte[] wpCom = Protocol.liveWpCommit();
        check((wpCom[8] & 0xFF) == 26 && wpCom[16] == 2 && wpCom.length == 20 + 1, "liveWpCommit framing");
        byte[] wpClr = Protocol.liveWpClear(8, 1);
        check((wpClr[8] & 0xFF) == 26 && wpClr[16] == 3 && wpClr[19] == 1 && wpClr.length == 20 + 4, "liveWpClear framing");
        List<byte[]> unbatched = Protocol.packAtomicBatches(Arrays.asList(wpBeg, wpCom));
        check(unbatched.size() == 2 && (unbatched.get(0)[8] & 0xFF) == 26, "sub 26 must NOT be batched");

        // v3.9 AssetSpec & StreamingController engines
        check(AssetSpec.NOMCAR_LAYERS.length == 25 && AssetSpec.GENERAL_ASSETS.length >= 10, "AssetSpec tables populated");
        check(AssetSpec.toJsonString().contains("NomCarTurnLeft") && AssetSpec.readableReport().contains("158×39"),
                "AssetSpec JSON and report contain key car-light/badge specs");
        check(StreamingController.ENGINES.length == 5
                && "高德离屏(后台)".equals(StreamingController.engineLabel(StreamingController.ENGINE_AMAP_SURFACE)),
                "StreamingController engine labels");

        // v3.10 real-car cmd 112 E260S match + mismatch detection
        VehicleIdentity.MatchResult mrReal = VehicleIdentity.evaluateModelMatch(
                "spm8666p2_64_mce", "spm8666p2_64_mce", "p 26131554 8450555 E260SP600HA0140007", "HV10260P");
        check(mrReal.severity == VehicleIdentity.Severity.MATCH,
                "real-car E260S cmd112 must be MATCH, got " + mrReal.severity + " " + mrReal.summary);
        VehicleIdentity.MatchResult mrOther112 = VehicleIdentity.evaluateModelMatch(
                "spm8666p2_64_mce", "spm8666p2_64_mce", "p 1234 F510CP100HA0140001", "HV10260P");
        check(mrOther112.severity == VehicleIdentity.Severity.MISMATCH,
                "other model code in cmd112 must be MISMATCH");

        // v3.10 split-screen region, sharp MediaProjection sizing, and PiP aspect matching
        check(StreamingController.isFullRegion(0f, 0f, 1f, 1f), "full region");
        float[] split = StreamingController.presetRegionForName("split_map");
        check(!StreamingController.isFullRegion(split[0], split[1], split[2], split[3]), "split_map is partial");
        int[] fullCap = StreamingController.computeProjectionSize(1280, 720, 640, 352, false);
        check(fullCap[0] == 640 && fullCap[1] == 352, "full screen uses fast 640x352");
        int[] cropCap = StreamingController.computeProjectionSize(1280, 720, 640, 352, true);
        check(cropCap[0] == 1280 && cropCap[1] == 720, "cropped region keeps native 1280x720 sharpness");
        int[] bigCrop = StreamingController.computeProjectionSize(2325, 1280, 640, 352, true);
        check(bigCrop[0] <= 1920 && bigCrop[1] <= 1080 && bigCrop[0] >= 640, "oversized screen caps cleanly at up to 1920x1080");
        int[] fitted = StreamingController.pipRectMatchingAspect(368, 108, 544, 300, 1.68f);
        check(fitted[0] >= 0 && fitted[1] >= 0 && fitted[0] + fitted[2] <= 1280 && fitted[1] + fitted[3] <= 480,
                "pipRectMatchingAspect bounds");
        check(Math.abs((fitted[2] / (float) fitted[3]) - 1.68f) < 0.05f, "pipRectMatchingAspect ratio");

        // v3.10 BT AVRCP non-music video/podcast filter
        check(NavNotificationService.looksLikeNonMusicTitle("每天过着神仙般的日子 #猫咪日常 #萌宠", "三十是只猫"),
                "douyin hashtags filtered");
        check(NavNotificationService.looksLikeNonMusicTitle("除了“造假”，拍美食还有哪些门道？", "影视飓风"),
                "bilibili question title filtered");
        check(NavNotificationService.looksLikeNonMusicTitle("完全沉浸的双周会，马斯克的独特管理手段 杨硕回忆，在 Optimus，马斯克每两周和团队开一次两小时的会，正式员工和实习生都能上台给他汇报。", "晚点聊"),
                "podcast long title filtered");
        check(!NavNotificationService.looksLikeNonMusicTitle("When I Was Your Man", "Bruno Mars"),
                "normal English song NOT filtered");
        check(!NavNotificationService.looksLikeNonMusicTitle("可惜我是水瓶座", "杨千嬅"),
                "normal Chinese song NOT filtered");

        // v4.0 sub 27 native subpages + TripHistoryStore sub 28 decode/archive/cost + AppConfig v4.0
        byte[] spCfg = Protocol.subpageConfig(3, true);
        check((spCfg[8] & 0xFF) == 27 && spCfg[16] == 0 && spCfg[17] == 3 && spCfg[18] == 1 && spCfg.length == 23,
                "subpageConfig framing");
        byte[] spJmp = Protocol.subpageJump(4);
        check((spJmp[8] & 0xFF) == 27 && spJmp[16] == 1 && spJmp[17] == 4 && spJmp.length == 22,
                "subpageJump framing");
        byte[] spProg = Protocol.lyricProgress(500, 65, 130);
        check((spProg[8] & 0xFF) == 27 && spProg[16] == 2 && spProg.length == 27,
                "lyricProgress framing");
        byte[] spRst = Protocol.tripReset();
        check((spRst[8] & 0xFF) == 27 && spRst[16] == 3 && spRst.length == 21,
                "tripReset framing");
        List<byte[]> unbatched27 = Protocol.packAtomicBatches(Arrays.asList(spCfg, spJmp));
        check(unbatched27.size() == 2 && (unbatched27.get(0)[8] & 0xFF) == 27, "sub 27 must NOT be batched");

        java.nio.ByteBuffer tb = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        tb.putInt(125);      // 12.5 km
        tb.putInt(900);      // 15 min
        tb.putInt(18500);    // 1.85 kWh discharged
        tb.putInt(2500);     // 0.25 kWh regenerated -> net 1.60 kWh
        tb.putInt(5000);     // 0.50 kWh charged
        tb.putShort((short) 128);  // 12.8 kWh/100km
        tb.putShort((short) 356);  // 356 V
        tb.putShort((short) -25);  // -25 A regen
        tb.put((byte) 78);         // 78% SOC
        tb.put((byte) 0);          // driving
        tb.putShort((short) 50);   // 50 km/h
        tb.putShort((short) 310);  // 310 km range
        TripHistoryStore.TripSnapshot snap = TripHistoryStore.TripSnapshot.decode(tb.array(), 0, 32, 1000L);
        check(snap != null && Math.abs(snap.tripKm() - 12.5) < 0.001, "TripSnapshot km");
        check(Math.abs(snap.netKwh() - 1.60) < 0.001 && Math.abs(snap.regenKwh() - 0.25) < 0.001, "TripSnapshot kWh");
        check(Math.abs(snap.avgKwhPer100Km() - 12.8) < 0.001 && snap.currA == -25 && snap.socPct == 78, "TripSnapshot avg/curr/soc");
        check(Math.abs(snap.estCostYuan(0.60) - 0.96) < 0.001, "TripSnapshot cost");
        TripHistoryStore.TripRecord rec = new TripHistoryStore.TripRecord(123456L, 125, 900, 16000, 2500, 128);
        List<TripHistoryStore.TripRecord> parsedRecs = TripHistoryStore.parseHistory(
                TripHistoryStore.serializeHistory(java.util.Collections.singletonList(rec)));
        check(parsedRecs.size() == 1 && parsedRecs.get(0).tripD10 == 125 && parsedRecs.get(0).netWhX10 == 16000,
                "TripHistoryStore roundtrip");
        check("歌词/封面".equals(TripHistoryStore.subpageKindLabel(3, 0))
                && "行程/实时电耗".equals(TripHistoryStore.subpageKindLabel(4, 0))
                && "充电监控".equals(TripHistoryStore.subpageKindLabel(0, 3)), "subpageKindLabel");
        check("6.8".equals(AppConfig.APP_VERSION) && "5.0".equals(AppConfig.BUNDLED_FW_VERSION) && AppConfig.APP_VERSION_CODE == 68, "AppConfig v6.8/fw v5.0");
        check("v6_jpeg_native_exp".equals(Cpv5Transport.KEY_JPEG_NATIVE), "v6.3 migrated native JPEG pref key");
        check(!Cpv5Transport.get().isNativeJpegActive(), "native 4:2:2 JPEG must default OFF for AMT630HV100 YUV420 NV12 LCD");
        String pingUrl = UsageStats.buildPingUrl("https://example.com/ping", "11111111-2222-3333-4444-555555555555", "4.6", 47);
        check(pingUrl.equals("https://example.com/ping?id=11111111-2222-3333-4444-555555555555&v=4.6&c=47"),
                "UsageStats ping url: " + pingUrl);
        check(UsageStats.buildPingUrl("", "id", "4.6", 47).isEmpty(), "empty stats url must not build");
        check(UsageStats.buildPingUrl("https://e.com/p?a=1", "id", "4.6", 47).contains("?a=1&id=id"),
                "existing query separator");
        System.out.println("[PASS] v3.8/v3.9/v3.10/v4.0 helpers (VehicleIdentity E260S, UpdateChecker, OtaExtractor, PsmapAidlBridge, AppConfig, AssetOptions, sub26/27/28, TripHistoryStore, AssetSpec, split-map projection, AVRCP filter)");
    }

    private static int readLe32(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static void writeAdbPkt(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws Exception {
        byte[] h = new byte[24];
        int[] vals = {cmd, arg0, arg1, data.length, 0, ~cmd};
        int sum = 0;
        for (byte x : data) sum += (x & 0xFF);
        vals[4] = sum;
        for (int i = 0; i < 6; i++) {
            int v = vals[i];
            h[i * 4] = (byte) v;
            h[i * 4 + 1] = (byte) (v >> 8);
            h[i * 4 + 2] = (byte) (v >> 16);
            h[i * 4 + 3] = (byte) (v >> 24);
        }
        out.write(h);
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static void testLocalAdbSyncAndOtaHelpers() throws Exception {
        // 1. Sync framing helpers
        byte[] sendPkt = LocalAdb.buildSyncSendPacket("/data/local/tmp/cp_upd.apk", 0100644);
        String sendMagic = new String(sendPkt, 0, 4, StandardCharsets.US_ASCII);
        String sendSpec = new String(sendPkt, 8, sendPkt.length - 8, StandardCharsets.UTF_8);
        check("SEND".equals(sendMagic), "sync SEND magic");
        check(readLe32(sendPkt, 4) == sendSpec.length(), "sync SEND len");
        check("/data/local/tmp/cp_upd.apk,33188".equals(sendSpec), "sync SEND decimal mode 33188: " + sendSpec);
        byte[] donePkt = LocalAdb.buildSyncDonePacket(1700000000);
        check("DONE".equals(new String(donePkt, 0, 4, StandardCharsets.US_ASCII)) && readLe32(donePkt, 4) == 1700000000, "sync DONE pkt");
        check(LocalAdb.parseSyncResponse(new byte[]{'O', 'K', 'A', 'Y', 0, 0, 0, 0}) == null, "sync OKAY");
        String failMsg = "permission denied";
        byte[] failResp = new byte[8 + failMsg.length()];
        System.arraycopy("FAIL".getBytes(StandardCharsets.US_ASCII), 0, failResp, 0, 4);
        failResp[4] = (byte) failMsg.length();
        System.arraycopy(failMsg.getBytes(StandardCharsets.UTF_8), 0, failResp, 8, failMsg.length());
        check(LocalAdb.parseSyncResponse(failResp).contains("permission denied"), "sync FAIL message");

        // 2. Real loopback mock adbd verifying LocalAdb.pushFileOnPort with maxData=4096 multi-chunk transfer
        byte[] payload = new byte[11500];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) ((i * 37 + 13) & 0xFF);
        File tmpApk = File.createTempFile("cp-sync-test-", ".apk");
        try (FileOutputStream fos = new FileOutputStream(tmpApk)) { fos.write(payload); }
        final ByteArrayOutputStream receivedFile = new ByteArrayOutputStream();
        final String[] gotSpec = {""};
        final boolean[] serverOk = {false};
        ServerSocket ss = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
        int port = ss.getLocalPort();
        Thread srv = new Thread(() -> {
            try (Socket s = ss.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                OutputStream out = s.getOutputStream();
                byte[] h = new byte[24];
                ByteArrayOutputStream syncBuf = new ByteArrayOutputStream();
                final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
                while (true) {
                    in.readFully(h);
                    int cmd = readLe32(h, 0), arg0 = readLe32(h, 4), len = readLe32(h, 12);
                    byte[] data = new byte[len];
                    if (len > 0) in.readFully(data);
                    if (cmd == CNXN) {
                        writeAdbPkt(out, CNXN, 0x01000000, 4096, "device::\0".getBytes(StandardCharsets.UTF_8));
                    } else if (cmd == OPEN) {
                        check("sync:\0".equals(new String(data, StandardCharsets.UTF_8)), "mock adbd expected sync:");
                        writeAdbPkt(out, OKAY, 99, arg0, new byte[0]);
                    } else if (cmd == WRTE) {
                        syncBuf.write(data);
                        writeAdbPkt(out, OKAY, 99, arg0, new byte[0]);
                        // Parse completed sync packets from stream
                        byte[] cur = syncBuf.toByteArray();
                        int p = 0;
                        boolean done = false;
                        while (cur.length - p >= 8) {
                            String id = new String(cur, p, 4, StandardCharsets.US_ASCII);
                            int dlen = readLe32(cur, p + 4);
                            if ("DONE".equals(id)) {
                                done = true;
                                p += 8;
                                break;
                            }
                            if (cur.length - p < 8 + dlen) break;
                            if ("SEND".equals(id)) {
                                gotSpec[0] = new String(cur, p + 8, dlen, StandardCharsets.UTF_8);
                            } else if ("DATA".equals(id)) {
                                receivedFile.write(cur, p + 8, dlen);
                            }
                            p += 8 + dlen;
                        }
                        if (p > 0) {
                            byte[] rem = Arrays.copyOfRange(cur, p, cur.length);
                            syncBuf.reset();
                            syncBuf.write(rem);
                        }
                        if (done) {
                            writeAdbPkt(out, WRTE, 99, arg0, new byte[]{'O', 'K', 'A', 'Y', 0, 0, 0, 0});
                            serverOk[0] = true;
                        }
                    } else if (cmd == CLSE) {
                        break;
                    }
                }
            } catch (Throwable t) {
                t.printStackTrace();
            } finally {
                try { ss.close(); } catch (Throwable ignored) {}
            }
        });
        srv.start();
        String pushErr = LocalAdb.pushFileOnPort(null, "127.0.0.1", port, tmpApk, "/data/local/tmp/cp_upd.apk", 10000);
        srv.join(5000);
        //noinspection ResultOfMethodCallIgnored
        tmpApk.delete();
        check(pushErr == null, "pushFileOnPort failed: " + pushErr);
        check(serverOk[0], "mock adbd finished sync DONE");
        check("/data/local/tmp/cp_upd.apk,33188".equals(gotSpec[0]), "mock adbd got spec: " + gotSpec[0]);
        check(Arrays.equals(payload, receivedFile.toByteArray()), "pushed bytes match exactly (" + receivedFile.size() + ")");

        // 3. OTA session install & detached relaunch helpers
        check(UpdateChecker.parseInstallSessionId("Success: created install session [123456]\n") == 123456, "parseInstallSessionId");
        check(UpdateChecker.parseInstallSessionId("Error: failed") == -1, "parseInstallSessionId invalid");
        check(UpdateChecker.parseRemoteFileSize("  684005\n") == 684005L, "parseRemoteFileSize");
        check(UpdateChecker.parseRemoteFileSize("No such file") == -1L, "parseRemoteFileSize invalid");
        check(!UpdateChecker.needsDowngradeFlag(66, 67), "upgrade must NOT pass -d");
        check(!UpdateChecker.needsDowngradeFlag(67, 67), "same version must NOT pass -d");
        check(UpdateChecker.needsDowngradeFlag(67, 66), "downgrade MUST pass -d");
        String detached = UpdateChecker.buildDetachedRelaunchCmd("/data/local/tmp/cp_upd.apk", "/data/local/tmp/cp_upd.log");
        check(detached.contains("setsid") && detached.contains("</dev/null") && detached.contains("cp_upd.cancel"),
                "detached cmd uses setsid + </dev/null + cancel guard");

        // 4. Bracket-depth matching in parseAssetUrls when trailing JSON contains ']'
        String jsonWithTrailingBracket = "{\"tag_name\":\"v6.8\",\"assets\":["
                + "{\"name\":\"ClusterPad-v6.8-full.apk\",\"browser_download_url\":\"https://example.com/app.apk\"}"
                + "],\"extra\":\"note [with] brackets\"}";
        Map<String, String> parsed = UpdateChecker.parseAssetUrls(jsonWithTrailingBracket);
        check(parsed.size() == 1 && "https://example.com/app.apk".equals(parsed.get("ClusterPad-v6.8-full.apk")),
                "parseAssetUrls ignores trailing bracket outside assets array");
        UpdateChecker.ReleaseInfo ri = UpdateChecker.parseReleaseJsonPure(jsonWithTrailingBracket, "6.7", "Test");
        check(ri != null && "https://example.com/app.apk".equals(ri.apkUrl) && ri.hasUpdate,
                "parseReleaseJsonPure ignores trailing bracket outside assets array");
        System.out.println("[PASS] LocalAdb sync SEND loopback + OTA session helpers + bracket matching");
    }

    private static void testRollbackUdiskDetection() throws Exception {
        // 1. Real udisk_rollback_V1.13.zip integrity + nested detection + extraction
        File realRollback = new File("firmware/udisk_packages/udisk_rollback_V1.13.zip");
        if (!realRollback.isFile()) realRollback = new File("../firmware/udisk_packages/udisk_rollback_V1.13.zip");
        check(realRollback.isFile(), "real udisk_rollback_V1.13.zip present");
        check(FirmwareRepository.isRollbackPackage(realRollback), "real rollback zip detected");
        File tmpDir = new File(System.getProperty("java.io.tmpdir"), "cp-rb-test-" + System.nanoTime());
        check(tmpDir.mkdirs(), "mk tmpDir");
        try {
            File inst = FirmwareRepository.extractInstrumentZipFromRollback(realRollback, tmpDir);
            check(inst != null && inst.isFile() && inst.length() == 10988033L, "extracted real instrument.zip size");
            // Validate extracted real stock zip structure & code SHA-256 against manifest
            File manifestFile = new File("android-app/assets/firmware_manifest.properties");
            if (!manifestFile.isFile()) manifestFile = new File("../android-app/assets/firmware_manifest.properties");
            SafetyGuard.Manifest manifest;
            try (FileInputStream mis = new FileInputStream(manifestFile)) {
                manifest = SafetyGuard.Manifest.parse(mis);
            }
            SafetyGuard.setManifestForTest(manifest);
            File updBin = new File(tmpDir, "update.bin");
            check(FirmwareRepository.extractEntry(inst, "update.bin", updBin), "extract update.bin from real instrument.zip");
            String stockErr = SafetyGuard.validateStockUpdateFile(updBin, manifest);
            check(stockErr == null, "real rollback update.bin must validate as stock: " + stockErr);
        } finally {
            SafetyGuard.setManifestForTest(null);
            deleteRecursive(tmpDir);
        }

        // 2. USB mount discovery skips emulated/self and builds <usb>/update scan dirs
        File storageRoot = new File(System.getProperty("java.io.tmpdir"), "cp-usb-test-" + System.nanoTime());
        File sEmu = new File(storageRoot, "emulated");
        File sSelf = new File(storageRoot, "self");
        File sUsb = new File(storageRoot, "1234-5678");
        File mntUsb = new File(storageRoot, "usb_otg");
        File mntOther = new File(storageRoot, "asec");
        check(sEmu.mkdirs() && sSelf.mkdirs() && sUsb.mkdirs() && mntUsb.mkdirs() && mntOther.mkdirs(), "mk mock usb dirs");
        try {
            List<File> roots = FirmwareRepository.collectUsbRoots(
                    new File[]{sEmu, sSelf, sUsb}, null, new File[]{mntUsb, mntOther});
            check(roots.size() == 2 && roots.contains(sUsb) && roots.contains(mntUsb),
                    "collectUsbRoots keeps only real USB drives: " + roots);
            List<String> scanDirs = FirmwareRepository.buildLocalScanDirs(roots);
            check(scanDirs.contains(sUsb.getAbsolutePath()) && scanDirs.contains(sUsb.getAbsolutePath() + "/update"),
                    "scanDirs includes USB root and USB /update");
            check(scanDirs.contains("/sdcard/Download/update") && scanDirs.contains("/sdcard/ClusterPad/update"),
                    "scanDirs includes Download/update and ClusterPad/update");
        } finally {
            deleteRecursive(storageRoot);
        }

        // 3. parseOtadataPaths handles `ls -1d` full paths and skips bare filenames / unrelated lines
        List<String> ota = FirmwareRepository.parseOtadataPaths(
                "49def1b56610b7224544cd183f6e46d5\n"
                        + "/otadata/49def1b56610b7224544cd183f6e46d5\n"
                        + "/data/otadata/stock.zip\n"
                        + "/otadata/bad name.zip\n"
                        + "/otadata/49def1b56610b7224544cd183f6e46d5\n");
        check(ota.size() == 2
                && "/otadata/49def1b56610b7224544cd183f6e46d5".equals(ota.get(0))
                && "/data/otadata/stock.zip".equals(ota.get(1)), "parseOtadataPaths: " + ota);
        System.out.println("[PASS] Rollback U-disk package integrity, USB scan dirs & /otadata full-path parsing");
    }
}
