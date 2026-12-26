package com.yubin.formyself;

import android.content.Context;
import android.os.Looper;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Fixed private legacy file reader for a future native-authenticated migration.
 * The required caller fence must own native Auth, the stable control lock, both
 * drained writer gates and the selected installation. This class is not a grant,
 * is not registered to WebView, and never writes, recovers or deletes source data.
 */
final class KanataP7LegacyMigrationSource {
    private static final String RECOVERY = "my_kanata_recovery_encrypted_v1";
    private final Context context;
    private final Runnable current;
    private final File files;
    private final int archiveLimit,primaryLimit;

    KanataP7LegacyMigrationSource(Context context, Runnable assertCurrent, int maxEncryptedBytes)
            throws IOException {
        this(context,assertCurrent,maxEncryptedBytes,maxEncryptedBytes);
    }

    KanataP7LegacyMigrationSource(Context context,Runnable assertCurrent,int maxArchiveBytes,int maxPrimaryBytes)
            throws IOException {
        if (context == null || context.isDeviceProtectedStorage() || assertCurrent == null
                || maxArchiveBytes < 44 || maxPrimaryBytes < maxArchiveBytes
                || (maxPrimaryBytes>maxArchiveBytes&&(!KanataP7NativeChatPlugin.productBuild(context)
                    ||maxArchiveBytes!=KanataP7LegacyMigrationSnapshot.SIGNED_MAX_ENCRYPTED_BYTES
                    ||maxPrimaryBytes!=KanataP7LegacyMigrationSnapshot.PRODUCT_MAX_PRIMARY_ENCRYPTED_BYTES))
                || Looper.myLooper() == Looper.getMainLooper()) throw refused();
        this.context = context;
        current = assertCurrent;
        archiveLimit = maxArchiveBytes;primaryLimit = maxPrimaryBytes;
        files = context.getFilesDir().getCanonicalFile();
        checkFence();
    }

