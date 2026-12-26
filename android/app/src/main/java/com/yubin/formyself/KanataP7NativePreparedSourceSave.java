package com.yubin.formyself;

import android.content.Context;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;

import java.util.Map;
import java.util.function.BooleanSupplier;

/** Native-only one-use source-save reservation, no SQL, identity, time or
 * message ID supplied by the renderer. Only existing signed owner dispatch. */
final class KanataP7NativePreparedSourceSave {
    record Plan(String ticket,KanataP7NativeTurnWrite.Turn turn,long deadline){
        @Override public String toString(){return "P7PreparedSource[redacted]";}
    }
    private KanataP7NativePreparedSourceSave(){}
    static Plan prepare(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
            String world,String conversation,String text,long deadline)throws Exception{
        var turn=KanataP7NativeTurnWrite.prepareFreshImmediate(tx,guard,world,conversation,text);
        return new Plan(java.util.UUID.randomUUID().toString(),turn,deadline);
    }
    static Map<String,Object> receipt(Plan plan,boolean includeTicket){
        var t=plan.turn();
        return includeTicket?Map.of("worldId",t.world(),"conversationId",t.conversation(),"messageId",t.source(),"ticket",plan.ticket()):
                Map.of("worldId",t.world(),"conversationId",t.conversation(),"messageId",t.source());
    }
    record Write(Plan plan,BooleanSupplier current) implements KanataP7NativeScopedWrite {
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            if(plan==null||!current.getAsBoolean())throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            var receipt=KanataP7NativeTurnWrite.save(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,plan.turn());
            if(!plan.turn().source().equals(receipt.sourceId())||receipt.sourceRevision()!=1||receipt.pendingId()!=null)
                throw new IllegalStateException("P7_PREPARED_SOURCE_REFUSED");
            if(KanataP7NativeChatPlugin.productBuild(context))
                KanataP7NativeReplyTiming.schedulePreparedProduct(context,db,catalog,guard,plan.turn(),receipt);
            guard.check();
        }
    }
}
