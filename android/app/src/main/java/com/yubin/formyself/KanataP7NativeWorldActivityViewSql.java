package com.yubin.formyself;

import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.List;

/** Query-only fixed catalog owner activity view on the existing signed worker. */
final class KanataP7NativeWorldActivityViewSql {
    private KanataP7NativeWorldActivityViewSql(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");}
    private static String checked(JSONObject catalog,KanataP7NativeWorldActivityView.Statement s)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(KanataDurableTxControl.sha256Hex(s.sql.getBytes(StandardCharsets.UTF_8)));
        need("business".equals(entry.getString("phase"))&&"query".equals(entry.getString("mode"))
            &&s.sql.equals(entry.getString("sql"))&&s.arity==entry.getInt("arity"));return s.sql;
    }
    static KanataP7NativeWorldActivityView.Tx bindForEventReview(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard){
        need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||BuildConfig.DEBUG&&BuildConfig.KANATA_PRODUCT_INTEGRATION)&&db!=null&&db.isOpen()&&(db.isReadOnly()||db.inTransaction()));
        return (s,args)->{
            need(args.length==s.arity);guard.check();long units=0;
            var result=new java.util.ArrayList<Map<String,Object>>();
            try(var rows=db.rawQuery(checked(catalog,s),args)){
                while(rows.moveToNext()){
                    need(result.size()<31&&rows.getColumnCount()<=9);
                    var row=new java.util.LinkedHashMap<String,Object>();
                    for(int i=0;i<rows.getColumnCount();i++){
                        Object value=switch(rows.getType(i)){case Cursor.FIELD_TYPE_INTEGER->rows.getLong(i);case Cursor.FIELD_TYPE_STRING->rows.getString(i);default->throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");};
                        if(value instanceof String text){need(text.length()<=8002);units+=text.length();}
                        need(units<=262144);row.put(rows.getColumnName(i),value);
                    }
                    result.add(Map.copyOf(row));guard.check();
                }
            }
            guard.check();return List.copyOf(result);
        };
    }
    static Map<String,Object> execute(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(KanataP7NativeChatCommand.isWorldActivityView(request));var tx=bindForEventReview(db,catalog,guard);
        return switch(request.kind()){
            case LIST_WORLD_ACTIVITY->KanataP7NativeWorldActivityView.list(tx,guard::check,request);
            case INSPECT_PRIVATE_ACTIVITY_SCENE->KanataP7NativeWorldActivityView.scene(tx,guard::check,request);
            case INSPECT_GROUP_ACTIVITY_LINK->KanataP7NativeWorldActivityView.group(tx,guard::check,request);
            default->throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");
        };
    }
}
