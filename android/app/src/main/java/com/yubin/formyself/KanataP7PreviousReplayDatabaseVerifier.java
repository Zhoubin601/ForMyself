package com.yubin.formyself;

import android.content.Context;
import android.util.AtomicFile;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Synthetic-P7 native decision verification. Records database evidence only; cannot finalize or reopen. */
final class KanataP7PreviousReplayDatabaseVerifier {
    private KanataP7PreviousReplayDatabaseVerifier() {}

    static boolean verifyAndRecord(Context context, char[] password, RotationHeadBinding expected) {return verifyAndRecord(context,password,expected,()->true);}
    static boolean verifyAndRecord(Context context,char[] password,RotationHeadBinding expected,java.util.function.BooleanSupplier ownerCurrent){
        if (!ownerCurrent.getAsBoolean()||context == null || expected == null || password == null || !writersFenced()
                || !KanataP7NativeChatPlugin.nativeRotationIdentity(context)) return false;
        File root = effectiveControlRoot(context);
        if (!root.isDirectory()) return false;
        var keys = AndroidKeyStoreBackend.INSTANCE;
        try (var lock = acquireControlLock(root)) {
            var state = probe(context, root, keys, FaultInjector.NONE);
            var head = state.headRecord;
            if (!isBoundPreviousDecision(state)) return false;
            expected.requireMatch(head);
            var auth = KanataP7PersistedAuthProbe.observeVerifiedSlot(context, password);
            if (auth == null || !bindingCurrent(context, state, auth) || !writersFenced()) return false;
            verifyGenerationMaterialsOnDisk(root, head.previousGeneration);
            verifyReadOnlyCopy(context, root, head.previousGeneration, password);
            if (!ownerCurrent.getAsBoolean()||!bindingCurrent(context, state, auth) || !writersFenced()) return false;
            var reread = probe(context, root, keys, FaultInjector.NONE);
            expected.requireMatch(reread.headRecord);
            if (!reread.blocked || !"BLOCKED_REPLAY_PREVIOUS".equals(reread.recoveryAction)) return false;
            // The existing recorder checks original material again. It does not mark Vault or Auth cleanup complete.
            recordDecisionGenerationVerified(context, root, head, head.previousGeneration, keys);
            assertDecisionGenerationVerified(context, root, head, keys);
            return ownerCurrent.getAsBoolean()&&writersFenced();
        } catch (Exception | LinkageError refused) {
            return false;
        }
    }

    static boolean isBoundPreviousDecision(AuthoritativeState state) {
        var head = state.headRecord;
        if (!state.initialized || !state.blocked || !"BLOCKED_REPLAY_PREVIOUS".equals(state.recoveryAction)
                    || state.installation == null || state.legacyInventory == null || !state.legacyInventory.clean
                    || state.legacyInventory.orphanOrConflict || head == null || !STATE_DECISION.equals(head.state)
                    || !DIR_PREVIOUS.equals(head.decisionDirection) || !ROTATION_TX_KIND.equals(head.kind)
                    || !ROTATION_TX_SCOPE.equals(head.scope) || !head.abortOnly || !head.payloadId.isEmpty()
                    || !head.ownerId.startsWith("native-") || !head.inputDigest.matches("[a-f0-9]{64}")
                    || head.targetGeneration != null || head.previousGeneration == null || head.previousGeneration.absent
                    || !head.activeGenerationId.equals(head.previousGeneration.generationId)
                    || !head.participants.equals(List.of("auth", "passwords", "kanata-sqlite"))) return false;
        return true;
    }

    static boolean writersFenced() {
        return KanataSqlitePlugin.getAdmissionState() == KanataSqlitePlugin.AdmissionState.CLOSED
                && KanataSqlitePlugin.getActiveOperationCount() == 0 && KanataSqlitePlugin.getActiveConnectionCount() == 0
                && KanataSqlitePlugin.getActiveTransactionCount() == 0
                && KanataDurableWriterCoordinator.getAdmissionState() == KanataDurableWriterCoordinator.AdmissionState.CLOSED
                && KanataDurableWriterCoordinator.getActiveLeaseCount() == 0;
    }

    static boolean bindingCurrent(Context context, AuthoritativeState current,
            KanataP7PersistedAuthProbe.VerifiedSlotObservation auth) {
        return auth.stillCurrent() && current.headRecord.inputDigest.equals(KanataP7PreviousCredentialBinding.capture(
                context, current.installation.installationId, current.headRecord.txnId));
    }

    static void verifyReadOnlyCopy(Context context, File root, GenerationRegistration previous, char[] password)
            throws Exception {
        File source = generationDbFile(root, previous.generationId);
        File envelope = generationEnvelopeFile(root, previous.generationId);
        for (String suffix : List.of("-wal", "-shm", "-journal")) {
            if (Files.exists(Path.of(source.getPath() + suffix), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("P7_PREVIOUS_DB_NOT_STANDALONE");
            }
        }
        for (String suffix : List.of(".bak", ".new")) {
            if (Files.exists(Path.of(envelope.getPath() + suffix), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("P7_PREVIOUS_ENVELOPE_NOT_STANDALONE");
            }
        }
        Path dir = Files.createTempDirectory(context.getCacheDir().toPath(), "p7-native-replay-");
        byte[] kek = null, dek = null, raw = null;
        try {
            Path db = Files.copy(source.toPath(), dir.resolve("sealed.db"));
            if (!previous.dbSha256Hex.equals(sha256FileHex(db.toFile()))) throw new IllegalStateException("P7_PREVIOUS_COPY_DRIFT");
            var header = KanataKeyEnvelope.readHeader(new AtomicFile(envelope));
            kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            if (dek.length != 32) throw new IllegalStateException("P7_PREVIOUS_DEK_INVALID");
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            var verified = SQLiteDatabase.openDatabase(db.toString(), raw, null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (dbName, error) -> {}, null);
            try {
                try (var check = verified.rawQuery("PRAGMA integrity_check(1)", new Object[0])) {
                    if (!check.moveToFirst() || !"ok".equals(check.getString(0)) || check.moveToNext()) {
                        throw new IllegalStateException("P7_PREVIOUS_INTEGRITY_REFUSED");
                    }
                }
            } finally {
                verified.close();
            }
        } finally {
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
            try (var paths = Files.newDirectoryStream(dir)) {
                for (var path : paths) Files.delete(path);
            } finally {
                Files.delete(dir);
            }
        }
    }
}
