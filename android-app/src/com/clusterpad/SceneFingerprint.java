package com.clusterpad;

/**
 * 64-bit scene fingerprint used to skip Canvas re-rendering and JPEG re-encoding when nothing
 * visually changed (parked / cruising). Pure Java, host-testable.
 */
public final class SceneFingerprint {
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private SceneFingerprint() {}

    public static long compute(ClusterSceneState st, ClusterLayoutConfig layout, int pipVersion) {
        if (st == null) return 0L;
        VehicleSignals s = st.signals != null ? st.signals : VehicleSignals.empty();
        long h = FNV_OFFSET;
        h = mix(h, s.speedKmh);
        h = mix(h, s.motorRpm / 20);
        h = mix(h, s.gear);
        h = mix(h, s.driveMode);
        h = mix(h, Math.round(s.powerKw * 10f));
        h = mix(h, s.powerValid ? 1 : 0);
        h = mix(h, s.voltageV);
        h = mix(h, s.currentA);
        h = mix(h, s.socPct);
        h = mix(h, s.rangeKm);
        h = mix(h, s.odoKm);
        h = mix(h, s.charging ? 1 : 0);
        h = mix(h, s.chargeRemainMin);
        h = mix(h, s.clockValid ? (s.clockHour * 60 + s.clockMin) : -1);
        h = mix(h, s.doorMask);
        h = mix(h, s.lightMask);
        h = mix(h, s.lampMask);
        DriverAssistState da = s.assist != null ? s.assist : DriverAssistState.EMPTY;
        h = mix(h, da.word60);
        h = mix(h, da.word64);
        if (da.workingIndicator == 1) h = mix(h, (st.animMs / 500L) & 1L);
        for (int i = 0; i < s.tpms.length; i++) {
            VehicleSignals.TpmsWheel w = s.tpms[i];
            if (w == null) continue;
            h = mix(h, w.status);
            h = mix(h, w.pressureKpa);
            h = mix(h, w.tempC);
        }
        h = mix(h, st.navActive ? 1 : 0);
        h = mix(h, st.navTurnCode);
        h = mixS(h, st.navTurnDist);
        h = mixS(h, st.navNextRoad);
        h = mixS(h, st.navRemain);
        h = mixS(h, st.navEta);
        h = mix(h, st.navSpeedLimit);
        h = mix(h, st.trafficLightActive ? 1 : 0);
        h = mix(h, st.trafficLightColor);
        h = mix(h, st.trafficLightSec);
        h = mixS(h, st.songTitle);
        h = mixS(h, st.songArtist);
        h = mixS(h, st.lyricPrev4);
        h = mixS(h, st.lyricPrev3);
        h = mixS(h, st.lyricPrev2);
        h = mixS(h, st.lyricPrev);
        h = mixS(h, st.lyricCurr);
        h = mixS(h, st.lyricNext);
        h = mixS(h, st.lyricNext2);
        h = mixS(h, st.lyricNext3);
        h = mixS(h, st.lyricNext4);
        h = mix(h, st.lyricLineCount);
        h = mix(h, st.lyricProgressPermille / 10);
        h = mix(h, st.laneActive ? 1 : 0);
        h = mix(h, st.laneRecommended);
        if (st.laneIcons != null) {
            for (int i = 0; i < st.laneIcons.length; i++) {
                h = mix(h, st.laneIcons[i]);
                h = mix(h, i < st.laneTypes.length ? st.laneTypes[i] : 0);
            }
        }
        h = mix(h, st.cameraActive ? 1 : 0);
        h = mixS(h, st.cameraText);
        h = mix(h, st.cameraLimit);
        h = mix(h, st.tmcActive ? 1 : 0);
        if (st.tmcStatus != null) {
            for (int i = 0; i < st.tmcStatus.length; i++) {
                h = mix(h, st.tmcStatus[i]);
                h = mix(h, Math.round((i < st.tmcFrac.length ? st.tmcFrac[i] : 0f) * 100f));
            }
        }
        h = mix(h, st.lyricScale);
        h = mix(h, st.showAlbum ? 1 : 0);
        h = mix(h, st.albumArt != null ? System.identityHashCode(st.albumArt.impl) : 0);
        h = mix(h, st.infoCardPage);
        h = mix(h, st.subpageFlashPage);
        h = mix(h, st.subpageFlashUntilMs > 0 ? 1 : 0);
        h = mix(h, st.effectiveNight() ? 1 : 0);
        h = mixS(h, st.outsideTempText);
        h = mix(h, st.clusterConnected ? 1 : 0);
        h = mix(h, st.liveFps);
        h = mix(h, st.showDate ? 1 : 0);
        h = mix(h, Math.round(st.trip.tripKm * 10f));
        h = mix(h, Math.round(st.trip.avgKwhPer100Km * 10f));
        h = mix(h, Math.round(st.trip.netKwh * 100f));
        h = mix(h, Math.round(st.trip.regenKwh * 100f));
        h = mix(h, Math.round(st.trip.peakPowerKw * 10f));
        h = mix(h, st.wallpaperBitmap != null ? System.identityHashCode(st.wallpaperBitmap.impl) : 0);
        h = mix(h, Math.round(st.wpDimNight));
        h = mix(h, Math.round(st.wpDimDay));
        h = mix(h, Math.round(st.wpBlurRadius));
        h = mix(h, Math.round(st.wpCardOpacity));
        h = mix(h, st.carBaseBitmap != null ? System.identityHashCode(st.carBaseBitmap.impl) : 0);
        h = mix(h, st.pipMapBitmap != null ? System.identityHashCode(st.pipMapBitmap.impl) : 0);
        h = mix(h, pipVersion);
        h = mix(h, st.pipMode);
        h = mix(h, st.pipX);
        h = mix(h, st.pipY);
        h = mix(h, st.pipW);
        h = mix(h, st.pipH);
        h = mix(h, Math.round(st.pipOpacity * 100f));
        h = mix(h, st.pipHasCustomRegion ? 1 : 0);
        h = mix(h, st.editMode ? 1 : 0);
        h = mix(h, st.selectedWidget != null ? st.selectedWidget.ordinal() + 1 : 0);
        h = mix(h, layout != null ? System.identityHashCode(layout) : 0);
        return h;
    }

    private static long mix(long h, long v) {
        h ^= v;
        return h * FNV_PRIME;
    }

    private static long mixS(long h, String s) {
        if (s == null) return mix(h, 0);
        for (int i = 0; i < s.length(); i++) {
            h = mix(h, s.charAt(i));
        }
        return mix(h, 0xFFFFL);
    }
}