    static final class Pin {
        private final KanataP7LegacyMigrationSource owner;
        private final File file;
        private final StructStat identity;
        private final byte[] digest;
        private Pin(KanataP7LegacyMigrationSource owner, File file, StructStat identity, byte[] digest) {
            this.owner = owner;
            this.file = file;
            this.identity = identity;
            this.digest = digest.clone();
        }
        String fingerprint() {
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest) hex.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        }
        long encryptedBytes() { return identity.st_size; }
    }

    Pin pinPrimary() throws IOException {
        return pin("kanata-v1.enc", null, -1);
    }

    /** Key/length must come from a validated, pinned primary header, not page arguments. */
    Pin pinArchive(String key, long encryptedBytes) throws IOException {
        if (key == null || !key.matches("[a-f0-9]{64}") || encryptedBytes < 44 || encryptedBytes > archiveLimit) throw refused();
        return pin("kanata-pages-v1/" + key + ".enc", key, encryptedBytes);
    }

    byte[] read(Pin pin, char[] nativePassword) throws IOException {
        if (pin == null || pin.owner != this) throw refused();
        byte[] raw = null, plaintext = null;
        boolean returned = false;
        try {
            checkFence();
            File expected = fixedFile(relativeName(pin.file));
            StructStat named = regular(expected);
            if (!same(pin.identity, named)) throw refused();
            raw = readStable(expected, named);
            plaintext = KanataP7LegacyCiphertext.decryptPinned(raw, pin.digest, bound(expected), nativePassword, () -> {
                try {
                    checkFence();
                    if (!same(pin.identity, regular(expected))) throw refused();
                } catch (IOException e) { throw new IllegalStateException("P7_LEGACY_SOURCE_REVOKED"); }
            });
            checkFence();
            if (!same(pin.identity, regular(expected))) throw refused();
            returned = true;
            return plaintext;
        } catch (Exception e) { throw refused(); }
        finally {
            if (raw != null) Arrays.fill(raw, (byte) 0);
            if (!returned && plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    /** Revalidate exact ciphertext, not merely its timestamp or pathname, before publication. */
    void verifyPinned(Pin pin) throws IOException {
        if (pin == null || pin.owner != this) throw refused();
        byte[] raw = null;
        try {
            checkFence();
            File expected = fixedFile(relativeName(pin.file));
            StructStat named = regular(expected);
            if (!same(pin.identity, named)) throw refused();
            raw = readStable(expected, named);
            if (!MessageDigest.isEqual(pin.digest, MessageDigest.getInstance("SHA-256").digest(raw))) throw refused();
            checkFence();
            if (!same(pin.identity, regular(expected))) throw refused();
        } catch (Exception e) { throw refused(); }
        finally { if (raw != null) Arrays.fill(raw, (byte) 0); }
    }

    private Pin pin(String relative, String expectedHash, long expectedSize) throws IOException {
        byte[] raw = null;
        try {
            checkFence();
            File file = fixedFile(relative);
            StructStat identity = regular(file);
            if (expectedSize != -1 && identity.st_size != expectedSize) throw refused();
            raw = readStable(file, identity);
            Pin pin = new Pin(this, file, identity, MessageDigest.getInstance("SHA-256").digest(raw));
            if (expectedHash != null && !expectedHash.equals(pin.fingerprint())) throw refused();
            checkFence();
            if (!same(identity, regular(file))) throw refused();
            return pin;
        } catch (Exception e) { throw refused(); }
        finally { if (raw != null) Arrays.fill(raw, (byte) 0); }
    }

    private byte[] readStable(File file, StructStat pin) throws IOException {
        FileDescriptor fd = null;
        byte[] raw = null;
        boolean returned = false;
        try {
            if (pin.st_size < 44 || pin.st_size > bound(file) || pin.st_size > Integer.MAX_VALUE) throw refused();
            fd = Os.open(file.getPath(), OsConstants.O_RDONLY | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
            {
                if (!same(pin, Os.fstat(fd))) throw refused();
                raw = new byte[(int) pin.st_size];
                int offset = 0;
                while (offset < raw.length) {
                    checkFence();
                    int n = Os.read(fd, raw, offset, Math.min(raw.length - offset, 64 * 1024));
                    if (n <= 0) throw refused();
                    offset += n;
                }
                if (Os.read(fd, new byte[1], 0, 1) != 0 || !same(pin, Os.fstat(fd)) || !same(pin, regular(file))) throw refused();
                if (!file.equals(fixedFile(relativeName(file)))) throw refused();
            }
            checkFence();
            returned = true;
            return raw;
        } catch (Exception e) { throw refused(); }
        finally {
            if (fd != null) try { Os.close(fd); } catch (Exception ignored) {}
            if (!returned && raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    private int bound(File file)throws IOException{
        return "kanata-v1.enc".equals(relativeName(file))?primaryLimit:archiveLimit;
    }

    private String relativeName(File file) throws IOException {
        String prefix = new File(files, "formyself").getPath() + File.separator;
        String path = file.getPath();
        if (!path.startsWith(prefix)) throw refused();
        return path.substring(prefix.length());
    }

    private File fixedFile(String relative) throws IOException {
        try {
            if (!"kanata-v1.enc".equals(relative) && !relative.matches("kanata-pages-v1/[a-f0-9]{64}\\.enc")) throw refused();
            File directory = new File(files, "formyself");
            requireDirectory(files);
            requireDirectory(directory);
            if (relative.startsWith("kanata-pages-v1/")) requireDirectory(new File(directory, "kanata-pages-v1"));
            File file = new File(directory, relative);
            if (!file.equals(file.getCanonicalFile())) throw refused();
            return file;
        } catch (Exception e) { throw refused(); }
    }

    private void checkFence() throws IOException {
        try {
            current.run();
            if (Looper.myLooper() == Looper.getMainLooper()
                    || !files.equals(context.getFilesDir().getCanonicalFile())) throw refused();
            var values = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                    Context.MODE_PRIVATE).getAll();
            if (values.containsKey(RECOVERY) || values.containsKey("my_master_password_rotation_tx_v1")
                    || values.containsKey("my_master_password_verifier_target_v1")) throw refused();
            File directory = new File(files, "formyself");
            requireDirectory(files);
            requireDirectory(directory);
            requireAbsent(new File(directory, "kanata-v1.tmp"));
            requireAbsent(new File(directory, "kanata-v1.rotation-target.enc"));
        } catch (Exception e) { throw refused(); }
    }

    private static void requireAbsent(File file) throws Exception {
        try { Os.lstat(file.getPath()); }
        catch (android.system.ErrnoException e) {
            if (e.errno == OsConstants.ENOENT) return;
            throw e;
        }
        throw refused();
    }

    private static void requireDirectory(File file) throws Exception {
        StructStat stat = Os.lstat(file.getPath());
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != android.os.Process.myUid()) throw refused();
    }

    private static StructStat regular(File file) throws IOException {
        try {
            StructStat stat = Os.lstat(file.getPath());
            if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1
                    || stat.st_uid != android.os.Process.myUid()) throw refused();
            return stat;
        } catch (Exception e) { throw refused(); }
    }
    private static boolean same(StructStat a, StructStat b) {
        return OsConstants.S_ISREG(b.st_mode) && a.st_dev == b.st_dev && a.st_ino == b.st_ino
                && a.st_uid == b.st_uid && b.st_nlink == 1 && a.st_size == b.st_size
                && a.st_mtime == b.st_mtime && a.st_ctime == b.st_ctime;
    }
    private static IOException refused() { return new IOException("P7_LEGACY_SOURCE_REFUSED"); }
}
