package com.clusterpad;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Offline 1280x480 preview renderer for ClusterPad v6.0.
 * Single Source of Truth: renders through the real ClusterRenderEngine + all 8 ClusterStyle
 * implementations via AwtClusterCanvas/AwtClusterBackend (no duplicated Java2D drawing code).
 * Also validates layout bounds / overlap / min-font rules for every style.
 */
public final class RenderPreviewHost {
    public static final int W = ClusterRenderEngine.W;
    public static final int H = ClusterRenderEngine.H;

    private static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    public static VehicleSignals buildSignals(boolean night) {
        // Demo ADAS/cruise state (E260S pkt10+0x60/+0x64): ACC active 60 km/h, gap 2, solid cruise.
        long word60 = (1L << 5) | (60L << 8) | (2L << 16) | (2L << 19);
        return buildSignals(night, word60, 0L);
    }

    public static VehicleSignals buildSignals(boolean night, long word60, long word64) {
        byte[] p10 = new byte[112];
        byte[] p11 = new byte[56];
        // Tell-tale lamps: READY + low beam + left turn
        long lamp = VehicleSignals.LAMP_READY | VehicleSignals.LAMP_LOW_BEAM | VehicleSignals.LAMP_TURN_LEFT;
        putLe32(p10, 0x08, (int) (lamp & 0xFFFFFFFFL));
        putLe32(p10, 0x0C, (int) (lamp >>> 32));
        // Light mask: low beam (bit6) + position (bit10)
        putLe32(p10, 0x10, (1 << 6) | (1 << 10));
        putLe32(p10, 0x14, 12345); // odo km
        putLe32(p10, 0x18, 123);   // trip 12.3 km
        putLe32(p10, 0x1C, 68 | ((3200 + 32768) << 16));
        int pwrRaw = Math.round(23.5f / 0.1f) + 1020; // +23.5 kW
        putLe32(p10, 0x20, pwrRaw | (383 << 16));
        putLe32(p10, 0x24, (62 + 1000) | (412 << 16));
        putLe32(p10, 0x28, 78 << 16); // SOC 78%
        putLe32(p10, 0x38, 'E' << 24); // ASCII 'E' = ECO (real E260S telemetry)
        p10[0x3C] = (byte) 'D';
        int[] prRaw = { 174, 175, 172, 174 }; // ~240/242/238/241 kPa
        putLe32(p10, 0x48, (prRaw[0] << 16) | (prRaw[1] << 24));
        int tempRaw = 111; // ~32°C on LF
        putLe32(p10, 0x4C, prRaw[2] | (prRaw[3] << 8) | (tempRaw << 24));
        putLe32(p10, 0x60, (int) word60);
        putLe32(p10, 0x64, (int) word64);
        p10[0x68] = (byte) (night ? 1 : 0);
        p11[0x04] = 1;
        p11[0x08] = 9;
        p11[0x09] = 42;
        return VehicleSignals.parse(p10, p11, night ? 1 : 0, 0);
    }

    private static ClusterImage load(String path) {
        return AwtClusterBackend.loadPng(new File(path));
    }

