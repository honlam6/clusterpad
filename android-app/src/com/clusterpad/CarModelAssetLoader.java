package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;

/**
 * Loads ClusterPad's custom car model (from CarModelImporter) or OEM NomCar layers
 * and custom wallpapers into ClusterSceneState for instant live rendering (zero reflashing!).
 */
public final class CarModelAssetLoader {
    private Bitmap carBase, doorFl, doorFr, doorRl, doorRr, doorTail;
    private Bitmap lowBeam, highBeam, brake, turnL, turnR;
    private Bitmap wallpaper;
    private long lastLoadedRev = -1L;
    private int lastNightMode = -1; // -1=unset, 0=day, 1=night

    public synchronized void reloadIfNeeded(Context ctx, ClusterSceneState st) {
        if (ctx == null || st == null) return;
        long rev = AssetOptions.currentRev(ctx);
        int nightMode = st.effectiveNight() ? 1 : 0;
        if (rev == lastLoadedRev && nightMode == lastNightMode) {
            applyTo(st);
            return;
        }
        lastLoadedRev = rev;
        lastNightMode = nightMode;

        // 1. Custom wallpaper (night or day slot) — primary path files/wallpapers/{night,day}.png
        File wpDir = new File(ctx.getFilesDir(), "wallpapers");
        File wpFile = new File(wpDir, nightMode == 1 ? "night.png" : "day.png");
        if (!wpFile.exists()) wpFile = new File(wpDir, "night.png");
        if (!wpFile.exists()) {
            File legacyDir = new File(ctx.getFilesDir(), "custom_wallpapers");
            wpFile = new File(legacyDir, nightMode == 1 ? "Bg_1.png" : "Bg_2.png");
            if (!wpFile.exists()) wpFile = new File(legacyDir, "Bg_1.png");
        }
        wallpaper = decodeIfExists(wpFile, wallpaper);

        // 2. Custom car model layers — primary path files/nomcar/NomCar.png
        File carDir = new File(ctx.getFilesDir(), "nomcar");
        File legacyCarDir = new File(ctx.getFilesDir(), "custom_car");
        carBase  = decodeFirstExists(new File(carDir, "NomCar.png"), new File(legacyCarDir, "NomCar.png"), carBase);
        doorFl   = decodeFirstExists(new File(carDir, "NomCarDoorLeftFO.png"), new File(legacyCarDir, "NomCarDoorLeftFO.png"), doorFl);
        doorFr   = decodeFirstExists(new File(carDir, "NomCarDoorRightFO.png"), new File(legacyCarDir, "NomCarDoorRightFO.png"), doorFr);
        doorRl   = decodeFirstExists(new File(carDir, "NomCarDoorLeftRO.png"), new File(legacyCarDir, "NomCarDoorLeftRO.png"), doorRl);
        doorRr   = decodeFirstExists(new File(carDir, "NomCarDoorRightRO.png"), new File(legacyCarDir, "NomCarDoorRightRO.png"), doorRr);
        doorTail = decodeFirstExists(new File(carDir, "NomCarDoorTailO.png"), new File(legacyCarDir, "NomCarDoorTailO.png"), doorTail);
        lowBeam  = decodeFirstExists(new File(carDir, "NomCarLowBeam.png"), new File(legacyCarDir, "NomCarLowBeam.png"), lowBeam);
        highBeam = decodeFirstExists(new File(carDir, "NomCarHighBeam.png"), new File(legacyCarDir, "NomCarHighBeam.png"), highBeam);
        brake    = decodeFirstExists(new File(carDir, "NomCarBrakeH.png"), new File(legacyCarDir, "NomCarBrakeH.png"), brake);
        turnL    = decodeFirstExists(new File(carDir, "NomCarTurnLeft.png"), new File(legacyCarDir, "NomCarTurnLeft.png"), turnL);
        turnR    = decodeFirstExists(new File(carDir, "NomCarTurnRight_FCRC.png"), new File(legacyCarDir, "NomCarTurnRight_FCRC.png"), turnR);

        applyTo(st);
    }

    public synchronized void invalidate() {
        lastLoadedRev = -1L;
        lastNightMode = -1;
    }

    private static Bitmap decodeFirstExists(File primary, File fallback, Bitmap prev) {
        if (primary != null && primary.exists() && primary.length() > 0) return decodeIfExists(primary, prev);
        return decodeIfExists(fallback, prev);
    }

    private void applyTo(ClusterSceneState st) {
        st.wallpaperBitmap = wallpaper;
        st.carBaseBitmap = carBase;
        st.carDoorFlBitmap = doorFl;
        st.carDoorFrBitmap = doorFr;
        st.carDoorRlBitmap = doorRl;
        st.carDoorRrBitmap = doorRr;
        st.carDoorTailBitmap = doorTail;
        st.carLowBeamBitmap = lowBeam;
        st.carHighBeamBitmap = highBeam;
        st.carBrakeBitmap = brake;
        st.carTurnLeftBitmap = turnL;
        st.carTurnRightBitmap = turnR;
    }

    private static Bitmap decodeIfExists(File f, Bitmap prev) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        try {
            Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bm != null) return bm;
        } catch (Throwable ignored) {}
        return prev;
    }
}
