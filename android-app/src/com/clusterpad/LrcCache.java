package com.clusterpad;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;

/** 7-day LRU disk cache for raw LRC text keyed by title|artist. */
public class LrcCache {
    private static final long TTL_MS = 7L * 24 * 3600 * 1000;
    private static final int MAX_FILES = 200;
    private static final Object LOCK = new Object();

    private static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "lrc_cache");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static String hash(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : h) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(key.hashCode());
        }
    }

    public static String get(Context ctx, String key) {
        if (key == null || key.isEmpty()) return null;
        synchronized (LOCK) {
            File f = new File(dir(ctx), hash(key) + ".lrc");
            if (!f.isFile()) return null;
            long age = System.currentTimeMillis() - f.lastModified();
            if (age > TTL_MS || f.length() > 512 * 1024) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                return null;
            }
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                // touch for LRU
                //noinspection ResultOfMethodCallIgnored
                f.setLastModified(System.currentTimeMillis());
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                return null;
            }
        }
    }

    public static void put(Context ctx, String key, String raw) {
        if (key == null || key.isEmpty() || raw == null || raw.isEmpty()) return;
        synchronized (LOCK) {
            File d = dir(ctx);
            File f = new File(d, hash(key) + ".lrc");
            File tmp;
            try {
                tmp = AtomicFiles.createSiblingTemp(f, "lrc");
            } catch (Exception e) {
                return;
            }
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(raw.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return;
            }
            try {
                AtomicFiles.moveReplace(tmp, f);
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                return;
            }
            trim(d);
        }
    }

    private static void trim(File d) {
        File[] files = d.listFiles((dir, name) -> name.endsWith(".lrc"));
        if (files == null || files.length <= MAX_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int remove = files.length - MAX_FILES;
        for (int i = 0; i < remove; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }
}
