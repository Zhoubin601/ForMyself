package com.yubin.formyself;

import android.os.SystemClock;
import android.util.Log;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

@CapacitorPlugin(name = "KanataP7FirstInstall")
public final class KanataP7FirstInstallPlugin extends Plugin {
    private static final long CHALLENGE_LIFETIME_MS = 30_000L;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicLong lifecycleEpoch = new AtomicLong();
    private volatile boolean foreground = true;
    private volatile boolean destroyed;
    private volatile Challenge challenge;
    private final java.util.concurrent.atomic.AtomicReference<Runnable> nextFixtureBeforeBegin =
            new java.util.concurrent.atomic.AtomicReference<>();

    /** Instrumentation-only; no PluginMethod, no production source set. */
    void armFixtureBeforeBegin(Runnable prepare) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                || prepare == null || !nextFixtureBeforeBegin.compareAndSet(null, prepare)) {
            throw new IllegalStateException("P7_BOOTSTRAP_FIXTURE_NOT_ARMED");
        }
    }

    private static final class Challenge {
        final String token = UUID.randomUUID().toString();
        final long deadline = SystemClock.elapsedRealtime() + CHALLENGE_LIFETIME_MS;
        final long epoch;
        final JSONObject header;

        Challenge(long epoch, JSONObject header) { this.epoch = epoch; this.header = header; }
    }

    private interface Work { void run(long epoch) throws Exception; }

    private void submit(PluginCall call, Work action) {
        long epoch = lifecycleEpoch.get();
        try {
            worker.execute(() -> {
                try {
                    requireCurrent(epoch);
                    action.run(epoch);
                } catch (Exception | LinkageError denied) {
                    Log.w("KanataP7Install", safeBootstrapRefusal(denied));
                    call.reject("P7_FIRST_INSTALL_REJECTED", "P7_FIRST_INSTALL_REJECTED");
                } finally {
                    call.getData().remove("kek");
                }
            });
        } catch (RuntimeException denied) {
            call.getData().remove("kek");
            call.reject("P7_FIRST_INSTALL_REJECTED", "P7_FIRST_INSTALL_REJECTED");
        }
    }

    private static String safeBootstrapRefusal(Throwable denied) {
        for (int depth = 0; denied != null && depth < 4; depth++, denied = denied.getCause()) {
            String message = denied.getMessage();
            if (message != null) {
                switch (message) {
                    case "P7_FIRST_INSTALL_INACTIVE", "P7_FIRST_INSTALL_BUSY", "P7_FIRST_INSTALL_NOT_FRESH",
                         "P7_FIRST_INSTALL_BAD_CHALLENGE", "P7_FIRST_INSTALL_REVOKED", "P7_NONCE_INVALID",
                         "P7_BOOTSTRAP_IDENTITY_REJECTED", "P7_BOOTSTRAP_STAGE_REJECTED",
                         "P7_BOOTSTRAP_PREHEAD_NOT_FENCED", "P7_BOOTSTRAP_NOT_FINALIZED",
                         "P7_BOOTSTRAP_LOCK_CHANGED", "P7_BOOTSTRAP_OLD_STORAGE_PRESENT",
                         "P7_BOOTSTRAP_PREFS_BACKUP_PRESENT", "P7_BOOTSTRAP_INVENTORY_UNVERIFIED",
                         "P7_BOOTSTRAP_ROTATION_PENDING", "P7_BOOTSTRAP_ROOT_EXISTS",
                         "P7_BOOTSTRAP_STATE_UNKNOWN", "P7_BOOTSTRAP_FIXTURE_NOT_ARMED",
                         "P7_BOOTSTRAP_FIXTURE_AUTH_NOT_READY" -> { return message; }
                    default -> { }
                }
            }
        }
        return "P7_NATIVE_BOOTSTRAP_FAILED";
    }

    private void requireCurrent(long epoch) {
        if (destroyed || !foreground || lifecycleEpoch.get() != epoch
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                        BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC,
                        getContext().getPackageName())) {
            throw new IllegalStateException("P7_FIRST_INSTALL_INACTIVE");
        }
    }

    private static String nonce(PluginCall call) {
        String value = call.getString("nonce", "");
        if (value == null || !value.matches("[A-Za-z0-9_-]{8,96}")) throw new IllegalArgumentException("P7_NONCE_INVALID");
        return value;
    }

    @PluginMethod public void status(PluginCall call) {
        submit(call, epoch -> {
            String nonce = nonce(call);
            boolean eligible = KanataP7FirstGenerationPublisher.canInitializeAfterPreferencesSettle(getContext(), () -> requireCurrent(epoch));
            requireCurrent(epoch);
            call.resolve(new JSObject().put("nonce", nonce).put("eligible", eligible));
        });
    }

    @PluginMethod public void begin(PluginCall call) {
        submit(call, epoch -> {
            String nonce = nonce(call);
            if (challenge != null && challenge.epoch == epoch && SystemClock.elapsedRealtime() < challenge.deadline) {
                throw new IllegalStateException("P7_FIRST_INSTALL_BUSY");
            }
            var fixture = nextFixtureBeforeBegin.getAndSet(null);
            if (fixture != null) {
                requireCurrent(epoch);
                fixture.run();
                requireCurrent(epoch);
                Log.w("KanataP7Install", "P7_BOOTSTRAP_FIXTURE_AFTER_AUTH");
            }
            // One begin call; only the read-only check may wait for a preferences write.
            if (!KanataP7FirstGenerationPublisher.canInitializeAfterPreferencesSettle(getContext(), () -> requireCurrent(epoch))) {
                throw new IllegalStateException("P7_FIRST_INSTALL_NOT_FRESH");
            }
            Log.w("KanataP7Install", "P7_BOOTSTRAP_BEGIN_ELIGIBLE");
            Challenge next = new Challenge(epoch, KanataKeyEnvelope.newHeader());
            requireCurrent(epoch);
            challenge = next;
            call.resolve(new JSObject().put("nonce", nonce).put("token", next.token).put("salt", next.header.getString("salt")));
        });
    }

    @PluginMethod public void cancel(PluginCall call) {
        // Revoke immediately, even if the worker is currently preparing the detached root.
        Challenge current = challenge;
        if (current != null && current.token.equals(call.getString("token", ""))) {
            challenge = null;
            call.resolve(new JSObject().put("cancelled", true));
        } else {
            call.resolve(new JSObject().put("cancelled", false));
        }
    }

    @PluginMethod public void commit(PluginCall call) {
        submit(call, epoch -> {
            Challenge current = challenge;
            if (current == null || current.epoch != epoch || !current.token.equals(call.getString("token", ""))
                    || SystemClock.elapsedRealtime() >= current.deadline) {
                throw new IllegalStateException("P7_FIRST_INSTALL_BAD_CHALLENGE");
            }
            // This worker serializes duplicate commit calls; preserve the ticket only until completion so cancel can revoke it.
            byte[] kek = new byte[32];
            try {
                KanataKeyEnvelope.decodeKek(call.getString("kek", ""), kek);
                call.getData().remove("kek");
                Log.w("KanataP7Install", "P7_BOOTSTRAP_COMMIT_ENTERED");
                KanataP7FirstGenerationPublisher.initialize(getContext(), current.header, kek, () -> {
                    requireCurrent(epoch);
                    if (challenge != current || SystemClock.elapsedRealtime() >= current.deadline) {
                        throw new IllegalStateException("P7_FIRST_INSTALL_REVOKED");
                    }
                });
                requireCurrent(epoch);
                call.resolve(new JSObject().put("initialized", true));
            } finally {
                if (challenge == current) challenge = null;
                Arrays.fill(kek, (byte) 0);
            }
        });
    }

    @Override protected void handleOnResume() {
        foreground = true;
        super.handleOnResume();
    }

    @Override protected void handleOnPause() {
        foreground = false;
        lifecycleEpoch.incrementAndGet();
        challenge = null;
        super.handleOnPause();
    }

    @Override protected void handleOnDestroy() {
        destroyed = true;
        foreground = false;
        lifecycleEpoch.incrementAndGet();
        challenge = null;
        nextFixtureBeforeBegin.set(null);
        worker.shutdown();
        super.handleOnDestroy();
    }
}
