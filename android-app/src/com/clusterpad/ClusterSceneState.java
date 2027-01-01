package com.clusterpad;

/**
 * Aggregated live state consumed by ClusterRenderEngine on every frame.
 * Pure-Java (no Android imports) so the exact same render engine runs on-device and in the
 * JVM preview renderer. Images are wrapped as ClusterImage handles.
 */
public final class ClusterSceneState {
    public VehicleSignals signals = VehicleSignals.empty();
    public TripComputer.Snapshot trip = new TripComputer.Snapshot(0, 0, 0, 0, 0, 0, 0, 0, 0);

    // Navigation state (from AmapJsonAidlBridge / PsmapAidlBridge / NavController)
    public boolean navActive = false;
    public int navTurnCode = 0;       // 0=straight,1=left,2=right,3=slightL,4=slightR,5=uturn,6=roundabout,7=arrive
    public String navTurnDist = "";   // e.g. "200米"
    public String navNextRoad = "";   // e.g. "里大线"
    public String navRemain = "";     // e.g. "剩 3.2km · 6分"
    public String navEta = "";        // e.g. "14:34 到"
    public int navSpeedLimit = 0;     // km/h, 0 = none

    // Lane guidance (from psmap NavigationInfo/Widget callbacks or Amap 30424)
    public boolean laneActive = false;
    public int laneRecommended = -1;   // index of advised lane, -1 = none
    public int[] laneIcons = new int[0]; // per-lane icon code (0..25, 255 = invalid)
    public int[] laneTypes = new int[0]; // 0 normal, 1 straight, 2 left, 3 right, 4 merge

    // Camera / interval-speed alert (Amap 80105 / 30407 cameraInfo)
    public boolean cameraActive = false;
    public String cameraText = "";
    public int cameraLimit = 0;

    // Segmented traffic (TMC 30435/30436 or psmap traffic callback)
    public boolean tmcActive = false;
    public int[] tmcStatus = new int[0];
    public float[] tmcFrac = new float[0];

    // Traffic light countdown (from Amap 80189)
    public boolean trafficLightActive = false;
    public int trafficLightColor = 0; // 1=red, 2=green, 3=yellow
    public int trafficLightSec = 0;

    // Media & lyrics (from NavNotificationService / LyricProviders)
    public String songTitle = "";
    public String songArtist = "";
    public String lyricPrev = "";
    public String lyricCurr = "";
    public String lyricNext = "";
    public String lyricPrev2 = "", lyricNext2 = "";
    public String lyricPrev3 = "", lyricNext3 = "";
    public String lyricPrev4 = "", lyricNext4 = "";
    public int lyricLineCount = 3;        // 1, 3, 5, 7 or 9 lines
    public int lyricProgressPermille = 0; // 0..1000
    public String lyricTimeElapsed = "";
    public String lyricTimeTotal = "";
    public ClusterImage albumArt = null;
    public int lyricScale = 100;          // percent (70..150) — v5_lyric_scale
    public boolean showAlbum = true;      // v5_show_album

    // Subpage card index (0=Trip, 1=TPMS+temp, 2=Electrical, 3=Nav/Music detail)
    public int infoCardPage = 0;
    public int subpageFlashPage = -1;     // page index to highlight for 1.5s after steering-wheel press
    public long subpageFlashUntilMs = 0L;

    // Theme & environment
    public boolean forceTheme = false;
    public boolean forcedNight = true;
    public String outsideTempText = "";   // only shown when a real value exists (never fake 24°C)
    public boolean clusterConnected = false;
    public int liveFps = 0;
    public boolean showDate = false;

    // Wallpaper optical compositing parameters (WallpaperManager)
    public float wpDimNight = 45f;        // 0..80
    public float wpDimDay = 25f;          // 0..80
    public float wpBlurRadius = 4f;       // 0..16 px
    public float wpCardOpacity = 78f;     // 40..95 %

