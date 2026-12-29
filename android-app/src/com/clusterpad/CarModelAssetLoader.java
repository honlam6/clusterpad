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

    public synchronized void reloadIfNeeded(Context ctx, ClusterSceneState st) {
        if (ctx == null || st == null) return;
        long rev = AssetOptions.currentRev(ctx);
        if (rev == lastLoadedRev) {
            applyTo(st);
            return;
        }
        lastLoadedRev = rev;

        // 1. Custom wallpaper (night or day slot)
        File wpDir = new File(ctx.getFilesDir(), "custom_wallpapers");
        File wpFile = new File(wpDir, st.effectiveNight() ? "Bg_1.png" : "Bg_2.png");
        if (!wpFile.exists()) wpFile = new File(wpDir, "Bg_1.png");
        wallpaper = decodeIfExists(wpFile, wallpaper);

        // 2. Custom car model layers (from CarModelImporter)
        File carDir = new File(ctx.getFilesDir(), "custom_car");
        carBase  = decodeIfExists(new File(carDir, "NomCar.png"), carBase);
        doorFl   = decodeIfExists(new File(carDir, "NomCarDoorLeftFO.png"), doorFl);
        doorFr   = decodeIfExists(new File(carDir, "NomCarDoorRightFO.png"), doorFr);
        doorRl   = decodeIfExists(new File(carDir, "NomCarDoorLeftRO.png"), doorRl);
        doorRr   = decodeIfExists(new File(carDir, "NomCarDoorRightRO.png"), doorRr);
        doorTail = decodeIfExists(new File(carDir, "NomCarDoorTailO.png"), doorTail);
        lowBeam  = decodeIfExists(new File(carDir, "NomCarLowBeam.png"), lowBeam);
        highBeam = decodeIfExists(new File(carDir, "NomCarHighBeam.png"), highBeam);
        brake    = decodeIfExists(new File(carDir, "NomCarBrakeH.png"), brake);
        turnL    = decodeIfExists(new File(carDir, "NomCarTurnLeft.png"), turnL);
        turnR    = decodeIfExists(new File(carDir, "NomCarTurnRight_FCRC.png"), turnR);

        applyTo(st);
    }

    public synchronized void invalidate() {
        lastLoadedRev = -1L;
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