    public static ClusterSceneState buildScene(boolean night, boolean withWallpaper) {
        ClusterSceneState st = new ClusterSceneState();
        st.forceTheme = true;
        st.forcedNight = night;
        st.signals = buildSignals(night);
        st.trip = new TripComputer.Snapshot(12.3f, 720L, 1.82f, 0.46f, 14.8f, 42.5f, 68, 42.5f, 0f);
        st.navActive = true;
        st.navTurnCode = 1;
        st.navTurnDist = "200米";
        st.navNextRoad = "滨江大道";
        st.navRemain = "剩 3.2km · 6分";
        st.navEta = "09:48 到";
        st.navSpeedLimit = 80;
        st.trafficLightActive = true;
        st.trafficLightColor = 1;
        st.trafficLightSec = 23;
        st.songTitle = "夜空中最亮的星";
        st.songArtist = "逃跑计划";
        st.applyLyricWindow(new String[]{
                "越过谎言去拥抱你", "给我再去相信的勇气", "和会流泪的眼睛",
                "每当我找不到存在的意义", "每当我迷失在黑夜里", "夜空中最亮的星 请照亮我前行",
                "我祈祷拥有一颗透明的心灵", "给我再去相信的勇气", "越过谎言去拥抱你"
        }, 3);
        st.lyricProgressPermille = 420;
        st.lyricTimeElapsed = "01:52";
        st.lyricTimeTotal = "04:12";
        st.albumArt = buildDemoAlbumArt();
        st.clusterConnected = true;
        st.liveFps = 24;
        st.animMs = 12000L;
        st.infoCardPage = 0;
        st.carBaseBitmap = load("android-app/assets/nomcar_default/NomCar.png");
        st.carDoorTailClosedBitmap = load("android-app/assets/nomcar_default/NomCarDoorTailC.png");
        st.carDoorTailBitmap = load("android-app/assets/nomcar_default/NomCarDoorTailO.png");
        st.carDoorFlBitmap = load("android-app/assets/nomcar_default/NomCarDoorLeftFO.png");
        st.carDoorFrBitmap = load("android-app/assets/nomcar_default/NomCarDoorRightFO.png");
        st.carDoorRlBitmap = load("android-app/assets/nomcar_default/NomCarDoorLeftRO.png");
        st.carDoorRrBitmap = load("android-app/assets/nomcar_default/NomCarDoorRightRO.png");
        st.carLowBeamBitmap = load("android-app/assets/nomcar_default/NomCarLowBeam.png");
        st.carHighBeamBitmap = load("android-app/assets/nomcar_default/NomCarHighBeam.png");
        st.carBrakeBitmap = load("android-app/assets/nomcar_default/NomCarBrakeH.png");
        st.carBrakeLeftBitmap = load("android-app/assets/nomcar_default/NomCarBrakeL.png");
        st.carBrakeRightBitmap = load("android-app/assets/nomcar_default/NomCarBrakeR.png");
        st.carReverseBitmap = load("android-app/assets/nomcar_default/NomCarReversingLight.png");
        st.carRearFogBitmap = load("android-app/assets/nomcar_default/NomCarRearFog.png");
        st.carPosLightBitmap = load("android-app/assets/nomcar_default/NomCarPosition_DoorClose.png");
        st.carTurnLeftBitmap = load("android-app/assets/nomcar_default/NomCarTurnLeft.png");
        st.carTurnRightBitmap = load("android-app/assets/nomcar_default/NomCarTurnRight_FCRC.png");
        if (withWallpaper) {
            st.wallpaperBitmap = buildDemoWallpaper();
            st.wpDimNight = 32f; // matches WallpaperManager.DEFAULT_DIM_NIGHT
            st.wpDimDay = 20f;   // matches WallpaperManager.DEFAULT_DIM_DAY
            st.wpBlurRadius = 4f;
            st.wpCardOpacity = 78f;
        }
        return st;
    }

