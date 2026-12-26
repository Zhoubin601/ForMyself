package com.yubin.formyself;

import android.content.Context;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import static com.yubin.formyself.KanataDurableTxControl.*;

/** Actual app-owned Settings native rotation. Reuses the durable M6/P7
 * prepare/decide/replay/retire implementation, not a companion fixture. */
final class KanataP7ProductRotationRunner {
    private KanataP7ProductRotationRunner(){}
    private static void need(boolean ok)throws Exception{if(!ok)throw new java.io.IOException("P7_PRODUCT_ROTATION_UNCONFIRMED");}
    private static AuthoritativeState state(Context c)throws Exception{return probe(c,defaultControlRoot(c),AndroidKeyStoreBackend.INSTANCE,FaultInjector.NONE);}
    private static RotationHeadBinding binding(Context c)throws Exception{return new RotationHeadBinding(state(c).headRecord);}
    static boolean productRotation(Context context,AuthoritativeState state){
        if(!KanataP7NativeChatPlugin.productBuild(context)||state==null||state.headRecord==null||state.installation==null)return false;
        var h=state.headRecord;
        return h.ownerId.startsWith("native-product-")&&ROTATION_TX_KIND.equals(h.kind)&&ROTATION_TX_SCOPE.equals(h.scope)
                &&h.participants.equals(java.util.List.of("auth","passwords","kanata-sqlite"));
    }
    static String recoveryPhase(Context context,AuthoritativeState state){
        if(!productRotation(context,state))return "";
        if("BLOCKED_ABORT_GATE".equals(state.recoveryAction)||"BLOCKED_ROLLBACK_PREPARED".equals(state.recoveryAction))return "PRODUCT_ROTATION_RECOVER_PREVIOUS";
        if(state.blocked&&("BLOCKED_REPLAY_PREVIOUS".equals(state.recoveryAction)||"BLOCKED_REPLAY_TARGET".equals(state.recoveryAction)
                ||"BLOCKED_FINALIZED_CLEANUP_PENDING".equals(state.recoveryAction)))
            return DIR_TARGET.equals(state.headRecord.decisionDirection)?"PRODUCT_ROTATION_RECOVER_TARGET":"PRODUCT_ROTATION_RECOVER_PREVIOUS";
        if("READY".equals(state.recoveryAction)&&productRotationPayloadPending(context,state))
            return DIR_TARGET.equals(state.headRecord.decisionDirection)?"PRODUCT_ROTATION_RECOVER_TARGET":"PRODUCT_ROTATION_RECOVER_PREVIOUS";
        return "";
    }
    private static long[] fence()throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        return new long[]{se,we};
    }
    static String rotate(Context context,char[] oldPassword,char[] replacement,BooleanSupplier live){
        try{
            need(KanataP7NativeChatPlugin.productBuild(context)&&live.getAsBoolean()&&oldPassword!=null&&replacement!=null
                    &&oldPassword.length>=4&&replacement.length>=4&&!Arrays.equals(oldPassword,replacement));
            var epochs=fence();RotationHeadBinding gate;
            try(var session=openAppOwnedProductSession(context,oldPassword,epochs[0],epochs[1],live)){
                need(session!=null);gate=session.beginProductRotationGate();
            }
            need(live.getAsBoolean());
            var candidate=KanataP7SettingsRotationPrepare.sealFromCurrentCredentialSlots(context,gate,oldPassword,replacement,live);
            var prepared=KanataP7SettingsRotationPrepare.prepareSealedCandidate(context,gate,oldPassword,replacement,candidate,live);
            need(live.getAsBoolean()&&KanataP7UnpublishedRotationSummary.decidePreparedTarget(context,new RotationHeadBinding(prepared),
                    oldPassword,replacement,live));
            return finish(context,replacement,live)?"COMPLETED":"RECOVERY_PENDING";
        }catch(Exception|LinkageError refused){return "RECOVERY_PENDING";}
    }
    static String recover(Context context,char[] password,BooleanSupplier live){
        try{
            need(KanataP7NativeChatPlugin.productBuild(context)&&live.getAsBoolean());
            fence();var observed=state(context);need(productRotation(context,observed));
            if("BLOCKED_ABORT_GATE".equals(observed.recoveryAction)||"BLOCKED_ROLLBACK_PREPARED".equals(observed.recoveryAction))
                need(KanataP7NativeAbortGate.decidePrevious(context,password,live));
            return finish(context,password,live)?"COMPLETED":"RECOVERY_PENDING";
        }catch(Exception|LinkageError refused){return "RECOVERY_PENDING";}
    }
    private static boolean finish(Context context,char[] password,BooleanSupplier live)throws Exception{
        var observed=state(context);need(productRotation(context,observed)&&live.getAsBoolean());
        var head=observed.headRecord;boolean target=DIR_TARGET.equals(head.decisionDirection);
        need(target||DIR_PREVIOUS.equals(head.decisionDirection));
        if(STATE_DECISION.equals(head.state)){
            if(target){
                need(KanataP7UnpublishedRotationSummary.replayPreparedSettingsTargetCredentials(context,password,binding(context),live));
                need(live.getAsBoolean()&&KanataP7UnpublishedRotationSummary.recordPreparedSettingsTargetVerification(context,password,binding(context),live));
                need(live.getAsBoolean()&&KanataP7UnpublishedRotationSummary.publishPreparedTargetCleanupPending(context,password,binding(context),live));
            }else if(head.abortOnly){
                need(KanataP7PreviousReplayDatabaseVerifier.verifyAndRecord(context,password,binding(context),live));
                need(live.getAsBoolean()&&KanataP7PreviousReplayFinalize.publishCleanupPending(context,password,binding(context),live));
            }else{
                need(KanataP7UnpublishedRotationSummary.verifyPreparedPreviousAndRecord(context,password,binding(context),live));
                need(live.getAsBoolean()&&KanataP7UnpublishedRotationSummary.publishPreparedPreviousCleanupPending(context,password,binding(context),live));
            }
        }
        observed=state(context);head=observed.headRecord;need(productRotation(context,observed)&&STATE_FINALIZED.equals(head.state)&&live.getAsBoolean());
        if(CLEANUP_PENDING.equals(head.cleanupStatus)){
            if(!head.cleanupCompletedParticipants.contains("kanata-sqlite")){
                boolean retired=target?KanataP7UnpublishedRotationSummary.retirePreparedTargetPrevious(context,password,binding(context),live):
                        head.abortOnly?KanataP7PreviousReplayCleanup.cleanNativePrevious(context,password,binding(context),live):
                        KanataP7UnpublishedRotationSummary.retirePreparedPreviousTarget(context,password,binding(context),live);
                need(retired);
            }
            observed=state(context);head=observed.headRecord;
            if(CLEANUP_PENDING.equals(head.cleanupStatus)){
                boolean confirmed=target?KanataP7UnpublishedRotationSummary.confirmPreparedTargetInstalledCredentials(context,password,binding(context),live):
                        head.abortOnly?KanataP7PreviousReplayCleanup.confirmRetainedCredentials(context,password,binding(context),live):
                        KanataP7UnpublishedRotationSummary.confirmPreparedPreviousRetainedCredentials(context,password,binding(context),live);
                need(confirmed);
            }
        }
        observed=state(context);head=observed.headRecord;
        need(productRotation(context,observed)&&!observed.blocked&&"READY".equals(observed.recoveryAction)
                &&KanataP7PersistedAuthProbe.verifyPersisted(context,password)
                &&KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context,password)&&live.getAsBoolean());
        if(!head.payloadId.isEmpty()&&productRotationPayloadPending(context,observed)){
            need(KanataP7UnpublishedRotationSummary.retireTerminalPreparedCredentialPayload(context,new RotationHeadBinding(head),new FaultInjector(){
                @Override public void beforeRename(String label)throws java.io.IOException{if(!live.getAsBoolean())throw new java.io.IOException("P7_ROTATION_REVOKED");}
                @Override public void beforeParentDirFsync(String label)throws java.io.IOException{if(!live.getAsBoolean())throw new java.io.IOException("P7_ROTATION_REVOKED");}
            }));
        }
        return live.getAsBoolean()&&isAppOwnedProductReady(context,state(context))
                &&KanataP7PersistedAuthProbe.verifyPersisted(context,password);
    }
}
