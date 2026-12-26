package com.yubin.formyself;

import android.app.AlertDialog;
import android.app.Application;
import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import java.util.Arrays;
import java.util.Map;
import org.json.JSONObject;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Native foreground admission for the disposable ordinary enrollment rehearsal.
 * No plugin registration or production authority. A pause permanently revokes this instance.
 */
final class KanataP7OrdinaryNativeReadHost implements AutoCloseable, Application.ActivityLifecycleCallbacks {
    record Prompt(AlertDialog dialog, CompletableFuture<Boolean> authenticated) {}
    private final MainActivity activity;
    private final Context context, testAssets;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicBoolean closeFailed = new AtomicBoolean(false);
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    // Only the worker touches the authenticated connection.
    private KanataDurableTxControl.OrdinaryEnrollmentReadSession session;
    private KanataDurableTxControl.ProductActiveConversationSession productSession;
    private final boolean productMode;
    private KanataDurableTxControl.MigratedConversationSession migratedSession;
    private KanataDurableTxControl.RotatedConversationSession rotatedSession;
    private KanataDurableTxControl.OrdinaryActiveConversationSession freshSession;
    private KanataDurableTxControl.FreshRestoredConversationSession freshRestoredSession;
    // Worker-confined, one-use synthetic reply ticket. The native plan/credentials
    // never cross to the page. The session itself separately binds plan identity.
    private KanataP7NativePreparedSourceSave.Plan preparedSource;
    private KanataP7NativePrivateReply.Plan replyPlan;
    private String replyTicket;
    private long replyDeadline;
    private KanataP7NativeReplyContextRehearsal.UiPrepared fullReply;
    private KanataP7NativeProviderAttempt.Attempt pendingProvider,lastProvider;
    private String replyDispatchChecked,replyDispatchedAttempt;
    private int providerAttempts;
    private KanataP7SignedProviderUiFixture providerUiFixture;
    private KanataP7NativeConfiguredReplyOwner productProvider;
    // Separate worker-only ticket for a role reminder; no conversation
    // message, raw life record or memory is persisted by this ceremony.
    private KanataP7NativeRoleReminder.Plan reminderPlan;
    private KanataP7NativeWeightInsight.Plan weightPlan;
    private KanataP7NativeAdditionalLifeInsight.Plan additionalPlan;
    private KanataP7NativeRecurringLifeInsight.Plan recurringPlan;
    private KanataP7NativeAggregateLifeInsight.Plan aggregatePlan;
    private String weightDispatchedAttempt,weightDispatchCheckedAttempt;
    private String reminderTicket;
    private long reminderDeadline;
    private KanataP7NativeProviderAttempt.Attempt reminderPending,reminderLast;
    private int reminderAttempts;
    private KanataP7NativeReplyContextRehearsal.GroupFixtureWrite groupSelected;
    private KanataP7NativeReplyContextRehearsal.GroupRolePrepared groupPrepared;
    private final java.util.ArrayList<String> groupPrefix=new java.util.ArrayList<>();
    private final KanataP7PostReplyOrganizerQueue postReplyOrganizers=new KanataP7PostReplyOrganizerQueue();

    private KanataP7NativeEventReview.State eventReview;
    private KanataP7NativeCandidateReview.State candidateReview;
    private KanataP7NativeMemoryReviewState memoryReview;

    private final boolean commandMode;
    private final long sqliteEpoch, writerEpoch;
    // Main-thread only.
    private boolean pending, admitted;
    private AlertDialog dialog;
    private CompletableFuture<Boolean> attempt;
    private static final java.util.concurrent.atomic.AtomicLong COMMAND_REVISION = new java.util.concurrent.atomic.AtomicLong();
    private Map<String, Object> commandReceipt;
    private volatile long commandDeadline;
    private boolean commandBusy;
    record CommandAdoption(AlertDialog dialog, CompletableFuture<Map<String, Object>> response) {}


    KanataP7OrdinaryNativeReadHost(MainActivity activity, Context testAssets) throws Exception {
        this(activity, testAssets, false, -1, -1);
    }

