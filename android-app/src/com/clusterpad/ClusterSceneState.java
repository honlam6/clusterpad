package com.clusterpad;

import android.graphics.Bitmap;

/**
 * Aggregated live state consumed by ClusterRenderEngine on every frame.
 * Combines E260S VehicleSignals, TripComputer, Amap/PSMap nav, traffic lights,
 * media/lyrics, custom car model/wallpaper, and optional PiP map frame.
 */
public final class ClusterSceneState {
    public VehicleSignals signals = VehicleSignals.empty();
    public TripComputer.Snapshot trip = new TripComputer.Snapshot(0, 0, 0, 0, 0, 0, 0, 0, 0);

    // Navigation state (from AmapJsonAidlBridge / PsmapAidlBridge / NavController)
    public boolean navActive = false;
    public int navTurnCode = 0;       // 0=straight, 1=left, 2=right, 3=slightL, 4=slightR, 5=uturn, 6=dest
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
    public Bitmap albumArt = null;

    // Subpage card index (0=Trip/Energy, 1=4-Wheel TPMS, 2=Electrical), cycled by steering wheel
    public int infoCardPage = 0;

    // Theme & environment
    public boolean forceTheme = false;
    public boolean forcedNight = true;
    public String outsideTempText = "24°C";
    public boolean clusterConnected = false;
    public int liveFps = 0;

    // Optional visual assets (ClusterPad custom wallpaper, car model, PiP map)
    public Bitmap wallpaperBitmap = null;
    public Bitmap pipMapBitmap = null;
    public boolean pipFullScreen = false;
    public boolean pipCoverScale = true;
    public Bitmap carBaseBitmap = null;
    public Bitmap carDoorFlBitmap = null;
    public Bitmap carDoorFrBitmap = null;
    public Bitmap carDoorRlBitmap = null;
    public Bitmap carDoorRrBitmap = null;
    public Bitmap carDoorTailBitmap = null;
    public Bitmap carDoorTailClosedBitmap = null;
    public Bitmap carLowBeamBitmap = null;
    public Bitmap carHighBeamBitmap = null;
    public Bitmap carBrakeBitmap = null;
    public Bitmap carBrakeLeftBitmap = null;
    public Bitmap carBrakeRightBitmap = null;
    public Bitmap carReverseBitmap = null;
    public Bitmap carRearFogBitmap = null;
    public Bitmap carPosLightBitmap = null;
    public Bitmap carTurnLeftBitmap = null;
    public Bitmap carTurnRightBitmap = null;

    // Interactive edit mode state (head-unit WYSIWYG editor)
    public boolean editMode = false;
    public ClusterWidgetId selectedWidget = null;

    public boolean effectiveNight() {
        return forceTheme ? forcedNight : (signals == null || signals.isNight);
    }
}
