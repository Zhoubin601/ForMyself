package com.yubin.formyself;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import androidx.lifecycle.Lifecycle;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Actual Capacitor entry point for the disposable ordinary Android rehearsal.
 * Not registered in ordinary debug/release, isolated QA, or physical hardware.
 * No renderer password, key, path, SQL, sender or revision may open a store.
 */
@CapacitorPlugin(name = "KanataP7NativeChat")
public final class KanataP7NativeChatPlugin extends Plugin {
    private static final String DENIED = "P7_NATIVE_CHAT_UNAVAILABLE";
    private final ExecutorService preflight = Executors.newSingleThreadExecutor();
    // The activity main thread exclusively owns this host and pending adoption.
    private KanataP7OrdinaryNativeReadHost host;
    private KanataP7OrdinaryNativeReadHost retiringHost;
    private KanataP7OrdinaryEnrollmentHost enrollment,retiringEnrollment;
    private KanataP7OrdinaryLegacyMigrationHost legacyMigration,retiringLegacyMigration;
    private PluginCall pending;
    private KanataP7OrdinaryRestoreRecoveryHost recovery;
    private KanataP7OrdinaryRotationCeremonyHost rotation,retiringRotation;
    private KanataP7OrdinaryVaultEditorHost vault,retiringVault;
    private volatile long epoch;
    private volatile boolean destroyed;
    // The portable settings plugin owns the picker and its separate lifecycle.
    // The chat plugin reserves the native operation slot until that worker
    // has actually drained; normal chat revoke still clears all chat data.
    private volatile CardAdmission cardAdmission;
    private KanataP7OrdinaryCardCeremonyHost productCard;
    private PluginCall productCardCall;
    static final class CardAdmission {
        private final KanataP7NativeChatPlugin owner;
        private final KanataP7OrdinaryNativeReadHost chat;
        private final KanataP7OrdinaryRotationCeremonyHost rotation;
        private final KanataP7OrdinaryVaultEditorHost vault;
        private final java.util.concurrent.atomic.AtomicBoolean live=new java.util.concurrent.atomic.AtomicBoolean(true);
        private CardAdmission(KanataP7NativeChatPlugin owner,KanataP7OrdinaryNativeReadHost chat,
                              KanataP7OrdinaryRotationCeremonyHost rotation,KanataP7OrdinaryVaultEditorHost vault){
            this.owner=owner;this.chat=chat;this.rotation=rotation;this.vault=vault;
        }
        boolean active(){return live.get()&&!owner.destroyed&&owner.cardAdmission==this;}
        void awaitDrained()throws Exception{
            if(chat!=null)chat.awaitDrained(60,java.util.concurrent.TimeUnit.SECONDS);
            if(rotation!=null)rotation.awaitDrained();
            if(vault!=null)vault.awaitDrained();
            if(!active())throw new IllegalStateException(DENIED);
        }
        void release(){
            live.set(false);
            if(owner.cardAdmission==this)owner.cardAdmission=null;
        }
    }
    CardAdmission reserveCard(MainActivity main){
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()||!current(main)||pending!=null||host!=null
                ||recovery!=null||rotation!=null||vault!=null||enrollment!=null||legacyMigration!=null)throw new IllegalStateException(DENIED);
        var reserved=new CardAdmission(this,retiringHost,retiringRotation,retiringVault);
        cardAdmission=reserved;
        return reserved;
    }

    static boolean rehearsalBuild(Context context) {
        return context != null && BuildConfig.DEBUG && BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL
                && !BuildConfig.KANATA_M2_SYNTHETIC && !BuildConfig.KANATA_P7_SYNTHETIC
                && "com.yubin.formyself".equals(BuildConfig.APPLICATION_ID)
                && "com.yubin.formyself".equals(context.getPackageName())
                && Build.VERSION.SDK_INT == 34 && Build.PRODUCT.startsWith("sdk_gphone")
                && ("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
    }

    static boolean productBuild(Context context){
        return context!=null&&"com.yubin.formyself".equals(BuildConfig.APPLICATION_ID)
                &&KanataP7ProductActivePolicy.candidate(BuildConfig.DEBUG,BuildConfig.KANATA_PRODUCT_INTEGRATION,
                    BuildConfig.KANATA_M2_SYNTHETIC,BuildConfig.KANATA_P7_SYNTHETIC,
                    BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL,context.getPackageName());
    }

    static boolean nativeRotationIdentity(Context context){
        return context!=null&&(productBuild(context)||KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG,BuildConfig.KANATA_P7_SYNTHETIC,BuildConfig.KANATA_M2_SYNTHETIC,context.getPackageName()));
    }

    @PluginMethod public void mode(PluginCall call){
        if(call.getData().length()!=0){call.reject(DENIED);return;}
        Context context=getContext();
        if(productBuild(context))call.resolve(new JSObject().put("state","PRODUCT_INTEGRATION"));
        else if(rehearsalBuild(context))call.resolve(new JSObject().put("state","SIGNED_REHEARSAL"));
        else call.reject(DENIED);
    }

    private MainActivity activity() {
        return getActivity() instanceof MainActivity main ? main : null;
    }

    private boolean current(MainActivity main) {
        if (destroyed || cardAdmission!=null || retiringEnrollment!=null&&!retiringEnrollment.drained() || retiringLegacyMigration!=null&&!retiringLegacyMigration.drained() || main == null || main != activity() || (!rehearsalBuild(main)&&!productBuild(main))
                || main.isDestroyed() || main.isFinishing()
                || !main.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) return false;
        String url = getBridge().getWebView().getUrl();
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        return ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))
                && "localhost".equals(uri.getHost()) && uri.getPort() == -1
                && uri.getUserInfo() == null;
    }

    private static Context signedTestAssets(MainActivity main) throws Exception {
        if (!rehearsalBuild(main)) throw new IllegalStateException(DENIED);
        Context assets = main.createPackageContext("com.yubin.formyself.test", 0);
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(main, assets);
        return assets;
    }

    // Advisory UI readiness, not a grant. Recheck identity and finalized HEAD
    // anew in adopt and every authorized worker operation.
    @PluginMethod public void probe(PluginCall call) {
        MainActivity main = activity();
        if (main == null || call.getData().length() != 0) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main)) { call.reject(DENIED); return; }
            long observed = epoch;
            try {
                preflight.execute(() -> {
                    String status = "BLOCKED";
                    try {
                        Context assets = productBuild(main)?main.getApplicationContext():signedTestAssets(main);
                        var root = KanataDurableTxControl.defaultControlRoot(main);
                        var state = KanataDurableTxControl.probe(main, root, null, null);
                        if(productBuild(main)){
                            String recovery=KanataDurableTxControl.productPortableRestorePhase(main,state);
                            if(recovery.isEmpty())recovery=KanataP7ProductRotationRunner.recoveryPhase(main,state);
                            status=!recovery.isEmpty()?recovery:KanataDurableTxControl.isAppOwnedProductReady(main,state)?"PRODUCT_READY":
                                    KanataDurableTxControl.isProductEnrollmentFinalizable(main,state)?"PRODUCT_ENROLLMENT_FINALIZE":
                                    KanataDurableTxControl.productMigrationFinalizable(main,state)?"PRODUCT_LEGACY_FINALIZE":
                                    KanataP7OrdinaryLegacyMigrationHost.available(main,assets,true)?"PRODUCT_LEGACY_CANDIDATE_PRESENT":
                                    KanataP7OrdinaryLegacyMigrationHost.available(main,assets,false)?"PRODUCT_LEGACY_MIGRATION_AVAILABLE":
                                    KanataP7OrdinaryEnrollmentHost.advisoryFresh(main,assets)?"PRODUCT_FRESH_AVAILABLE":"BLOCKED";
                        }else if (state.blocked && state.headRecord != null) {
                            status = switch (state.reasonCode) {
                                case "P7_MIGRATED_RESTORE_FINALIZED_VETO", "P7_MIGRATED_ROTATION_FINALIZED_VETO" -> "REHEARSAL_READY";
                                case "P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO" ->
                                    KanataDurableTxControl.isFinalizedRepeatRestoreRehearsal(main,assets)?"REHEARSAL_REPEAT_RESTORED_READY":"BLOCKED";
                                case "P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO" ->
                                    KanataDurableTxControl.isFinalizedFreshRotationRehearsal(main,assets)?"REHEARSAL_FRESH_ROTATED_READY":"BLOCKED";
                                case "P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO" ->
                                    KanataDurableTxControl.isFinalizedFreshRestoreRehearsal(main,assets)?"REHEARSAL_FRESH_RESTORED_READY":"BLOCKED";
                                case "P7_ORDINARY_REHEARSAL_VETO" -> "REHEARSAL_FRESH_SEALED";
                                case "P7_ORDINARY_WRITER_PREPARED_VETO" -> "REHEARSAL_FRESH_WRITER_PREPARED";
                                case "P7_ORDINARY_ACTIVE_REHEARSAL_VETO" ->
                                    KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(main, assets) ? "REHEARSAL_FRESH_READY" : "BLOCKED";
                                case "P7_ORDINARY_LEGACY_MIGRATION_VETO" ->
                                    KanataDurableTxControl.isActiveMigratedConversationRehearsal(main, assets) ? "REHEARSAL_READY" :
                                    KanataP7OrdinaryLegacyMigrationHost.activationAvailable(main,assets)?"REHEARSAL_LEGACY_PUBLISHED":"BLOCKED";
                                case "P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO" -> "REHEARSAL_ROTATION_STAGED";
                                case "P7_ORDINARY_FIRSTGEN_ROTATION_PREPARED_VETO" -> "REHEARSAL_ROTATION_PREPARED";
                                case "P7_ORDINARY_FIRSTGEN_ROTATION_DECIDED_VETO" -> "REHEARSAL_ROTATION_DECIDED";
                                case "P7_MIGRATED_RESTORE_PREPARED_VETO", "P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO", "P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO" -> "REHEARSAL_RESTORE_PREPARED";
                                case "P7_MIGRATED_RESTORE_DECIDED_VETO", "P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO" -> "REHEARSAL_RESTORE_DECIDED";
                                default -> "BLOCKED";
                            };
                        }else if(state.headRecord==null&&KanataP7OrdinaryEnrollmentHost.advisoryFresh(main,assets)){
                            status="REHEARSAL_FRESH_ENROLLMENT_AVAILABLE";
                        }else if(state.headRecord==null&&KanataP7OrdinaryLegacyMigrationHost.available(main,assets,false)){
                            status="REHEARSAL_LEGACY_MIGRATION_AVAILABLE";
                        }else if(state.headRecord==null&&KanataP7OrdinaryLegacyMigrationHost.available(main,assets,true)){
                            status="REHEARSAL_LEGACY_CANDIDATE_PRESENT";
                        }
                    } catch (Exception | LinkageError refused) { status = "BLOCKED"; }
                    final String positive = status;
                    main.runOnUiThread(() -> {
                        if (epoch != observed || !current(main)) { call.reject(DENIED); return; }
                        call.resolve(new JSObject().put("state", positive));
                    });
                });
            } catch (RuntimeException refused) { call.reject(DENIED); }
        });
    }

    @PluginMethod public void enrollFresh(PluginCall call){enrollmentOperation(call,false);}
    @PluginMethod public void activateFresh(PluginCall call){enrollmentOperation(call,true);}
    private void enrollmentOperation(PluginCall call,boolean activation){
        MainActivity main=activity();
        if(main==null||call.getData().length()!=0){call.reject(DENIED);return;}
        main.runOnUiThread(()->{
            if(!current(main)||pending!=null||host!=null||enrollment!=null||recovery!=null||rotation!=null||vault!=null
                    ||retiringHost!=null||retiringRotation!=null||retiringVault!=null){call.reject(DENIED);return;}
            final long started=++epoch;pending=call;
            try{
                Context assets=productBuild(main)?main.getApplicationContext():signedTestAssets(main);
                var bound=activation?KanataP7OrdinaryEnrollmentHost.startActivation(main,assets):KanataP7OrdinaryEnrollmentHost.start(main,assets);
                enrollment=bound;
                bound.result().whenComplete((state,error)->main.runOnUiThread(()->{
                    if(pending!=call||epoch!=started||enrollment!=bound)return;
                    pending=null;enrollment=null;retiringEnrollment=bound;
                    if(error!=null||state==null||!current(main)){call.reject(DENIED);return;}
                    call.resolve(new JSObject().put("state",state));
                }));
            }catch(Exception|LinkageError denied){rejectPending(call,started);}
        });
    }

    @PluginMethod public void stageLegacyMigration(PluginCall call){legacyMigrationOperation(call,false,false);}
    @PluginMethod public void publishLegacyMigration(PluginCall call){legacyMigrationOperation(call,true,false);}
    @PluginMethod public void activateLegacyMigration(PluginCall call){legacyMigrationOperation(call,false,true);}
    private void legacyMigrationOperation(PluginCall call,boolean publish,boolean activate){
        MainActivity main=activity();
        if(main==null||call.getData().length()!=0){call.reject(DENIED);return;}
        main.runOnUiThread(()->{
            if(!current(main)||pending!=null||host!=null||enrollment!=null||legacyMigration!=null||recovery!=null||rotation!=null||vault!=null
                    ||retiringHost!=null||retiringRotation!=null||retiringVault!=null){call.reject(DENIED);return;}
            final long started=++epoch;pending=call;
            try{
                var bound=KanataP7OrdinaryLegacyMigrationHost.start(main,productBuild(main)?main.getApplicationContext():signedTestAssets(main),publish,activate);
                legacyMigration=bound;
                bound.result().whenComplete((state,error)->main.runOnUiThread(()->{
                    if(pending!=call||epoch!=started||legacyMigration!=bound)return;
                    pending=null;legacyMigration=null;retiringLegacyMigration=bound;
                    if(error!=null||state==null||!current(main)){call.reject(DENIED);return;}
                    call.resolve(new JSObject().put("state",state));
                }));
            }catch(Exception|LinkageError denied){rejectPending(call,started);}
        });
    }

    @PluginMethod public void restoreRecovery(PluginCall call) {
        MainActivity main = activity();
        if(main!=null&&productBuild(main)){productRestoreRecovery(main,call);return;}
        if (main == null) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main) || call.getData().length() != 0 || pending != null || host != null || recovery != null || vault!=null || (retiringVault!=null&&!retiringVault.isDrained())) {
                call.reject(DENIED); return;
            }
            long started = ++epoch;
            pending = call;
            try {
                recovery = KanataP7OrdinaryRestoreRecoveryHost.start(main, signedTestAssets(main));
                recovery.result().whenComplete((state, error) -> main.runOnUiThread(() -> {
                    if (pending != call || epoch != started) return;
                    pending = null; recovery = null;
                    if (error != null || state == null || !current(main)) call.reject(DENIED);
                    else call.resolve(new JSObject().put("state", state));
                }));
            } catch (Exception | LinkageError refused) { rejectPending(call, started); }
        });
    }

    private void productRestoreRecovery(MainActivity main,PluginCall call){
        main.runOnUiThread(()->{
            if(!productBuild(main)||!KanataP7ProductionPortableProfile.available()||call.getData().length()!=0||!current(main)
                    ||pending!=null||host!=null||enrollment!=null||legacyMigration!=null||rotation!=null||vault!=null||recovery!=null){
                call.reject(DENIED);return;
            }
            long started=++epoch;pending=call;
            final var retired=retiringHost;final var retiredRotation=retiringRotation;final var retiredVault=retiringVault;
            java.util.function.BooleanSupplier live=()->!destroyed&&epoch==started&&!main.isFinishing()&&!main.isDestroyed()
                    &&main.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
            java.util.function.Consumer<String> finish=value->main.runOnUiThread(()->{
                if(pending!=call||epoch!=started)return;
                pending=null;if(!live.getAsBoolean())call.reject(DENIED);else call.resolve(new JSObject().put("state",value));
            });
            try{preflight.execute(()->{
                try{
                    if(retired!=null)retired.awaitDrained(60,java.util.concurrent.TimeUnit.SECONDS);
                    if(retiredRotation!=null)retiredRotation.awaitDrained();if(retiredVault!=null)retiredVault.awaitDrained();
                    if(!live.getAsBoolean())throw new java.io.IOException(DENIED);
                    var context=main.getApplicationContext();
                    var state=KanataDurableTxControl.probe(context,KanataDurableTxControl.defaultControlRoot(context),null,null);
                    String phase=KanataDurableTxControl.productPortableRestorePhase(context,state);
                    if(phase.isEmpty()||state.headRecord==null)throw new java.io.IOException(DENIED);
                    String expected=state.headRecord.recordDigest;
                    java.util.function.Consumer<Boolean> authenticate=target->{
                        if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                        KanataNativePasswordDialog.show(main,target?"验证主密码，确认启用所选备份":"验证主密码，核对恢复状态",borrowed->{
                            if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                            char[] owned=borrowed.clone();
                            try{preflight.execute(()->{
                                try{
                                    KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                                    KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                                    KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                                    finish.accept(KanataDurableTxControl.confirmProductPortableRestore(context,owned,expected,target,se,we,live));
                                }catch(Exception|LinkageError denied){finish.accept("RECOVERY_PENDING");}
                                finally{java.util.Arrays.fill(owned,'\0');}
                            });}catch(RuntimeException denied){java.util.Arrays.fill(owned,'\0');finish.accept("RECOVERY_PENDING");}
                        },()->finish.accept("CANCELLED"));
                    };
                    main.runOnUiThread(()->{
                        if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                        if("PRODUCT_RESTORE_PREPARED".equals(phase)){
                            var choose=new android.app.AlertDialog.Builder(main).setTitle("恢复已准备，尚未切换")
                                    .setMessage("确认启用已核验备份，或保留当前原库。两者都需主密码。")
                                    .setPositiveButton("启用备份",(d,w)->authenticate.accept(true))
                                    .setNeutralButton("保留原库",(d,w)->authenticate.accept(false))
                                    .setNegativeButton("暂不处理",(d,w)->finish.accept("CANCELLED"))
                                    .setOnCancelListener(d->finish.accept("CANCELLED")).create();
                            if(choose.getWindow()!=null)choose.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
                            choose.show();
                        }else authenticate.accept(false);
                    });
                }catch(Exception|LinkageError denied){finish.accept("RECOVERY_PENDING");}
            });}catch(RuntimeException denied){finish.accept("RECOVERY_PENDING");}
        });
    }

    private void productRotation(MainActivity main,PluginCall call){
        main.runOnUiThread(()->{
            if(!productBuild(main)||call.getData().length()!=0||!current(main)||pending!=null||host!=null||enrollment!=null||legacyMigration!=null||rotation!=null||vault!=null||recovery!=null){
                call.reject(DENIED);return;}
            long started=++epoch;pending=call;
            final var retired=retiringHost;
            java.util.function.BooleanSupplier live=()->!destroyed&&epoch==started&&!main.isFinishing()&&!main.isDestroyed()
                    &&main.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
            java.util.function.Consumer<String> finish=state->main.runOnUiThread(()->{
                if(pending!=call||epoch!=started)return;
                pending=null;
                if(!live.getAsBoolean()){call.reject(DENIED);return;}
                call.resolve(new JSObject().put("state",state));
            });
            try{preflight.execute(()->{
                try{
                    if(retired!=null)retired.awaitDrained(30,java.util.concurrent.TimeUnit.SECONDS);
                    if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                    var context=main.getApplicationContext();
                    var observed=KanataDurableTxControl.probe(context,KanataDurableTxControl.defaultControlRoot(context),null,null);
                    String phase=KanataP7ProductRotationRunner.recoveryPhase(context,observed);
                    if(!phase.isEmpty()){
                        main.runOnUiThread(()->{
                            if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                            KanataNativePasswordDialog.show(main,phase.endsWith("TARGET")?"使用已选择的新密码继续改密":"验证旧密码，处理未决改密",borrowed->{
                                if(!live.getAsBoolean()){finish.accept("RECOVERY_PENDING");return;}
                                char[] owned=borrowed.clone();
                                try{preflight.execute(()->{
                                    try{finish.accept(KanataP7ProductRotationRunner.recover(context,owned,live));}
                                    finally{java.util.Arrays.fill(owned,'\0');}
                                });}catch(RuntimeException denied){java.util.Arrays.fill(owned,'\0');finish.accept("RECOVERY_PENDING");}
                            },()->finish.accept("CANCELLED"));
                        });
                    }else if(KanataDurableTxControl.isAppOwnedProductReady(context,observed)){
                        var outcome=new java.util.concurrent.atomic.AtomicReference<>("RECOVERY_PENDING");
                        KanataP7SettingsRotationDialog.show(main,preflight,()->{if(!live.getAsBoolean())throw new java.io.IOException("P7_ROTATION_REVOKED");},
                                (oldPassword,replacement,guard)->outcome.set(KanataP7ProductRotationRunner.rotate(context,oldPassword,replacement,()->{
                                    try{guard.assertCurrent();return live.getAsBoolean();}catch(Exception denied){return false;}
                                })),disposition->finish.accept(disposition==KanataP7SettingsRotationDialog.Disposition.CANCELLED_BEFORE_HANDOFF?"CANCELLED":outcome.get()));
                    }else finish.accept("RECOVERY_PENDING");
                }catch(Exception|LinkageError denied){finish.accept("RECOVERY_PENDING");}
            });}catch(RuntimeException denied){finish.accept("RECOVERY_PENDING");}
        });
    }

    @PluginMethod public void importProductCard(PluginCall call){
        MainActivity main=activity();
        if(main==null||!productBuild(main)||call.getData().length()!=0){call.reject(DENIED);return;}
        main.runOnUiThread(()->{
            if(!current(main)||productCard!=null||productCardCall!=null){call.reject(DENIED);return;}
            CardAdmission admission=null;
            try{
                admission=reserveCard(main);
                final var reserved=admission;
                var bound=KanataP7OrdinaryCardCeremonyHost.start(main,main.getApplicationContext(),reserved);
                productCard=bound;productCardCall=call;
                bound.result().whenComplete((receipt,error)->{
                    try{
                        preflight.execute(()->{
                            boolean drained=false;
                            try{bound.awaitDrained();drained=true;}catch(Exception refused){}
                            final boolean stopped=drained;
                            main.runOnUiThread(()->{
                                if(productCard!=bound||productCardCall!=call)return;
                                productCardCall=null;
                                if(!stopped){call.reject(DENIED);return;}
                                productCard=null;reserved.release();
                                if(error!=null||receipt==null||!current(main)){call.reject(DENIED);return;}
                                call.resolve(new JSObject().put("state","IMPORTED"));
                            });
                        });
                    }catch(RuntimeException refused){main.runOnUiThread(()->{
                        if(productCardCall==call){productCardCall=null;call.reject(DENIED);}
                    });}
                });
            }catch(Exception|LinkageError refused){
                if(admission!=null)admission.release();
                productCard=null;productCardCall=null;call.reject(DENIED);
            }
        });
    }

    @PluginMethod public void rotationCeremony(PluginCall call) {
        MainActivity main=activity();
        if(main==null){call.reject(DENIED);return;}
        if(productBuild(main)){productRotation(main,call);return;}
        main.runOnUiThread(()->{
            if(!current(main)||call.getData().length()!=0||pending!=null||host!=null||recovery!=null||rotation!=null||vault!=null){
                call.reject(DENIED);return;
            }
            long started=++epoch;pending=call;
            try{
                var bound=KanataP7OrdinaryRotationCeremonyHost.start(main,signedTestAssets(main),retiringHost,retiringRotation,retiringVault);
                rotation=bound;
                bound.result().whenComplete((state,error)->main.runOnUiThread(()->{
                    if(pending!=call||epoch!=started||rotation!=bound)return;
                    pending=null;rotation=null;retiringRotation=bound;
                    if(error!=null||state==null||!current(main))call.reject(DENIED);
                    else call.resolve(new JSObject().put("state",state));
                }));
            }catch(Exception|LinkageError refused){rejectPending(call,started);}
        });
    }

    @PluginMethod public void vaultEditor(PluginCall call) { vaultEditor(call,false); }
    @PluginMethod public void vaultManage(PluginCall call) { vaultEditor(call,true); }
    private void vaultEditor(PluginCall call,boolean manage) {
        MainActivity main=activity();
        if(main==null){call.reject(DENIED);return;}
        main.runOnUiThread(()->{
            if(!current(main)||call.getData().length()!=0||pending!=null||host!=null||recovery!=null||rotation!=null||vault!=null){
                call.reject(DENIED);return;
            }
            long started=++epoch;pending=call;
            try{
                var bound=KanataP7OrdinaryVaultEditorHost.start(main,productBuild(main)?main.getApplicationContext():signedTestAssets(main),retiringHost,retiringRotation,retiringVault,manage);
                vault=bound;
                bound.result().whenComplete((state,error)->main.runOnUiThread(()->{
                    if(pending!=call||epoch!=started||vault!=bound)return;
                    pending=null;vault=null;retiringVault=bound;
                    if(error!=null||(!"SAVED".equals(state)&&!(productBuild(main)&&manage&&"VIEWED".equals(state)))||!current(main))call.reject(DENIED);
                    else call.resolve(new JSObject().put("state",state));
                }));
            }catch(Exception|LinkageError refused){rejectPending(call,started);}
        });
    }

    @PluginMethod public void adopt(PluginCall call) {
        MainActivity main = activity();
        if (main == null) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main) || call.getData().length() != 0 || pending != null || host != null) {
                call.reject(DENIED); return;
            }
            final long started = ++epoch;
            pending = call;
            var retiring = retiringHost;
            var retiredRotation=retiringRotation;
            var retiredVault=retiringVault;
            try {
                preflight.execute(() -> {
                    Context assets;
                    long sqliteEpoch, writerEpoch;
                    try {
                        if (retiring != null) retiring.awaitDrained(60, java.util.concurrent.TimeUnit.SECONDS);
                        if (retiredRotation != null) retiredRotation.awaitDrained();
                        if (retiredVault != null) retiredVault.awaitDrained();
                        assets = productBuild(main)?main.getApplicationContext():signedTestAssets(main);
                        if (!KanataDurableTxControl.isFinalizedRepeatRestoreRehearsal(main,assets)
                                && !KanataDurableTxControl.isFinalizedFreshRotationRehearsal(main,assets)
                                && !KanataDurableTxControl.isFinalizedFreshRestoreRehearsal(main,assets)
                                && !KanataDurableTxControl.isFinalizedMigratedRestoreRehearsal(main, assets)
                                && !KanataDurableTxControl.isFinalizedMigratedRotationRehearsal(main, assets)
                                && !KanataDurableTxControl.isActiveMigratedConversationRehearsal(main, assets)
                                && !KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(main, assets))
                            throw new IllegalStateException(DENIED);
                        if (destroyed || epoch != started) throw new IllegalStateException(DENIED);
                        KanataSqlitePlugin.closeAdmission();
                        sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
                        KanataDurableWriterCoordinator.closeAdmission();
                        writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
                        KanataSqlitePlugin.drainAndRevokeAllInstances();
                        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                    } catch (Exception | LinkageError refused) {
                        main.runOnUiThread(() -> rejectPending(call, started)); return;
                    }
                    main.runOnUiThread(() -> {
                        if (pending != call || epoch != started || !current(main)) {
                            rejectPending(call, started); return;
                        }
                        try {
                            if (retiringHost == retiring) retiringHost = null;
                            if (retiringRotation==retiredRotation)retiringRotation=null;
                            if (retiringVault==retiredVault)retiringVault=null;
                            host = new KanataP7OrdinaryNativeReadHost(main, assets, true, sqliteEpoch, writerEpoch);
                            var adoption = host.adoptCommandSession();
                            if (adoption == null) { rejectPending(call, started); return; }
                            adoption.response().whenComplete((receipt, error) -> main.runOnUiThread(() -> {
                                if (pending != call || epoch != started) return;
                                if (error != null || receipt == null || !current(main)) {
                                    rejectPending(call, started); return;
                                }
                                pending = null;
                                call.resolve(wire(receipt));
                            }));
                        } catch (Exception | LinkageError refused) { rejectPending(call, started); }
                    });
                });
            } catch (RuntimeException refused) { rejectPending(call, started); }
        });
    }

    @PluginMethod public void execute(PluginCall call) {
        MainActivity main = activity();
        if (main == null) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> {
            if (!current(main) || pending != null || host == null) { call.reject(DENIED); return; }
            final Map<String, Object> request;
            try {
                JSONObject data = call.getData();
                if (data.length() != 2) throw new IllegalArgumentException();
                request = Map.of("session", leaf(data.getJSONObject("session")), "command", leaf(data.getJSONObject("command")));
            } catch (Exception malformed) { call.reject(DENIED); return; }
            var bound = host;
            long started = epoch;
            bound.dispatchCommand(request).whenComplete((reply, error) -> main.runOnUiThread(() -> {
                if (error != null || reply == null || host != bound || epoch != started || !current(main)) {
                    // A native refusal may mean a source committed but its reply was lost.
                    // Never replay; the caller must reconcile via fresh authenticated read.
                    if (host == bound && epoch == started) revokeNow();
                    call.reject(DENIED); return;
                }
                call.resolve(wire(reply));
            }));
        });
    }

    @PluginMethod public void configureProductProvider(PluginCall call){
        MainActivity main=activity();
        if(main==null||!productBuild(main)||call.getData().length()!=0){call.reject(DENIED);return;}
        main.runOnUiThread(()->{
            if(!current(main)||pending!=null||host==null){call.reject(DENIED);return;}
            var bound=host;long started=epoch;
            bound.configureProductProvider().whenComplete((state,error)->main.runOnUiThread(()->{
                if(host!=bound||epoch!=started||!current(main)){call.reject(DENIED);return;}
                // Native setting commits change the authenticated preference
                // pin. Always retire this session before the renderer continues.
                revokeNow();
                if(error!=null||state==null){call.reject(DENIED);return;}
                call.resolve(new JSObject().put("state",state));
            }));
        });
    }

    @PluginMethod public void revoke(PluginCall call) {
        MainActivity main = activity();
        if (main == null || call.getData().length() != 0) { call.reject(DENIED); return; }
        main.runOnUiThread(() -> { revokeNow(); call.resolve(); });
    }

    private static Map<String, Object> leaf(JSONObject values) throws Exception {
        if (values.length() > 6) throw new IllegalArgumentException();
        var result = new LinkedHashMap<String, Object>();
        var iterator = values.keys();
        while (iterator.hasNext()) {
            String key = iterator.next();
            Object value = values.get(key);
            if (!(value instanceof String) && !(value instanceof Number)) throw new IllegalArgumentException();
            result.put(key, value);
        }
        return result;
    }

    private static JSObject wire(Map<String, Object> response) {
        var result = new JSObject();
        for (var entry : response.entrySet()) result.put(entry.getKey(), JSONObject.wrap(entry.getValue()));
        return result;
    }

    private void rejectPending(PluginCall call, long started) {
        if (pending != call || epoch != started) return;
        pending = null; revokeNow(); call.reject(DENIED);
    }

    private void revokeNow() {
        ++epoch;
        var awaiting = pending; pending = null;
        var migrating=legacyMigration;legacyMigration=null;
        if(migrating!=null){retiringLegacyMigration=migrating;migrating.close();}
        var enrolling=enrollment;enrollment=null;
        if(enrolling!=null){retiringEnrollment=enrolling;enrolling.close();}
        var restore = recovery; recovery = null;
        if (restore != null) restore.close();
        var editing=vault;vault=null;
        if(editing!=null){retiringVault=editing;editing.close();}
        var rotating=rotation;rotation=null;
        if(rotating!=null){retiringRotation=rotating;rotating.close();}
        var old = host; host = null;
        if (old != null) { retiringHost = old; old.close(); }
        if (awaiting != null) awaiting.reject(DENIED);
    }

    @Override protected void handleOnPause() {
        MainActivity main = activity();
        if (main != null) main.runOnUiThread(this::revokeNow);
    }

    @Override protected void handleOnDestroy() {
        MainActivity main = activity();
        if (main != null) main.runOnUiThread(() -> {
            destroyed = true;
            var ceremony=productCard;productCard=null;if(ceremony!=null)ceremony.close();
            var cardCall=productCardCall;productCardCall=null;if(cardCall!=null)cardCall.reject(DENIED);
            var card=cardAdmission;if(card!=null)card.release();revokeNow();
        });
        preflight.shutdownNow();
    }
}
