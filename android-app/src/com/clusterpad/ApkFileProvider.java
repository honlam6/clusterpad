package com.clusterpad;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal zero-dependency read-only ContentProvider for launching Android's package installer
 * with the verified downloaded update APK when LocalAdb self-update is unavailable.
 */
public final class ApkFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.clusterpad.updateprovider";

    @Override public boolean onCreate() { return true; }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (getContext() == null || uri == null) throw new FileNotFoundException("invalid uri");
        if (mode != null && !mode.equals("r")) throw new SecurityException("read-only provider");
        String seg = uri.getLastPathSegment();
        if (seg == null || !seg.equals("update_latest.apk")) {
            throw new FileNotFoundException("file not allowed");
        }
        File target = new File(new File(getContext().getFilesDir(), "updates"), "update_latest.apk");
        if (!target.isFile()) throw new FileNotFoundException("update apk missing");
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] sa, String so) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] sa) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] sa) { return 0; }
}
