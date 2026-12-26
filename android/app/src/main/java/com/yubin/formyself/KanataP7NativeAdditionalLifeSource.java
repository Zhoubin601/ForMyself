package com.yubin.formyself;

import android.content.Context;
import android.util.JsonReader;
import android.util.JsonToken;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;

/** Two additional fixed life repositories. This is an internal native
 * projection only. No arbitrary preference key, reader, or provider authority. */
final class KanataP7NativeAdditionalLifeSource {
    private static final int MAX_RAW=12*1024*1024,MAX_RECORDS=100_000,MAX_ROWS=14,MAX_PROJECTED=10500;
    enum Module {
        MOOD("mood"), SAVINGS("savings");
        final String key;
        Module(String key){this.key=key;}
    }
    private KanataP7NativeAdditionalLifeSource(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_LIFE_SOURCE_UNAVAILABLE");}
    sealed interface Row permits Mood,Savings{
        String id();
        JSONObject projected()throws Exception;
    }
    record Mood(String id,String date,String mood,String note,long created,boolean autoFilled) implements Row{
        @Override public String toString(){return "P7MoodRow[redacted]";}
        @Override public JSONObject projected()throws Exception{
            return new JSONObject().put("id",id).put("date",date).put("mood",mood).put("note",note);
        }
    }
    record Savings(String id,String name,double total,double remaining,String startDate,boolean cleared) implements Row{
        @Override public String toString(){return "P7SavingsRow[redacted]";}
        @Override public JSONObject projected()throws Exception{
            return new JSONObject().put("id",id).put("name",name).put("totalAmount",total)
                .put("remainingAmount",remaining).put("startDate",startDate).put("isCleared",cleared);
        }
    }
    record Projection(Module module,String sourceDigest,List<Row> rows){
        Projection{rows=List.copyOf(rows);}
        @Override public String toString(){return "P7LifeProjection[redacted]";}
        JSONArray projected()throws Exception{
            var array=new JSONArray();for(var row:rows)array.put(row.projected());return array;
        }
    }
    record Admission(String status,KanataP7NativeLifeBindingQuery.Scope scope,Projection projection){
        @Override public String toString(){return "P7LifeAdmission[redacted]";}
    }
    private static KanataP7NativeLifeBindingQuery.Scope scope(Module module,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,boolean commit,KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        if(aggregate!=null)return KanataP7NativeLifeBindingQuery.readAggregateSource(db,catalog,aggregate,module.key,guard,commit);
        return commit?KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,module.key,guard):
            KanataP7NativeLifeBindingQuery.readScope(db,catalog,module.key);
    }
    static Admission read(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readChecked(context,module,db,catalog,guard,false,null);
    }
    static Admission readForAggregate(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
            KanataP7NativeLifeBindingQuery.Scope aggregate,boolean committing)throws Exception{
        if(aggregate==null)throw refused();
        return readChecked(context,module,db,catalog,guard,committing,aggregate);
    }
    static Admission readForCommit(Context context,Module module,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        return readChecked(context,module,db,catalog,guard,true,null);
    }
    private static Admission readChecked(Context context,Module module,SQLiteDatabase db,JSONObject catalog,
            KanataP7NativeTurnWrite.Guard guard,boolean commit,KanataP7NativeLifeBindingQuery.Scope aggregate)throws Exception{
        if(module==null)throw refused();guard.check();
        var admitted=scope(module,db,catalog,guard,commit,aggregate);guard.check();
        if(!"ready".equals(admitted.status())||!admitted.read())return new Admission(admitted.status(),admitted,null);
        try{
            if(context==null||context.isDeviceProtectedStorage()||(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))
                    ||!"com.yubin.formyself".equals(context.getPackageName()))throw refused();
            File data=context.getDataDir();if(data==null||!data.isAbsolute())throw refused();
            File prefs=new File(data.getCanonicalFile(),"shared_prefs");
            String raw=switch(module){
                case MOOD->KanataP7NativeInstallationUsage.readPinnedMoodXml(prefs);
                case SAVINGS->KanataP7NativeInstallationUsage.readPinnedSavingsXml(prefs);
            };
            Projection value=project(module,raw);guard.check();
            if(!admitted.equals(scope(module,db,catalog,guard,commit,aggregate)))throw refused();
            guard.check();return new Admission("ready",admitted,value);
        }catch(Exception|LinkageError invalid){throw refused();}
    }
    // Comparator is ascending quality for the bounded heap. Mood is date,
    // createdAt, ID; savings gives uncleared plans priority then date/ID,
    // matching the persisted product reader. No auto-filled mood placeholders.
    private static final Comparator<Mood> MOOD_ORDER=Comparator.comparing(Mood::date).thenComparingLong(Mood::created).thenComparing(Mood::id);
    private static final Comparator<Savings> SAVINGS_ORDER=Comparator.comparing(Savings::cleared).reversed()
        .thenComparing(Savings::startDate).thenComparing(Savings::id,Comparator.reverseOrder());
    private static String text(JsonReader r,int max,boolean clip)throws Exception{return KanataP7NativeLifeSource.checkedText(r,max,clip);}
    private static void idDate(String id,String date){
        if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,119}")||!KanataP7NativeLifeSource.validDate(date))throw refused();
    }
    private static boolean flag(JsonReader r)throws Exception{
        if(r.peek()!=JsonToken.BOOLEAN)throw refused();return r.nextBoolean();
    }
    private static double amount(JsonReader r)throws Exception{
        if(r.peek()!=JsonToken.NUMBER)throw refused();double n=r.nextDouble();
        if(!Double.isFinite(n)||n<0||n>1e12)throw refused();return n;
    }
    private static long created(JsonReader r)throws Exception{
        if(r.peek()==JsonToken.NULL){r.nextNull();return 0;}
        if(r.peek()==JsonToken.STRING){
            String s=r.nextString();if(!s.matches("[0-9]{1,16}"))throw refused();
            long n=Long.parseLong(s);if(n>9_007_199_254_740_991L)throw refused();return n;
        }
        if(r.peek()!=JsonToken.NUMBER)throw refused();double n=r.nextDouble();
        if(!Double.isFinite(n)||n<0||n>9_007_199_254_740_991L||n!=(long)n)throw refused();return (long)n;
    }
    private static Row row(Module module,JsonReader r)throws Exception{
        if(r.peek()!=JsonToken.BEGIN_OBJECT)throw refused();
        String id=null,date=null,mood=null,note="",name=null;long created=0;
        Double total=null,remaining=null;boolean filled=false,cleared=false;
        var fields=new HashSet<String>();r.beginObject();
        while(r.hasNext()){
            String key=r.nextName();if(key.length()>128||!fields.add(key)||fields.size()>64)throw refused();
            if("id".equals(key)){id=text(r,120,false);continue;}
            if(module==Module.MOOD){
                switch(key){
                    case "date"->date=text(r,10,false);
                    case "mood"->mood=text(r,64,false);
                    case "note"->note=text(r,420,true);
                    case "createdAt"->created=created(r);
                    case "autoFilled"->filled=flag(r);
                    default->r.skipValue();
                }
            }else{
                switch(key){
                    case "startDate"->date=text(r,10,false);
                    case "name"->name=text(r,160,true);
                    case "totalAmount"->total=amount(r);
                    case "remainingAmount"->remaining=amount(r);
                    case "isCleared"->cleared=flag(r);
                    default->r.skipValue();
                }
            }
        }
        r.endObject();idDate(id,date);
        if(module==Module.MOOD){
            if(mood==null||mood.isBlank()||mood.codePoints().anyMatch(cp->cp<32||cp==127))throw refused();
            return new Mood(id,date,mood,note,created,filled);
        }
        if(name==null||name.isBlank()||total==null||remaining==null||remaining>total)throw refused();
        return new Savings(id,name,total,remaining,date,cleared);
    }
    static Projection project(Module module,String raw)throws Exception{
        if(module==null)throw refused();
        if(raw==null)return new Projection(module,KanataP7NativeLifeSource.digest(null),List.of());
        if(raw.length()>MAX_RAW)throw refused();
        Comparator<Row> order=(a,b)->module==Module.MOOD?MOOD_ORDER.compare((Mood)a,(Mood)b):SAVINGS_ORDER.compare((Savings)a,(Savings)b);
        var latest=new PriorityQueue<Row>(MAX_ROWS,order);
        var ids=new HashSet<String>();int count=0;
        try(var json=new JsonReader(new StringReader(raw))){
            json.setLenient(false);json.beginArray();
            while(json.hasNext()){
                if(++count>MAX_RECORDS)throw refused();
                var item=row(module,json);if(!ids.add(item.id()))throw refused();
                if(item instanceof Mood mood&&mood.autoFilled())continue;
                if(latest.size()<MAX_ROWS)latest.add(item);
                else if(order.compare(item,latest.peek())>0){latest.poll();latest.add(item);}
            }
            json.endArray();if(json.peek()!=JsonToken.END_DOCUMENT)throw refused();
        }
        var sorted=new ArrayList<>(latest);sorted.sort(order.reversed());
        var bounded=new ArrayList<Row>();int chars=2;
        for(var item:sorted){
            int size=item.projected().toString().length()+(bounded.isEmpty()?0:1);
            if(chars+size>MAX_PROJECTED)break;
            chars+=size;bounded.add(item);
        }
        return new Projection(module,KanataP7NativeLifeSource.digest(raw),bounded);
    }
}
