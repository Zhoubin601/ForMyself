package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.List;

/** Fixed schedule catalog adapter; caller holds signed native worker and generation. */
final class KanataP7NativeVirtualScheduleSql {
    private KanataP7NativeVirtualScheduleSql(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");}
    private static String checked(JSONObject catalog,KanataP7NativeVirtualSchedule.Statement s)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(s.sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&(s.write?"write":"query").equals(entry.getString("mode"))
            &&s.sql.equals(entry.getString("sql"))&&s.arity==entry.getInt("arity"));return s.sql;
    }
    static KanataP7NativeVirtualSchedule.Tx bind(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard){
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        var activity=KanataP7NativeActivitySql.bind(db,catalog);
        return new KanataP7NativeVirtualSchedule.Tx(){
            public List<Map<String,Object>> query(KanataP7NativeVirtualSchedule.Statement s,Object... args)throws Exception{
                need(!s.write&&args.length==s.arity);guard.check();
                var result=new java.util.ArrayList<Map<String,Object>>();
                try(var rows=db.rawQuery(checked(catalog,s),args)){
                    while(rows.moveToNext()){
                        need(result.size()<51&&rows.getColumnCount()<=7);
                        var row=new java.util.LinkedHashMap<String,Object>();
                        for(int i=0;i<rows.getColumnCount();i++){
                            Object value=switch(rows.getType(i)){case Cursor.FIELD_TYPE_INTEGER->rows.getLong(i);case Cursor.FIELD_TYPE_STRING->rows.getString(i);default->throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");};
                            if(value instanceof String text)need(text.length()<=200);
                            row.put(rows.getColumnName(i),value);
                        }
                        result.add(Map.copyOf(row));guard.check();
                    }
                }
                guard.check();return List.copyOf(result);
            }
            public int execute(KanataP7NativeVirtualSchedule.Statement s,Object... args)throws Exception{
                need(s.write&&args.length==s.arity&&!db.isReadOnly()&&db.inTransaction());guard.check();
                int affected;
                try(var stmt=db.compileStatement(checked(catalog,s))){
                    for(int i=0;i<args.length;i++){
                        if(args[i] instanceof Long n)stmt.bindLong(i+1,n);
                        else if(args[i] instanceof String text){need(text.length()<=200);stmt.bindString(i+1,text);}
                        else throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");
                    }
                    affected=stmt.executeUpdateDelete();
                }
                guard.check();return affected;
            }
            public KanataP7NativeActivityControl.Projection scope(String world,String actor)throws Exception{
                return KanataP7NativeActivityControl.read(activity,guard::check,world,actor);
            }
            public void advance(String world,long revision,long watermark)throws Exception{
                guard.check();need(activity.execute(KanataP7NativeActivityControl.Statement.WORLD_BARRIER,watermark,world,revision)==1);guard.check();
            }
        };
    }
    static KanataP7NativeVirtualSchedule.Page list(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        return KanataP7NativeVirtualSchedule.list(bind(db,catalog,guard),guard::check,request);
    }
    static Map<String,Object> inspect(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        return KanataP7NativeVirtualSchedule.inspect(bind(db,catalog,guard),guard::check,request);
    }
    static final class Write implements KanataP7NativeScopedWrite{
        private final KanataP7NativeChatCommand.Request request;
        private final java.util.function.BooleanSupplier current;
        private KanataP7NativeVirtualSchedule.Receipt receipt;
        Write(KanataP7NativeChatCommand.Request request,java.util.function.BooleanSupplier current){
            need(request!=null&&current!=null&&(request.kind()==KanataP7NativeChatCommand.Kind.CREATE_ACTOR_SCHEDULE
                ||request.kind()==KanataP7NativeChatCommand.Kind.EDIT_ACTOR_SCHEDULE||request.kind()==KanataP7NativeChatCommand.Kind.DELETE_ACTOR_SCHEDULE));
            this.request=request;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean()&&!db.isReadOnly()&&db.inTransaction());
            receipt=KanataP7NativeVirtualSchedule.mutate(bind(db,catalog,guard),guard::check,request,System.currentTimeMillis(),()->java.util.UUID.randomUUID().toString());
        }
        KanataP7NativeVirtualSchedule.Receipt receipt(){need(receipt!=null);return receipt;}
    }
}
