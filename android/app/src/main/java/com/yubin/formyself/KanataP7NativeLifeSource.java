package com.yubin.formyself;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;

/** Explicitly selected weight source only, under the authenticated ordinary
 * worker's pinned read and existing writer drain. No raw preference key, data,
 * or fallback can cross the bridge. A later authorized foreground role call
 * may consume this internal projection; reminders must never use it. */
final class KanataP7NativeLifeSource {
    private static final int MAX_RECORDS=100_000,MAX_RAW=12*1024*1024,MAX_ROWS=14,MAX_PROJECTED=10500;
    private static final Comparator<WeightRow> ORDER=Comparator.comparing(WeightRow::date)
        .thenComparing(WeightRow::time).thenComparing(WeightRow::id);
    private KanataP7NativeLifeSource(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_WEIGHT_SOURCE_UNAVAILABLE");}
    record WeightRow(String id,String date,String time,double weight,String note){
        @Override public String toString(){return "P7WeightRow[redacted]";}
        JSONObject projected()throws Exception{
            return new JSONObject().put("id",id).put("date",date).put("time",time).put("weight",weight).put("note",note);
        }
    }
    record WeightProjection(String sourceDigest,List<WeightRow> rows){
        WeightProjection{rows=List.copyOf(rows);}
        @Override public String toString(){return "P7WeightProjection[redacted]";}
        JSONArray projected()throws Exception{
            var array=new JSONArray();for(var row:rows)array.put(row.projected());return array;
        }
    }
    record WeightAdmission(String status,KanataP7NativeLifeBindingQuery.Scope scope,WeightProjection projection){
        @Override public String toString(){return "P7WeightAdmission[redacted]";}
    }
    // Only read the typed CE source once the same pinned SQLite grant is ready.
    // This is the signed ordinary rehearsal boundary, not an ordinary release gate.
    static WeightAdmission readWeight(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readWeightChecked(context,db,catalog,guard,false,null);
    }
    /** Only the typed native provider pending transaction reaches this path.
     * The caller must keep the exact existing durable write/session guard. */
    static WeightAdmission readWeightForCommit(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readWeightChecked(context,db,catalog,guard,true,null);
    }
    static WeightAdmission readWeightForAggregate(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeLifeBindingQuery.Scope aggregate,boolean committing)throws Exception{
        if(aggregate==null)throw refused();
        return readWeightChecked(context,db,catalog,guard,committing,aggregate);
    }
    private static KanataP7NativeLifeBindingQuery.Scope scope(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,boolean committing,
            KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        if(aggregate!=null)return KanataP7NativeLifeBindingQuery.readAggregateSource(db,catalog,aggregate,"weight",guard,committing);
        return committing?KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,"weight",guard):
            KanataP7NativeLifeBindingQuery.readScope(db,catalog,"weight");
    }
    private static WeightAdmission readWeightChecked(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,boolean committing,KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        guard.check();
        var scope=scope(db,catalog,guard,committing,aggregate);
        guard.check();
        if(!"ready".equals(scope.status())||!scope.read())return new WeightAdmission(scope.status(),scope,null);
        try{
            if(context==null||context.isDeviceProtectedStorage()||(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))
                ||!"com.yubin.formyself".equals(context.getPackageName()))throw refused();
            File data=context.getDataDir();if(data==null||!data.isAbsolute())throw refused();
            String raw=KanataP7NativeInstallationUsage.readPinnedWeightXml(new File(data.getCanonicalFile(),"shared_prefs"));
            var projection=projectWeight(raw);
            guard.check();
            if(!scope.equals(scope(db,catalog,guard,committing,aggregate)))throw refused();
            guard.check();
            return new WeightAdmission("ready",scope,projection);
        }catch(Exception|LinkageError invalid){
            // No data, exception text, path, or raw selected value propagates.
            throw refused();
        }
    }
    static String digest(String raw)throws Exception{
        // Domain-separate an absent key from an actual empty JSON array.
        var hash=MessageDigest.getInstance("SHA-256");
        hash.update((byte)(raw==null?0:1));
        if(raw!=null)hash.update(raw.getBytes(StandardCharsets.UTF_8));
        var hex=new StringBuilder();for(byte b:hash.digest())hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return hex.toString();
    }
    static String checkedText(JsonReader reader,int limit,boolean trim)throws Exception{
        if(reader.peek()!=JsonToken.STRING)throw refused();
        String value=reader.nextString();
        if(value.indexOf(0)>=0||value.codePoints().anyMatch(cp->cp>=0xd800&&cp<=0xdfff))throw refused();
        if(value.length()<=limit)return value;
        if(!trim)throw refused();
        int end=limit;if(Character.isHighSurrogate(value.charAt(end-1)))end--;
        return value.substring(0,end);
    }
    static boolean validDate(String date){
        if(date==null||!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return false;
        int y=Integer.parseInt(date.substring(0,4)),m=Integer.parseInt(date.substring(5,7)),d=Integer.parseInt(date.substring(8,10));
        if(y<1||m<1||m>12||d<1)return false;
        int max=switch(m){case 2 -> y%4==0&&(y%100!=0||y%400==0)?29:28;case 4,6,9,11 -> 30;default -> 31;};
        return d<=max;
    }
    private static WeightRow row(JsonReader reader)throws Exception{
        if(reader.peek()!=JsonToken.BEGIN_OBJECT)throw refused();
        String id=null,date=null,time="",note="";Double weight=null;
        var names=new HashSet<String>();
        reader.beginObject();
        while(reader.hasNext()){
            String key=reader.nextName();if(key.length()>128||!names.add(key)||names.size()>32)throw refused();
            switch(key){
                case "id" -> id=checkedText(reader,120,false);
                case "date" -> date=checkedText(reader,10,false);
                case "time" -> time=checkedText(reader,5,false);
                case "note" -> note=checkedText(reader,420,true);
                case "weight" -> {
                    if(reader.peek()!=JsonToken.NUMBER)throw refused();
                    double value=reader.nextDouble();
                    if(!Double.isFinite(value)||value<20||value>300)throw refused();weight=value;
                }
                default -> reader.skipValue();
            }
        }
        reader.endObject();
        if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||!validDate(date)||weight==null
            ||!time.isEmpty()&&!time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"))throw refused();
        return new WeightRow(id,date,time,weight,note);
    }
    /** Bounded source projection matching newest date/time/id selection. Bad
     * records refuse the whole result rather than silently inventing history.
     * Keep a 14-row heap, not a large materialized JSONArray. */
    static WeightProjection projectWeight(String raw)throws Exception{
        if(raw==null)return new WeightProjection(digest(null),List.of());
        if(raw.length()>MAX_RAW)throw refused();
        var latest=new PriorityQueue<WeightRow>(MAX_ROWS,ORDER);
        var ids=new HashSet<String>();int count=0;
        try(var json=new JsonReader(new StringReader(raw))){
            json.setLenient(false);json.beginArray();
            while(json.hasNext()){
                if(++count>MAX_RECORDS)throw refused();
                var item=row(json);
                if(!ids.add(item.id()))throw refused();
                if(latest.size()<MAX_ROWS)latest.add(item);
                else if(ORDER.compare(item,latest.peek())>0){latest.poll();latest.add(item);}
            }
            json.endArray();if(json.peek()!=JsonToken.END_DOCUMENT)throw refused();
        }
        var sorted=new ArrayList<>(latest);sorted.sort(ORDER.reversed());
        var bounded=new ArrayList<WeightRow>();int chars=2;
        for(var item:sorted){
            int size=item.projected().toString().length()+(bounded.isEmpty()?0:1);
            if(chars+size>MAX_PROJECTED)break;
            chars+=size;bounded.add(item);
        }
        return new WeightProjection(digest(raw),bounded);
    }
}
