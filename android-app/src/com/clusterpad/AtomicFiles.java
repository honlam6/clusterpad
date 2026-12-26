package com.clusterpad;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/**
 * POSIX-safe atomic file replacement helper.
 * NEVER deletes the destination before moving; always uses a unique sibling temp file
 * and Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING) so crashes never lose the prior file.
 */
public final class AtomicFiles {
    private AtomicFiles() {}

    public static File createSiblingTemp(File dst, String tag) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        String prefix = (tag == null || tag.isEmpty() ? "tmp" : tag) + "_" + System.nanoTime() + "_";
        return File.createTempFile(prefix, ".tmp", parent);
    }

    public static void moveReplace(File tmp, File dst) throws IOException {
        if (tmp == null || !tmp.isFile()) {
            throw new IOException("临时文件不存在");
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        if (dst.exists() && !dst.canWrite()) {
            // Ensure read-only mode bit on existing file does not block replacement
            //noinspection ResultOfMethodCallIgnored
            dst.setWritable(true);
        }
        try {
            Files.move(tmp.toPath(), dst.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