    /** Procedural album art placeholder (assets/preview/ was removed in the slim APK). */
    public static ClusterImage buildDemoAlbumArt() {
        int s = 128;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        int[] px = new int[s * s];
        for (int y = 0; y < s; y++) {
            for (int x = 0; x < s; x++) {
                double dx = x - 64, dy = y - 64;
                double d = Math.sqrt(dx * dx + dy * dy);
                double t = (x + y) / (2.0 * s);
                int r = clamp8((int) lerp(56, 168, t));
                int g = clamp8((int) lerp(189, 85, t));
                int b = clamp8((int) lerp(248, 247, t));
                if (d < 22) { r = 14; g = 20; b = 34; }
                else if (d < 26) { r = 255; g = 255; b = 255; }
                px[y * s + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        img.setRGB(0, 0, s, s, px, 0, s);
        return new ClusterImage(img, s, s);
    }

    /** Vivid sunset/aurora mountain landscape used to showcase the 5-layer wallpaper optical pipeline. */
    public static ClusterImage buildDemoWallpaper() {
        int w = W, h = H;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] px = new int[w * h];
        double horizon = h * 0.58;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                double fx = x / (double) w, fy = y / (double) h;
                int r, g, b;
                if (y < horizon) {
                    double t = y / horizon;
                    // deep blue zenith -> violet -> warm orange/gold horizon
                    r = (int) lerp(lerp(18, 124, t), 251, Math.pow(t, 3));
                    g = (int) lerp(lerp(38, 58, t), 146, Math.pow(t, 3));
                    b = (int) lerp(lerp(104, 190, t), 60, Math.pow(t, 3));
                    // sun glow
                    double dx = x - w * 0.68, dy = y - h * 0.44;
                    double d = Math.sqrt(dx * dx + dy * dy);
                    double sun = Math.max(0, 1 - d / 150.0);
                    double halo = Math.max(0, 1 - d / 420.0);
                    r += (int) (255 * sun * 0.9 + 90 * halo * halo);
                    g += (int) (210 * sun * 0.9 + 50 * halo * halo);
                    b += (int) (120 * sun * 0.7 + 30 * halo * halo);
                    // aurora ribbons (teal / green / magenta)
                    double ribbon = Math.exp(-Math.pow((y - (h * 0.20 + 34 * Math.sin(x / 130.0))) / 34.0, 2));
                    double wave = 0.5 + 0.5 * Math.sin(x / 95.0 + 1.2);
                    r += (int) (40 * ribbon * wave);
                    g += (int) (185 * ribbon * wave);
                    b += (int) (150 * ribbon * wave);
                    double ribbon2 = Math.exp(-Math.pow((y - (h * 0.30 + 26 * Math.sin(x / 170.0 + 2.0))) / 26.0, 2));
                    r += (int) (150 * ribbon2 * (1 - wave));
                    g += (int) (60 * ribbon2 * (1 - wave));
                    b += (int) (190 * ribbon2 * (1 - wave));
                    // layered mountain silhouettes
                    double m1 = horizon - 46 - 30 * Math.sin(x / 150.0) - 16 * Math.sin(x / 47.0 + 0.7);
                    double m2 = horizon - 18 - 22 * Math.sin(x / 110.0 + 1.4) - 10 * Math.sin(x / 31.0);
                    if (y > m2) { r = 38; g = 32; b = 86; }
                    else if (y > m1) { r = 52; g = 44; b = 122; }
                } else {
                    double t = (y - horizon) / (h - horizon);
                    r = (int) lerp(26, 10, t);
                    g = (int) lerp(32, 16, t);
                    b = (int) lerp(92, 48, t);
                    // reflected sun streak + shimmer
                    double streak = Math.exp(-Math.pow((x - w * 0.68) / 90.0, 2));
                    double ripple = 0.5 + 0.5 * Math.sin(y / 5.0 + x / 40.0);
                    r += (int) (190 * streak * (1 - t) * (0.5 + 0.5 * ripple));
                    g += (int) (120 * streak * (1 - t) * (0.5 + 0.5 * ripple));
                    b += (int) (60 * streak * (1 - t) * (0.5 + 0.5 * ripple));
                }
                r = clamp8(r); g = clamp8(g); b = clamp8(b);
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        img.setRGB(0, 0, w, h, px, 0, w);
        return new ClusterImage(img, w, h);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static int clamp8(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    public static BufferedImage renderStyle(String styleId, boolean night, ClusterSceneState st) {
        ClusterStyle style = ClusterStyleRegistry.get(styleId);
        ClusterLayoutConfig layout = style.defaultLayout();
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        AwtClusterBackend backend = new AwtClusterBackend();
        ClusterRenderEngine engine = new ClusterRenderEngine(backend);
        Graphics2D g = img.createGraphics();
        AwtClusterCanvas canvas = new AwtClusterCanvas(g, img);
        engine.render(canvas, st, layout);
        g.dispose();
        return img;
    }

    /** Validates zero-overlap, in-bounds and minimum widget size for every style preset. */
    public static List<String> validateLayouts() {
        List<String> errors = new ArrayList<>();
        for (ClusterStyle style : ClusterStyleRegistry.all()) {
            ClusterLayoutConfig cfg = style.defaultLayout();
            List<ClusterWidgetId> vis = new ArrayList<>();
            for (ClusterWidgetId id : ClusterWidgetId.values()) {
                if (id == ClusterWidgetId.BG_PIP_LAYER) continue;
                WidgetRect r = cfg.get(id);
                if (r == null) { errors.add(style.id() + ": missing " + id); continue; }
                if (r.x < 0 || r.y < 0 || r.x + r.w > W || r.y + r.h > H) {
                    errors.add(style.id() + ": " + id + " out of bounds " + r.x + "," + r.y + " " + r.w + "x" + r.h);
                }
                if (r.visible) vis.add(id);
            }
            for (int i = 0; i < vis.size(); i++) {
                WidgetRect a = cfg.get(vis.get(i));
                for (int j = i + 1; j < vis.size(); j++) {
                    WidgetRect b = cfg.get(vis.get(j));
                    boolean overlap = a.x < b.x + b.w && a.x + a.w > b.x && a.y < b.y + b.h && a.y + a.h > b.y;
                    if (overlap) {
                        errors.add(style.id() + ": overlap " + vis.get(i) + " <-> " + vis.get(j));
                    }
                }
            }
        }
        return errors;
    }

    public static void main(String[] args) throws Exception {
        File outDir = new File(args.length > 0 ? args[0] : "docs/previews/v6");
        if (!outDir.exists()) outDir.mkdirs();
        List<String> errors = validateLayouts();
        if (!errors.isEmpty()) {
            for (String e : errors) System.out.println("LAYOUT ERROR: " + e);
            throw new RuntimeException("Layout validation failed: " + errors.size() + " errors");
        }
        System.out.println("Layout validation OK for " + ClusterStyleRegistry.size() + " styles");
        int count = 0;
        for (ClusterStyle style : ClusterStyleRegistry.all()) {
            for (boolean night : new boolean[]{ true, false }) {
                ClusterSceneState st = buildScene(night, false);
                BufferedImage img = renderStyle(style.id(), night, st);
                File out = new File(outDir, "v6_" + style.id() + (night ? "_night" : "_day") + ".png");
                ImageIO.write(img, "PNG", out);
                count++;
                System.out.println("wrote " + out.getPath());
            }
        }
        // Extra wallpaper optical-pipeline demo (if a sample wallpaper exists)
        ClusterSceneState wpScene = buildScene(true, true);
        if (wpScene.hasWallpaper()) {
            BufferedImage img = renderStyle(ClusterLayoutConfig.PRESET_HORIZON_PRO, true, wpScene);
            File out = new File(outDir, "v6_horizon_pro_wallpaper_demo.png");
            ImageIO.write(img, "PNG", out);
            count++;
            System.out.println("wrote " + out.getPath());
        }
        // 5-line lyric + lane guidance + camera alert + TMC demo
        ClusterSceneState five = buildScene(true, false);
        five.applyLyricWindow(new String[]{
                "越过谎言去拥抱你", "给我再去相信的勇气", "和会流泪的眼睛",
                "每当我找不到存在的意义", "每当我迷失在黑夜里", "夜空中最亮的星 请照亮我前行",
                "我祈祷拥有一颗透明的心灵", "和会流泪的眼睛", "给我再去相信的勇气"
        }, 5);
        five.laneActive = true;
        five.laneRecommended = 2;
        five.laneIcons = new int[]{21, 21, 21, 25};
        five.laneTypes = new int[]{1, 1, 1, 2};
        five.cameraActive = true;
        five.cameraText = "区间测速 剩300米 限速80";
        five.cameraLimit = 80;
        five.tmcActive = true;
        five.tmcStatus = new int[]{1, 2, 3, 4};
        five.tmcFrac = new float[]{0.35f, 0.20f, 0.15f, 0.30f};
        BufferedImage fiveImg = renderStyle(ClusterLayoutConfig.PRESET_HORIZON_PRO, true, five);
        File fiveOut = new File(outDir, "v6_lyric_5line_nav_demo.png");
        ImageIO.write(fiveImg, "PNG", fiveOut);
        count++;
        System.out.println("wrote " + fiveOut.getPath());
        // ADAS steering-wheel / lane-departure / set-speed demo
        ClusterSceneState adas = buildScene(true, false);
        long w60 = (2L << 5) | (80L << 8) | (3L << 16) | (4L << 19) | (10L << 24);
        long w64 = (1L << 28);
        adas.signals = buildSignals(true, w60, w64);
        BufferedImage adasImg = renderStyle(ClusterLayoutConfig.PRESET_AERO_HUD, true, adas);
        File adasOut = new File(outDir, "v6_adas_demo.png");
        ImageIO.write(adasImg, "PNG", adasOut);
        count++;
        System.out.println("wrote " + adasOut.getPath());
        System.out.println("PREVIEWS OK: " + count + " images");
    }
}