    // Optional visual assets (ClusterPad custom wallpaper, car model, PiP map)
    public ClusterImage wallpaperBitmap = null;
    public ClusterImage pipMapBitmap = null;
    // PiP mode: 0 = adaptive window (fits captured aspect in style safe zone), 1 = free rect, 2 = fullscreen
    public int pipMode = 0;
    public int pipX = 0, pipY = 0, pipW = 0, pipH = 0;
    public float pipOpacity = 1f;
    public boolean pipHasCustomRegion = false;
    public boolean pipCoverScale = false;
    public ClusterImage carBaseBitmap = null;
    public ClusterImage carDoorFlBitmap = null;
    public ClusterImage carDoorFrBitmap = null;
    public ClusterImage carDoorRlBitmap = null;
    public ClusterImage carDoorRrBitmap = null;
    public ClusterImage carDoorTailBitmap = null;
    public ClusterImage carDoorTailClosedBitmap = null;
    public ClusterImage carLowBeamBitmap = null;
    public ClusterImage carHighBeamBitmap = null;
    public ClusterImage carBrakeBitmap = null;
    public ClusterImage carBrakeLeftBitmap = null;
    public ClusterImage carBrakeRightBitmap = null;
    public ClusterImage carReverseBitmap = null;
    public ClusterImage carRearFogBitmap = null;
    public ClusterImage carPosLightBitmap = null;
    public ClusterImage carTurnLeftBitmap = null;
    public ClusterImage carTurnRightBitmap = null;

    // Interactive edit mode state (head-unit WYSIWYG editor)
    public boolean editMode = false;
    public ClusterWidgetId selectedWidget = null;

    // Monotonic animation clock (vinyl rotation, blinking, progress pulses)
    public long animMs = 0L;

    public boolean effectiveNight() {
        return forceTheme ? forcedNight : (signals == null || signals.isNight);
    }

    public boolean hasWallpaper() {
        return wallpaperBitmap != null && wallpaperBitmap.valid();
    }

    public boolean hasPip() {
        return pipMapBitmap != null && pipMapBitmap.valid();
    }

    /** Clamp a user-selected lyric line count to the supported odd values. */
    public static int normalizeLyricLines(int n) {
        if (n >= 9) return 9;
        if (n >= 7) return 7;
        if (n >= 5) return 5;
        if (n >= 2) return 3;
        return 1;
    }

    /**
     * Apply a 9-entry lyric window (indices 0..8 = offsets -4..+4 around the current line)
     * plus the configured line count. Pure Java so host tests can verify the mapping.
     */
    public void applyLyricWindow(String[] win, int lineCount) {
        this.lyricLineCount = normalizeLyricLines(lineCount);
        if (win == null) {
            lyricPrev4 = lyricPrev3 = lyricPrev2 = lyricPrev = "";
            lyricCurr = lyricNext = lyricNext2 = lyricNext3 = lyricNext4 = "";
            return;
        }
        lyricPrev4 = at(win, 0);
        lyricPrev3 = at(win, 1);
        lyricPrev2 = at(win, 2);
        lyricPrev = at(win, 3);
        lyricCurr = at(win, 4);
        lyricNext = at(win, 5);
        lyricNext2 = at(win, 6);
        lyricNext3 = at(win, 7);
        lyricNext4 = at(win, 8);
    }

    private static String at(String[] a, int i) {
        if (a == null || i < 0 || i >= a.length) return "";
        return a[i] != null ? a[i] : "";
    }

    /** Line text at a signed offset relative to the current line (-4..+4). */
    public String lyricAtOffset(int offset) {
        switch (offset) {
            case -4: return lyricPrev4;
            case -3: return lyricPrev3;
            case -2: return lyricPrev2;
            case -1: return lyricPrev;
            case 0: return lyricCurr;
            case 1: return lyricNext;
            case 2: return lyricNext2;
            case 3: return lyricNext3;
            case 4: return lyricNext4;
            default: return "";
        }
    }
}
