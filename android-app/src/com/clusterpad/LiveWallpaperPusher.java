package com.clusterpad;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * Live uploaded wallpaper hot-pusher over TCP 10004 subtype 26 (cluster firmware v3.9+).
 *
 * Pushes the user's actual uploaded day/night wallpaper as a chunked Baseline JPEG into cluster RAM
 * ("WPLV" on DrivingBg) so changes appear within ~1 second WITHOUT reflashing the 15 MB firmware.
 *
 * Important caveat: RAM only! Cleared on power cycle (auto-re-pushed on reconnect); users should
 * still rebuild & flash permanently in Tab ③ once happy with their wallpaper.
 */
public final class LiveWallpaperPusher {
    public static final int MAX_JPEG_BYTES = 128 * 1024;
    private static final int CHUNK_BYTES = 8 * 1024;
    private static final String PREF_SAFE_DIM = "wp_live_safe_dim"; // "1280x480" or "640x240"

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "clusterpad-wp-live");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger SEQ = new AtomicInteger(1);

    private static volatile int pendingSeq = 0;
    private static volatile int pendingW = 1280;
    private static volatile int pendingH = 480;
    private static volatile long pendingStartMs = 0;
    private static volatile Context lastCtx;
    private static volatile String lastStatus = "尚未热推（需固件 v3.9+；重启后需重连补推，建议最终刷写固定）";

    private LiveWallpaperPusher() {}

    public static String statusSummary() { return lastStatus; }

    public static String statusLabel(int code) {
        switch (code) {
            case 0: return "成功";
            case 1: return "CRC/参数错误";
            case 2: return "仪表堆内存不足(OOM)";
            case 3: return "仪表解码忙";
            case 4: return "JPEG解码失败";
            case 5: return "已恢复原厂/刷写底图";
            case 6: return "尺寸与已分配缓冲不一致";
            default: return "未知(" + code + ")";
        }
    }

    /** Push current theme's uploaded custom wallpaper (or restore OEM if none uploaded). */
    public static void pushCurrentThemeAsync(Context ctx, boolean userTriggered) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        lastCtx = app;
        EXEC.execute(() -> {
            ReverseChannel rev = ReverseChannel.get();
            if (!rev.isActive()) {
                if (userTriggered) {
                    lastStatus = "仪表未连接，无法热推；请先连接仪表（上传已保存，也可直接刷写固定）";
                    AppLog.log(app, "WP_LIVE", lastStatus);
                }
                return;
            }
            if (!rev.supportsLiveWallpaper()) {
                lastStatus = "当前仪表固件 " + rev.firmwareVersionLabel()
                        + " 暂不支持壁纸热推（需刷入一次 v" + AppConfig.BUNDLED_FW_VERSION + " 后即可免重刷秒换）";
                if (userTriggered) AppLog.log(app, "WP_LIVE", lastStatus);
                return;
            }
            if (UpgradeService.isRunning()) return;

            boolean night = ThemeState.isNight(app);
            File f = new File(new File(app.getFilesDir(), "wallpapers"), night ? "night.png" : "day.png");
            if (!f.isFile()) {
                clearAsync(app, night ? 1 : 2);
                return;
            }
            String prefDim = app.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_SAFE_DIM, "1280x480");
            boolean small = "640x240".equals(prefDim);
            sendFile(app, f, small ? 640 : 1280, small ? 240 : 480, night ? "夜间" : "白天");
        });
    }

    /** Silent reconnect restore: pushes only if the user actually has an uploaded custom wallpaper for the current theme. */
    public static void pushIfCustomExistsAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        lastCtx = app;
        EXEC.execute(() -> {
            ReverseChannel rev = ReverseChannel.get();
            if (!rev.isActive() || !rev.supportsLiveWallpaper() || UpgradeService.isRunning()) return;
            boolean night = ThemeState.isNight(app);
            File f = new File(new File(app.getFilesDir(), "wallpapers"), night ? "night.png" : "day.png");
            if (!f.isFile()) return;
            String prefDim = app.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .getString(PREF_SAFE_DIM, "1280x480");
            boolean small = "640x240".equals(prefDim);
            sendFile(app, f, small ? 640 : 1280, small ? 240 : 480, night ? "夜间" : "白天");
        });
    }

    public static void clearAsync(Context ctx, int theme) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        lastCtx = app;
        EXEC.execute(() -> {
            ReverseChannel rev = ReverseChannel.get();
            if (!rev.isActive() || !rev.supportsLiveWallpaper()) {
                lastStatus = "当前未连接 v3.9+ 仪表";
                return;
            }
            int seq = nextSeq();
            pendingSeq = seq;
            pendingStartMs = SystemClock.elapsedRealtime();
            boolean ok = rev.send(Protocol.liveWpClear(seq, theme));
            if (ok) {
                AppLog.log(app, "WP_LIVE", "已发送清除内存热推指令 seq=" + seq + " theme=" + (theme == 1 ? "Bg_1夜" : "Bg_2白"));
                lastStatus = "正在恢复仪表刷写底图…";
            }
        });
    }

    private static void sendFile(Context app, File pngFile, int w, int h, String slotLabel) {
        Bitmap src = null;
        Bitmap scaled = null;
        try {
            long t0 = SystemClock.elapsedRealtime();
            src = ImagePipeline.decodeCanonical(pngFile);
            if (src == null) {
                lastStatus = "读取" + slotLabel + "壁纸失败";
                AppLog.log(app, "WP_LIVE", lastStatus + ": " + pngFile.getAbsolutePath());
                return;
            }
            scaled = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(scaled);
            c.drawBitmap(src, new Rect(0, 0, src.getWidth(), src.getHeight()), new Rect(0, 0, w, h), null);
            byte[] jpeg = compressBoundedJpeg(scaled, MAX_JPEG_BYTES);
            if (jpeg == null || jpeg.length < 128) {
                lastStatus = "壁纸压缩失败或超出 128 KB 上限";
                AppLog.log(app, "WP_LIVE", lastStatus);
                return;
            }
            CRC32 crc = new CRC32();
            crc.update(jpeg);
            int crcVal = (int) crc.getValue();
            int seq = nextSeq();
            List<byte[]> frames = new ArrayList<>();
            frames.add(Protocol.liveWpBegin(seq, w, h, jpeg.length, crcVal));
            for (int off = 0; off < jpeg.length; off += CHUNK_BYTES) {
                int len = Math.min(CHUNK_BYTES, jpeg.length - off);
                frames.add(Protocol.liveWpChunk(off, jpeg, off, len));
            }
            frames.add(Protocol.liveWpCommit());

            pendingSeq = seq;
            pendingW = w;
            pendingH = h;
            pendingStartMs = SystemClock.elapsedRealtime();
            boolean queued = ReverseChannel.get().sendBatchIfActive(frames);
            long encMs = SystemClock.elapsedRealtime() - t0;
            if (queued) {
                lastStatus = "正在热推" + slotLabel + "壁纸 " + w + "×" + h + " (" + (jpeg.length / 1024) + " KB)…";
                AppLog.log(app, "WP_LIVE", "已发送" + slotLabel + "壁纸热推 seq=" + seq
                        + " " + w + "x" + h + " jpeg=" + jpeg.length + "B chunks=" + (frames.size() - 2)
                        + " enc=" + encMs + "ms");
            } else {
                lastStatus = "发送失败：仪表反向通道未就绪";
                AppLog.log(app, "WP_LIVE", lastStatus);
            }
        } catch (Throwable t) {
            lastStatus = "热推异常: " + t.getMessage();
            AppLog.log(app, "WP_LIVE", lastStatus);
        } finally {
            if (scaled != null && !scaled.isRecycled()) scaled.recycle();
            if (src != null && !src.isRecycled()) src.recycle();
        }
    }

    private static byte[] compressBoundedJpeg(Bitmap bmp, int maxBytes) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
        int[] qualities = {86, 76, 66, 56, 46, 36};
        for (int q : qualities) {
            bos.reset();
            bmp.compress(Bitmap.CompressFormat.JPEG, q, bos);
            if (bos.size() <= maxBytes) return bos.toByteArray();
        }
        return null;
    }

    private static int nextSeq() {
        int s = SEQ.incrementAndGet() & 0x7FFF;
        return s == 0 ? 1 : s;
    }

    public static void onClusterAck(int seq, int status) {
        Context app = lastCtx;
        long rtt = pendingStartMs > 0 ? (SystemClock.elapsedRealtime() - pendingStartMs) : -1;
        String detail = "ACK seq=" + seq + " status=" + status + "(" + statusLabel(status) + ") rtt=" + rtt + "ms"
                + " dim=" + pendingW + "x" + pendingH;
        if (app != null) AppLog.log(app, "WP_LIVE", detail);
        if (status == 0) {
            lastStatus = "已实时热推 " + pendingW + "×" + pendingH + " (" + rtt + "ms) · 仅内存生效，建议最终到「③ 刷写」固定";
        } else if (status == 5) {
            lastStatus = "已清除内存热推，恢复仪表刷写底图";
        } else if ((status == 2 || status == 6) && pendingW == 1280 && app != null) {
            // Auto-fallback to 640x240 safe RAM bitmap (~600 KB) and remember for this head unit!
            app.getSharedPreferences(ThemeState.PREFS, Context.MODE_PRIVATE)
                    .edit().putString(PREF_SAFE_DIM, "640x240").apply();
            lastStatus = "1280×480 内存不足/尺寸受限，自动切换 640×240 省内存重试…";
            AppLog.log(app, "WP_LIVE", lastStatus);
            pushCurrentThemeAsync(app, false);
        } else {
            lastStatus = "热推未成功：" + statusLabel(status) + "（可直接刷写固定）";
        }
    }
}
