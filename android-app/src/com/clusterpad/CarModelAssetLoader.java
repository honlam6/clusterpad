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
    private Bitmap carBase, doorFl, doorFr, doorRl, doorRr, doorTail, doorTailC;
    private Bitmap lowBeam, highBeam, brake, brakeL, brakeR, reverseLight, rearFog, posLight, turnL, turnR;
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

        // 2. Custom car model layers — primary files/nomcar/, legacy files/custom_car/,
        //    bundled fallback assets/nomcar_default/ (yellow Yep Plus out-of-the-box!).
        File carDir = new File(ctx.getFilesDir(), "nomcar");
        File legacyCarDir = new File(ctx.getFilesDir(), "custom_car");
        carBase      = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCar.png", carBase);
        doorFl       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorLeftFO.png", doorFl);
        doorFr       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorRightFO.png", doorFr);
        doorRl       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorLeftRO.png", doorRl);
        doorRr       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorRightRO.png", doorRr);
        doorTail     = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorTailO.png", doorTail);
        doorTailC    = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarDoorTailC.png", doorTailC);
        lowBeam      = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarLowBeam.png", lowBeam);
        highBeam     = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarHighBeam.png", highBeam);
        brake        = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarBrakeH.png", brake);
        brakeL       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarBrakeL.png", brakeL);
        brakeR       = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarBrakeR.png", brakeR);
        reverseLight = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarReversingLight.png", reverseLight);
        rearFog      = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarRearFog.png", rearFog);
        posLight     = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarPosition_DoorClose.png", posLight);
        turnL        = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarTurnLeft.png", turnL);
        turnR        = decodeCarLayer(ctx, carDir, legacyCarDir, "NomCarTurnRight_FCRC.png", turnR);

        applyTo(st);
    }

    public synchronized void invalidate() {
        lastLoadedRev = -1L;
        lastNightMode = -1;
    }

    private static Bitmap decodeCarLayer(Context ctx, File primaryDir, File legacyDir, String fileName, Bitmap prev) {
        File primary = new File(primaryDir, fileName);
        if (primary.exists() && primary.length() > 0) return decodeIfExists(primary, prev);
        File legacy = new File(legacyDir, fileName);
        if (legacy.exists() && legacy.length() > 0) return decodeIfExists(legacy, prev);
        return decodeAsset(ctx, "nomcar_default/" + fileName, prev);
    }

    private static Bitmap decodeAsset(Context ctx, String assetPath, Bitmap prev) {
        if (ctx == null) return prev;
        java.io.InputStream is = null;
        try {
            is = ctx.getAssets().open(assetPath);
            Bitmap bm = BitmapFactory.decodeStream(is);
            if (bm != null) return bm;
        } catch (Throwable ignored) {
        } finally {
            if (is != null) {
                try { is.close(); } catch (Throwable ignored) {}
            }
        }
        return prev;
    }

    private void applyTo(ClusterSceneState st) {
        st.wallpaperBitmap = wallpaper;
        st.carBaseBitmap = carBase;
        st.carDoorFlBitmap = doorFl;
        st.carDoorFrBitmap = doorFr;
        st.carDoorRlBitmap = doorRl;
        st.carDoorRrBitmap = doorRr;
        st.carDoorTailBitmap = doorTail;
        st.carDoorTailClosedBitmap = doorTailC;
        st.carLowBeamBitmap = lowBeam;
        st.carHighBeamBitmap = highBeam;
        st.carBrakeBitmap = brake;
        st.carBrakeLeftBitmap = brakeL;
        st.carBrakeRightBitmap = brakeR;
        st.carReverseBitmap = reverseLight;
        st.carRearFogBitmap = rearFog;
        st.carPosLightBitmap = posLight;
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
