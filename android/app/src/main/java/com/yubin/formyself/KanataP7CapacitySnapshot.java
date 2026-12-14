package com.yubin.formyself;

/** Pure metadata arithmetic. Neither an export permission nor a size policy. */
final class KanataP7CapacitySnapshot {
    enum State { ADVISORY_ONLY, UNAVAILABLE }
    record FileMetadata(boolean regular, long device, long inode, long bytes) {}
    record Sample(FileMetadata database, FileMetadata wal, FileMetadata shm) {}
    record Volume(long device, long availableBlocks, long bytesPerBlock) {}
    record Result(State state, Long observedSourceBytes, Long observedAvailableBytes) {}
    private static final Result UNAVAILABLE = new Result(State.UNAVAILABLE, null, null);

    private KanataP7CapacitySnapshot() {}

    /** Optional sidecars are null only when the sampler positively observed absence. */
    static Result observe(Sample before, Sample after, Volume volume) {
        if (before == null || !before.equals(after) || volume == null || volume.device() < 0
                || volume.availableBlocks() < 0 || volume.bytesPerBlock() <= 0) return UNAVAILABLE;
        var db = before.database();
        var wal = before.wal();
        var shm = before.shm();
        if (db == null || !valid(db, volume.device()) || !valid(wal, volume.device())
                || !valid(shm, volume.device()) || aliases(db, wal) || aliases(db, shm)
                || aliases(wal, shm)) return UNAVAILABLE;
        try {
            return new Result(State.ADVISORY_ONLY, Math.addExact(db.bytes(),
                Math.addExact(bytes(wal), bytes(shm))),
                Math.multiplyExact(volume.availableBlocks(), volume.bytesPerBlock()));
        } catch (ArithmeticException overflow) {
            return UNAVAILABLE;
        }
    }

    private static boolean valid(FileMetadata file, long device) {
        return file == null || (file.regular() && file.device() == device
            && file.inode() > 0 && file.bytes() >= 0);
    }

    private static long bytes(FileMetadata file) { return file == null ? 0L : file.bytes(); }

    private static boolean aliases(FileMetadata a, FileMetadata b) {
        return a != null && b != null && a.device() == b.device() && a.inode() == b.inode();
    }
}
