package com.yubin.formyself;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Bundle;
import android.os.Looper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Exact QA lane; never registered as a Capacitor plugin or wired to the ordinary app root. */
final class KanataP7NativeFreshEnrollmentRehearsal {
    private KanataP7NativeFreshEnrollmentRehearsal() {}

    static AlertDialog show(Activity host, String lane, Executor worker, Consumer<Boolean> finish) {
        Objects.requireNonNull(host);
        Objects.requireNonNull(worker);
        Objects.requireNonNull(finish);
        if (!BuildConfig.DEBUG || !BuildConfig.KANATA_P7_SYNTHETIC || BuildConfig.KANATA_M2_SYNTHETIC
                || !KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(BuildConfig.APPLICATION_ID)
                || !KanataSqliteActivationPolicy.P7_PACKAGE_NAME.equals(host.getPackageName())
                || Looper.myLooper() != Looper.getMainLooper()
                || !(host instanceof androidx.lifecycle.LifecycleOwner)
                || !((androidx.lifecycle.LifecycleOwner) host).getLifecycle().getCurrentState()
                    .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            throw new IllegalStateException("P7_NATIVE_FRESH_ENROLLMENT_UNAVAILABLE");
        }
        final var app = host.getApplication();
        final var live = new AtomicBoolean(true);
        final var completed = new AtomicBoolean();
        final var observer = new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityPaused(Activity activity) { if (activity == host) live.set(false); }
            @Override public void onActivityStopped(Activity activity) { if (activity == host) live.set(false); }
            @Override public void onActivityDestroyed(Activity activity) { if (activity == host) live.set(false); }
            @Override public void onActivityCreated(Activity activity, Bundle saved) {}
            @Override public void onActivityStarted(Activity activity) {}
            @Override public void onActivityResumed(Activity activity) {}
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle out) {}
        };
        Consumer<Boolean> complete = status -> {
            if (completed.compareAndSet(false, true)) host.runOnUiThread(() -> {
                app.unregisterActivityLifecycleCallbacks(observer);
                finish.accept(status && live.get());
            });
        };
        app.registerActivityLifecycleCallbacks(observer);
        try {
            return KanataP7NativeCredentialPrompt.show(host, borrowed -> {
                if (borrowed.length < 4 || borrowed.length > 1024 || !live.get()) { complete.accept(false); return; }
                char[] password = borrowed.clone();
                try { worker.execute(() -> {
                    byte[] verifier = null;
                    byte[] kek = null;
                    boolean ready = false;
                    Runnable requireCurrent = () -> {
                        if (!live.get() || Looper.myLooper() == Looper.getMainLooper()) {
                            throw new IllegalStateException("P7_NATIVE_FRESH_ENROLLMENT_INACTIVE");
                        }
                    };
                    try {
                        requireCurrent.run();
                        var header = KanataKeyEnvelope.newHeader();
                        kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
                        verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password)
                                .getBytes(StandardCharsets.US_ASCII);
                        requireCurrent.run();
                        var staged = KanataP7FirstGenerationStage.build(app, header, kek);
                        requireCurrent.run();
                        KanataP7FirstGenerationStage.verifySealedMaterial(staged.root, staged.registration);
                        KanataDurableTxControl.installQaNativeFreshEnrollment(app, lane, staged.root,
                                staged.registration, verifier, requireCurrent);
                        ready = verifyReadback(app, lane, password);
                    } catch (Exception | LinkageError denied) {
                        // Bounded outcome only; any pre-HEAD authority is left fenced for diagnosis.
                    } finally {
                        Arrays.fill(password, '\0');
                        if (verifier != null) Arrays.fill(verifier, (byte) 0);
                        if (kek != null) Arrays.fill(kek, (byte) 0);
                        complete.accept(ready);
                    }
                }); } catch (RuntimeException refused) {
                    Arrays.fill(password, '\0');
                    complete.accept(false);
                }
            }, () -> complete.accept(false));
        } catch (RuntimeException refused) {
            complete.accept(false);
            throw refused;
        }
    }
    static boolean verifyReadback(android.content.Context context, String lane, char[] password) throws Exception {
        if (!KanataDurableTxControl.verifyQaNativeFreshEnrollment(context, lane, password)) return false;
        var root = KanataDurableTxControl.qaNativeFreshEnrollmentRoot(context, lane);
        var state = KanataDurableTxControl.probe(context, root, KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE,
                KanataDurableTxControl.FaultInjector.NONE);
        if (state.headRecord == null || state.blocked) return false;
        String generation = state.headRecord.activeGenerationId;
        var keyHeader = KanataKeyEnvelope.readHeader(new android.util.AtomicFile(
                KanataDurableTxControl.generationEnvelopeFile(root, generation)));
        byte[] key = null;
        byte[] dek = null;
        byte[] rawKey = null;
        try {
            key = KanataP7NativeCredentialKdf.derive(password, keyHeader.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(key, keyHeader);
            rawKey = KanataKeyEnvelope.rawSqlCipherKey(dek);
            System.loadLibrary("sqlcipher");
            int flags = net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READONLY
                    | net.zetetic.database.sqlcipher.SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (var db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(
                    KanataDurableTxControl.generationDbFile(root, generation).getPath(),
                    rawKey, null, flags, (unused, error) -> {}, null);
                 var rows = db.rawQuery("SELECT count(*) FROM sqlite_master WHERE type='table'", new Object[0]);
                 var integrity = db.rawQuery("PRAGMA cipher_integrity_check", new Object[0])) {
                return rows.moveToFirst() && rows.getInt(0) >= 50 && !integrity.moveToFirst();
            }
        } finally {
            if (key != null) Arrays.fill(key, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (rawKey != null) Arrays.fill(rawKey, (byte) 0);
        }
    }
}
