package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;

/**
 * Loads the custom 30-layer car model (CarModelImporter / bundled nomcar_default) and the
 * custom wallpaper into ClusterSceneState for instant live rendering.
 *
 * Wallpaper rules (v6.0):
 *  - NEVER falls back across day/night slots, and NEVER reads legacy custom_wallpapers/Bg_*.png;
 *  - when the day/night slot has no file (or sync is off and slot missing) wallpaper becomes null
 *    so the style's native backdrop is shown cleanly;
 *  - "share one wallpaper day/night" (wp_sync_day_night) reads common.png (written by WallpaperManager);
 *  - dropping the old bitmap reference lets GC reclaim it after the next frame (no recycle race).
 */
public final class CarModelAssetLoader {
    private ClusterImage carBase, doorFl, doorFr, doorRl, doorRr, doorTail, doorTailC;
    private ClusterImage lowBeam, highBeam, brake, brakeL, brakeR, reverseLight, rearFog, posLight, turnL, turnR;
    private ClusterImage wallpaper;
    private long lastLoadedRev = -1L;
    private int lastNightMode = -1; // -1=unset, 0=day, 1=night
    private String lastWpSig = "";

    public synchronized void reloadIfNeeded(Context ctx, ClusterSceneState st) {
        if (ctx == null || st == null) return;
        long rev = AssetOptions.currentRev(ctx);
        int nightMode = st.effectiveNight() ? 1 : 0;
        String wpSig = wallpaperSignature(ctx, nightMode == 1);
        if (rev == lastLoadedRev && nightMode == lastNightMode && wpSig.equals(lastWpSig)) {
            applyTo(st, ctx);
            return;
        }
        boolean reloadCars = rev != lastLoadedRev;
        lastLoadedRev = rev;
        lastNightMode = nightMode;
        lastWpSig = wpSig;

        // 1. Custom wallpaper — strict slot resolution, never cross-slot / legacy fallback
        File wpDir = WallpaperManager.wpDir(ctx);
        File wpFile = WallpaperManager.resolveWallpaperFile(wpDir, nightMode == 1, WallpaperManager.syncDayNight(ctx));
        wallpaper = decodeIfExists(wpFile);

        if (reloadCars) {
            // 2. Custom car model layers — files/nomcar, legacy files/custom_car, bundled nomcar_default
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
        }
        applyTo(st, ctx);
    }

    public synchronized void invalidate() {
        lastLoadedRev = -1L;
        lastNightMode = -1;
        lastWpSig = "";
    }

    private static String wallpaperSignature(Context ctx, boolean night) {
        boolean sync = WallpaperManager.syncDayNight(ctx);
        File f = WallpaperManager.resolveWallpaperFile(WallpaperManager.wpDir(ctx), night, sync);
        if (f == null) return (sync ? "S1" : "S0") + ":none";
        return (sync ? "S1" : "S0") + ":" + f.getName() + ":" + f.length() + ":" + f.lastModified();
    }

    private static ClusterImage decodeCarLayer(Context ctx, File primaryDir, File legacyDir, String fileName, ClusterImage prev) {
        File primary = new File(primaryDir, fileName);
        if (primary.exists() && primary.length() > 0) {
            ClusterImage img = decodeIfExists(primary);
            if (img != null) return img;
        }
        File legacy = new File(legacyDir, fileName);
        if (legacy.exists() && legacy.length() > 0) {
            ClusterImage img = decodeIfExists(legacy);
            if (img != null) return img;
        }
        ClusterImage asset = decodeAsset(ctx, "nomcar_default/" + fileName);
        return asset != null ? asset : prev;
    }

    private static ClusterImage decodeAsset(Context ctx, String assetPath) {
        if (ctx == null) return null;
        java.io.InputStream is = null;
        try {
            is = ctx.getAssets().open(assetPath);
            Bitmap bm = BitmapFactory.decodeStream(is);
            if (bm != null) return new ClusterImage(bm, bm.getWidth(), bm.getHeight());
        } catch (Throwable ignored) {
        } finally {
            if (is != null) {
                try { is.close(); } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private void applyTo(ClusterSceneState st, Context ctx) {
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
        WallpaperManager.applyToScene(ctx, st);
    }

    /** Returns null when the file is missing/empty/unreadable (never falls back to another slot). */
    private static ClusterImage decodeIfExists(File f) {
        if (f == null || !f.isFile() || f.length() == 0) return null;
        try {
            Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bm != null) return new ClusterImage(bm, bm.getWidth(), bm.getHeight());
        } catch (Throwable ignored) {}
        return null;
    }
}
