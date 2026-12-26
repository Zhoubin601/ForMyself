package com.yubin.formyself;

import android.content.Context;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;

/** Terminal-only private reply settlement. Only an already-persisted pending
 * receipt for the same trusted private plan may be finalized after source
 * revocation. This cannot read prompts, send a request or commit a reply. */
final class KanataP7NativeTerminalReplyUsage {
    private KanataP7NativeTerminalReplyUsage(){}
    static final class Write implements KanataP7NativeScopedWrite {
        private final KanataP7NativePrivateReply.Plan plan;
        private final KanataP7NativeProviderAttempt.Attempt before,after;
        private final java.util.function.BooleanSupplier current;
        Write(KanataP7NativePrivateReply.Plan plan,KanataP7NativeProviderAttempt.Attempt before,
                KanataP7NativeProviderAttempt.Attempt after,java.util.function.BooleanSupplier current){
            if(plan==null||before==null||after==null||current==null||!"pending".equals(before.status())
                    ||"pending".equals(after.status())||!before.sameRequest(after))throw refused();
            this.plan=plan;this.before=before;this.after=after;this.current=current;
        }
        KanataP7NativePrivateReply.Plan plan(){return plan;}
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            if((!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))||context==null||!"com.yubin.formyself".equals(context.getPackageName())
                    ||!current.getAsBoolean()||db.isReadOnly()||!db.inTransaction())throw refused();
            guard.check();KanataP7NativeProviderAttempt.record(db,catalog,guard,plan,before,after);guard.check();
        }
        private static IllegalStateException refused(){return new IllegalStateException("P7_TERMINAL_REPLY_USAGE_REFUSED");}
    }
}
