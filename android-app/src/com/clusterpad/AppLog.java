package com.clusterpad;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Persistent rotating log so every step can be traced after the fact. */
public class AppLog {
    private static final String FILE = "clusterpad.log";
    private static final long MAX_BYTES = 2L * 1024 * 1024;

    public static File logFile(Context ctx) {
        File d = new File(ctx.getFilesDir(), "logs");
        if (!d.exists()) d.mkdirs();
        return new File(d, FILE);
    }

    public static synchronized void log(Context ctx, String tag, String msg) {
        if (ctx == null) return;
        try {
            File f = logFile(ctx);
            if (f.length() > MAX_BYTES) {
                File old = new File(f.getParentFile(), FILE + ".1");
                //noinspection ResultOfMethodCallIgnored
                old.delete();
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(old);
            }
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
            String line = ts + " [" + (tag == null ? "-" : tag) + "] "
                    + (msg == null ? "" : msg) + "\n";
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    public static synchronized String tail(Context ctx, int maxBytes) {
        File f = logFile(ctx);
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

    public static synchronized void clear(Context ctx) {
        try {
            File f = logFile(ctx);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            File old = new File(f.getParentFile(), FILE + ".1");
            //noinspection ResultOfMethodCallIgnored
            old.delete();
        } catch (Throwable ignored) {
        }
    }
}
