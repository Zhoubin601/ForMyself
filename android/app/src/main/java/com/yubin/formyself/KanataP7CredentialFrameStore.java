package com.yubin.formyself;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;

/** Immutable ciphertext storage; not a credential grant or an authoritative pointer. */
final class KanataP7CredentialFrameStore {
    private static final int MAX_FRAME_BYTES = 512 * 1024;

    private KanataP7CredentialFrameStore() {}

    // Caller holds the stable authenticated control lock throughout. directory must be
    // a previously created, synced, installation-private directory, not caller input.
    // Context must be independently authenticated before this call; never recover by
    // scanning for a frame. A successful return is required before publishing HEAD.
    static void publishLocked(File directory, byte[] canonical, String installation, long epoch,
            String generation, byte[] ciphertext) throws IOException {
        if (ciphertext == null || ciphertext.length == 0 || ciphertext.length > MAX_FRAME_BYTES) {
            throw new IOException("P7_CREDENTIAL_FRAME_SIZE");
        }
        // Own the verified bytes across write and readback.
        byte[] stable = ciphertext.clone();
        var ref = KanataP7CredentialEpochRef.decodeBound(canonical, installation, epoch, generation);
        if (!KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(ref.encryptedFrameDigest,
                stable, MAX_FRAME_BYTES)) throw new IOException("P7_CREDENTIAL_FRAME_DIGEST");
        File target = target(directory, ref);
        File temporary = new File(directory, "." + ref.encryptedFrameDigest + ".pending");
        boolean ownTemp = false;
        try {
            var staged = statIfPresent(temporary);
            if (staged != null) {
                if (!OsConstants.S_ISREG(staged.st_mode) || (staged.st_mode & 0077) != 0) {
                    throw new IOException("P7_CREDENTIAL_FRAME_STAGE");
                }
                var named = statIfPresent(target);
                if (named != null && staged.st_dev == named.st_dev && staged.st_ino == named.st_ino
                        && staged.st_nlink == 2 && named.st_nlink == 2) {
                    // Recover only the exact private sibling of an interrupted publication.
                    readVerified(target, ref, named);
                    removeStage(temporary);
                    KanataDurableTxControl.fsyncDirectoryStrict(directory);
                    readVerified(target, ref, null);
                    return;
                }
                if (staged.st_nlink != 1) throw new IOException("P7_CREDENTIAL_FRAME_STAGE");
                removeStage(temporary);
            }
            FileDescriptor fd = Os.open(temporary.getPath(), OsConstants.O_WRONLY
                    | OsConstants.O_CREAT | OsConstants.O_EXCL | OsConstants.O_NOFOLLOW, 0600);
            ownTemp = true;
            try {
                for (int written = 0; written < stable.length;) {
                    int count = Os.write(fd, stable, written, stable.length - written);
                    if (count <= 0) throw new IOException("P7_CREDENTIAL_FRAME_WRITE");
                    written += count;
                }
                Os.fsync(fd);
            } finally {
                Os.close(fd);
            }
            try {
                Os.link(temporary.getPath(), target.getPath());
            } catch (ErrnoException linkError) {
                if (linkError.errno != OsConstants.EEXIST) throw linkError;
                // Idempotent only if the existing name already authenticates.
            }
            removeStage(temporary);
            ownTemp = false;
            KanataDurableTxControl.fsyncDirectoryStrict(directory);
            readVerified(target, ref, null);
        } catch (ErrnoException failed) {
            throw new IOException("P7_CREDENTIAL_FRAME_PUBLISH", failed);
        } finally {
            if (ownTemp) {
                // Best effort after an earlier failure; the next publish verifies the stage.
                temporary.delete();
            }
        }
    }

    // Android does not expose unlink in its public Os API. File.delete removes
    // this verified private staging name; it never opens the named file.
    private static void removeStage(File stage) throws IOException {
        if (!stage.delete()) throw new IOException("P7_CREDENTIAL_FRAME_STAGE_REMOVE");
    }

    static byte[] readLocked(File directory, byte[] canonical, String installation, long epoch,
            String generation) throws IOException {
        var ref = KanataP7CredentialEpochRef.decodeBound(canonical, installation, epoch, generation);
        return readVerified(target(directory, ref), ref, null);
    }

    private static android.system.StructStat statIfPresent(File file) throws ErrnoException {
        try {
            return Os.lstat(file.getPath());
        } catch (ErrnoException missing) {
            if (missing.errno == OsConstants.ENOENT) return null;
            throw missing;
        }
    }

    private static File target(File dir, KanataP7CredentialEpochRef ref) throws IOException {
        if (dir == null || !dir.isAbsolute()) throw new IOException("P7_CREDENTIAL_FRAME_DIRECTORY");
        try {
            var stat = Os.lstat(dir.getPath());
            if (!OsConstants.S_ISDIR(stat.st_mode) || (stat.st_mode & 0077) != 0) {
                throw new IOException("P7_CREDENTIAL_FRAME_DIRECTORY");
            }
        } catch (ErrnoException failed) {
            throw new IOException("P7_CREDENTIAL_FRAME_DIRECTORY", failed);
        }
        return new File(dir, ref.encryptedFrameDigest + ".frame");
    }

    private static byte[] readVerified(File target, KanataP7CredentialEpochRef ref,
            android.system.StructStat interruptedLink) throws IOException {
        try {
            var named = Os.lstat(target.getPath());
            if (!OsConstants.S_ISREG(named.st_mode)) throw new IOException("P7_CREDENTIAL_FRAME_STAT");
            FileDescriptor fd = Os.open(target.getPath(), OsConstants.O_RDONLY
                    | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
            try {
                var stat = Os.fstat(fd);
                if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_size <= 0
                        || stat.st_size > MAX_FRAME_BYTES
                        || stat.st_dev != named.st_dev || stat.st_ino != named.st_ino
                        || stat.st_nlink != (interruptedLink == null ? 1 : 2)
                        || (interruptedLink != null && (stat.st_dev != interruptedLink.st_dev
                                || stat.st_ino != interruptedLink.st_ino))
                        || (stat.st_mode & 0077) != 0) {
                    throw new IOException("P7_CREDENTIAL_FRAME_STAT");
                }
                byte[] frame = new byte[(int) stat.st_size];
                for (int offset = 0; offset < frame.length;) {
                    int count = Os.read(fd, frame, offset, frame.length - offset);
                    if (count <= 0) throw new IOException("P7_CREDENTIAL_FRAME_SHORT_READ");
                    offset += count;
                }
                byte[] extra = new byte[1];
                if (Os.read(fd, extra, 0, 1) != 0
                        || !KanataP7CredentialEpochRef.matchesEncryptedFrameDigest(
                                ref.encryptedFrameDigest, frame, MAX_FRAME_BYTES)) {
                    throw new IOException("P7_CREDENTIAL_FRAME_DIGEST");
                }
                return frame;
            } finally {
                Os.close(fd);
            }
        } catch (ErrnoException failed) {
            throw new IOException("P7_CREDENTIAL_FRAME_READ", failed);
        }
    }
}
