package com.yubin.formyself;

import android.content.Context;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;

/** Closed signed-rehearsal mutation protocol. Each type owns a fixed domain
 * operation; no renderer-provided SQL, callback or migration authority. The
 * session pins its authenticated worker, generation and writer fence. */
sealed interface KanataP7NativeScopedWrite permits KanataP7NativeRoleReminder.Write, KanataP7NativePreparedSourceSave.Write,
        KanataP7NativeWeightInsight.Write, KanataP7NativeAdditionalLifeInsight.Write,
        KanataP7NativeRecurringLifeInsight.Write, KanataP7NativeAggregateLifeInsight.Write,
        KanataP7NativeRoleControls.Write, KanataP7NativeActivitySql.Write, KanataP7NativeVirtualScheduleSql.Write, KanataP7NativeWorldPolicySql.Write, KanataP7NativeManualWindow.Write, KanataP7NativeManualWindow.FixtureSeed, KanataP7NativeEventManagement.Write, KanataP7NativeCandidateEvent.Write, KanataP7NativeSocialStage.Write, KanataP7NativeSocialStage.FixtureSeed, KanataP7NativeActualSummaryStage.Write, KanataP7NativeActualMemoryStage.Write, KanataP7NativeActualContactStage.Write, KanataP7NativeMemoryReviewStage.Write, KanataP7NativeActualContactStage.HistoricalWorldSeed, KanataP7NativeMessageRevisionRehearsal.Write,
        KanataP7NativeCardImportRehearsal.Write, KanataP7NativeGroupLimits.Write, KanataP7NativeTerminalReplyUsage.Write,
        KanataP7NativeDeferredReply.SourceWrite, KanataP7NativeDeferredReply.ActionWrite,
        KanataP7NativeDeferredReply.FailureWrite, KanataP7NativeDeferredReply.GroupFailureWrite, KanataP7NativeDeferredReply.ExpireWrite, KanataP7NativeReplyTiming.Write, KanataP7NativeReplyTiming.ConfiguredWrite {
    java.util.function.BooleanSupplier current();
    void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception;
}
