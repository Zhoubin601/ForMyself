package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Closed signed native policy-only transaction adapter. */
final class KanataP7NativeWorldPolicySql {
    private KanataP7NativeWorldPolicySql(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");}
    private static String checked(JSONObject catalog,KanataP7NativeWorldPolicy.Statement s)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(s.sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&(s.write?"write":"query").equals(entry.getString("mode"))
            &&s.sql.equals(entry.getString("sql"))&&s.arity==entry.getInt("arity"));return s.sql;
    }
    static KanataP7NativeWorldPolicy.Tx bind(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard){
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        var activity=KanataP7NativeActivitySql.bind(db,catalog);
        return new KanataP7NativeWorldPolicy.Tx(){
            public Map<String,Object> one(KanataP7NativeWorldPolicy.Statement s,Object... args)throws Exception{
                need(!s.write&&args.length==s.arity);guard.check();
                try(var row=db.rawQuery(checked(catalog,s),args)){
                    if(!row.moveToFirst())return null;
                    var result=new java.util.LinkedHashMap<String,Object>();need(row.getColumnCount()<=7);
                    for(int i=0;i<row.getColumnCount();i++){
                        String key=row.getColumnName(i);int type=row.getType(i);
                        if(type==Cursor.FIELD_TYPE_NULL&&"social_channel".equals(key))continue;
                        Object value=switch(type){case Cursor.FIELD_TYPE_INTEGER->row.getLong(i);case Cursor.FIELD_TYPE_STRING->row.getString(i);default->throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");};
                        if(value instanceof String text)need(text.length()<=200);
                        result.put(key,value);
                    }
                    need(!row.moveToNext());guard.check();return Map.copyOf(result);
                }
            }
            public int execute(KanataP7NativeWorldPolicy.Statement s,Object... args)throws Exception{
                need(s.write&&args.length==s.arity&&!db.isReadOnly()&&db.inTransaction());guard.check();int affected;
                try(var stmt=db.compileStatement(checked(catalog,s))){
                    for(int i=0;i<args.length;i++){
                        if(args[i] instanceof Long n)stmt.bindLong(i+1,n);
                        else if(args[i] instanceof String text){need(text.length()<=200);stmt.bindString(i+1,text);}
                        else throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");
                    }
                    affected=stmt.executeUpdateDelete();
                }
                guard.check();return affected;
            }
            public KanataP7NativeActivityControl.World world(String id)throws Exception{return KanataP7NativeActivityControl.read(activity,guard::check,id,null).world();}
            public void advance(String id,long revision,long watermark)throws Exception{
                guard.check();need(activity.execute(KanataP7NativeActivityControl.Statement.WORLD_BARRIER,watermark,id,revision)==1);guard.check();
            }
        };
    }
    static KanataP7NativeWorldPolicy.Receipt inspect(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_WORLD_POLICY&&request.conversationId()==null
            &&request.text()==null&&request.cursor()==null&&request.payload()==null&&request.expectedRevision()==0);
        return new KanataP7NativeWorldPolicy.Receipt(false,KanataP7NativeWorldPolicy.read(bind(db,catalog,guard),guard::check,request.worldId()));
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;private final java.util.function.BooleanSupplier current;
        private KanataP7NativeWorldPolicy.Receipt receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            need(request!=null&&current!=null&&request.kind()==KanataP7NativeChatCommand.Kind.SET_WORLD_POLICY);this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean()&&!db.isReadOnly()&&db.inTransaction());
            receipt=KanataP7NativeWorldPolicy.mutate(bind(db,catalog,guard),guard::check,request,System.currentTimeMillis());
        }
        KanataP7NativeWorldPolicy.Receipt receipt(){need(receipt!=null);return receipt;}
    }
}
