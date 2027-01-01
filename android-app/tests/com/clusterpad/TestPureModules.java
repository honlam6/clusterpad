package com.clusterpad;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

/** Host JVM tests for pure-Java modules (no Android runtime required). */
public class TestPureModules {
    private static void check(boolean ok, String msg) {
        if (!ok) throw new RuntimeException("FAIL: " + msg);
    }

    private static int rgb565(int r, int g, int b) {
        return ((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3);
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static void main(String[] args) {
        testPng();
        testPixelOps();
        testScreencapParser();
        testScreenConverter();
        testVideoEncoderV3();
        testCpv5Protocol();
        testVehicleSignalsDecodeAll();
        testTripComputerPowerOffsetAndPeakGuard();
        testClusterLayoutConfig();
        testV6StylesAndOptics();
        testDriveModeAsciiAndChargingGuard();
        testDriverAssistDecode();
        testLyricWindowMapping();
        testJpegBudget();
        System.out.println("ALL PURE MODULE TESTS OK");
    }

    private static void testDriverAssistDecode() {
        // Build pkt10 with OEM-verified word60/word64 fields:
        // accState=1 (bits 5..6), level1=false, set speed 80 (bits 8..15),
        // timeGap=3 (bits 16..18), workingIndicator=4 (bits 19..21), speedLimitCode=13 (bits 24..28).
        long w60 = (1L << 5) | (80L << 8) | (3L << 16) | (4L << 19) | (13L << 24);
        // laneDeparture=1 (bits 28..29), rightLineType=5 (bits 8..10), leftLineColor=2 (bits 5..7).
        long w64 = (1L << 28) | (5L << 8) | (2L << 5);
        byte[] p10 = new byte[112];
        p10[0x60] = (byte) w60; p10[0x61] = (byte) (w60 >> 8);
        p10[0x62] = (byte) (w60 >> 16); p10[0x63] = (byte) (w60 >> 24);
        p10[0x64] = (byte) w64; p10[0x65] = (byte) (w64 >> 8);
        p10[0x66] = (byte) (w64 >> 16); p10[0x67] = (byte) (w64 >> 24);
        DriverAssistState da = VehicleSignals.parse(p10, new byte[56], 1, 0).assist;
        check(da.accState == 1, "accState");
        check(da.setSpeedStyle() == 1 && da.setSpeedKmh() == 80, "setSpeed " + da.setSpeedKmh());
        check(da.followingGap() == 3, "followingGap " + da.followingGap());
        check(da.workingIndicator == 4 && da.indicatorOnAt(0) && da.hasWorkingIndicator(), "workingIndicator");
        check(da.speedLimitKmh() == 60, "speedLimit " + da.speedLimitKmh());
        check(da.laneDeparture == 1 && da.rightLineType == 5 && da.leftLineColor == 2, "word64 fields");
        // Blink state 1 at 0..499ms on, 500..999ms off
        long blink = (1L << 19);
        DriverAssistState b = DriverAssistState.ofWords(blink, 0);
        check(b.workingIndicator == 1 && b.indicatorOnAt(0) && !b.indicatorOnAt(500) && b.indicatorOnAt(1000),
                "blink phase");
        // level1Speed fallback -> style 3; invalid set speed 0/255 hidden
        DriverAssistState lv1 = DriverAssistState.ofWords((1L << 7) | (255L << 8), 0);
        check(lv1.setSpeedStyle() == 3 && lv1.setSpeedKmh() == 0, "level1 invalid speed");
        DriverAssistState lv2 = DriverAssistState.ofWords((1L << 7) | (45L << 8), 0);
        check(lv2.setSpeedStyle() == 3 && lv2.setSpeedKmh() == 45, "level1 valid speed");
        // Standby accState=2 gray
        DriverAssistState stby = DriverAssistState.ofWords((2L << 5) | (60L << 8), 0);
        check(stby.setSpeedStyle() == 2 && stby.setSpeedKmh() == 60, "standby style");
        check(!DriverAssistState.EMPTY.hasAnyVisual(), "empty assist");
        // Blinking cruise indicator (workingIndicator=1): fingerprint must change with blink phase.
        byte[] blinkP10 = new byte[112];
        long blinkWord = (1L << 19);
        blinkP10[0x60] = (byte) blinkWord; blinkP10[0x61] = (byte) (blinkWord >> 8);
        blinkP10[0x62] = (byte) (blinkWord >> 16); blinkP10[0x63] = (byte) (blinkWord >> 24);
        ClusterSceneState sa = new ClusterSceneState();
        ClusterSceneState sb = new ClusterSceneState();
        sa.signals = VehicleSignals.parse(blinkP10, new byte[56], 1, 0);
        sb.signals = sa.signals;
        sa.animMs = 400; sb.animMs = 900;
        ClusterLayoutConfig lc = ClusterLayoutConfig.forPreset("horizon_pro");
        check(SceneFingerprint.compute(sa, lc, 0) != SceneFingerprint.compute(sb, lc, 0),
                "fingerprint must include 500ms blink phase");
        System.out.println("[PASS] DriverAssistState E260S word60/word64 decode (cruise/set-speed/gap/limit/lane)");
    }

    private static void testLyricWindowMapping() {
        ClusterSceneState st = new ClusterSceneState();
        String[] win = {"-4", "-3", "-2", "-1", "CUR", "+1", "+2", "+3", "+4"};
        st.applyLyricWindow(win, 5);
        check(st.lyricLineCount == 5, "lineCount 5");
        check("CUR".equals(st.lyricCurr) && "-1".equals(st.lyricPrev) && "+1".equals(st.lyricNext), "prev/cur/next mapping");
        check("-2".equals(st.lyricPrev2) && "+2".equals(st.lyricNext2), "prev2/next2 mapping");
        check("-4".equals(st.lyricAtOffset(-4)) && "+4".equals(st.lyricAtOffset(4)), "offset accessor");
        st.applyLyricWindow(win, 9);
        check(st.lyricLineCount == 9, "lineCount 9");
        st.applyLyricWindow(win, 4);
        check(st.lyricLineCount == 3, "normalize 4 -> 3");
        check(ClusterSceneState.normalizeLyricLines(0) == 1 && ClusterSceneState.normalizeLyricLines(4) == 3 && ClusterSceneState.normalizeLyricLines(8) == 7, "normalize bounds");
        // Fingerprint must change when line count or outer lyric lines change.
        ClusterLayoutConfig cfg = ClusterLayoutConfig.forPreset("horizon_pro");
        ClusterSceneState a = new ClusterSceneState();
        ClusterSceneState b = new ClusterSceneState();
        a.applyLyricWindow(win, 3);
        b.applyLyricWindow(win, 5);
        check(SceneFingerprint.compute(a, cfg, 0) != SceneFingerprint.compute(b, cfg, 0), "fingerprint lyricLineCount");
        a.applyLyricWindow(win, 5);
        check(SceneFingerprint.compute(a, cfg, 0) == SceneFingerprint.compute(b, cfg, 0), "fingerprint equal after sync");
        System.out.println("[PASS] Lyric 9-line window mapping / normalization / fingerprint");
    }

    private static void testJpegBudget() {
        JpegBudget jb = new JpegBudget(92);
        check(jb.effectiveQuality() == 92, "initial quality");
        jb.syncBaseQuality(95);
        check(jb.effectiveQuality() == 95, "raise target lifts effective");
        jb.onOverflow(95);
        check(jb.effectiveQuality() == 83, "overflow drops 12 -> " + jb.effectiveQuality());
        check(jb.totalOverflows() == 1, "overflow count");
        // 15 safe frames recover +4 once
        for (int i = 0; i < 15; i++) jb.onSuccess(83, 200 * 1024);
        check(jb.effectiveQuality() == 87, "recovery +4 -> " + jb.effectiveQuality());
        // Large frames do not advance the recovery streak
        for (int i = 0; i < 15; i++) jb.onSuccess(87, 350 * 1024);
        check(jb.effectiveQuality() == 87, "unsafe frames no recovery");
        // Ladder starts at effective and descends to >= 60
        int[] ladder = jb.qualityLadder(5);
        check(ladder[0] == 87 && ladder.length == 5, "ladder start " + ladder[0]);
        for (int i = 1; i < ladder.length; i++) {
            check(ladder[i] <= ladder[i - 1] && ladder[i] >= JpegBudget.MIN_QUALITY, "ladder monotonic");
        }
        jb.onFailure(); jb.onFailure();
        check(jb.consecutiveFailures() == 2, "failure count");
        jb.onSuccess(87, 100 * 1024);
        check(jb.consecutiveFailures() == 0, "success resets failures");
        jb.syncBaseQuality(60);
        check(jb.effectiveQuality() == 60, "lower target applies immediately");
        System.out.println("[PASS] JpegBudget overflow / recovery / ladder / failure accounting");
    }

    private static void testPng() {
        int w = 333, h = 211;
        int[] px = new int[w * h];
        Random r = new Random(42);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int alpha = (x == 0 && y == 0) ? 0 : (x == w - 1 && y == h - 1) ? 128 : 255;
                px[y * w + x] = (alpha << 24) | (((x * 7) & 255) << 16) | (((y * 11) & 255) << 8) | ((x + y) & 255);
            }
        }
        try {
            byte[] png = PngCodec.encodeRgba(px, w, h);
            PngCodec.Info info = PngCodec.inspect(png);
            check(info.ok() && info.isRgba8() && info.width == w && info.height == h, "png inspect " + info);
            byte[] bad = png.clone();
            bad[bad.length / 2] ^= 0x55;
            check(!PngCodec.inspect(bad).ok(), "png corruption not detected");
            check(!PngCodec.inspect(java.util.Arrays.copyOf(png, png.length - 5)).ok(), "png truncation not detected");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void testPixelOps() {
        int[] neutral = {0xFF102030};
        PixelOps.adjustColor(neutral, 0, 0, 100);
        check(neutral[0] == 0xFF102030, "neutral changed");
        int[] b = {0xFF102030};
        PixelOps.adjustColor(b, 50, 0, 100);
        check(((b[0] >> 16) & 255) == 0x10 + 100 && ((b[0] >>> 24) & 255) == 255, "brightness/alpha");
        int[] c = {0xFF808080};
        PixelOps.adjustColor(c, 0, 50, 100);
        check(((c[0] >> 16) & 255) == 128, "contrast center");
        int[] s = {0xFFFF0000};
        PixelOps.adjustColor(s, 0, 0, 0);
        int r0 = (s[0] >> 16) & 255, g0 = (s[0] >> 8) & 255, b0 = s[0] & 255;
        check(r0 == g0 && g0 == b0, "saturation 0 not gray");
    }

    private static byte[] screencap(int w, int h, int header, int stride, int fmt) {
        byte[] raw = new byte[header + stride * h];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, w); bb.putInt(4, h); bb.putInt(8, fmt);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int o = header + y * stride + x * 4;
                if (x < w / 2) { raw[o] = (byte) 255; } else { raw[o + 2] = (byte) 255; }
                if (y < h / 2) raw[o + 1] = (byte) 200;
                raw[o + 3] = (byte) 255;
            }
        }
        return raw;
    }

    private static void testScreencapParser() {
        int w = 2325, h = 1280;
        byte[] raw12 = screencap(w, h, 12, w * 4, 1);
        ScreencapRaw.Info a = ScreencapRaw.parse(raw12);
        check(a.ok() && a.width == w && a.height == h && a.headerBytes == 12 && a.rowStride == w * 4, "parse12 " + a.describe());
        int stride16 = (w * 4 + 63) & ~63;
        byte[] raw16 = screencap(w, h, 16, stride16, 1);
        ScreencapRaw.Info b = ScreencapRaw.parse(raw16);
        check(b.ok() && b.headerBytes == 16 && b.rowStride == stride16, "parse16 " + b.describe());
        byte[] bad = java.util.Arrays.copyOf(raw12, raw12.length - 7);
        check(!ScreencapRaw.parse(bad).ok(), "bad length not detected");
    }

    private static void testScreenConverter() {
        int sw = 2325, sh = 1280, stride = sw * 4;
        byte[] raw = screencap(sw, sh, 12, stride, 1);
        // flatten full-screen: top-left red+green, top-right blue+green, bottom-left red
        byte[] out = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        long t = System.currentTimeMillis();
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, true, false, out, 0);
        long dt = System.currentTimeMillis() - t;
        check(le16(out, 0) == rgb565(255, 200, 0), "top-left color/order " + Integer.toHexString(le16(out, 0)));
        check(le16(out, 1279 * 2) == rgb565(0, 200, 255), "top-right color/order");
        check(le16(out, 479 * 1280 * 2) == rgb565(255, 0, 0), "bottom-left color/order");
        // swap RB
        byte[] outSwap = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, true, true, outSwap, 0);
        check(le16(outSwap, 0) == rgb565(0, 200, 255), "swapRB");
        // fit letterbox: black bars on left/right
        byte[] fit = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 1, 1, false, false, fit, 0);
        check(le16(fit, 0) == 0, "fit bar not black");
        // crop left quarter region and flatten
        byte[] crop = new byte[ScreenFrameConverter.OUT_RGB565_BYTES];
        ScreenFrameConverter.convert(ByteBuffer.wrap(raw), 12, sw, sh, stride, 4,
                0, 0, 0.25f, 0.5f, true, false, crop, 0);
        check(le16(crop, 0) == rgb565(255, 200, 0), "crop top-left");
        check(le16(crop, 1279 * 2) == rgb565(255, 200, 0), "crop right edge should still be red");
        // region from crop specs
        float[] reg = ScreenFrameConverter.regionFromCropSpec(0.5f, 0.5f, 1f, sw, sh, 1280, 480);
        check(reg[2] > 0.99f && Math.abs(reg[3] - 0.681f) < 0.02f, "regionFromCropSpec " + java.util.Arrays.toString(reg));
        System.out.println("ScreenFrameConverter OK (" + dt + " ms for 1280x480)");
    }

    private static void testVideoEncoderV3() {
        int w = VideoEncoderV3.PIP_W, h = VideoEncoderV3.PIP_H;
        short[] f1 = new short[w * h];
        short[] f2 = new short[w * h];
        short bg = (short) rgb565(16, 26, 44);
        short road = (short) rgb565(48, 162, 255);
        java.util.Arrays.fill(f1, bg);
        java.util.Arrays.fill(f2, bg);
        // Draw road line across f1 & f2, then change only 1 tile in f2
        for (int y = 0; y < h; y++) { f1[y * w + 240] = road; f2[y * w + 240] = road; }
        for (int y = 64; y < 96; y++) {
            for (int x = 64; x < 96; x++) f2[y * w + x] = (short) rgb565(255, 80, 80);
        }
        // 1. Keyframe encodes cleanly and compresses huge flat map dramatically
        byte[] key = VideoEncoderV3.encodeTileDeltaRle16(f1, null, w, h, true);
        check(key != null && key.length > 6 && key.length < 15000, "tile keyframe size=" + (key == null ? -1 : key.length));
        // 2. Identical frame returns empty array (0 network traffic!)
        byte[] same = VideoEncoderV3.encodeTileDeltaRle16(f1, f1, w, h, false);
        check(same != null && same.length == 0, "identical frame should skip");
        // 3. Single dirty tile delta is tiny (< 100 B!)
        byte[] delta = VideoEncoderV3.encodeTileDeltaRle16(f2, f1, w, h, false);
        check(delta != null && delta.length > 10 && delta.length < 200, "single tile delta=" + (delta == null ? -1 : delta.length));
        check(le16(delta, 4) == 1, "expected exactly 1 dirty tile, got " + le16(delta, 4));
        // 4. UDP chunking + header verification
        byte[] fakeJpeg = new byte[12000];
        for (int i = 0; i < fakeJpeg.length; i++) fakeJpeg[i] = (byte) (i * 31);
        byte[] wrapped = VideoEncoderV3.wrapJpegFrame(w, h, fakeJpeg);
        check(wrapped != null && wrapped.length == 4 + fakeJpeg.length, "wrapJpegFrame");
        java.util.List<byte[]> pkts = VideoEncoderV3.chunkUdp(42, VideoEncoderV3.FMT_JPEG, 0, wrapped);
        check(pkts != null && pkts.size() == 9, "expected 9 UDP chunks, got " + (pkts == null ? -1 : pkts.size()));
        int reasm = 0;
        for (int i = 0; i < pkts.size(); i++) {
            byte[] p = pkts.get(i);
            check(p[0] == 'C' && p[1] == 'P' && p[2] == 'V' && p[3] == '3', "CPV3 magic");
            check(le16(p, 4) == 42 && le16(p, 6) == i && le16(p, 8) == pkts.size(), "chunk hdr");
            check(p[10] == VideoEncoderV3.FMT_JPEG, "fmt=7");
            check(le16(p, 12) == reasm, "chunk offset");
            reasm += p.length - VideoEncoderV3.UDP_HDR_BYTES;
        }
        check(reasm == wrapped.length, "UDP reassembled size mismatch");
        System.out.println("VideoEncoderV3 OK (key=" + key.length + "B, 1-tile-delta=" + delta.length + "B, udpChunks=" + pkts.size() + ")");
    }

    private static void putLe32(byte[] b, int off, int v) {
        b[off]     = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void testCpv5Protocol() {
        byte[] pl = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 };
        byte[] frame = Cpv5Protocol.encodeFrame(Cpv5Protocol.MSG_DISP_CTRL, 0, 42, pl, pl.length);
        check(frame.length == Cpv5Protocol.HDR_BYTES + pl.length, "cpv5 frame len");
        Cpv5Protocol.Header h = Cpv5Protocol.decodeHeader(frame);
        check(h != null && h.type == Cpv5Protocol.MSG_DISP_CTRL && h.seq == 42 && h.payloadLen == pl.length, "cpv5 hdr");
        check(Cpv5Protocol.verifyCrc32(frame, Cpv5Protocol.HDR_BYTES, h.payloadLen, h.crc32), "cpv5 crc ok");
        frame[Cpv5Protocol.HDR_BYTES] ^= 0x55;
        check(!Cpv5Protocol.verifyCrc32(frame, Cpv5Protocol.HDR_BYTES, h.payloadLen, h.crc32), "cpv5 crc bad");
        // Oversize (> 256 KB) rejected
        byte[] badHdr = new byte[20];
        putLe32(badHdr, 0, Cpv5Protocol.MAGIC);
        badHdr[4] = 1; badHdr[5] = Cpv5Protocol.MSG_FRAME_JPEG;
        putLe32(badHdr, 12, Cpv5Protocol.MAX_PAYLOAD + 1);
        check(Cpv5Protocol.decodeHeader(badHdr) == null, "cpv5 oversize reject");
        // Legacy v4 header detection (frame type 0x72 at offset 4 or 0)
        byte[] v4Hdr = new byte[20];
        putLe32(v4Hdr, 0, 0x00000072);
        check(Cpv5Protocol.isLegacyV4Header(v4Hdr), "legacy v4 detect");
        check(!Cpv5Protocol.isLegacyV4Header(frame), "cpv5 not legacy");
        System.out.println("Cpv5Protocol OK");
    }

    private static void testVehicleSignalsDecodeAll() {
        byte[] p10 = new byte[112];
        byte[] p11 = new byte[56];
        // Lamps: READY(bit0), LowBeam(bit2), TurnLeft(bit6), DoorOpen(bit8), EPBWork(bit20), TirePressure(bit28), ABS(bit29)
        int w08 = (1 << 0) | (1 << 2) | (1 << 6) | (1 << 8) | (1 << 20) | (1 << 28) | (1 << 29);
        int w0c = (1 << 4) | (1 << 11); // SeatBelt(bit4), HV(bit11)
        putLe32(p10, 0x08, w08);
        putLe32(p10, 0x0C, w0c);
        // Doors & lights: FL door(0) + Tailgate(5) + LowBeam(6) + TurnLeft(8) + Brake(13)
        putLe32(p10, 0x10, (1 << 0) | (1 << 5) | (1 << 6) | (1 << 8) | (1 << 13));
        putLe32(p10, 0x14, 12345); // ODO km
        putLe32(p10, 0x18, 256);   // Trip 25.6 km
        putLe32(p10, 0x1C, 68 | ((32768 + 3200) << 16)); // 68 km/h, 3200 rpm
        putLe32(p10, 0x20, 1195 | (412 << 16)); // (1195-1020)*0.1 = +17.5 kW, 412 V
        putLe32(p10, 0x24, 1042 | (312 << 16)); // +42 A, 312 km range
        putLe32(p10, 0x28, 35 | (78 << 16));    // 35 min, 78% SOC
        putLe32(p10, 0x38, 3 << 24);            // Sport mode
        p10[0x3C] = 'D';                        // Gear D
        putLe32(p10, 0x48, (1 << 0) | (170 << 16) | (175 << 24)); // LF low alarm, LF=170*1.38=234kPa, RF=241kPa
        putLe32(p10, 0x4C, 172 | (174 << 8) | (0 << 16) | (100 << 24)); // LR=237kPa, RR=240kPa, LF temp=(100*65/100)-40=25C
        p10[0x68] = 1; // Night
        p11[0x04] = 1; p11[0x08] = 14; p11[0x09] = 28; // 14:28

        VehicleSignals s = VehicleSignals.parse(p10, p11, 1, 5);
        check(s.speedKmh == 68 && s.gear == 'D' && s.ready, "speed/gear/ready");
        check(s.driveMode == 3 && s.isNight, "mode/night");
        check(Math.abs(s.powerKw - 17.5f) < 0.01f && s.powerValid, "power +17.5kW");
        check(s.voltageV == 412 && s.currentA == 42 && s.socPct == 78 && s.rangeKm == 312, "batt/range");
        check(s.odoKm == 12345 && Math.abs(s.tripKm - 25.6f) < 0.01f, "odo/trip");
        check(s.clockValid && s.clockHour == 14 && s.clockMin == 28, "clock");
        check((s.doorMask & VehicleSignals.DOOR_FL) != 0 && (s.doorMask & VehicleSignals.DOOR_TAIL) != 0, "doors");
        check((s.lightMask & VehicleSignals.LIGHT_LOW_BEAM) != 0 && (s.lightMask & VehicleSignals.LIGHT_BRAKE) != 0, "lights");
        check(s.hasLamp(VehicleSignals.LAMP_TURN_LEFT) && s.hasLamp(VehicleSignals.LAMP_ABS) && s.hasLamp(VehicleSignals.LAMP_SEATBELT_DRV), "lamps");
        check(s.tpms[0].pressureKpa == 234 && s.tpms[0].alarm && s.tpms[1].pressureKpa == 241, "tpms");
        check(s.activeAlerts().size() >= 2, "safety alerts populated");

        // Regen power (-8.2 kW => pwr_raw = 1020 - 82 = 938) & bit15 invalid
        putLe32(p10, 0x20, 938 | (412 << 16));
        VehicleSignals s2 = VehicleSignals.parse(p10, p11, 2, 5);
        check(Math.abs(s2.powerKw - (-8.2f)) < 0.01f && !s2.isNight, "regen -8.2kW & day");
        putLe32(p10, 0x20, (1 << 15) | 938 | (412 << 16));
        VehicleSignals s3 = VehicleSignals.parse(p10, p11, 1, 5);
        check(!s3.powerValid, "bit15 power invalid");
        System.out.println("VehicleSignals OK (" + s.activeAlerts().size() + " alerts)");
    }

    private static void testTripComputerPowerOffsetAndPeakGuard() {
        TripComputer tc = new TripComputer();
        byte[] p10 = new byte[112];
        byte[] p11 = new byte[56];
        putLe32(p10, 0x18, 100); // 10.0 km base
        putLe32(p10, 0x1C, 60);
        putLe32(p10, 0x20, 1195 | (400 << 16)); // +17.5 kW
        tc.update(VehicleSignals.parse(p10, p11, 1, 0), 1000L);

        putLe32(p10, 0x18, 110); // +1.0 km
        putLe32(p10, 0x20, 1195 | (400 << 16)); // +17.5 kW for 60s (1Hz ticks)
        VehicleSignals sDrive = VehicleSignals.parse(p10, p11, 1, 0);
        for (int i = 1; i <= 60; i++) {
            tc.update(sDrive, 1000L + i * 1000L);
        }

        // Sudden regen -10.0 kW (920) must NOT underflow peak power!
        putLe32(p10, 0x20, 920 | (400 << 16));
        VehicleSignals sRegen = VehicleSignals.parse(p10, p11, 1, 0);
        for (int i = 1; i <= 10; i++) {
            tc.update(sRegen, 61000L + i * 1000L);
        }

        TripComputer.Snapshot sn = tc.snapshot();
        check(Math.abs(sn.peakPowerKw - 17.5f) < 0.05f, "peakPowerKw=" + sn.peakPowerKw);
        check(sn.tripKm >= 0.99f && sn.netKwh > 0.25f && sn.regenKwh > 0.02f, "trip integration");
        System.out.println("TripComputer OK (peak=" + sn.peakPowerKw + "kW, net=" + sn.netKwh + "kWh, regen=" + sn.regenKwh + "kWh)");
    }

    private static void testDriveModeAsciiAndChargingGuard() {
        byte[] p10 = new byte[112];
        byte[] p11 = new byte[56];
        ClusterPalette pal = ClusterPalette.NIGHT;
        // Real E260S telemetry carries the drive mode as an ASCII byte at pkt10+0x38[31:24].
        char[] ascii = { 'N', 'E', 'e', 'S' };
        String[] labels = { "STD", "ECO", "ECO+", "SPORT" };
        int[] colors = { pal.accent, pal.regen, 0xFF10B981, pal.warn };
        for (int i = 0; i < 4; i++) {
            putLe32(p10, 0x38, ascii[i] << 24);
            VehicleSignals s = VehicleSignals.parse(p10, p11, 1, 0);
            check(s.driveMode == i, "ASCII drive mode " + ascii[i] + " -> " + s.driveMode);
            check(labels[i].equals(s.driveModeLabel()), "label " + labels[i] + " got " + s.driveModeLabel());
            check(s.driveModeColor(pal) == colors[i], "color " + labels[i]);
        }
        // Legacy numeric simulation values remain accepted
        for (int i = 0; i < 4; i++) {
            putLe32(p10, 0x38, i << 24);
            check(VehicleSignals.parse(p10, p11, 1, 0).driveMode == i, "numeric drive mode " + i);
        }
        // Unknown byte falls back to STD
        putLe32(p10, 0x38, 'X' << 24);
        check(VehicleSignals.parse(p10, p11, 1, 0).driveMode == 0, "unknown mode -> STD");

        // Charging guard: CHRG_STATUS alone must not report charging; needs CHRG_LINE or power < -0.5kW
        putLe32(p10, 0x08, 0);
        putLe32(p10, 0x0C, 0);
        putLe32(p10, 0x44, 0);
        putLe32(p10, 0x20, 1020 | (400 << 16)); // 0.0 kW
        // Set LAMP_CHRG_STATUS (bit12) in w08
        putLe32(p10, 0x08, 1 << 12);
        VehicleSignals sChrg = VehicleSignals.parse(p10, p11, 1, 0);
        check(!sChrg.charging, "CHRG_STATUS alone must not report charging (parked false positive guard)");
        // Plug in cable (LAMP_CHRG_LINE bit11) -> charging
        putLe32(p10, 0x08, (1 << 12) | (1 << 11));
        check(VehicleSignals.parse(p10, p11, 1, 0).charging, "CHRG_STATUS + CHRG_LINE -> charging");
        // Negative power (< -0.5 kW) with CHRG_STATUS -> charging
        putLe32(p10, 0x08, 1 << 12);
        putLe32(p10, 0x20, 980 | (400 << 16)); // -4.0 kW
        check(VehicleSignals.parse(p10, p11, 1, 0).charging, "CHRG_STATUS + negative power -> charging");
        // chrgFlag == 3 always charging
        putLe32(p10, 0x08, 0);
        putLe32(p10, 0x20, 1020 | (400 << 16));
        putLe32(p10, 0x44, 3 << 8);
        check(VehicleSignals.parse(p10, p11, 1, 0).charging, "chrgFlag==3 -> charging");
        System.out.println("DriveMode ASCII + charging guard OK");
    }

    private static void testClusterLayoutConfig() {
        String[] presets = ClusterLayoutConfig.ALL_PRESETS;
        check(presets.length == 8, "8 presets");
        for (String p : presets) {
            ClusterLayoutConfig cfg = ClusterLayoutConfig.forPreset(p);
            check(cfg.getPresetId().equals(p), "preset id " + p);
            ClusterWidgetId[] ids = ClusterWidgetId.values();
            check(ids.length == 12, "12 widgets");
            for (ClusterWidgetId id : ids) {
                WidgetRect r = cfg.get(id);
                check(r != null, "missing rect " + id);
                check(r.x >= 0 && r.y >= 0 && r.x + r.w <= 1280 && r.y + r.h <= 480,
                        p + " out of bounds: " + id + " " + r.x + "," + r.y + "," + r.w + "," + r.h);
            }
            // Verify zero overlap between visible foreground widgets
            for (int i = 0; i < ids.length; i++) {
                if (ids[i] == ClusterWidgetId.BG_PIP_LAYER) continue;
                WidgetRect a = cfg.get(ids[i]);
                if (!a.visible) continue;
                for (int j = i + 1; j < ids.length; j++) {
                    if (ids[j] == ClusterWidgetId.BG_PIP_LAYER) continue;
                    WidgetRect b = cfg.get(ids[j]);
                    if (!b.visible) continue;
                    boolean ov = a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y;
                    check(!ov, p + " overlap between " + ids[i] + " and " + ids[j]);
                }
            }
            // JSON round-trip
            String json = cfg.toJson();
            ClusterLayoutConfig rt = ClusterLayoutConfig.fromJson(json);
            check(rt.getPresetId().equals(p), "rt preset");
            for (ClusterWidgetId id : ids) {
                WidgetRect a = cfg.get(id);
                WidgetRect b = rt.get(id);
                check(a.x == b.x && a.y == b.y && a.w == b.w && a.h == b.h && a.visible == b.visible, "rt rect " + id);
            }
        }
        // Legacy alias compatibility
        check(ClusterLayoutConfig.forPreset("starlight").getPresetId().equals("horizon_pro"), "alias starlight");
        check(ClusterLayoutConfig.forPreset("dual_arc").getPresetId().equals("taycan_chrono"), "alias dual_arc");
        check(ClusterLayoutConfig.forPreset("aero_dual_arc").getPresetId().equals("taycan_chrono"), "alias aero_dual_arc");
        check(ClusterStyleRegistry.size() == 8, "registry 8 styles");
        check(ClusterStyleRegistry.get("dual_arc").id().equals("taycan_chrono"), "registry alias dual_arc");
        check(ClusterStyleRegistry.get("starlight").id().equals("horizon_pro"), "registry alias starlight");
        // v6.6: every preset fills down to the 480px bottom edge
        for (String p : ClusterLayoutConfig.ALL_PRESETS) {
            ClusterLayoutConfig pc = ClusterLayoutConfig.forPreset(p);
            int maxBottom = 0;
            for (ClusterWidgetId id : ClusterWidgetId.values()) {
                if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
                WidgetRect r = pc.get(id);
                if (r != null && r.visible) maxBottom = Math.max(maxBottom, r.y + r.h);
            }
            check(maxBottom == 480, p + " visible bottom must reach 480, got " + maxBottom);
        }
        // v6.6: one-time migration extends old 440..479 bottom-margin widgets
        ClusterLayoutConfig oldCfg = ClusterLayoutConfig.forPreset(ClusterLayoutConfig.PRESET_HORIZON_PRO);
        WidgetRect oldBat = oldCfg.get(ClusterWidgetId.BATTERY_RANGE);
        oldCfg.set(ClusterWidgetId.BATTERY_RANGE, new WidgetRect(oldBat.x, oldBat.y, oldBat.w, 122));
        oldCfg.set(ClusterWidgetId.CAR_STAGE, new WidgetRect(392, 228, 496, 234));
        ClusterLayoutConfig mig = oldCfg.extendBottomToCanvas();
        check(mig.get(ClusterWidgetId.BATTERY_RANGE).y + mig.get(ClusterWidgetId.BATTERY_RANGE).h == 480, "migrate battery to bottom");
        check(mig.get(ClusterWidgetId.CAR_STAGE).y + mig.get(ClusterWidgetId.CAR_STAGE).h == 480, "migrate car stage to bottom");
        check(mig.get(ClusterWidgetId.NAV_CARD).h == oldCfg.get(ClusterWidgetId.NAV_CARD).h, "migration must not touch non-bottom widgets");
        // Corrupted JSON & out-of-bounds clamping
        ClusterLayoutConfig bad = ClusterLayoutConfig.fromJson("{not valid json!!");
        check(bad.get(ClusterWidgetId.SPEED_CLUSTER) != null, "corrupt json fallback");
        WidgetRect clamped = new WidgetRect(-200, -50, 5000, 900, 9.9f, -1f, true).clamped(ClusterWidgetId.SPEED_CLUSTER);
        check(clamped.x >= 0 && clamped.y >= 0 && clamped.x + clamped.w <= 1280 && clamped.y + clamped.h <= 480, "clamped bounds");
        check(clamped.scale >= 0.6f && clamped.scale <= 1.6f && clamped.alpha >= 0.15f && clamped.alpha <= 1.0f, "clamped scale/alpha");
        System.out.println("ClusterLayoutConfig OK (8 presets, 12 widgets, 0 overlaps)");
    }

    private static void testV6StylesAndOptics() {
        // Style registry metadata + adaptive PiP stage binding
        for (ClusterStyle st : ClusterStyleRegistry.all()) {
            check(st.displayName() != null && !st.displayName().isEmpty(), "style name " + st.id());
            ClusterLayoutConfig def = st.defaultLayout();
            check(def.getPresetId().equals(st.id()), "style layout " + st.id());
            check(st.palette(true) != null && st.palette(false) != null, "palette " + st.id());
            float[] safe = st.pipSafeRect(def);
            check(safe != null && safe.length == 4 && safe[2] > 100 && safe[3] > 100, "pip safe " + st.id());
            if (!ClusterLayoutConfig.PRESET_MINIMALIST_ZEN.equals(st.id())) {
                WidgetRect stage = def.get(ClusterWidgetId.CAR_STAGE);
                check(stage != null && safe[0] == stage.x && safe[1] == stage.y
                        && safe[2] == stage.w && safe[3] == stage.h,
                        "pipSafeRect must match CAR_STAGE in " + st.id());
                WidgetRect nav = def.get(ClusterWidgetId.NAV_CARD);
                if (nav != null && nav.visible) {
                    boolean overlap = safe[0] < nav.x + nav.w && safe[0] + safe[2] > nav.x
                            && safe[1] < nav.y + nav.h && safe[1] + safe[3] > nav.y;
                    check(!overlap, "pipSafeRect must not overlap NAV_CARD in " + st.id());
                }
                def.set(ClusterWidgetId.CAR_STAGE, new WidgetRect(430, 220, 420, 200));
                float[] moved = st.pipSafeRect(def);
                check(moved[0] == 430f && moved[1] == 220f && moved[2] == 420f && moved[3] == 200f,
                        "pipSafeRect must track edited CAR_STAGE in " + st.id());
            }
        }
        // Typography minimums
        check(ClusterTypography.labelSize(11f, 1f) >= 15f, "min label 15px");
        check(ClusterTypography.primarySize(20f, 1f) >= 28f, "min primary 28px");
        check(ClusterTypography.navMainSize(16f, 1f) >= 20f, "min nav main 20px");
        check(ClusterTypography.speedSize(new WidgetRect(0, 0, 300, 150), 0.7f) >= 72f, "min speed 72px");
        // Wallpaper optics: luminance + blur preserve dimensions and alpha
        int w = 64, h = 32;
        int[] dark = new int[w * h];
        int[] bright = new int[w * h];
        for (int i = 0; i < w * h; i++) {
            dark[i] = 0xFF0A0A0A;
            bright[i] = 0xFFF0F0F0;
        }
        float lDark = WallpaperOptics.averageLuminance(dark, w, h);
        float lBright = WallpaperOptics.averageLuminance(bright, w, h);
        check(lDark < 0.1f && lBright > 0.9f, "luminance sample " + lDark + " " + lBright);
        int[] noisy = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) noisy[y * w + x] = (x % 2 == 0) ? 0xFFFFFFFF : 0xFF000000;
        int[] blurred = WallpaperOptics.stackBlur(noisy, w, h, 4);
        check(blurred.length == w * h, "blur size");
        int center = blurred[(h / 2) * w + (w / 2)];
        int c = center & 0xFF;
        check(c > 30 && c < 225, "blur smooths checkerboard: " + c);
        check(((blurred[0] >>> 24) & 0xFF) == 0xFF, "blur preserves alpha");
        // Scene fingerprint: changes with visual state, stable otherwise
        ClusterSceneState a = new ClusterSceneState();
        ClusterSceneState b = new ClusterSceneState();
        ClusterLayoutConfig cfg = ClusterLayoutConfig.forPreset("horizon_pro");
        long f1 = SceneFingerprint.compute(a, cfg, 0);
        long f2 = SceneFingerprint.compute(b, cfg, 0);
        check(f1 == f2, "fingerprint stable");
        b.signals = RenderPreviewHost.buildSignals(true);
        long f3 = SceneFingerprint.compute(b, cfg, 0);
        check(f3 != f1, "fingerprint changes with signals");
        long f4 = SceneFingerprint.compute(b, cfg, 1);
        check(f4 != f3, "fingerprint changes with pip version");
    }
}
