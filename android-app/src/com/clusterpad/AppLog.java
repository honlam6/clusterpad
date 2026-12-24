package com.clusterpad;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Non-blocking persistent rotating log.
 * Callers never do synchronous disk I/O on the UI or Binder threads.
 */
public class AppLog {
    private static final String FILE = "clusterpad.log";
    private static final long MAX_BYTES = 2L * 1024 * 1024;
    private static final int MAX_QUEUE = 512;

    private static final LinkedBlockingQueue<String> QUEUE = new LinkedBlockingQueue<>(MAX_QUEUE);
    private static final Object FILE_LOCK = new Object();
    private static volatile File activeLogFile;
    private static volatile boolean writerStarted = false;

    public static File logFile(Context ctx) {
        File d = new File(ctx.getFilesDir(), "logs");
        if (!d.exists()) d.mkdirs();
        File f = new File(d, FILE);
        activeLogFile = f;
        return f;
    }

    private static void ensureWriter() {
        if (writerStarted) return;
        synchronized (AppLog.class) {
            if (writerStarted) return;
            writerStarted = true;
            Thread t = new Thread(() -> {
                while (true) {
                    try {
                        String line = QUEUE.take();
                        File f = activeLogFile;
                        if (f == null) continue;
                        synchronized (FILE_LOCK) {
                            if (f.length() > MAX_BYTES) {
                                File old = new File(f.getParentFile(), FILE + ".1");
                                //noinspection ResultOfMethodCallIgnored
                                old.delete();
                                //noinspection ResultOfMethodCallIgnored
                                f.renameTo(old);
                            }
                            try (FileOutputStream out = new FileOutputStream(f, true)) {
                                out.write(line.getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "clusterpad-log");
            t.setDaemon(true);
            t.start();
        }
    }

    public static void log(Context ctx, String tag, String msg) {
        if (ctx == null) return;
        try {
            if (activeLogFile == null) logFile(ctx);
            ensureWriter();
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            String line = ts + " [" + (tag == null ? "-" : tag) + "] "
                    + (msg == null ? "" : msg) + "\n";
            QUEUE.offer(line); // non-blocking drop if saturated
        } catch (Throwable ignored) {
        }
    }

    public static String tail(Context ctx, int maxBytes) {
        File f = logFile(ctx);
        synchronized (FILE_LOCK) {
            if (!f.isFile()) return "(日志为空)";
            try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
                long len = raf.length();
                long start = Math.max(0, len - maxBytes);
                raf.seek(start);
                byte[] b = new byte[(int) (len - start)];
                raf.readFully(b);
                String s = new String(b, StandardCharsets.UTF_8);
                if (start > 0) s = "…\n" + s;
                return s;
            } catch (Exception e) {
                return "(读取日志失败: " + e.getMessage() + ")";
            }
        }
    }

    public static void clear(Context ctx) {
        QUEUE.clear();
        File f = logFile(ctx);
        synchronized (FILE_LOCK) {
            try {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                File old = new File(f.getParentFile(), FILE + ".1");
                //noinspection ResultOfMethodCallIgnored
                old.delete();
            } catch (Throwable ignored) {
            }
        }
    }
}