    KanataP7OrdinaryNativeReadHost(MainActivity activity, Context testAssets, boolean commandMode,
            long sqliteEpoch, long writerEpoch) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null
                || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED))
            throw new IllegalStateException("P7_ORDINARY_HOST_NOT_RESUMED");
        productMode=KanataP7NativeChatPlugin.productBuild(activity)&&testAssets==activity.getApplicationContext();
        if(!productMode)KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(activity, testAssets);
        if(productMode&&!commandMode)throw new IllegalStateException("P7_PRODUCT_COMMAND_MODE_REQUIRED");
        this.activity = activity; this.context = activity.getApplicationContext(); this.testAssets = testAssets;
        this.commandMode = commandMode; this.sqliteEpoch = sqliteEpoch; this.writerEpoch = writerEpoch;
        activity.getApplication().registerActivityLifecycleCallbacks(this);
    }

    private boolean foreground() {
        return Looper.myLooper() == Looper.getMainLooper() && live.get()
                && !closeFailed.get() && !activity.isFinishing() && !activity.isDestroyed()
                && activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private boolean workerCurrent() {
        long deadline = commandDeadline;
        return live.get() && (deadline == 0 || android.os.SystemClock.elapsedRealtime() < deadline);
    }

    Prompt prompt() {
        if (!foreground() || pending || admitted) return null;
        pending = true;
        var result = new CompletableFuture<Boolean>();
        attempt = result;
        try {
            dialog = KanataNativePasswordDialog.show(activity, "解锁本地会话", borrowed -> {
                if (!foreground() || borrowed.length < 4 || borrowed.length > 1024) {
                    finishAttempt(result, false); return;
                }
                char[] owned = borrowed.clone();
                try {
                    worker.execute(() -> {
                        boolean opened = false;
                        try {
                            if (live.get()) {
                                if(productMode){
                                    productSession=KanataDurableTxControl.openAppOwnedProductSession(context,owned,sqliteEpoch,writerEpoch,this::workerCurrent);
                                }else if (commandMode) {
                                    if (KanataDurableTxControl.isFinalizedRepeatRestoreRehearsal(context,testAssets))
                                        freshRestoredSession=KanataDurableTxControl.openRepeatRestoredNativeHost(
                                                context,testAssets,owned,sqliteEpoch,writerEpoch,this::workerCurrent,null);
                                    else if (KanataDurableTxControl.isFinalizedFreshRotationRehearsal(context,testAssets))
                                        freshRestoredSession=KanataDurableTxControl.openFreshRotatedConversationSession(
                                                context,testAssets,owned,sqliteEpoch,writerEpoch,this::workerCurrent,null,null);
                                    else if (KanataDurableTxControl.isFinalizedFreshRestoreRehearsal(context,testAssets))
                                        freshRestoredSession=KanataDurableTxControl.openFreshRestoredConversationSession(
                                                context,testAssets,owned,sqliteEpoch,writerEpoch,this::workerCurrent);
                                    else if (KanataDurableTxControl.isFinalizedMigratedRestoreRehearsal(context, testAssets))
                                        rotatedSession = KanataDurableTxControl.openRestoredConversationSession(
                                                context, testAssets, owned, sqliteEpoch, writerEpoch, this::workerCurrent);
                                    else if (KanataDurableTxControl.isFinalizedMigratedRotationRehearsal(context, testAssets))
                                        rotatedSession = KanataDurableTxControl.openRotatedConversationSession(
                                                context, testAssets, owned, sqliteEpoch, writerEpoch, this::workerCurrent);
                                    else if (KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(context, testAssets))
                                        freshSession = KanataDurableTxControl.openOrdinaryActiveConversationSession(
                                                context, testAssets, owned, sqliteEpoch, writerEpoch, this::workerCurrent);
                                    else migratedSession = KanataDurableTxControl.openMigratedConversationSession(
                                            context, testAssets, owned, sqliteEpoch, writerEpoch, this::workerCurrent);
                                }
                                else session = KanataDurableTxControl.openOrdinaryEnrollmentReadSession(
                                        context, testAssets, owned);
                            }
                            opened = live.get() && (commandMode ? productSession != null || migratedSession != null || rotatedSession != null || freshSession != null || freshRestoredSession != null : session != null);
                        } catch (Exception | LinkageError refused) {
                            opened = false;
                        } finally {
                            Arrays.fill(owned, '\0');
                            if (!opened) releaseWorkerSession();
                            boolean answer = opened;
                            main.post(() -> finishAttempt(result, answer));
                        }
                    });
                } catch (RuntimeException rejected) {
                    Arrays.fill(owned, '\0');
                    finishAttempt(result, false);
                }
            }, () -> finishAttempt(result, false));
            return new Prompt(dialog, result);
        } catch (RuntimeException refused) {
            finishAttempt(result, false);
            return null;
        }
    }

    private void finishAttempt(CompletableFuture<Boolean> answer, boolean accepted) {
        if (attempt != answer) { answer.complete(false); return; }
        pending = false; dialog = null; attempt = null;
        admitted = accepted && foreground() && !answer.isCancelled();
        if (!admitted && accepted && live.get()) worker.execute(this::releaseWorkerSession);
        answer.complete(admitted);
    }

    CompletableFuture<Map<String, Object>> read(KanataP7NativeChatCommand.Request request) {
        if (request == null || request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION)
            return CompletableFuture.completedFuture(null);
        return executeCommand(request);
    }

    private CompletableFuture<Map<String, Object>> executeCommand(KanataP7NativeChatCommand.Request request) {
        var result = new CompletableFuture<Map<String, Object>>();
        if (!foreground() || !admitted || request == null
                || (!commandMode && request.kind() != KanataP7NativeChatCommand.Kind.READ_CONVERSATION)) {
            result.complete(null); return result;
        }
        final Map<String,Object> nativeReceipt=commandReceipt;
        worker.execute(() -> {
            Map<String, Object> value = null;
            boolean groupDiagnostic = KanataP7NativeChatCommand.isGroupReply(request)
                    || (groupSelected!=null && request.kind()==KanataP7NativeChatCommand.Kind.READ_CONVERSATION);
            long groupStarted = android.os.SystemClock.elapsedRealtime();
            if(groupDiagnostic)android.util.Log.i("P7GroupReply","start "+request.kind().name()+" prefix="+groupPrefix.size());
            try {
                if (live.get() && !result.isCancelled()) {
                    if(preparedSource!=null&&!java.util.Set.of(KanataP7NativeChatCommand.Kind.COMMIT_SOURCE_SEND,
                            KanataP7NativeChatCommand.Kind.CANCEL_SOURCE_SEND,KanataP7NativeChatCommand.Kind.INSPECT_SOURCE_SEND,
                            KanataP7NativeChatCommand.Kind.INSPECT_PENDING_SOURCE_SEND,KanataP7NativeChatCommand.Kind.READ_CONVERSATION).contains(request.kind()))
                        throw new IllegalStateException("P7_PREPARED_SOURCE_PENDING");
                    if(!KanataP7NativeChatCommand.isWorldEventReview(request))eventReview=null;
                    if(!KanataP7NativeChatCommand.isCandidateEventReview(request))candidateReview=null;
                    if(!KanataP7NativeChatCommand.isMemoryReview(request))memoryReview=null;
                    if((reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null)&&!KanataP7NativeChatCommand.isLifeCall(request))
                        throw new IllegalStateException("P7_ROLE_REMINDER_PENDING");
                    if(groupSelected!=null&&!KanataP7NativeChatCommand.isGroupReply(request)
                            &&!KanataP7NativeChatCommand.isProviderUiFixture(request)
                            &&!(productMode&&KanataP7NativeChatCommand.isConfiguredProductProvider(request))
                            &&request.kind()!=KanataP7NativeChatCommand.Kind.READ_CONVERSATION
                            &&request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_GROUP_FAILURE)
                        throw new IllegalStateException("P7_GROUP_REPLY_PENDING");
                    if(fullReply!=null&&fullReply.plan().deferredClaim()!=null&&!java.util.Set.of(
                            KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT,KanataP7NativeChatCommand.Kind.VERIFY_FULL_REPLY_DISPATCH,
                            KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY,KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_FAILURE,
                            KanataP7NativeChatCommand.Kind.READ_CONVERSATION).contains(request.kind())
                            &&!(productMode&&KanataP7NativeChatCommand.isConfiguredProductProvider(request)))
                        throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
                    if(KanataP7NativeChatCommand.isDirectoryMutation(request)&&(replyPlan!=null||fullReply!=null))
                        throw new IllegalStateException("P7_DIRECTORY_REPLY_PENDING");
                    if(productMode){
                        if(productSession==null||!productSession.owns(context,testAssets))throw new IllegalStateException("P7_PRODUCT_NATIVE_COMMAND_UNAVAILABLE");
                        if(KanataP7NativeChatCommand.isConfiguredProductProvider(request))value=executeProductProvider(request,nativeReceipt);
                        else if(KanataP7NativeChatCommand.isReplyTiming(request)){
                            if(request.kind()==KanataP7NativeChatCommand.Kind.SEND_CONFIGURED_MESSAGE||replyPlan!=null||fullReply!=null||groupSelected!=null)
                                throw new IllegalStateException("P7_PRODUCT_REPLY_TIMING_REFUSED");
                            value=executeReplyTiming(request);
                        }else if(KanataP7NativeChatCommand.isDeferredCommand(request)){
                            if(request.kind()==KanataP7NativeChatCommand.Kind.SEND_DEFERRED_MESSAGE||replyPlan!=null
                                ||groupSelected!=null&&request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_GROUP_FAILURE)
                                throw new IllegalStateException("P7_PRODUCT_DEFERRED_REFUSED");
                            value=executeDeferred(request);
                        }
                        else if(KanataP7NativeChatCommand.isMemoryReview(request))value=executeMemoryReview(request);
                        else if(KanataP7NativeChatCommand.isCandidateEventReview(request))value=executeCandidateEventReview(request);
                        else if(KanataP7NativeChatCommand.isWorldEventReview(request))value=executeWorldEventReview(request);
                        else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_ACTUAL_SOCIAL_WORLD){
                            if(!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null||preparedSource!=null)
                                throw new IllegalStateException("P7_PRODUCT_SOCIAL_REFUSED");
                            final long deadline=commandDeadline;
                            var driver=KanataP7NativeSocialDriver.product(context,testAssets,productSession,(String)nativeReceipt.get("lease"),
                                    (Long)nativeReceipt.get("revision"),()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline,deadline);
                            value=Map.of("state","OK","data",driver.run(request.worldId()).wire());
                        }
                        else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_POST_REPLY_ORGANIZERS){
                            if(!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null||preparedSource!=null)
                                throw new IllegalStateException("P7_PRODUCT_POST_REPLY_REFUSED");
                            final long deadline=commandDeadline;
                            var claim=postReplyOrganizers.take(request.worldId(),request.conversationId(),request.text());
                            int summary=0,memory=0;String status="not-needed";
                            if(claim.scope()!=null){
                                var scope=claim.scope();
                                java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline;
                                var summaryDriver=KanataP7NativeActualOrganizerDriver.product(context,testAssets,productSession,
                                        KanataP7NativeActualOrganizerDriver.Kind.SUMMARY_AUTO,(String)nativeReceipt.get("lease"),
                                        (Long)nativeReceipt.get("revision"),current,deadline);
                                var summaryReceipt=summaryDriver.run(scope.world(),scope.conversation(),scope.actor());summary=summaryReceipt.resultCount();
                                if(!current.getAsBoolean())throw new IllegalStateException("P7_PRODUCT_POST_REPLY_REFUSED");
                                var memoryDriver=KanataP7NativeActualOrganizerDriver.product(context,testAssets,productSession,
                                        KanataP7NativeActualOrganizerDriver.Kind.MEMORY,(String)nativeReceipt.get("lease"),
                                        (Long)nativeReceipt.get("revision"),current,deadline);
                                var memoryReceipt=memoryDriver.run(scope.world(),scope.conversation(),scope.actor());memory=memoryReceipt.resultCount();
                                status="failed".equals(summaryReceipt.status())||"failed".equals(memoryReceipt.status())?"failed":summary+memory>0?"completed":"not-needed";
                            }
                            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_PRODUCT_POST_REPLY_REFUSED");
                            value=Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"sourceId",request.text(),
                                    "status",status,"summaryCount",summary,"memoryCount",memory,"remaining",claim.remaining()));
                        }
                        else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_ACTUAL_ORGANIZER){
                            if(!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null||preparedSource!=null)
                                throw new IllegalStateException("P7_PRODUCT_ORGANIZER_REFUSED");
                            final long deadline=commandDeadline;
                            var kind=switch(request.text()){
                                case "summary"->KanataP7NativeActualOrganizerDriver.Kind.SUMMARY;
                                case "memory"->KanataP7NativeActualOrganizerDriver.Kind.MEMORY;
                                case "contact"->KanataP7NativeActualOrganizerDriver.Kind.CONTACT;
                                default->throw new IllegalStateException("P7_PRODUCT_ORGANIZER_REFUSED");
                            };
                            var owner=KanataP7NativeActualOrganizerDriver.product(context,testAssets,productSession,kind,
                                    (String)nativeReceipt.get("lease"),(Long)nativeReceipt.get("revision"),
                                    ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline,deadline);
                            value=Map.of("state","OK","data",owner.run(request.worldId(),request.conversationId(),request.payload()).wire());
                        }
                        else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_PRODUCT_LIFE_INSIGHT){
                            if(!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null||preparedSource!=null)
                                throw new IllegalStateException("P7_PRODUCT_LIFE_INSIGHT_REFUSED");
                            final long deadline=commandDeadline;
                            value=Map.of("state","OK","data",KanataP7ProductLifeInsight.run(context,testAssets,productSession,request.text(),
                                    (String)nativeReceipt.get("lease"),(Long)nativeReceipt.get("revision"),
                                    ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline,deadline));
                        }
                        else if(java.util.Set.of(KanataP7NativeChatCommand.Kind.PREPARE_FULL_REPLY,KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT,
                                KanataP7NativeChatCommand.Kind.VERIFY_FULL_REPLY_DISPATCH,KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY).contains(request.kind()))
                            value=executeFullReply(request);
                        else if(KanataP7NativeChatCommand.isGroupReply(request))value=executeGroupReply(request);
                        else{
                            if(!KanataDurableTxControl.ProductActiveConversationSession.supported(request))
                                throw new IllegalStateException("P7_PRODUCT_NATIVE_COMMAND_UNAVAILABLE");
                            if(KanataP7NativeChatCommand.isPreparedSourceSend(request))value=executePreparedSourceSend(request);
                            else {
                                @SuppressWarnings("unchecked")
                                Map<String,Object> response=(Map<String,Object>)productSession.readCommand(request);
                                value=response;
                            }
                        }
                    }else if(KanataP7NativeChatCommand.isPreparedSourceSend(request)){
                        value=executePreparedSourceSend(request);
                    }else if(KanataP7NativeChatCommand.isProviderUiFixture(request)){
                        value=executeProviderUiFixture(request,nativeReceipt);
                    }else if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET
                            ||request.kind()==KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET){
                        if(!commandMode||freshSession==null||!exactlyOneReplySession()||replyPlan!=null
                                ||fullReply!=null||groupSelected!=null||!workerCurrent())
                            throw new IllegalStateException("P7_PRESET_ROUTE_REFUSED");
                        @SuppressWarnings("unchecked")
                        Map<String,Object> response=(Map<String,Object>)freshSession.execute(request);
                        if(!workerCurrent()||response==null)throw new IllegalStateException("P7_PRESET_ROUTE_REFUSED");
                        value=response;
                    }else if(KanataP7NativeChatCommand.isMemoryReview(request)){
                        value=executeMemoryReview(request);
                    }else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_ACTUAL_SOCIAL_WORLD){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_NATIVE_SOCIAL_DRIVER_REFUSED");
                        final long deadline=commandDeadline;
                        var driver=KanataP7NativeSocialDriver.signed(context,testAssets,replySession(),()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                        var receipt=driver.run(request.worldId());
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_NATIVE_SOCIAL_DRIVER_REFUSED");
                        value=Map.of("state","OK","data",receipt.wire());
                    }else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_POST_REPLY_ORGANIZERS){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_POST_REPLY_ORGANIZER_REFUSED");
                        final long deadline=commandDeadline;
                        var claim=postReplyOrganizers.take(request.worldId(),request.conversationId(),request.text());
                        int summary=0,memory=0;String status="not-needed";
                        if(claim.scope()!=null){
                            var scope=claim.scope();
                            java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline;
                            var summaryDriver=KanataP7NativeActualOrganizerDriver.signed(context,testAssets,replySession(),KanataP7NativeActualOrganizerDriver.Kind.SUMMARY_AUTO,current);
                            var summaryReceipt=summaryDriver.run(scope.world(),scope.conversation(),scope.actor());summary=summaryReceipt.resultCount();
                            if(!current.getAsBoolean())throw new IllegalStateException("P7_POST_REPLY_ORGANIZER_REFUSED");
                            var memoryDriver=KanataP7NativeActualOrganizerDriver.signed(context,testAssets,replySession(),KanataP7NativeActualOrganizerDriver.Kind.MEMORY,current);
                            var memoryReceipt=memoryDriver.run(scope.world(),scope.conversation(),scope.actor());memory=memoryReceipt.resultCount();
                            status="failed".equals(summaryReceipt.status())||"failed".equals(memoryReceipt.status())?"failed":summary+memory>0?"completed":"not-needed";
                        }
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_POST_REPLY_ORGANIZER_REFUSED");
                        value=Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"sourceId",request.text(),"status",status,"summaryCount",summary,"memoryCount",memory,"remaining",claim.remaining()));
                    }else if(request.kind()==KanataP7NativeChatCommand.Kind.RUN_ACTUAL_ORGANIZER){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_NATIVE_ACTUAL_ORGANIZER_REFUSED");
                        final long deadline=commandDeadline;
                        var kind=switch(request.text()){
                            case "summary"->KanataP7NativeActualOrganizerDriver.Kind.SUMMARY;
                            case "memory"->KanataP7NativeActualOrganizerDriver.Kind.MEMORY;
                            case "contact"->KanataP7NativeActualOrganizerDriver.Kind.CONTACT;
                            default->throw new IllegalStateException("P7_NATIVE_ACTUAL_ORGANIZER_REFUSED");
                        };
                        var driver=KanataP7NativeActualOrganizerDriver.signed(context,testAssets,replySession(),kind,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                        var receipt=driver.run(request.worldId(),request.conversationId(),request.payload());
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_NATIVE_ACTUAL_ORGANIZER_REFUSED");
                        value=Map.of("state","OK","data",receipt.wire());
                    }else if(KanataP7NativeChatCommand.isLifeCall(request)){
                        if(!commandMode||!exactlyOneReplySession()||replyPlan!=null
                                ||fullReply!=null||groupSelected!=null)throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
                        value=KanataP7NativeChatCommand.isWeightInsight(request)?executeWeightInsight(request):
                            KanataP7NativeChatCommand.isAdditionalLifeInsight(request)?executeAdditionalLifeInsight(request):
                            KanataP7NativeChatCommand.isRecurringLifeInsight(request)?executeRecurringLifeInsight(request):
                            KanataP7NativeChatCommand.isAggregateLifeInsight(request)?executeAggregateLifeInsight(request):executeLifeReminder(request);
                    }else if(KanataP7NativeChatCommand.isCandidateEventReview(request)){
                        value=executeCandidateEventReview(request);
                    }else if(KanataP7NativeChatCommand.isWorldEventReview(request)){
                        value=executeWorldEventReview(request);
                    }else if(KanataP7NativeChatCommand.isWorldActivityView(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");
                        final long deadline=commandDeadline;
                        @SuppressWarnings("unchecked")
                        Map<String,Object> data=(Map<String,Object>)replySession().backup((db,guard)->{
                            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                return KanataP7NativeWorldActivityViewSql.execute(db,catalog,guard,request);
                            }
                        });
                        if(data==null||!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");
                        value=Map.of("state","OK","data",data);
                    }else if(request.kind()==KanataP7NativeChatCommand.Kind.ADVANCE_MANUAL_WINDOW){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_MANUAL_WINDOW_REFUSED");
                        final long deadline=commandDeadline;
                        var write=new KanataP7NativeManualWindow.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                        replySession().executeScopedWriteRehearsal(testAssets,write);
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_MANUAL_WINDOW_REFUSED");
                        value=Map.of("state","OK","data",write.receipt().wire());
                    }else if(KanataP7NativeChatCommand.isWorldPolicyControl(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");
                        var policySession=replySession();final long deadline=commandDeadline;
                        KanataP7NativeWorldPolicy.Receipt receipt;
                        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_POLICY){
                            receipt=(KanataP7NativeWorldPolicy.Receipt)policySession.backup((db,guard)->{
                                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                    return KanataP7NativeWorldPolicySql.inspect(db,catalog,guard,request);
                                }
                            });
                        }else{
                            var write=new KanataP7NativeWorldPolicySql.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                            policySession.executeScopedWriteRehearsal(testAssets,write);receipt=write.receipt();
                        }
                        if(receipt==null||!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");
                        value=Map.of("state","OK","data",receipt.wire());
                    }else if(KanataP7NativeChatCommand.isScheduleControl(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");
                        var scheduleSession=replySession();final long deadline=commandDeadline;
                        Map<String,Object> data;
                        if(request.kind()==KanataP7NativeChatCommand.Kind.LIST_ACTOR_SCHEDULES){
                            var page=(KanataP7NativeVirtualSchedule.Page)scheduleSession.backup((db,guard)->{
                                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                    return KanataP7NativeVirtualScheduleSql.list(db,catalog,guard,request);
                                }
                            });
                            data=page.wire();
                        }else if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_SCHEDULE){
                            @SuppressWarnings("unchecked")
                            Map<String,Object> selected=(Map<String,Object>)scheduleSession.backup((db,guard)->{
                                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                    return KanataP7NativeVirtualScheduleSql.inspect(db,catalog,guard,request);
                                }
                            });
                            data=selected;
                        }else{
                            var write=new KanataP7NativeVirtualScheduleSql.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                            scheduleSession.executeScopedWriteRehearsal(testAssets,write);data=write.receipt().wire();
                        }
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");
                        value=Map.of("state","OK","data",data);
                    }else if(KanataP7NativeChatCommand.isActivityControl(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");
                        var activitySession=replySession();final long deadline=commandDeadline;
                        KanataP7NativeActivityControl.Receipt receipt;
                        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_ACTIVITY||request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_ACTIVITY){
                            receipt=(KanataP7NativeActivityControl.Receipt)activitySession.backup((db,guard)->{
                                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                    return KanataP7NativeActivitySql.inspect(db,catalog,guard,request);
                                }
                            });
                        }else{
                            var write=new KanataP7NativeActivitySql.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                            activitySession.executeScopedWriteRehearsal(testAssets,write);receipt=write.receipt();
                        }
                        if(receipt==null||!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");
                        value=Map.of("state","OK","data",receipt.wire());
                    }else if(KanataP7NativeChatCommand.isRoleControl(request)){
                        if(!commandMode||!exactlyOneReplySession()||replyPlan!=null||fullReply!=null
                                ||groupSelected!=null||!workerCurrent())throw new IllegalStateException("P7_ROLE_CONTROL_REFUSED");
                        final long deadline=commandDeadline;
                        var write=new KanataP7NativeRoleControls.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                        replySession().executeScopedWriteRehearsal(testAssets,write);
                        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ROLE_CONTROL_REFUSED");
                        value=Map.of("state","OK","data",write.receipt());
                    }else if(KanataP7NativeChatCommand.isReplyTiming(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_REPLY_TIMING_REFUSED");
                        value=executeReplyTiming(request);
                    }else if(KanataP7NativeChatCommand.isDeferredCommand(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null
                                ||groupSelected!=null&&request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_GROUP_FAILURE)
                            throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
                        value=executeDeferred(request);
                    }else if(KanataP7NativeChatCommand.isGroupLimits(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_GROUP_LIMITS_REFUSED");
                        var policySession=replySession();final long deadline=commandDeadline;
                        KanataP7NativeGroupLimits.Settings settings;
                        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_GROUP_LIMITS){
                            settings=(KanataP7NativeGroupLimits.Settings)policySession.backup((db,guard)->{
                                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                                    return KanataP7NativeGroupLimits.read(db,catalog,guard,request.worldId(),request.conversationId());
                                }
                            });
                        }else{
                            var write=new KanataP7NativeGroupLimits.Write(request,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                            policySession.executeScopedWriteRehearsal(testAssets,write);settings=write.receipt();
                        }
                        if(settings==null||!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_GROUP_LIMITS_REFUSED");
                        value=Map.of("state","OK","data",settings.wire());
                    }else if(KanataP7NativeChatCommand.isMessageRevision(request)){
                        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()
                                ||replyPlan!=null||fullReply!=null||groupSelected!=null)
                            throw new IllegalStateException("P7_MESSAGE_REVISION_REFUSED");
                        var revisionSession=replySession();final long deadline=commandDeadline;
                        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_MESSAGE_REVISION){
                            @SuppressWarnings("unchecked")
                            Map<String,Object> inspected=(Map<String,Object>)revisionSession.backup((db,guard)->
                                KanataP7NativeMessageRevisionRehearsal.inspectPinned(db,guard,request.worldId(),
                                    request.conversationId(),request.text()));
                            value=Map.of("state","OK","data",inspected);
                        }else{
                            boolean deleted=request.kind()==KanataP7NativeChatCommand.Kind.DELETE_MESSAGE;
                            var write=new KanataP7NativeMessageRevisionRehearsal.Write(testAssets,
                                new KanataP7NativeMessageRevisionRehearsal.Request(request.worldId(),request.conversationId(),
                                    request.text(),request.expectedRevision(),request.payload(),deleted),
                                ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
                            revisionSession.executeScopedWriteRehearsal(testAssets,write);
                            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_MESSAGE_REVISION_REFUSED");
                            var receipt=write.receipt();
                            value=Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
                                    "messageId",receipt.id(),"revision",receipt.revision(),"deleted",receipt.deleted()));
                        }
                    }else if(KanataP7NativeChatCommand.isGroupReply(request)){
                        if(!commandMode||!exactlyOneReplySession())throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
                        value=executeGroupReply(request);
                    }else if (commandMode && (freshRestoredSession!=null || freshSession != null)) {
                        // Same signed offline provider ceremony, authenticated against
                        // the fresh session's own native Auth/HEAD, never a legacy alias.
                        if (request.kind() == KanataP7NativeChatCommand.Kind.PREPARE_SYNTHETIC_REPLY
                                || request.kind() == KanataP7NativeChatCommand.Kind.COMMIT_SYNTHETIC_REPLY) {
                            value = executeSyntheticReply(request);
                        } else if (request.kind() == KanataP7NativeChatCommand.Kind.PREPARE_FULL_REPLY
                                || request.kind() == KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT
                                || request.kind() == KanataP7NativeChatCommand.Kind.VERIFY_FULL_REPLY_DISPATCH
                                || request.kind() == KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY) {
                            value = executeFullReply(request);
                        } else {
                            @SuppressWarnings("unchecked")
                            Map<String,Object> answer=(Map<String,Object>)(freshRestoredSession!=null?
                                    freshRestoredSession.execute(request):freshSession.execute(request));
                            value = answer;
                        }
                    } else if (commandMode && (migratedSession != null || rotatedSession != null)) {
                        if (request.kind() == KanataP7NativeChatCommand.Kind.PREPARE_SYNTHETIC_REPLY
                                || request.kind() == KanataP7NativeChatCommand.Kind.COMMIT_SYNTHETIC_REPLY) {
                            value = executeSyntheticReply(request);
                        } else if (request.kind() == KanataP7NativeChatCommand.Kind.PREPARE_FULL_REPLY
                                || request.kind() == KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT
                                || request.kind() == KanataP7NativeChatCommand.Kind.VERIFY_FULL_REPLY_DISPATCH
                                || request.kind() == KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY) {
                            value = executeFullReply(request);
                        } else {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> read = (Map<String, Object>) (rotatedSession != null ?
                                    rotatedSession.execute(request, null) : migratedSession.execute(request, null));
                            value = read;
                        }
                    } else if (!commandMode && session != null) value = session.read(request);
                }
            } catch (Exception | LinkageError refused) {
                if(groupDiagnostic){
                    String code=refused.getMessage();
                    // Fixed signed-rehearsal diagnostics only. Never log SQL,
                    // prompts, identifiers, credential data or exception text.
                    String known=switch(code==null?"":code){
                        case "P7_GROUP_PLAN_REFUSED","P7_GROUP_ROLE_STALE","P7_GROUP_ROLE_REFUSED",
                             "P7_GROUP_USAGE_REFUSED","P7_GROUP_REPLY_REFUSED","P7_REPLY_CONTEXT_FIXTURE_FAILED",
                             "P7_REPLY_CONTEXT_NATIVE_REFUSED","P7_REPLY_CONTEXT_FIXTURE_TIMEOUT",
                             "P7_FRESH_RESTORE_SESSION_REVOKED","P7_ROTATED_SESSION_REVOKED",
                             "P7_LEGACY_MIGRATION_OPERATION_REVOKED","P7_GROUP_REPLY_PENDING" -> code;
                        default -> refused instanceof java.io.IOException?"IO_REFUSED":
                                refused instanceof java.util.concurrent.TimeoutException?"WAIT_TIMEOUT":"OTHER_REFUSED";
                    };
                    android.util.Log.i("P7GroupReply","refused "+request.kind().name()+" code="+known
                            +" live="+workerCurrent()+" elapsedMs="+(android.os.SystemClock.elapsedRealtime()-groupStarted));
                }
                releaseWorkerSession();
            }
            if(groupDiagnostic&&value!=null)android.util.Log.i("P7GroupReply","ok "+request.kind().name()
                    +" prefix="+groupPrefix.size()+" elapsedMs="+(android.os.SystemClock.elapsedRealtime()-groupStarted));
            var answer = value;
            main.post(() -> {
                if (!foreground() || !admitted || result.isCancelled()) result.complete(null);
                else {
                    if (answer == null) { admitted = false; worker.execute(this::releaseWorkerSession); }
                    result.complete(answer);
                }
            });
        });
        return result;
    }

    private boolean exactlyOneReplySession() {
        return (productSession==null?0:1)+(freshSession==null?0:1)+(freshRestoredSession==null?0:1)
                +(migratedSession==null?0:1)+(rotatedSession==null?0:1)==1;
    }

    private KanataDurableTxControl.NativeReplySession replySession() {
        return productSession!=null?productSession:freshRestoredSession!=null?freshRestoredSession:freshSession != null ? freshSession : rotatedSession != null ? rotatedSession : migratedSession;
    }

    private void clearReminder(){
        reminderPlan=null;weightPlan=null;additionalPlan=null;recurringPlan=null;aggregatePlan=null;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderTicket=null;reminderDeadline=0;
        reminderPending=null;reminderLast=null;reminderAttempts=0;
    }

    private String nativeSourceDataset(KanataDurableTxControl.NativeReplySession elected)throws Exception{
        return (String)elected.backup((db,guard)->{
            guard.check();if(!db.isReadOnly())throw new IllegalStateException("P7_SOURCE_HINT_REFUSED");
            try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                if(!row.moveToFirst())throw new IllegalStateException("P7_SOURCE_HINT_REFUSED");
                String dataset=row.getString(0);
                if(dataset==null||row.moveToNext())throw new IllegalStateException("P7_SOURCE_HINT_REFUSED");
                guard.check();return dataset;
            }
        });
    }

    private Map<String,Object> executePreparedSourceSend(KanataP7NativeChatCommand.Request request)throws Exception{
        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null
                ||reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null)
            throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
        var elected=replySession();
        String world=request.worldId(),conversation=request.conversationId();
        var root=KanataDurableTxControl.defaultControlRoot(context).getCanonicalFile();
        // The same signed control lock spans journal admission and the existing
        // synchronous native mutation; inner session calls are same-thread
        // reentrant. No native lock is retained across renderer callbacks.
        try(var lock=KanataDurableTxControl.acquireExistingControlLock(root)){
            String dataset=nativeSourceDataset(elected);
            var pending=KanataDurableTxControl.readNativeSourceHintLocked(context,testAssets,lock,dataset);
            if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_PENDING_SOURCE_SEND){
                if(!workerCurrent())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
                return Map.of("state","OK","data",pending==null?Map.of("status","none"):
                    Map.of("status","pending","worldId",pending.world(),"conversationId",pending.conversation(),"messageId",pending.messageId()));
            }
            if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_SOURCE_SEND){
                if(preparedSource!=null||pending!=null)throw new IllegalStateException("P7_PREPARED_SOURCE_PENDING");
                long deadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+60_000L);
                if(deadline<=android.os.SystemClock.elapsedRealtime())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
                var candidate=(KanataP7NativePreparedSourceSave.Plan)elected.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                        return KanataP7NativePreparedSourceSave.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation,request.text(),deadline);
                    }
                });
                if(!workerCurrent()||candidate==null||android.os.SystemClock.elapsedRealtime()>=deadline)
                    throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
                preparedSource=candidate;
                return Map.of("state","OK","data",KanataP7NativePreparedSourceSave.receipt(candidate,true));
            }
            if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_SOURCE_SEND){
                String source=request.text();
                var hint=new KanataP7NativeSourceHintRecord.Hint(world,conversation,source);
                var existing=(Boolean)elected.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                        return KanataP7NativeTurnWrite.inspectPreparedSource(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation,source);
                    }
                });
                if(!workerCurrent())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
                if(Boolean.TRUE.equals(existing)&&hint.equals(pending))
                    KanataDurableTxControl.clearNativeSourceHintLocked(context,testAssets,lock,dataset,hint);
                if(!workerCurrent())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
                return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"messageId",source,
                        "status",Boolean.TRUE.equals(existing)?"present":"unconfirmed"));
            }
            var plan=preparedSource;
            if(plan==null||!plan.ticket().equals(request.text())||!plan.turn().world().equals(world)||!plan.turn().conversation().equals(conversation))
                throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            preparedSource=null;
            if(request.kind()==KanataP7NativeChatCommand.Kind.CANCEL_SOURCE_SEND)
                return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"ticket",plan.ticket(),"status","cancelled"));
            if(pending!=null||request.kind()!=KanataP7NativeChatCommand.Kind.COMMIT_SOURCE_SEND||android.os.SystemClock.elapsedRealtime()>=plan.deadline())
                throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<plan.deadline();
            var hint=new KanataP7NativeSourceHintRecord.Hint(world,conversation,plan.turn().source());
            if(!current.getAsBoolean())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            // The native authenticated, fsynced recovery record must be
            // established before the actual SQL write. It is retained even if
            // the write result is ambiguous or the process exits.
            KanataDurableTxControl.persistNativeSourceHintLocked(context,testAssets,lock,dataset,hint);
            if(!current.getAsBoolean())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            elected.executeScopedWriteRehearsal(testAssets,new KanataP7NativePreparedSourceSave.Write(plan,current));
            if(!current.getAsBoolean())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            return Map.of("state","OK","data",KanataP7NativePreparedSourceSave.receipt(plan,false));
        }
    }

    private Map<String,Object> executeWeightInsight(KanataP7NativeChatCommand.Request request)throws Exception{
        var electedSession=replySession();
        if(!workerCurrent()||!exactlyOneReplySession()||!"weight".equals(request.text()))throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_WEIGHT_INSIGHT){
            if(reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket!=null||reminderPending!=null||reminderLast!=null)
                throw new IllegalStateException("P7_WEIGHT_INSIGHT_PENDING");
            var admitted=(KanataP7NativeWeightInsight.Admission)electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeWeightInsight.prepare(context,db,catalog,guard);
                }
            });
            if(!workerCurrent()||admitted==null)throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
            if(admitted.plan()==null)return Map.of("state","OK","data",Map.of("moduleId","weight","status",admitted.status()));
            weightPlan=admitted.plan();reminderTicket=java.util.UUID.randomUUID().toString();
            reminderDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("moduleId","weight","status","ready",
                    "ticket",reminderTicket,"messages",KanataP7NativeWeightInsight.prompt(weightPlan)));
        }
        if(weightPlan==null||reminderPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket==null||!reminderTicket.equals(request.cursor())
                ||android.os.SystemClock.elapsedRealtime()>=reminderDeadline)throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
        final long deadline=reminderDeadline;
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_WEIGHT_INSIGHT_DISPATCH){
            if(reminderPending==null||!reminderPending.id().equals(request.payload())||weightDispatchCheckedAttempt!=null)
                throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
            boolean ready=Boolean.TRUE.equals(electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeWeightInsight.verifyDispatch(context,db,catalog,guard,weightPlan);
                }
            }));
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
            weightDispatchCheckedAttempt=reminderPending.id();
            if(ready)weightDispatchedAttempt=reminderPending.id();
            return Map.of("state","OK","data",Map.of("moduleId","weight","attemptId",reminderPending.id(),"status",ready?"ready":"stale"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_WEIGHT_INSIGHT_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(reminderPending!=null||reminderAttempts>=2||(reminderLast!=null
                        &&(!"failed".equals(reminderLast.status())||reminderLast.id().equals(attempt.id()))))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeWeightInsight.Write(weightPlan,null,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=attempt;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderAttempts++;
            }else{
                if(reminderPending==null||!reminderPending.sameRequest(attempt)
                        ||!attempt.id().equals(weightDispatchedAttempt)&&("succeeded".equals(attempt.status())
                            ||attempt.usage()!=null||attempt.output()!=0L||!attempt.reason().isEmpty()))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeWeightInsight.Write(weightPlan,reminderPending,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=null;reminderLast=attempt;
            }
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
            return Map.of("state","OK","data",Map.of("moduleId","weight","attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_WEIGHT_INSIGHT||reminderPending!=null||reminderLast==null
                ||!"succeeded".equals(reminderLast.status()))throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
        var plan=weightPlan;clearReminder();
        String body=(String)electedSession.backup((db,guard)->{
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                return KanataP7NativeWeightInsight.finish(context,db,catalog,guard,plan,request.payload());
            }
        });
        if(!workerCurrent()||body==null||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_WEIGHT_INSIGHT_REFUSED");
        return Map.of("state","OK","data",Map.of("moduleId","weight","status","succeeded","body",body));
    }

    private Map<String,Object> executeAdditionalLifeInsight(KanataP7NativeChatCommand.Request request)throws Exception{
        var electedSession=replySession();
        String module=request.text();
        if(!workerCurrent()||!exactlyOneReplySession()||!KanataP7NativeChatCommand.isAdditionalInsightModule(module))throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_ADDITIONAL_LIFE_INSIGHT){
            if(reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket!=null||reminderPending!=null||reminderLast!=null)
                throw new IllegalStateException("P7_ADDITIONAL_LIFE_INSIGHT_PENDING");
            var admitted=(KanataP7NativeAdditionalLifeInsight.Admission)electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeAdditionalLifeInsight.prepare(context,db,catalog,guard,KanataP7NativeAdditionalLifeInsight.module(module));
                }
            });
            if(!workerCurrent()||admitted==null)throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
            if(admitted.plan()==null)return Map.of("state","OK","data",Map.of("moduleId",module,"status",admitted.status()));
            additionalPlan=admitted.plan();reminderTicket=java.util.UUID.randomUUID().toString();
            reminderDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("moduleId",module,"status","ready",
                    "ticket",reminderTicket,"messages",KanataP7NativeAdditionalLifeInsight.prompt(additionalPlan)));
        }
        if(additionalPlan==null||!module.equals(additionalPlan.scope().module())||reminderPlan!=null||weightPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket==null||!reminderTicket.equals(request.cursor())
                ||android.os.SystemClock.elapsedRealtime()>=reminderDeadline)throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
        final long deadline=reminderDeadline;
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_ADDITIONAL_LIFE_INSIGHT_DISPATCH){
            if(reminderPending==null||!reminderPending.id().equals(request.payload())||weightDispatchCheckedAttempt!=null)
                throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
            boolean ready=Boolean.TRUE.equals(electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeAdditionalLifeInsight.verifyDispatch(context,db,catalog,guard,additionalPlan);
                }
            }));
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
            weightDispatchCheckedAttempt=reminderPending.id();
            if(ready)weightDispatchedAttempt=reminderPending.id();
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",reminderPending.id(),"status",ready?"ready":"stale"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_ADDITIONAL_LIFE_INSIGHT_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(reminderPending!=null||reminderAttempts>=2||(reminderLast!=null
                        &&(!"failed".equals(reminderLast.status())||reminderLast.id().equals(attempt.id()))))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeAdditionalLifeInsight.Write(additionalPlan,null,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=attempt;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderAttempts++;
            }else{
                if(reminderPending==null||!reminderPending.sameRequest(attempt)
                        ||!attempt.id().equals(weightDispatchedAttempt)&&("succeeded".equals(attempt.status())
                            ||attempt.usage()!=null||attempt.output()!=0L||!attempt.reason().isEmpty()))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeAdditionalLifeInsight.Write(additionalPlan,reminderPending,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=null;reminderLast=attempt;
            }
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_ADDITIONAL_LIFE_INSIGHT||reminderPending!=null||reminderLast==null
                ||!"succeeded".equals(reminderLast.status()))throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
        var plan=additionalPlan;clearReminder();
        String body=(String)electedSession.backup((db,guard)->{
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                return KanataP7NativeAdditionalLifeInsight.finish(context,db,catalog,guard,plan,request.payload());
            }
        });
        if(!workerCurrent()||body==null||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ADDITIONAL_INSIGHT_REFUSED");
        return Map.of("state","OK","data",Map.of("moduleId",module,"status","succeeded","body",body));
    }

    private Map<String,Object> executeRecurringLifeInsight(KanataP7NativeChatCommand.Request request)throws Exception{
        var electedSession=replySession();
        String module=request.text();
        if(!workerCurrent()||!exactlyOneReplySession()||!KanataP7NativeChatCommand.isRecurringInsightModule(module))throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_RECURRING_LIFE_INSIGHT){
            if(reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket!=null||reminderPending!=null||reminderLast!=null)
                throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_PENDING");
            var admitted=(KanataP7NativeRecurringLifeInsight.Admission)electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeRecurringLifeInsight.prepare(context,db,catalog,guard,KanataP7NativeRecurringLifeInsight.module(module));
                }
            });
            if(!workerCurrent()||admitted==null)throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
            if(admitted.plan()==null)return Map.of("state","OK","data",Map.of("moduleId",module,"status",admitted.status()));
            recurringPlan=admitted.plan();reminderTicket=java.util.UUID.randomUUID().toString();
            reminderDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("moduleId",module,"status","ready",
                    "ticket",reminderTicket,"messages",KanataP7NativeRecurringLifeInsight.prompt(recurringPlan)));
        }
        if(recurringPlan==null||!module.equals(recurringPlan.scope().module())||reminderPlan!=null||weightPlan!=null||additionalPlan!=null||aggregatePlan!=null||reminderTicket==null||!reminderTicket.equals(request.cursor())
                ||android.os.SystemClock.elapsedRealtime()>=reminderDeadline)throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
        final long deadline=reminderDeadline;
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_RECURRING_LIFE_INSIGHT_DISPATCH){
            if(reminderPending==null||!reminderPending.id().equals(request.payload())||weightDispatchCheckedAttempt!=null)
                throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
            boolean ready=Boolean.TRUE.equals(electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeRecurringLifeInsight.verifyDispatch(context,db,catalog,guard,recurringPlan);
                }
            }));
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
            weightDispatchCheckedAttempt=reminderPending.id();
            if(ready)weightDispatchedAttempt=reminderPending.id();
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",reminderPending.id(),"status",ready?"ready":"stale"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_RECURRING_LIFE_INSIGHT_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(reminderPending!=null||reminderAttempts>=2||(reminderLast!=null
                        &&(!"failed".equals(reminderLast.status())||reminderLast.id().equals(attempt.id()))))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeRecurringLifeInsight.Write(recurringPlan,null,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=attempt;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderAttempts++;
            }else{
                if(reminderPending==null||!reminderPending.sameRequest(attempt)
                        ||!attempt.id().equals(weightDispatchedAttempt)&&("succeeded".equals(attempt.status())
                            ||attempt.usage()!=null||attempt.output()!=0L||!attempt.reason().isEmpty()))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeRecurringLifeInsight.Write(recurringPlan,reminderPending,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=null;reminderLast=attempt;
            }
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_RECURRING_LIFE_INSIGHT||reminderPending!=null||reminderLast==null
                ||!"succeeded".equals(reminderLast.status()))throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
        var plan=recurringPlan;clearReminder();
        String body=(String)electedSession.backup((db,guard)->{
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                return KanataP7NativeRecurringLifeInsight.finish(context,db,catalog,guard,plan,request.payload());
            }
        });
        if(!workerCurrent()||body==null||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_RECURRING_LIFE_INSIGHT_REFUSED");
        return Map.of("state","OK","data",Map.of("moduleId",module,"status","succeeded","body",body));
    }

    private Map<String,Object> executeAggregateLifeInsight(KanataP7NativeChatCommand.Request request)throws Exception{
        var electedSession=replySession();
        String module=request.text();
        if(!workerCurrent()||!exactlyOneReplySession()||!KanataP7NativeChatCommand.isAggregateInsightModule(module))throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_AGGREGATE_LIFE_INSIGHT){
            if(reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket!=null||reminderPending!=null||reminderLast!=null)
                throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_PENDING");
            var admitted=(KanataP7NativeAggregateLifeInsight.Admission)electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeAggregateLifeInsight.prepare(context,db,catalog,guard,module);
                }
            });
            if(!workerCurrent()||admitted==null)throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
            if(admitted.plan()==null)return Map.of("state","OK","data",Map.of("moduleId",module,"status",admitted.status()));
            aggregatePlan=admitted.plan();reminderTicket=java.util.UUID.randomUUID().toString();
            reminderDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("moduleId",module,"status","ready",
                    "ticket",reminderTicket,"messages",KanataP7NativeAggregateLifeInsight.prompt(aggregatePlan)));
        }
        if(aggregatePlan==null||!module.equals(aggregatePlan.anchor().module())||reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||reminderTicket==null||!reminderTicket.equals(request.cursor())
                ||android.os.SystemClock.elapsedRealtime()>=reminderDeadline)throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
        final long deadline=reminderDeadline;
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_AGGREGATE_LIFE_INSIGHT_DISPATCH){
            if(reminderPending==null||!reminderPending.id().equals(request.payload())||weightDispatchCheckedAttempt!=null)
                throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
            boolean ready=Boolean.TRUE.equals(electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeAggregateLifeInsight.verifyDispatch(context,db,catalog,guard,aggregatePlan);
                }
            }));
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
            weightDispatchCheckedAttempt=reminderPending.id();
            if(ready)weightDispatchedAttempt=reminderPending.id();
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",reminderPending.id(),"status",ready?"ready":"stale"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_AGGREGATE_LIFE_INSIGHT_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(reminderPending!=null||reminderAttempts>=2||(reminderLast!=null
                        &&(!"failed".equals(reminderLast.status())||reminderLast.id().equals(attempt.id()))))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeAggregateLifeInsight.Write(aggregatePlan,null,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=attempt;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderAttempts++;
            }else{
                if(reminderPending==null||!reminderPending.sameRequest(attempt)
                        ||!attempt.id().equals(weightDispatchedAttempt)&&("succeeded".equals(attempt.status())
                            ||attempt.usage()!=null||attempt.output()!=0L||!attempt.reason().isEmpty()))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeAggregateLifeInsight.Write(aggregatePlan,reminderPending,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=null;reminderLast=attempt;
            }
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_AGGREGATE_LIFE_INSIGHT||reminderPending!=null||reminderLast==null
                ||!"succeeded".equals(reminderLast.status()))throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
        var plan=aggregatePlan;clearReminder();
        String body=(String)electedSession.backup((db,guard)->{
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                return KanataP7NativeAggregateLifeInsight.finish(context,db,catalog,guard,plan,request.payload());
            }
        });
        if(!workerCurrent()||body==null||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_AGGREGATE_LIFE_INSIGHT_REFUSED");
        return Map.of("state","OK","data",Map.of("moduleId",module,"status","succeeded","body",body));
    }

    private Map<String,Object> executeLifeReminder(KanataP7NativeChatCommand.Request request)throws Exception{
        var electedSession=replySession();
        if(!workerCurrent()||!exactlyOneReplySession())throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
        String module=request.text();
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_LIFE_REMINDER){
            if(reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null||reminderTicket!=null||reminderPending!=null||reminderLast!=null)
                throw new IllegalStateException("P7_ROLE_REMINDER_PENDING");
            var admitted=(KanataP7NativeRoleReminder.Admission)electedSession.backup((db,guard)->{
                org.json.JSONObject catalog;
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                }
                return KanataP7NativeRoleReminder.prepare(db,catalog,guard,module);
            });
            if(!workerCurrent()||admitted==null)throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
            if(admitted.plan()==null)return Map.of("state","OK","data",Map.of("moduleId",module,"status",admitted.status()));
            reminderPlan=admitted.plan();reminderTicket=java.util.UUID.randomUUID().toString();
            reminderDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("moduleId",module,"status","ready",
                    "ticket",reminderTicket,"messages",KanataP7NativeRoleReminder.prompt(reminderPlan)));
        }
        if(reminderPlan==null||reminderTicket==null||!reminderTicket.equals(request.cursor())
                ||!module.equals(reminderPlan.scope().module())||android.os.SystemClock.elapsedRealtime()>=reminderDeadline)
            throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
        final long deadline=reminderDeadline;
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_LIFE_REMINDER_DISPATCH){
            if(reminderPending==null||!reminderPending.id().equals(request.payload())||weightDispatchCheckedAttempt!=null)
                throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
            boolean ready=Boolean.TRUE.equals(electedSession.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeRoleReminder.verifyDispatch(db,catalog,guard,reminderPlan);
                }
            }));
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
            weightDispatchCheckedAttempt=reminderPending.id();
            if(ready)weightDispatchedAttempt=reminderPending.id();
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",reminderPending.id(),"status",ready?"ready":"stale"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_LIFE_REMINDER_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(reminderPending!=null||reminderAttempts>=2||(reminderLast!=null
                        &&(!"failed".equals(reminderLast.status())||reminderLast.id().equals(attempt.id()))))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeRoleReminder.Write(reminderPlan,null,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=attempt;weightDispatchedAttempt=null;weightDispatchCheckedAttempt=null;reminderAttempts++;
            }else{
                if(reminderPending==null||!reminderPending.sameRequest(attempt)
                        ||!attempt.id().equals(weightDispatchedAttempt)&&("succeeded".equals(attempt.status())
                            ||attempt.usage()!=null||attempt.output()!=0L||!attempt.reason().isEmpty()))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                electedSession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeRoleReminder.Write(reminderPlan,reminderPending,attempt,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                reminderPending=null;reminderLast=attempt;
            }
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
            return Map.of("state","OK","data",Map.of("moduleId",module,"attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.FINISH_LIFE_REMINDER||reminderPending!=null||reminderLast==null
                ||!"succeeded".equals(reminderLast.status()))throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
        var plan=reminderPlan;clearReminder(); // Consume before the final authorized read.
        String body=(String)electedSession.backup((db,guard)->{
            org.json.JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            }
            return KanataP7NativeRoleReminder.finish(db,catalog,guard,plan,request.payload());
        });
        if(!workerCurrent()||body==null||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_ROLE_REMINDER_REFUSED");
        return Map.of("state","OK","data",Map.of("moduleId",module,"status","succeeded","body",body));
    }

    private Map<String, Object> executeSyntheticReply(KanataP7NativeChatCommand.Request request) throws Exception {
        var replySession = replySession();
        if (!workerCurrent() || replySession == null) throw new IllegalStateException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        if (request.kind() == KanataP7NativeChatCommand.Kind.PREPARE_SYNTHETIC_REPLY) {
            if (replyPlan != null || replyTicket != null || fullReply != null) throw new IllegalStateException("P7_PRIVATE_REPLY_ALREADY_PREPARED");
            replyPlan = replySession.preparePrivateReply(request.worldId(),request.conversationId(),request.text());
            if (!workerCurrent() || !request.text().equals(replyPlan.source()))
                throw new IllegalStateException("P7_PRIVATE_REPLY_SESSION_REFUSED");
            replyTicket = java.util.UUID.randomUUID().toString();
            replyDeadline = Math.min(commandDeadline, android.os.SystemClock.elapsedRealtime() + 60_000L);
            return Map.of("state","OK","data",Map.of("worldId",replyPlan.world(),"conversationId",replyPlan.conversation(),
                    "sourceId",replyPlan.source(),"ticket",replyTicket));
        }
        if (request.kind() != KanataP7NativeChatCommand.Kind.COMMIT_SYNTHETIC_REPLY || replyPlan == null
                || fullReply != null || replyTicket == null || !replyTicket.equals(request.text())
                || !replyPlan.world().equals(request.worldId()) || !replyPlan.conversation().equals(request.conversationId())
                || android.os.SystemClock.elapsedRealtime() >= replyDeadline)
            throw new IllegalStateException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        var plan = replyPlan;
        replyPlan = null; replyTicket = null; replyDeadline = 0;
        var receipt = replySession.commitPrivateReply(plan);
        if (!workerCurrent() || !plan.source().equals(receipt.sourceId())) throw new IllegalStateException("P7_PRIVATE_REPLY_SESSION_REFUSED");
        return Map.of("state","OK","data",Map.of("worldId",plan.world(),"conversationId",plan.conversation(),
                "sourceId",receipt.sourceId(),"messageId",receipt.messageId()));
    }

    private Map<String,Object> executeReplyTiming(KanataP7NativeChatCommand.Request request)throws Exception{
        var session=replySession();JSONObject catalog=deferredCatalog();
        String world=request.worldId(),conversation=request.conversationId();
        final long deadline=commandDeadline;
        java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline;
        if(!current.getAsBoolean())throw new IllegalStateException("P7_REPLY_TIMING_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.SEND_CONFIGURED_MESSAGE){
            var write=new KanataP7NativeReplyTiming.ConfiguredWrite(world,conversation,request.text(),current,testAssets);
            session.executeScopedWriteRehearsal(testAssets,write);var receipt=write.receipt();
            var view=deferredView(session,catalog,world,conversation);
            if(!current.getAsBoolean()||receipt.deferred()&&(!"pending".equals(view.status())||!receipt.source().sourceId().equals(view.source()))
                    ||!receipt.deferred()&&!"none".equals(view.status()))throw new IllegalStateException("P7_REPLY_TIMING_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"messageId",receipt.source().sourceId(),
                    "status",receipt.deferred()?"pending":"ready","checkAt",receipt.deferred()?view.checkAt():0L));
        }
        KanataP7NativeReplyTiming.Settings settings;
        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_REPLY_TIMING){
            settings=(KanataP7NativeReplyTiming.Settings)session.backup((db,guard)->KanataP7NativeReplyTiming.read(db,catalog,guard,world,conversation));
        }else if(request.kind()==KanataP7NativeChatCommand.Kind.SET_REPLY_TIMING){
            var write=new KanataP7NativeReplyTiming.Write(world,conversation,request.expectedRevision(),"1".equals(request.text()),Long.parseLong(request.payload()),current);
            session.executeScopedWriteRehearsal(testAssets,write);settings=write.receipt();
        }else throw new IllegalStateException("P7_REPLY_TIMING_REFUSED");
        if(!current.getAsBoolean()||settings==null)throw new IllegalStateException("P7_REPLY_TIMING_REFUSED");
        return Map.of("state","OK","data",settings.wire());
    }
    private JSONObject deferredCatalog()throws Exception{
        try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
            return new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    private KanataP7NativeDeferredReply.View deferredView(KanataDurableTxControl.NativeReplySession session,JSONObject catalog,
                                                         String world,String conversation)throws Exception{
        return (KanataP7NativeDeferredReply.View)session.backup((db,guard)->
                KanataP7NativeDeferredReply.inspect(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation));
    }
    private KanataP7NativeDeferredReply.Pending deferredPending(KanataDurableTxControl.NativeReplySession session,JSONObject catalog,
                                                               String world,String conversation)throws Exception{
        Object result=session.backup((db,guard)->java.util.Optional.ofNullable(
            KanataP7NativeDeferredReply.pending(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,world,conversation)));
        return (KanataP7NativeDeferredReply.Pending)((java.util.Optional<?>)result).orElse(null);
    }
    private Map<String,Object> executeDeferred(KanataP7NativeChatCommand.Request request)throws Exception{
        final var session=replySession();final long deadline=commandDeadline;
        java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline;
        String world=request.worldId(),conversation=request.conversationId();
        if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_GROUP_FAILURE){
            if(groupSelected==null||groupSelected.deferredClaim()==null||groupPrepared==null||pendingProvider!=null
                    ||replyTicket==null||!replyTicket.equals(request.text())||!world.equals(groupSelected.world())
                    ||!conversation.equals(groupSelected.conversation()))throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            var selected=groupSelected;
            session.executeScopedWriteRehearsal(testAssets,new KanataP7NativeDeferredReply.GroupFailureWrite(selected,current));
            groupSelected=null;groupPrepared=null;groupPrefix.clear();replyTicket=null;replyDeadline=0;lastProvider=null;pendingProvider=null;clearProviderUiFixture();
            replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts=0;
            if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"sourceId",selected.source(),
                    "status",selected.deferredClaim().immediate()?"cancelled":"failed"));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_FAILURE){
            if(fullReply==null||fullReply.plan().deferredClaim()==null||pendingProvider!=null||replyTicket==null||!replyTicket.equals(request.text())
                    ||!world.equals(fullReply.plan().world())||!conversation.equals(fullReply.plan().conversation()))
                throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            var plan=fullReply.plan();
            session.executeScopedWriteRehearsal(testAssets,new KanataP7NativeDeferredReply.FailureWrite(plan,current));
            fullReply=null;replyTicket=null;replyDeadline=0;lastProvider=null;pendingProvider=null;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts=0;clearProviderUiFixture();
            if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"sourceId",plan.source(),"status",plan.deferredClaim().immediate()?"cancelled":"failed"));
        }
        if(fullReply!=null||replyTicket!=null||pendingProvider!=null)throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
        JSONObject catalog=deferredCatalog();
        if(request.kind()==KanataP7NativeChatCommand.Kind.LIST_DUE_DEFERRED_SCOPES){
            if(groupSelected!=null||replyPlan!=null)throw new IllegalStateException("P7_NATIVE_DUE_SCOPE_REFUSED");
            var page=(KanataP7NativeDueScopeRead.Page)session.backup((db,guard)->KanataP7NativeDueScopeRead.list(db,catalog,guard,request));
            if(page==null||!current.getAsBoolean())throw new IllegalStateException("P7_NATIVE_DUE_SCOPE_REFUSED");
            return Map.of("state","OK","data",page.wire());
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.SEND_DEFERRED_MESSAGE){
            var write=new KanataP7NativeDeferredReply.SourceWrite(world,conversation,request.text(),request.expectedRevision(),current);
            session.executeScopedWriteRehearsal(testAssets,write);
            var receipt=write.receipt();var view=deferredView(session,catalog,world,conversation);
            if(!current.getAsBoolean()||!"pending".equals(view.status())||!receipt.sourceId().equals(view.source()))throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"messageId",view.source(),"checkAt",view.checkAt()));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_DEFERRED_REPLY){
            var view=deferredView(session,catalog,world,conversation);
            // A cold interrupted running lease is never replayed. Expire only
            // the actually observed scoped task; no renderer timing authority.
            if("running".equals(view.status())&&view.checkAt()<=System.currentTimeMillis()){
                session.executeScopedWriteRehearsal(testAssets,new KanataP7NativeDeferredReply.ExpireWrite(view,current));
                view=deferredView(session,catalog,world,conversation);
            }
            if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            return Map.of("state","OK","data",view.wire());
        }
        var pending=deferredPending(session,catalog,world,conversation);
        boolean matches=pending!=null&&request.text().equals(pending.source());
        if(request.kind()==KanataP7NativeChatCommand.Kind.CANCEL_DEFERRED_REPLY){
            if(matches){
                var write=new KanataP7NativeDeferredReply.ActionWrite(KanataP7NativeDeferredReply.Action.CANCEL,pending,null,null,current);
                session.executeScopedWriteRehearsal(testAssets,write);
            }
            var view=deferredView(session,catalog,world,conversation);
            if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
            return Map.of("state","OK","data",view.wire());
        }
        boolean group=request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_DEFERRED_GROUP_REPLY
                ||request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY;
        boolean immediate=request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_IMMEDIATE_DEFERRED_REPLY
                ||request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY;
        if(!group&&!immediate&&request.kind()!=KanataP7NativeChatCommand.Kind.PREPARE_DEFERRED_FULL_REPLY)
            throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
        // A malformed cross-kind request cannot consume the other type's
        // pending task. Read the actual authenticated conversation kind first.
        String kind=(String)session.backup((db,guard)->{
            var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
            KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
            var row=tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation);
            guard.check();return row==null?"":row.get("type");
        });
        if(!(group?"group":"private").equals(kind))throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
        if(matches&&(immediate||pending.notBefore()<=System.currentTimeMillis())){
            var write=new KanataP7NativeDeferredReply.ActionWrite(immediate?KanataP7NativeDeferredReply.Action.CLAIM_IMMEDIATE:KanataP7NativeDeferredReply.Action.CLAIM,pending,null,null,current);
            session.executeScopedWriteRehearsal(testAssets,write);
            var claim=write.claimed();
            if(claim!=null){
                if(group){
                    var plan=KanataP7NativeReplyContextRehearsal.readGroupPlan(context,testAssets,session,world,conversation,request.text(),claim);
                    if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
                    groupSelected=new KanataP7NativeReplyContextRehearsal.GroupFixtureWrite(world,conversation,request.text(),plan,claim);
                    groupPrefix.clear();
                    return executeGroupReply(new KanataP7NativeChatCommand.Request(KanataP7NativeChatCommand.Kind.PREPARE_GROUP_REPLY,
                            world,conversation,request.text()));
                }
                fullReply=KanataP7NativeReplyContextRehearsal.prepareUi(context,testAssets,session,world,conversation,request.text(),claim);
                if(!current.getAsBoolean()||!claim.equals(fullReply.plan().deferredClaim()))throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
                replyTicket=java.util.UUID.randomUUID().toString();
                replyDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+120_000L);
                return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"sourceId",request.text(),
                        "ticket",replyTicket,"messages",fullReply.proof().promptMessages()));
            }
        }
        if(!current.getAsBoolean())throw new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");
        return Map.of("state","OK","data",Map.of("worldId",world,"conversationId",conversation,"sourceId",request.text(),"status","not-ready"));
    }

    private Map<String,Object> executeProviderUiFixture(KanataP7NativeChatCommand.Request request,
            Map<String,Object> nativeReceipt)throws Exception {
        if(!commandMode||freshSession==null||!exactlyOneReplySession()||nativeReceipt==null||!workerCurrent()
                ||replyTicket==null||!replyTicket.equals(request.text())||android.os.SystemClock.elapsedRealtime()>=replyDeadline
                ||(fullReply==null)==(groupPrepared==null))throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
        final boolean group=groupPrepared!=null;
        if(group?(groupSelected==null||groupSelected.deferredClaim()!=null||!groupSelected.world().equals(request.worldId())
                ||!groupSelected.conversation().equals(request.conversationId())):(fullReply.plan().deferredClaim()!=null
                ||!fullReply.plan().world().equals(request.worldId())||!fullReply.plan().conversation().equals(request.conversationId())))
            throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
        final long deadline=replyDeadline;
        final String ticket=replyTicket;
        if(request.kind()==KanataP7NativeChatCommand.Kind.READ_NATIVE_REPLY_PROVIDER_RUNTIME){
            if(providerUiFixture==null){
                if(pendingProvider!=null||lastProvider!=null||providerAttempts!=0)throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
                String scope=group?KanataP7NativeProviderRequestSource.groupScope(groupPrepared):KanataP7NativeProviderRequestSource.privateScope(fullReply);
                providerUiFixture=new KanataP7SignedProviderUiFixture(context,testAssets,freshSession,ticket,
                        (String)nativeReceipt.get("lease"),(Long)nativeReceipt.get("revision"),scope,
                        ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline&&ticket.equals(replyTicket));
            }
            return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"runtime",providerUiFixture.runtime(ticket)));
        }
        if(providerUiFixture==null||pendingProvider==null||!pendingProvider.id().equals(request.cursor())
                ||!request.cursor().equals(replyDispatchedAttempt))throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
        var result=providerUiFixture.dispatch(context,testAssets,freshSession,ticket,request.payload(),request.cursor(),
                fullReply,groupPrepared,pendingProvider,lastProvider);
        return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"exchange",result));
    }

    // Only an authenticated actual app worker can select the configured HTTPS
    // transport. No renderer key, endpoint override, fixture substitute or
    // implicit network call is admitted. The user send owns this one attempt.
    private Map<String,Object> executeProductProvider(KanataP7NativeChatCommand.Request request,Map<String,Object> nativeReceipt)throws Exception{
        if(!productMode||productSession==null||!productSession.owns(context,testAssets)||!exactlyOneReplySession()
                ||nativeReceipt==null||!workerCurrent()||replyTicket==null||!replyTicket.equals(request.text())
                ||android.os.SystemClock.elapsedRealtime()>=replyDeadline||(fullReply==null)==(groupPrepared==null))
            throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
        final boolean group=groupPrepared!=null;
        if(group?(groupSelected==null||!groupSelected.world().equals(request.worldId())
                ||!groupSelected.conversation().equals(request.conversationId())):(!fullReply.plan().world().equals(request.worldId())
                ||!fullReply.plan().conversation().equals(request.conversationId())))
            throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
        final long deadline=replyDeadline;final String ticket=replyTicket;
        if(request.kind()==KanataP7NativeChatCommand.Kind.READ_CONFIGURED_NATIVE_REPLY_RUNTIME){
            if(productProvider==null){
                if(pendingProvider!=null||lastProvider!=null||providerAttempts!=0)throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
                String scope=group?KanataP7NativeProviderRequestSource.groupScope(groupPrepared):KanataP7NativeProviderRequestSource.privateScope(fullReply);
                productProvider=new KanataP7NativeConfiguredReplyOwner(context,testAssets,productSession,ticket,
                        (String)nativeReceipt.get("lease"),(Long)nativeReceipt.get("revision"),scope,
                        ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline&&ticket.equals(replyTicket));
            }
            var runtime=productProvider.runtime(ticket);
            String host=java.net.URI.create((String)runtime.get("endpoint")).getHost();
            if(host==null||host.endsWith(".invalid")||"p7-offline-rehearsal".equals(runtime.get("model")))
                throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),"runtime",runtime));
        }
        if(productProvider==null||pendingProvider==null||!pendingProvider.id().equals(request.cursor())
                ||!request.cursor().equals(replyDispatchedAttempt))throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
        long remaining=Math.min(120_000L,deadline-android.os.SystemClock.elapsedRealtime());
        if(remaining<=0)throw new IllegalStateException("P7_CONFIGURED_PRODUCT_PROVIDER_REFUSED");
        var actual=productProvider.dispatch(context,testAssets,productSession,ticket,request.payload(),request.cursor(),
                fullReply,groupPrepared,pendingProvider,lastProvider,new KanataP7NativeOkHttpTransport(),remaining);
        return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
                "exchange",Map.of("attemptId",request.cursor(),"status",actual.status(),"contentType",actual.contentType(),
                        "body",actual.body(),"errorCode",actual.physicalError())));
    }

    private void clearProviderUiFixture(){
        if(providerUiFixture!=null){providerUiFixture.close();providerUiFixture=null;}
        if(productProvider!=null){productProvider.close();productProvider=null;}
    }

    private Map<String,Object> executeFullReply(KanataP7NativeChatCommand.Request request)throws Exception{
        var replySession = replySession();
        if(!workerCurrent()||replySession==null)throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_FULL_REPLY){
            if(replyPlan!=null||replyTicket!=null||fullReply!=null)throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
            fullReply=KanataP7NativeReplyContextRehearsal.prepareUi(context,testAssets,replySession,
                    request.worldId(),request.conversationId(),request.text());
            if(!workerCurrent()||!request.text().equals(fullReply.plan().source()))throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
            replyTicket=java.util.UUID.randomUUID().toString();
            replyDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("worldId",fullReply.plan().world(),"conversationId",fullReply.plan().conversation(),
                    "sourceId",fullReply.plan().source(),"ticket",replyTicket,"messages",fullReply.proof().promptMessages()));
        }
        if(fullReply==null||replyTicket==null||!replyTicket.equals(request.text())||replyPlan!=null
                ||!fullReply.plan().world().equals(request.worldId())||!fullReply.plan().conversation().equals(request.conversationId())
                ||android.os.SystemClock.elapsedRealtime()>=replyDeadline)throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_FULL_REPLY_DISPATCH){
            if(pendingProvider==null||!pendingProvider.id().equals(request.payload())||replyDispatchChecked!=null)throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
            boolean ready=KanataP7NativeReplyContextRehearsal.verifyUiDispatch(context,testAssets,replySession,fullReply,pendingProvider);
            return replyDispatchReceipt(request,ready);
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            boolean beginning="pending".equals(attempt.status());
            if(beginning){
                if(pendingProvider!=null||providerAttempts>=2||(lastProvider!=null&&!"failed".equals(lastProvider.status())))
                    throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                KanataP7NativeReplyContextRehearsal.recordUiUsage(context,testAssets,replySession,fullReply,null,attempt);
                pendingProvider=attempt;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts++;
            }else{
                if(!terminalReplyReceiptAllowed(attempt)||providerUiFixture!=null&&!providerUiFixture.permitsTerminal(attempt)||productMode&&(productProvider==null||!productProvider.permitsTerminal(attempt)))throw new IllegalStateException("P7_PROVIDER_ATTEMPT_REFUSED");
                final long deadline=replyDeadline;
                replySession.executeScopedWriteRehearsal(testAssets,new KanataP7NativeTerminalReplyUsage.Write(fullReply.plan(),pendingProvider,attempt,
                    ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline));
                pendingProvider=null;lastProvider=attempt;
            }
            if(!workerCurrent())throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
                    "attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY||pendingProvider!=null||lastProvider==null
                ||!"succeeded".equals(lastProvider.status()))throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
        if(providerUiFixture!=null&&!providerUiFixture.permitsCommit(request.payload())||productMode&&(productProvider==null||!productProvider.permitsCommit(request.payload())))throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
        clearProviderUiFixture();
        var prepared=fullReply;
        fullReply=null;replyTicket=null;replyDeadline=0;lastProvider=null;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts=0;
        var receipt=KanataP7NativeReplyContextRehearsal.commitUi(context,testAssets,replySession,prepared,request.payload());
        if(!workerCurrent()||receipt.replyId()==null)throw new IllegalStateException("P7_FULL_REPLY_REFUSED");
        rememberPostReply(prepared.plan().world(),prepared.plan().conversation(),prepared.plan().source(),prepared.plan().speaker(),receipt.replyId());
        return Map.of("state","OK","data",Map.of("worldId",prepared.plan().world(),"conversationId",prepared.plan().conversation(),
                "sourceId",prepared.plan().source(),"messageId",receipt.replyId()));
    }

    // Separate group ceremony. The renderer receives only the next role prompt
    // and opaque one-use ticket; selected members and prefix stay on this worker.
    private Map<String,Object> executeGroupReply(KanataP7NativeChatCommand.Request request)throws Exception{
        if(!workerCurrent()||!exactlyOneReplySession()||replyPlan!=null||fullReply!=null)throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
        var groupSession=replySession();
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREPARE_GROUP_REPLY){
            if(groupPrepared!=null||replyTicket!=null||pendingProvider!=null)throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
            if(groupSelected==null){
                var plan=KanataP7NativeReplyContextRehearsal.readGroupPlan(context,testAssets,groupSession,request.worldId(),request.conversationId(),request.text());
                groupSelected=new KanataP7NativeReplyContextRehearsal.GroupFixtureWrite(request.worldId(),request.conversationId(),request.text(),plan);
                groupPrefix.clear();
                android.util.Log.i("P7GroupReply","selected count="+plan.speakers().size());
            }
            if(!groupSelected.world().equals(request.worldId())||!groupSelected.conversation().equals(request.conversationId())
                    ||!groupSelected.source().equals(request.text())||groupPrefix.size()>=groupSelected.expected().speakers().size())throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
            groupPrepared=KanataP7NativeReplyContextRehearsal.prepareGroupRole(context,testAssets,groupSession,
                    new KanataP7NativeReplyContextRehearsal.GroupRoleRequest(groupSelected,java.util.List.copyOf(groupPrefix)));
            if(!workerCurrent())throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
            replyTicket=java.util.UUID.randomUUID().toString();
            replyDeadline=Math.min(commandDeadline,android.os.SystemClock.elapsedRealtime()+150_000L);
            return Map.of("state","OK","data",Map.of("worldId",groupSelected.world(),"conversationId",groupSelected.conversation(),
                    "sourceId",groupSelected.source(),"ticket",replyTicket,"speakerId",groupPrepared.speaker(),
                    "index",groupPrefix.size(),"count",groupSelected.expected().speakers().size(),"messages",groupPrepared.messages()));
        }
        if(groupSelected==null||groupPrepared==null||replyTicket==null||!replyTicket.equals(request.text())
                ||!groupSelected.world().equals(request.worldId())||!groupSelected.conversation().equals(request.conversationId())
                ||android.os.SystemClock.elapsedRealtime()>=replyDeadline)throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.VERIFY_GROUP_REPLY_DISPATCH){
            if(pendingProvider==null||!pendingProvider.id().equals(request.payload())||replyDispatchChecked!=null)throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
            boolean ready=KanataP7NativeReplyContextRehearsal.verifyGroupDispatch(context,testAssets,groupSession,groupPrepared,pendingProvider);
            return replyDispatchReceipt(request,ready);
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.RECORD_GROUP_REPLY_ATTEMPT){
            var attempt=KanataP7NativeProviderAttempt.parse(request.payload());
            if("pending".equals(attempt.status())){
                if(pendingProvider!=null||providerAttempts>=2||(lastProvider!=null&&!"failed".equals(lastProvider.status())))throw new IllegalStateException("P7_GROUP_USAGE_REFUSED");
                recordGroupRoleUsage(new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(groupPrepared,null,null,attempt));
                pendingProvider=attempt;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts++;
            }else{
                if(!terminalReplyReceiptAllowed(attempt)||providerUiFixture!=null&&!providerUiFixture.permitsTerminal(attempt)||productMode&&(productProvider==null||!productProvider.permitsTerminal(attempt)))throw new IllegalStateException("P7_GROUP_USAGE_REFUSED");
                recordGroupRoleUsage(new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(groupPrepared,null,pendingProvider,attempt));
                pendingProvider=null;lastProvider=attempt;
            }
            if(!workerCurrent())throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
            return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
                    "attemptId",attempt.id(),"status",attempt.status()));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.COMMIT_GROUP_REPLY||pendingProvider!=null||lastProvider==null||!"succeeded".equals(lastProvider.status()))
            throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
        if(providerUiFixture!=null&&!providerUiFixture.permitsCommit(request.payload())||productMode&&(productProvider==null||!productProvider.permitsCommit(request.payload())))throw new IllegalStateException("P7_SIGNED_PROVIDER_UI_REFUSED");
        clearProviderUiFixture();
        var prepared=groupPrepared;groupPrepared=null;replyTicket=null;replyDeadline=0;lastProvider=null;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts=0;
        var write=new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(prepared,request.payload());
        var receipt=(KanataP7NativeReplyContextRehearsal.GroupRoleReceipt)groupSession.executeGroupRoleRehearsal(testAssets,write);
        if(!workerCurrent()||!prepared.speaker().equals(receipt.speaker())||groupPrefix.contains(receipt.messageId()))throw new IllegalStateException("P7_GROUP_REPLY_REFUSED");
        rememberPostReply(groupSelected.world(),groupSelected.conversation(),groupSelected.source(),receipt.speaker(),receipt.messageId());
        groupPrefix.add(receipt.messageId());int remaining=groupSelected.expected().speakers().size()-groupPrefix.size();
        var data=Map.of("worldId",groupSelected.world(),"conversationId",groupSelected.conversation(),"sourceId",groupSelected.source(),
                "speakerId",receipt.speaker(),"messageId",receipt.messageId(),"remaining",remaining);
        if(remaining==0){groupSelected=null;groupPrefix.clear();}
        return Map.of("state","OK","data",data);
    }

    private Map<String,Object> replyDispatchReceipt(KanataP7NativeChatCommand.Request request,boolean ready){
        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=replyDeadline||pendingProvider==null)throw new IllegalStateException("P7_REPLY_DISPATCH_REFUSED");
        replyDispatchChecked=pendingProvider.id();
        if(ready)replyDispatchedAttempt=pendingProvider.id();
        return Map.of("state","OK","data",Map.of("worldId",request.worldId(),"conversationId",request.conversationId(),
            "attemptId",pendingProvider.id(),"status",ready?"ready":"stale"));
    }
    private boolean terminalReplyReceiptAllowed(KanataP7NativeProviderAttempt.Attempt attempt){
        return pendingProvider!=null&&pendingProvider.sameRequest(attempt)&&(attempt.id().equals(replyDispatchedAttempt)
            || "failed".equals(attempt.status())&&attempt.usage()==null&&attempt.output()==0L&&attempt.reason().isEmpty());
    }

    private void recordGroupRoleUsage(KanataP7NativeReplyContextRehearsal.GroupRoleWrite write)throws Exception{
        if(!exactlyOneReplySession()||!Boolean.TRUE.equals(replySession().executeGroupRoleRehearsal(testAssets,write)))
            throw new IllegalStateException("P7_GROUP_USAGE_REFUSED");
    }

    // Product Settings: native fields only. The renderer receives a final
    // disposition, never the API key, endpoint override for a pending reply,
    // credential frame or control-lock capability.
    CompletableFuture<String> configureProductProvider(){
        var result=new CompletableFuture<String>();
        if(!productMode||!foreground()||!admitted||commandBusy||commandReceipt==null){result.complete("BLOCKED");return result;}
        commandBusy=true;
        try{
            var panel=new android.widget.LinearLayout(activity);panel.setOrientation(android.widget.LinearLayout.VERTICAL);
            int padding=(int)(18*activity.getResources().getDisplayMetrics().density);panel.setPadding(padding,0,padding,0);
            var url=new android.widget.EditText(activity);url.setMaxLines(1);url.setHint("HTTPS API 地址");
            url.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_URI);url.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2048)});
            var model=new android.widget.EditText(activity);model.setMaxLines(1);model.setHint("模型 ID");
            model.setInputType(android.text.InputType.TYPE_CLASS_TEXT);model.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(100)});
            var key=new android.widget.EditText(activity);key.setMaxLines(1);key.setHint("API Key");
            key.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);key.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(8192)});
            panel.addView(url);panel.addView(model);panel.addView(key);
            var submitted=new AtomicBoolean(false);
            var prompt=new AlertDialog.Builder(activity).setTitle("配置原生模型").setView(panel)
                    .setNegativeButton("取消",null).setPositiveButton("保存",(d,which)->{
                if(!foreground()||!submitted.compareAndSet(false,true)){result.complete("BLOCKED");return;}
                String endpoint=url.getText().toString().trim(),name=model.getText().toString().trim();
                char[] secret=new char[key.getText().length()];key.getText().getChars(0,secret.length,secret,0);key.getText().clear();
                try{worker.execute(()->{
                    String state="BLOCKED";
                    try{if(workerCurrent()&&productSession!=null)state=productSession.configureProvider(endpoint,name,secret);}
                    catch(Exception|LinkageError refused){/* authenticated intent may still require reconciliation */}
                    finally{Arrays.fill(secret,'\0');}
                    final String answer=state;
                    main.post(()->{commandBusy=false;result.complete(live.get()?answer:"BLOCKED");});
                });}catch(RuntimeException rejected){Arrays.fill(secret,'\0');commandBusy=false;result.complete("BLOCKED");}
            }).create();
            dialog=prompt;
            prompt.setOnDismissListener(d->{
                key.getText().clear();if(dialog==prompt)dialog=null;
                if(!submitted.get()){commandBusy=false;result.complete("CANCELLED");}
            });
            prompt.show();
        }catch(Exception refused){commandBusy=false;result.complete("BLOCKED");}
        return result;
    }

    /** Renderer-shaped entry for disposable Android rehearsal. The dialog owns
     * the password; the returned receipt is opaque and only this host can use it.
     * Still not registered as a production Capacitor plugin. */
    CommandAdoption adoptCommandSession() {
        if (!foreground() || !commandMode || commandBusy || commandReceipt != null) return null;
        var prompt = prompt();
        if (prompt == null) return null;
        var response = prompt.authenticated().thenApply(accepted -> {
            if (!Boolean.TRUE.equals(accepted) || !foreground() || !admitted) return null;
            long revision = COMMAND_REVISION.incrementAndGet();
            if (revision < 1 || revision > 9_007_199_254_740_991L) {
                close(); return null;
            }
            commandReceipt = Map.of("state", "READY", "lease", java.util.UUID.randomUUID().toString(), "revision", revision);
            commandDeadline = android.os.SystemClock.elapsedRealtime() + 300_000L;
            return commandReceipt;
        });
        return new CommandAdoption(prompt.dialog(), response);
    }

    CompletableFuture<Map<String, Object>> dispatchCommand(Map<?, ?> input) {
        if (!foreground() || !admitted || commandReceipt == null || commandBusy)
            return CompletableFuture.completedFuture(null);
        if (android.os.SystemClock.elapsedRealtime() >= commandDeadline) {
            close(); return CompletableFuture.completedFuture(null);
        }
        if (input == null || !input.keySet().equals(java.util.Set.of("session", "command"))
                || !(input.get("session") instanceof Map<?, ?> supplied)
                || !supplied.keySet().equals(java.util.Set.of("state", "lease", "revision"))
                || !"READY".equals(supplied.get("state"))
                || !commandReceipt.get("lease").equals(supplied.get("lease"))
                || !exactCommandRevision(supplied.get("revision"), (Long) commandReceipt.get("revision"))
                || !(input.get("command") instanceof Map<?, ?> raw)) return CompletableFuture.completedFuture(null);
        final KanataP7NativeChatCommand.Request request;
        try { request = KanataP7NativeChatCommand.parse(raw); }
        catch (IllegalArgumentException refused) { return CompletableFuture.completedFuture(null); }
        commandBusy = true;
        var activeReceipt = commandReceipt;
        return executeCommand(request).thenApply(answer -> {
            commandBusy = false;
            if (!foreground() || !admitted || commandReceipt != activeReceipt
                    || android.os.SystemClock.elapsedRealtime() >= commandDeadline || answer == null) {
                commandReceipt = null;
                if (live.get()) close();
                return null;
            }
            return answer;
        });
    }

    private static boolean exactCommandRevision(Object supplied, long expected) {
        // Capacitor JSON numbers may be Integer, Long or Double; reject strings,
        // fractions, NaN and overflow rather than coercing a stale revision.
        return supplied instanceof Number number && number.doubleValue() == (double) expected
                && number.longValue() == expected;
    }

    // Typed native caller only; neither credentials nor this method are registered
    // as WebView plugin input. Refusal revokes the admitted session, never retries.
    CompletableFuture<KanataP7NativeTurnWrite.Receipt> writeMigratedTurn(KanataP7NativeTurnWrite.Turn turn) {
        var result = new CompletableFuture<KanataP7NativeTurnWrite.Receipt>();
        if (!foreground() || !admitted || !commandMode || turn == null) {
            result.complete(null); return result;
        }
        worker.execute(() -> {
            KanataP7NativeTurnWrite.Receipt value = null;
            try {
                if (live.get() && (migratedSession != null || rotatedSession != null) && !result.isCancelled())
                    value = (KanataP7NativeTurnWrite.Receipt) (rotatedSession != null ?
                            rotatedSession.execute(null, turn) : migratedSession.execute(null, turn));
            } catch (Exception | LinkageError refused) { releaseWorkerSession(); }
            var answer = value;
            main.post(() -> {
                if (!foreground() || !admitted || result.isCancelled()) result.complete(null);
                else {
                    if (answer == null) { admitted = false; worker.execute(this::releaseWorkerSession); }
                    result.complete(answer);
                }
            });
        });
        return result;
    }

    private Map<String,Object> executeCandidateEventReview(KanataP7NativeChatCommand.Request request)throws Exception{
        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null
            ||reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null)
            throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
        final long deadline=commandDeadline;
        String world=request.worldId(),event=request.conversationId();
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREVIEW_CANDIDATE_EVENT){
            candidateReview=null;
            var projection=(KanataP7NativeCandidateReview.Projection)replySession().backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeCandidateEvent.preview(context,db,catalog,guard,request);
                }
            });
            if(!workerCurrent()||projection==null)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
            candidateReview=new KanataP7NativeCandidateReview.State(projection,java.util.UUID.randomUUID().toString(),
                Math.min(deadline,android.os.SystemClock.elapsedRealtime()+120000L));
            return Map.of("state","OK","data",candidateReview.wire());
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_CANDIDATE_EVENT_OUTCOME){
            candidateReview=null;
            @SuppressWarnings("unchecked") Map<String,Object> proof=(Map<String,Object>)replySession().backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeCandidateEvent.outcome(context,db,catalog,guard,request);
                }
            });
            if(!workerCurrent()||proof==null)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
            return Map.of("state","OK","data",proof);
        }
        var prior=candidateReview;if(prior==null)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
        prior.check(world,event,request.text(),android.os.SystemClock.elapsedRealtime());
        candidateReview=null;
        if(request.kind()==KanataP7NativeChatCommand.Kind.CANCEL_CANDIDATE_EVENT)
            return Map.of("state","OK","data",Map.of("worldId",world,"eventId",event,"ticket",prior.ticket(),"cancelled",true));
        if(request.kind()!=KanataP7NativeChatCommand.Kind.CONFIRM_CANDIDATE_EVENT)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
        var write=new KanataP7NativeCandidateEvent.Write(prior,()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<prior.deadline());
        replySession().executeScopedWriteRehearsal(testAssets,write);
        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");
        return Map.of("state","OK","data",write.receipt().wire());
    }

    private Map<String,Object> executeWorldEventReview(KanataP7NativeChatCommand.Request request)throws Exception{
        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null
            ||reminderPlan!=null||weightPlan!=null||additionalPlan!=null||recurringPlan!=null||aggregatePlan!=null)
            throw KanataP7NativeEventReview.refused();
        final long deadline=commandDeadline;
        final String world=request.worldId(),event=request.conversationId();
        final var prior=eventReview;
        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_EVENT_REVIEW_OUTCOME){
            eventReview=null;
            @SuppressWarnings("unchecked")
            Map<String,Object> proof=(Map<String,Object>)replySession().backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                    return KanataP7NativeEventManagement.inspectOutcome(db,catalog,guard,request);
                }
            });
            if(!workerCurrent()||proof==null)throw KanataP7NativeEventReview.refused();
            return Map.of("state","OK","data",proof);
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREVIEW_WORLD_EVENT_REVIEW){
            eventReview=null;
            var write=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(world,event,true,null,null,null),
                ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline);
            replySession().executeScopedWriteRehearsal(testAssets,write);
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw KanataP7NativeEventReview.refused();
            var page=write.result().page();
            eventReview=KanataP7NativeEventReview.first(page,java.util.UUID.randomUUID().toString(),
                Math.min(deadline,android.os.SystemClock.elapsedRealtime()+120000L));
            return Map.of("state","OK","data",eventReview.wire(page));
        }
        if(prior==null)throw KanataP7NativeEventReview.refused();
        prior.check(world,event,request.text(),android.os.SystemClock.elapsedRealtime());
        if(request.kind()==KanataP7NativeChatCommand.Kind.CANCEL_WORLD_EVENT_REVIEW){
            eventReview=null;return Map.of("state","OK","data",Map.of("worldId",world,"eventId",event,"ticket",prior.ticket(),"cancelled",true));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.NEXT_WORLD_EVENT_REVIEW){
            eventReview=null;
            var write=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(world,event,true,prior,null,null),
                ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<prior.deadline());
            replySession().executeScopedWriteRehearsal(testAssets,write);
            if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=prior.deadline())throw KanataP7NativeEventReview.refused();
            var page=write.result().page();eventReview=KanataP7NativeEventReview.next(prior,page);
            return Map.of("state","OK","data",eventReview.wire(page));
        }
        if(request.kind()!=KanataP7NativeChatCommand.Kind.CONFIRM_WORLD_EVENT_REVIEW)throw KanataP7NativeEventReview.refused();
        // Consume before submitting. A refusal or lost receipt never restores
        // this plan or retries the write; a cold review can inspect the durable receipt.
        eventReview=null;
        var write=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(world,event,false,prior,request.cursor(),request.payload()),
            ()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<prior.deadline());
        replySession().executeScopedWriteRehearsal(testAssets,write);
        if(!workerCurrent()||android.os.SystemClock.elapsedRealtime()>=deadline)throw KanataP7NativeEventReview.refused();
        return Map.of("state","OK","data",write.result().commit().wire());
    }

    // Once the actual reply already committed, an organizer control
    // failure must not turn it into an unconfirmed chat publication.
    private void rememberPostReply(String world,String conversation,String source,String actor,String reply){
        try{postReplyOrganizers.offer(new KanataP7PostReplyOrganizerQueue.Scope(world,conversation,source,actor,reply));}
        catch(IllegalArgumentException|IllegalStateException refused){postReplyOrganizers.clear();android.util.Log.w("P7Organizer","post-reply scope refused");}
    }
    private Map<String,Object> executeMemoryReview(KanataP7NativeChatCommand.Request request)throws Exception{
        if(!commandMode||!exactlyOneReplySession()||!workerCurrent()||replyPlan!=null||fullReply!=null||groupSelected!=null)
            throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_REFUSED");
        final long deadline=commandDeadline;
        java.util.function.BooleanSupplier current=()->workerCurrent()&&android.os.SystemClock.elapsedRealtime()<deadline;
        var scope=new KanataP7NativeMemoryReviewState.Scope(request.worldId(),request.conversationId(),request.text());
        var session=replySession();
        if(request.kind()==KanataP7NativeChatCommand.Kind.LIST_MEMORY_CANDIDATES){
            memoryReview=null;
            var result=KanataP7NativeMemoryReviewStage.read(context,testAssets,session,KanataP7NativeMemoryReviewState.listRequest(scope,request.cursor()),current);
            return Map.of("state","OK","data",KanataP7NativeMemoryReviewState.listed(result.receipt(),scope,request.cursor()));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_MEMORY_CANDIDATE_OUTCOME){
            memoryReview=null;
            var result=KanataP7NativeMemoryReviewStage.read(context,testAssets,session,KanataP7NativeMemoryReviewState.inspectRequest(scope,request.cursor()),current);
            return Map.of("state","OK","data",KanataP7NativeMemoryReviewState.inspected(result.receipt(),scope,request.cursor()));
        }
        if(request.kind()==KanataP7NativeChatCommand.Kind.PREVIEW_MEMORY_CANDIDATE){
            memoryReview=null;
            var result=KanataP7NativeMemoryReviewStage.read(context,testAssets,session,KanataP7NativeMemoryReviewState.previewRequest(scope,request.cursor(),request.expectedRevision()),current);
            memoryReview=KanataP7NativeMemoryReviewState.begin(result.receipt(),scope,request.cursor(),request.expectedRevision(),result.issuedMonotonic());
            return Map.of("state","OK","data",memoryReview.wire());
        }
        var review=memoryReview;
        if(review==null||!review.matches(scope,request.cursor(),request.payload(),android.os.SystemClock.elapsedRealtime()))
            throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_REFUSED");
        if(request.kind()==KanataP7NativeChatCommand.Kind.NEXT_MEMORY_CANDIDATE){
            var result=KanataP7NativeMemoryReviewStage.read(context,testAssets,session,review.nextRequest(android.os.SystemClock.elapsedRealtime()),current);
            review.nextRecorded(result.receipt(),android.os.SystemClock.elapsedRealtime());return Map.of("state","OK","data",review.wire());
        }
        memoryReview=null;
        if(request.kind()==KanataP7NativeChatCommand.Kind.CANCEL_MEMORY_CANDIDATE)
            return Map.of("state","OK","data",Map.of("worldId",scope.world(),"conversationId",scope.conversation(),"instanceId",scope.actor(),"memoryId",request.cursor(),"ticket",request.payload(),"status","cancelled"));
        if(request.kind()!=KanataP7NativeChatCommand.Kind.CONFIRM_MEMORY_CANDIDATE)
            throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_REFUSED");
        String decision=request.expectedRevision()==1?"adopt":"dismiss";
        var write=new KanataP7NativeMemoryReviewStage.Write(review.confirmRequest(decision,android.os.SystemClock.elapsedRealtime()),()->current.getAsBoolean()&&review.current(android.os.SystemClock.elapsedRealtime()));
        session.executeScopedWriteRehearsal(testAssets,write);
        var committed=review.result(write.result().receipt(),"confirm");
        var outcome=KanataP7NativeMemoryReviewStage.read(context,testAssets,session,review.outcomeRequest(),current);
        var verified=review.result(outcome.receipt(),"outcome");
        if(!current.getAsBoolean()||!committed.equals(verified))throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_REFUSED");
        return Map.of("state","OK","data",verified);
    }

    private void releaseWorkerSession() {
        clearProviderUiFixture();
        eventReview=null;candidateReview=null;memoryReview=null;postReplyOrganizers.clear();
        preparedSource=null;replyPlan = null; replyTicket = null; replyDeadline = 0;
        fullReply=null;pendingProvider=null;lastProvider=null;replyDispatchChecked=null;replyDispatchedAttempt=null;providerAttempts=0;
        clearReminder();
        groupSelected=null;groupPrepared=null;groupPrefix.clear();
        var productPrevious=productSession;productSession=null;
        if(productPrevious!=null){try{productPrevious.close();}catch(RuntimeException refused){closeFailed.set(true);}}
        var restoredFreshPrevious=freshRestoredSession; freshRestoredSession=null;
        if(restoredFreshPrevious!=null){
            try{restoredFreshPrevious.close();}catch(RuntimeException refused){closeFailed.set(true);}
        }
        var freshPrevious = freshSession; freshSession = null;
        if (freshPrevious != null) {
            try { freshPrevious.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
        var rotatedPrevious = rotatedSession; rotatedSession = null;
        if (rotatedPrevious != null) {
            try { rotatedPrevious.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
        var migratedPrevious = migratedSession; migratedSession = null;
        if (migratedPrevious != null) {
            try { migratedPrevious.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
        var previous = session; session = null;
        if (previous != null) {
            try { previous.close(); } catch (RuntimeException refused) { closeFailed.set(true); }
        }
    }

    @Override public void close() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("P7_HOST_WRONG_THREAD");
        if (!live.compareAndSet(true, false)) return;
        admitted = false; pending = false;
        commandReceipt = null; commandBusy = false;
        if (attempt != null) attempt.complete(false);
        attempt = null;
        if (dialog != null) dialog.dismiss();
        dialog = null;
        activity.getApplication().unregisterActivityLifecycleCallbacks(this);
        worker.execute(() -> {
            try { releaseWorkerSession(); } finally {
                if (closeFailed.get()) drained.completeExceptionally(new IllegalStateException("P7_READ_SESSION_CLOSE_FAILED"));
                else drained.complete(null);
            }
        });
        worker.shutdown();
    }

    void awaitDrained(long timeout, java.util.concurrent.TimeUnit unit) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("P7_HOST_WRONG_THREAD");
        drained.get(timeout, unit);
    }

    @Override public void onActivityPaused(Activity a) { if (a == activity) close(); }
    @Override public void onActivityStopped(Activity a) { if (a == activity) close(); }
    @Override public void onActivityDestroyed(Activity a) { if (a == activity) close(); }
    @Override public void onActivityCreated(Activity a, Bundle state) {}
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityResumed(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
}
