package com.clusterpad;

import android.app.Activity;
import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Screen-mirror experiment: captures the head-unit display via MediaProjection,
 * converts each frame to RGB565 and pushes raw frames to the cluster's fullscreen
 * mirror surface over the reverse channel (subtype 21 start/stop, subtype 20 frames).
 * The cluster side does zero decoding — one persistent bitmap buffer + memcpy —
 * so the achievable fps is bounded only by the transport.
 */
public final class StreamingController {
    public interface Stats { void onStats(double fps, long sent, long dropped, String note); }

    private static final int WIDTH = 1280, HEIGHT = 480;
    private static final int PIXELS = WIDTH * HEIGHT;
    private static final int FRAME_BYTES = 5 + PIXELS * 2;

    private static volatile boolean running;
    private static MediaProjection projection;
    private static VirtualDisplay display;
    private static ImageReader reader;
    private static HandlerThread captureThread;
    private static Handler captureHandler;
    private static long sent, dropped;
    private static long windowStart, windowFrames;
    private static final byte[] frame = new byte[16 + FRAME_BYTES + 4];
    private static final int[] line = new int[WIDTH];
    private static Stats stats;

    private StreamingController() {}

    public static boolean isRunning() { return running; }

    /** Builds and returns the media projection consent intent caller. */
    public static android.content.Intent consentIntent(Context ctx) {
        MediaProjectionManager mpm =
                (MediaProjectionManager) ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        return mpm.createScreenCaptureIntent();
    }

    public static void start(Activity act, int resultCode, android.content.Intent data, Stats cb) {
        if (running) return;
        stats = cb;
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) act.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            MediaProjection mp = mpm.getMediaProjection(resultCode, data);
            if (mp == null) {
                report(0, 0, 0, "未获得投屏授权");
                return;
            }
            projection = mp;
            sent = 0;
            dropped = 0;
            windowFrames = 0;
            windowStart = SystemClock.elapsedRealtime();

            buildHeader();

            captureThread = new HandlerThread("clusterpad-mirror");
            captureThread.start();
            captureHandler = new Handler(captureThread.getLooper());
            reader = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 3);
            display = mp.createVirtualDisplay("clusterpad-mirror", WIDTH, HEIGHT,
                    act.getResources().getDisplayMetrics().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, captureHandler);
            running = true;

            Protocol.Sender s = Protocol.fromPrefs(act);
            s.send(Protocol.frame(21, new byte[]{1}));

            reader.setOnImageAvailableListener(reader1 -> {
                if (!running) return;
                Image img = null;
                try {
                    img = reader1.acquireLatestImage();
                    if (img == null) return;
                    pushFrame(img);
                } catch (Throwable t) {
                    dropped++;
                    report(0, sent, dropped, t.getClass().getSimpleName());
                } finally {
                    if (img != null) img.close();
                }
            }, captureHandler);
            report(0, 0, 0, "推流中…");
        } catch (Throwable t) {
            stop(act);
            report(0, 0, 0, "启动失败: " + t.getMessage());
        }
    }

    public static void stop(Context ctx) {
        if (!running) return;
        running = false;
        try {
            Protocol.Sender s = Protocol.fromPrefs(ctx);
            s.send(Protocol.frame(21, new byte[]{0}));
            UiStyle.sendAll(ctx);
        } catch (Throwable ignored) {}
        try {
            if (display != null) display.release();
        } catch (Throwable ignored) {}
        try {
            if (reader != null) reader.close();
        } catch (Throwable ignored) {}
        try {
            if (projection != null) projection.stop();
        } catch (Throwable ignored) {}
        display = null;
        reader = null;
        projection = null;
        report(0, sent, dropped, "已停止");
    }

    private static void pushFrame(Image img) {
        Image.Plane p = img.getPlanes()[0];
        ByteBuffer in = p.getBuffer();
        int rowStride = p.getRowStride();
        if (rowStride == WIDTH * 4) {
            in.order(ByteOrder.LITTLE_ENDIAN);
            java.nio.IntBuffer ints = in.asIntBuffer();
            int o = 16 + 5; // header + frame meta
            for (int y = 0; y < HEIGHT; y++) {
                ints.get(line, 0, WIDTH);
                packRow(line, frame, o);
                o += WIDTH * 2;
            }
        } else {
            int o = 16 + 5;
            for (int y = 0; y < HEIGHT; y++) {
                in.position(y * rowStride);
                for (int x = 0; x < WIDTH; x++) {
                    line[x] = in.getInt();
                }
                packRow(line, frame, o);
                o += WIDTH * 2;
            }
            in.rewind();
        }
        // frame length field (payload = 5 meta + pixels)
        int payloadLen = FRAME_BYTES;
        frame[12] = (byte) payloadLen;
        frame[13] = (byte) (payloadLen >> 8);
        frame[14] = (byte) (payloadLen >> 16);
        frame[15] = (byte) (payloadLen >> 24);
        if (ReverseChannel.get().writeDirect(frame)) {
            sent++;
            windowFrames++;
        } else {
            dropped++;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - windowStart >= 1000) {
            report(windowFrames * 1000.0 / (now - windowStart), sent, dropped, "");
            windowStart = now;
            windowFrames = 0;
        }
    }

    private static void packRow(int[] rgba, byte[] out, int o) {
        for (int x = 0; x < WIDTH; x++) {
            int c = rgba[x];
            int r = (c >> 16) & 0xF8;
            int g = (c >> 8) & 0xFC;
            int b = c & 0xF8;
            int v = (r << 8) | (g << 3) | (b >> 3);
            out[o + x * 2] = (byte) v;
            out[o + x * 2 + 1] = (byte) (v >> 8);
        }
    }

    private static void buildHeader() {
        frame[0] = (byte) 0xFF; frame[1] = (byte) 0x5A; frame[2] = (byte) 0xFF; frame[3] = (byte) 0xA5;
        int t = 0x72;
        frame[4] = (byte) t; frame[5] = (byte) (t >> 8); frame[6] = (byte) (t >> 16); frame[7] = (byte) (t >> 24);
        int sub = 20;
        frame[8] = (byte) sub; frame[9] = (byte) (sub >> 8); frame[10] = (byte) (sub >> 16); frame[11] = (byte) (sub >> 24);
        // length filled per frame in pushFrame
        frame[16] = (byte) 5;             // fmt
        frame[17] = (byte) (WIDTH & 0xFF); frame[18] = (byte) (WIDTH >> 8);
        frame[19] = (byte) (HEIGHT & 0xFF); frame[20] = (byte) (HEIGHT >> 8);
        frame[16 + FRAME_BYTES] = (byte) 0xFF;
        frame[17 + FRAME_BYTES] = (byte) 0xA5;
        frame[18 + FRAME_BYTES] = (byte) 0xFF;
        frame[19 + FRAME_BYTES] = (byte) 0x5A;
    }

    private static void report(double fps, long s, long d, String note) {
        Stats c = stats;
        if (c != null) c.onStats(fps, s, d, note);
    }
}
