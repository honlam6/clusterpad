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
}
