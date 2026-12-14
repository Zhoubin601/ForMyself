package com.yubin.formyself;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static com.yubin.formyself.KanataP7CapacitySnapshot.*;

/** Native advisory stat sampler only. Caller must supply its trusted existing app-private anchor. */
final class KanataP7CapacityFsSampler {
    private static final Result UNAVAILABLE = new Result(State.UNAVAILABLE, null, null);
    private record Directory(long device, long inode) {}

    private KanataP7CapacityFsSampler() {}

    static Result observe(File privateAnchor, File existingDatabase) {
        if (privateAnchor == null || existingDatabase == null || !privateAnchor.isAbsolute()
                || !existingDatabase.isAbsolute() || !"kanata.db".equals(existingDatabase.getName())) return UNAVAILABLE;
        try {
            List<String> segments = relativeDirectory(privateAnchor, existingDatabase.getParentFile());
            if (segments == null) return UNAVAILABLE;
            // Permit Android's resolved system aliases above an already trusted app-private anchor.
            // Do not permit symlinks at/below it.
            var originalAnchor = directory(Os.lstat(privateAnchor.getPath()));
            File anchor = privateAnchor.getCanonicalFile();
            if (!originalAnchor.equals(directory(Os.lstat(anchor.getPath())))) return UNAVAILABLE;
            var beforeDirs = directories(anchor, segments, originalAnchor.device());
            var leaf = beforeDirs.get(beforeDirs.size() - 1);
            File parent = anchor;
            for (String segment : segments) parent = new File(parent, segment);
            // No open(2): the public SDK lacks O_DIRECTORY, so opening a
            // path replaced by a special file cannot be safely ruled out.
            var before = sample(parent);
            var first = Os.statvfs(parent.getPath());
            var after = sample(parent);
            var last = Os.statvfs(parent.getPath());
            if (first.f_fsid != last.f_fsid || first.f_frsize != last.f_frsize
                    || !originalAnchor.equals(directory(Os.lstat(privateAnchor.getPath())))
                    || !beforeDirs.equals(directories(anchor, segments, originalAnchor.device()))) return UNAVAILABLE;
            return KanataP7CapacitySnapshot.observe(before, after,
                    new Volume(leaf.device(), last.f_bavail, last.f_frsize));
        } catch (ErrnoException | IOException | RuntimeException refused) {
            return UNAVAILABLE;
        }
    }

    private static List<String> relativeDirectory(File anchor, File parent) {
        List<String> reversed = new ArrayList<>();
        while (parent != null && !anchor.equals(parent)) {
            String part = parent.getName();
            if (reversed.size() == 3 || !part.matches("[A-Za-z0-9_-]{1,128}")) return null;
            reversed.add(0, part);
            parent = parent.getParentFile();
        }
        return parent == null ? null : reversed;
    }

    private static List<Directory> directories(File root, List<String> segments, long device)
            throws ErrnoException, IOException {
        var result = new ArrayList<Directory>();
        for (int i = 0; i <= segments.size(); i++) {
            var observed = directory(Os.lstat(root.getPath()));
            if (observed.device() != device) throw new IOException();
            result.add(observed);
            if (i < segments.size()) root = new File(root, segments.get(i));
        }
        return result;
    }

    private static Directory directory(StructStat stat) throws IOException {
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_ino <= 0 || stat.st_dev < 0) throw new IOException();
        return new Directory(stat.st_dev, stat.st_ino);
    }

    private static Sample sample(File parent) throws ErrnoException {
        return new Sample(file(parent, "kanata.db", false), file(parent, "kanata.db-wal", true),
                file(parent, "kanata.db-shm", true));
    }

    private static FileMetadata file(File parent, String name, boolean optional) throws ErrnoException {
        try {
            var st = Os.lstat(new File(parent, name).getPath());
            return new FileMetadata(OsConstants.S_ISREG(st.st_mode), st.st_dev, st.st_ino, st.st_size);
        } catch (ErrnoException error) {
            if (optional && error.errno == OsConstants.ENOENT) return null;
            throw error;
        }
    }
}
