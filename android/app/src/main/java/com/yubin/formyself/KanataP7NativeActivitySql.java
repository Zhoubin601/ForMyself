package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Fixed SQL catalog adapter usable only in the existing signed ordinary
 * pinned native session. It does not acquire a lease or commit itself. */
final class KanataP7NativeActivitySql {
    private KanataP7NativeActivitySql(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");}
    private static String checked(JSONObject catalog,KanataP7NativeActivityControl.Statement s)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(s.sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&(s.write?"write":"query").equals(entry.getString("mode"))
                &&s.sql.equals(entry.getString("sql"))&&s.arity==entry.getInt("arity"));return s.sql;
    }
    static KanataP7NativeActivityControl.Transaction bind(SQLiteDatabase db,JSONObject catalog){
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        return new KanataP7NativeActivityControl.Transaction(){
            public Map<String,Object> one(KanataP7NativeActivityControl.Statement s,Object... args)throws Exception{
                need(!s.write&&args.length==s.arity);
                try(var row=db.rawQuery(checked(catalog,s),args)){
                    if(!row.moveToFirst())return null;
                    var result=new java.util.LinkedHashMap<String,Object>();
                    for(int i=0;i<row.getColumnCount();i++){
                        Object value=switch(row.getType(i)){case Cursor.FIELD_TYPE_INTEGER->row.getLong(i);case Cursor.FIELD_TYPE_STRING->row.getString(i);default->throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");};
                        result.put(row.getColumnName(i),value);
                    }
                    need(!row.moveToNext());return Map.copyOf(result);
                }
            }
            public int execute(KanataP7NativeActivityControl.Statement s,Object... args)throws Exception{
                need(s.write&&args.length==s.arity&&!db.isReadOnly()&&db.inTransaction());
                try(var stmt=db.compileStatement(checked(catalog,s))){
                    for(int i=0;i<args.length;i++){
                        if(args[i] instanceof Long n)stmt.bindLong(i+1,n);
                        else if(args[i] instanceof String value)stmt.bindString(i+1,value);
                        else throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");
                    }
                    return stmt.executeUpdateDelete();
                }
            }
        };
    }
    static KanataP7NativeActivityControl.Receipt inspect(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&(request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_ACTIVITY||request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_ACTIVITY));
        need((request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_ACTIVITY)==(request.conversationId()!=null)
                &&request.expectedRevision()==0&&request.text()==null&&request.cursor()==null&&request.payload()==null);
        return new KanataP7NativeActivityControl.Receipt(false,KanataP7NativeActivityControl.read(bind(db,catalog),guard::check,request.worldId(),request.conversationId()));
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;
        private final java.util.function.BooleanSupplier current;
        private KanataP7NativeActivityControl.Receipt receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            need(request!=null&&current!=null&&(request.kind()==KanataP7NativeChatCommand.Kind.SET_WORLD_ACTIVITY||request.kind()==KanataP7NativeChatCommand.Kind.SET_ACTOR_ACTIVITY));
            this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean()&&!db.isReadOnly()&&db.inTransaction());
            receipt=KanataP7NativeActivityControl.mutate(bind(db,catalog),guard::check,request,System.currentTimeMillis());
        }
        KanataP7NativeActivityControl.Receipt receipt(){need(receipt!=null);return receipt;}
    }
}
