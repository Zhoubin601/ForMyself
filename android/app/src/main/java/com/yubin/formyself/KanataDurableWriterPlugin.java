package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * M6-03 R03-02 Production-safe Capacitor plugin providing:
 * 1) Commit-backed SharedPreferences ("CapacitorStorage") set/remove executed atomically inside
 *    KanataDurableTxControl.control.lock + KanataDurableWriterCoordinator admission fence.
 * 2) Native WriterLease acquire/release for SecureCredentials spanning BOTH credential write
 *    and readback verification.
 *
 * Ordinary uninitialized APKs (controlRoot absent) incur zero side effects:
 * no control root creation, no Keystore key creation, canonical legacy storage unchanged.
 */
@CapacitorPlugin(name = "KanataDurableWriter")
public final class KanataDurableWriterPlugin extends Plugin {
    public static final String CAPACITOR_STORAGE_GROUP = "CapacitorStorage";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kanata-durable-writer");
        t.setDaemon(true);
        return t;
    });

    private static String extractCode(Throwable t) {
        if (t instanceof KanataDurableTxControl.TxControlException) {
            return ((KanataDurableTxControl.TxControlException) t).code;
        }
        String msg = t.getMessage();
        if (msg != null && msg.matches("[A-Z0-9_]{3,64}")) return msg;
        return "DURABLE_WRITE_FAILED";
    }

    @PluginMethod
    public void getPreference(PluginCall call) {
        final String key = call.getString("key");
        if (key == null) {
            call.reject("Must provide key", "INVALID_ARGUMENT");
            return;
        }
        WORKER.execute(() -> {
            try {
                SharedPreferences prefs = getContext().getSharedPreferences(CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
                String value = prefs.getString(key, null);
                JSObject out = new JSObject();
                // Match Capacitor Preferences: a missing key is represented as an explicit JSON null.
                out.put("value", value == null ? JSObject.NULL : value);
                call.resolve(out);
            } catch (Exception e) {
                call.reject(e.getMessage(), extractCode(e));
            }
        });
    }

    @PluginMethod
    public void setPreference(PluginCall call) {
        final String key = call.getString("key");
        final String value = call.getString("value");
        final JSObject exclusiveTx = call.getObject("exclusiveTx");
        if (key == null) {
            call.reject("Must provide key", "INVALID_ARGUMENT");
            return;
        }
        WORKER.execute(() -> {
            try {
                File root = KanataDurableTxControl.effectiveControlRoot(getContext());
                if (exclusiveTx != null) {
                    String txnId = exclusiveTx.getString("txnId", "");
                    String ownerId = exclusiveTx.getString("ownerId", "");
                    long epoch = exclusiveTx.optLong("epoch", 0L);
                    KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                            getContext(),
                            root,
                            txnId,
                            ownerId,
                            epoch,
                            "preference:exclusive-set:" + key,
                            CAPACITOR_STORAGE_GROUP,
                            false,
                            editor -> editor.putString(key, KanataP7ProviderSettingsBinding.checkWrite(getContext(),key,value)));
                } else {
                    KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                            getContext(),
                            root,
                            "preference:set:" + key,
                            CAPACITOR_STORAGE_GROUP,
                            false,
                            editor -> editor.putString(key, KanataP7ProviderSettingsBinding.checkWrite(getContext(),key,value)));
                }
                call.resolve();
            } catch (Exception e) {
                call.reject(e.getMessage(), extractCode(e));
            }
        });
    }

    @PluginMethod
    public void removePreference(PluginCall call) {
        final String key = call.getString("key");
        final JSObject exclusiveTx = call.getObject("exclusiveTx");
        if (key == null) {
            call.reject("Must provide key", "INVALID_ARGUMENT");
            return;
        }
        WORKER.execute(() -> {
            try {
                File root = KanataDurableTxControl.effectiveControlRoot(getContext());
                if (exclusiveTx != null) {
                    String txnId = exclusiveTx.getString("txnId", "");
                    String ownerId = exclusiveTx.getString("ownerId", "");
                    long epoch = exclusiveTx.optLong("epoch", 0L);
                    KanataDurableWriterCoordinator.commitSharedPreferencesForExclusiveTx(
                            getContext(),
                            root,
                            txnId,
                            ownerId,
                            epoch,
                            "preference:exclusive-remove:" + key,
                            CAPACITOR_STORAGE_GROUP,
                            false,
                            editor -> { KanataP7ProviderSettingsBinding.checkWrite(getContext(),key,null); editor.remove(key); });
                } else {
                    KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                            getContext(),
                            root,
                            "preference:remove:" + key,
                            CAPACITOR_STORAGE_GROUP,
                            false,
                            editor -> { KanataP7ProviderSettingsBinding.checkWrite(getContext(),key,null); editor.remove(key); });
                }
                call.resolve();
            } catch (Exception e) {
                call.reject(e.getMessage(), extractCode(e));
            }
        });
    }

    /** Fixed opaque AI credential reference only; no generic alias/key/plaintext. */
    @PluginMethod
    public void getAiCredentialReference(PluginCall call) {
        if(call.getData().length()!=0){call.reject("P7_PROVIDER_CONFIG_BINDING_REFUSED","P7_PROVIDER_CONFIG_BINDING_REFUSED");return;}
        WORKER.execute(()->{
            try{
                String reference=KanataP7ProviderSettingsBinding.credentialReference(getContext());
                JSObject out=new JSObject();out.put("credentialRef",reference==null?JSObject.NULL:reference);call.resolve(out);
            }catch(Exception denied){call.reject("P7_PROVIDER_CONFIG_BINDING_REFUSED","P7_PROVIDER_CONFIG_BINDING_REFUSED");}
        });
    }

    @PluginMethod
    public void acquireCredentialWriteLease(PluginCall call) {
        final String scope = call.getString("scope", "credential");
        final JSObject exclusiveTx = call.getObject("exclusiveTx");
        WORKER.execute(() -> {
            try {
                File root = KanataDurableTxControl.effectiveControlRoot(getContext());
                KanataDurableWriterCoordinator.WriterLease lease;
                if (exclusiveTx != null) {
                    String txnId = exclusiveTx.getString("txnId", "");
                    String ownerId = exclusiveTx.getString("ownerId", "");
                    long epoch = exclusiveTx.optLong("epoch", 0L);
                    lease = KanataDurableWriterCoordinator.acquireExclusiveCredentialLease(
                            getContext(), root, txnId, ownerId, epoch, "credential:" + scope);
                } else {
                    lease = KanataDurableWriterCoordinator.acquireCredentialLease(
                            getContext(), root, "credential:" + scope);
                }
                JSObject out = new JSObject();
                out.put("leaseId", lease.leaseId);
                out.put("scope", lease.scope);
                out.put("ownerId", lease.ownerId);
                out.put("activeGenerationId", lease.activeGenerationId);
                out.put("epoch", lease.epoch);
                out.put("barrierEpoch", lease.barrierEpoch);
                call.resolve(out);
            } catch (Exception e) {
                call.reject(e.getMessage(), extractCode(e));
            }
        });
    }

    @PluginMethod
    public void releaseCredentialWriteLease(PluginCall call) {
        final String leaseId = call.getString("leaseId", "");
        boolean released = KanataDurableWriterCoordinator.releaseLeaseById(leaseId);
        JSObject out = new JSObject();
        out.put("released", released);
        call.resolve(out);
    }

    @PluginMethod
    public void getAdmissionStatus(PluginCall call) {
        JSObject out = new JSObject();
        out.put("state", KanataDurableWriterCoordinator.getAdmissionState().name());
        out.put("barrierEpoch", KanataDurableWriterCoordinator.getBarrierEpoch());
        out.put("activeLeaseCount", KanataDurableWriterCoordinator.getActiveLeaseCount());
        call.resolve(out);
    }
}
