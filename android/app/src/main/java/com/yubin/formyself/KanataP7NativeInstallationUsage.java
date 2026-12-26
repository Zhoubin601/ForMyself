package com.yubin.formyself;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Xml;
import android.util.JsonReader;
import android.util.JsonToken;
import org.xmlpull.v1.XmlPullParser;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Read only the local non-role ledger under the authenticated native
 * worker's existing stable lock and writer fences. Do not use
 * SharedPreferences.get(): it may recover a backup or silently return
 * an empty map for malformed XML. No other value or raw ledger is returned. */
final class KanataP7NativeInstallationUsage {
    private static final int MAX_LEDGER=512_000,MAX_PENDING=512,MAX_TERMINAL=72;
    // Fixed internal reader choices only; do not expose a preference key to
    // the renderer. Weight projection has its own bounded JSON decoder.
    private enum Source{
        LEDGER("my_ai_installation_usage_v1",MAX_LEDGER),
        WEIGHT("my_weight_records_data",12*1024*1024),
        MOOD("my_mood_records_data",12*1024*1024),
        SAVINGS("my_debt_manager_data",12*1024*1024),
        SCHEDULE("my_schedule_data_v2",12*1024*1024),
        TODO("my_todo_data_v1",12*1024*1024);
        final String key;final int max;
        Source(String key,int max){this.key=key;this.max=max;}
    }
    private static final long MAX_INTEGER=9_007_199_254_740_991L,MAX_XML_BYTES=32L*1024*1024;
    private static final Set<String> SOURCES=Set.of("legacy","reminder","connection");
    private static final Set<String> TERMINAL=Set.of("succeeded","failed");
    private static final Set<String> TIERS=Set.of("flash","pro","unpriced");
    private static final Set<String> FLASH=Set.of("deepseek-flash","deepseek-v4-flash","deepseek-v4-flash-vision-exp");
    private static final Set<String> PRO=Set.of("deepseek-v4-pro");
    private KanataP7NativeInstallationUsage(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_INSTALLATION_USAGE_UNAVAILABLE");}
    static Map<String,Object> read(Context context,KanataP7NativeTurnWrite.Guard guard)throws Exception{
        guard.check();
        Map<String,Object> result;
        try{
            if(context==null||context.isDeviceProtectedStorage()||(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))
                ||!"com.yubin.formyself".equals(context.getPackageName()))throw refused();
            File data=context.getDataDir();if(data==null||!data.isAbsolute())throw refused();
            String raw=readPinnedXml(new File(data.getCanonicalFile(),"shared_prefs"));
            var groups=raw==null?java.util.List.<Map<String,Object>>of():decodeLedger(strictLedger(raw));
            result=Map.of("state","AVAILABLE","priceVersion",KanataP7NativeUsageQuery.PRICE_VERSION,"groups",groups);
        }catch(Exception|LinkageError invalid){
            // Unavailable is not zero; the independently verified role totals
            // remain displayable. Never read a fallback or recover sidecars.
            result=Map.of("state","UNAVAILABLE");
        }
        guard.check();return result;
    }
    private static StructStat stat(File file)throws Exception{
        try{return Os.lstat(file.getPath());}
        catch(ErrnoException error){if(error.errno==OsConstants.ENOENT)return null;throw error;}
    }
    private static boolean same(StructStat a,StructStat b){
        return a!=null&&b!=null&&a.st_dev==b.st_dev&&a.st_ino==b.st_ino&&a.st_size==b.st_size
            &&a.st_nlink==b.st_nlink&&a.st_mode==b.st_mode&&a.st_mtime==b.st_mtime&&a.st_ctime==b.st_ctime;
    }
    private static void noRecovery(File file)throws Exception{
        if(stat(new File(file.getPath()+".bak"))!=null||stat(new File(file.getPath()+".new"))!=null)throw refused();
    }
    // Java-internal reader; production supplies only the canonical CE path.
    static String readPinnedXml(File dir)throws Exception{return readPinnedXml(dir,Source.LEDGER);}
    static String readPinnedWeightXml(File dir)throws Exception{return readPinnedXml(dir,Source.WEIGHT);}
    static String readPinnedMoodXml(File dir)throws Exception{return readPinnedXml(dir,Source.MOOD);}
    static String readPinnedSavingsXml(File dir)throws Exception{return readPinnedXml(dir,Source.SAVINGS);}
    static String readPinnedScheduleXml(File dir)throws Exception{return readPinnedXml(dir,Source.SCHEDULE);}
    static String readPinnedTodoXml(File dir)throws Exception{return readPinnedXml(dir,Source.TODO);}
    private static String readPinnedXml(File dir,Source source)throws Exception{
        var directory=stat(dir);
        if(directory==null){if(stat(dir)!=null)throw refused();return null;}
        if(!OsConstants.S_ISDIR(directory.st_mode))throw refused();
        File file=new File(dir,"CapacitorStorage.xml");
        noRecovery(file);
        var before=stat(file);
        if(before==null){noRecovery(file);if(stat(file)!=null||!same(directory,stat(dir)))throw refused();return null;}
        if(!OsConstants.S_ISREG(before.st_mode)||before.st_nlink!=1||before.st_size<=0||before.st_size>MAX_XML_BYTES)throw refused();
        var fd=Os.open(file.getPath(),OsConstants.O_RDONLY|OsConstants.O_NOFOLLOW|OsConstants.O_CLOEXEC,0);
        try{
            if(!same(before,Os.fstat(fd)))throw refused();
            try(var stream=new FileInputStream(fd)){
                String value=extract(new BoundedInput(stream),source);
                if(!same(before,Os.fstat(fd))||!same(before,stat(file))||!same(directory,stat(dir)))throw refused();
                noRecovery(file);return value;
            }
        }finally{if(fd.valid())Os.close(fd);}
    }
    private static final class BoundedInput extends FilterInputStream{
        long read=0;BoundedInput(InputStream in){super(in);}
        private void used(long size)throws java.io.IOException{if(size>0&&(read+=size)>MAX_XML_BYTES)throw new java.io.IOException("P7_INSTALLATION_USAGE_LIMIT");}
        @Override public int read()throws java.io.IOException{int value=super.read();if(value>=0)used(1);return value;}
        @Override public int read(byte[] buf,int off,int len)throws java.io.IOException{int n=super.read(buf,off,len);used(n);return n;}
        @Override public long skip(long n)throws java.io.IOException{long size=super.skip(n);used(size);return size;}
    }
    // Shared ledger JSON is strict, generated by JSON.stringify. Android's
    // JSONObject parser is lenient: reject comments, duplicate keys, trailing
    // values, fractional numbers and noncanonical integer syntax up front.
    static JSONObject strictLedger(String raw)throws Exception{
        if(raw==null||raw.length()>MAX_LEDGER)throw refused();
        try(var reader=new JsonReader(new StringReader(raw))){
            reader.setLenient(false);Object result=strictValue(reader,0);
            if(!(result instanceof JSONObject object)||reader.peek()!=JsonToken.END_DOCUMENT)throw refused();
            return object;
        }
    }
    private static Object strictValue(JsonReader reader,int depth)throws Exception{
        if(depth>5)throw refused();
        return switch(reader.peek()){
            case BEGIN_OBJECT -> {
                var object=new JSONObject();var names=new HashSet<String>();
                reader.beginObject();
                while(reader.hasNext()){
                    String key=reader.nextName();if(!names.add(key)||key.length()>64||names.size()>12)throw refused();
                    object.put(key,strictValue(reader,depth+1));
                }
                reader.endObject();yield object;
            }
            case BEGIN_ARRAY -> {
                var array=new JSONArray();reader.beginArray();
                while(reader.hasNext()){if(array.length()>=MAX_PENDING)throw refused();array.put(strictValue(reader,depth+1));}
                reader.endArray();yield array;
            }
            case STRING -> reader.nextString();
            case BOOLEAN -> reader.nextBoolean();
            case NULL -> {reader.nextNull();yield JSONObject.NULL;}
            case NUMBER -> {
                String number=reader.nextString();
                if(!number.matches("0|[1-9][0-9]{0,15}"))throw refused();
                long value=Long.parseLong(number);if(value>MAX_INTEGER)throw refused();yield value;
            }
            default -> throw refused();
        };
    }
    /** Parser only, also used for bounded synthetic Android fixture tests. */
    static String extractLedger(InputStream stream)throws Exception{return extract(stream,Source.LEDGER);}
    static String extractWeight(InputStream stream)throws Exception{return extract(stream,Source.WEIGHT);}
    static String extractMood(InputStream stream)throws Exception{return extract(stream,Source.MOOD);}
    static String extractSavings(InputStream stream)throws Exception{return extract(stream,Source.SAVINGS);}
    static String extractSchedule(InputStream stream)throws Exception{return extract(stream,Source.SCHEDULE);}
    static String extractTodo(InputStream stream)throws Exception{return extract(stream,Source.TODO);}
    private static String extract(InputStream stream,Source source)throws Exception{
        var parser=Xml.newPullParser();parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);parser.setInput(stream,"UTF-8");
        boolean root=false,closed=false,seen=false;String found=null;
        for(int event=parser.nextToken();event!=XmlPullParser.END_DOCUMENT;event=parser.nextToken()){
            if(event==XmlPullParser.DOCDECL)throw refused();
            if(event==XmlPullParser.START_TAG){
                if(parser.getDepth()==1){
                    if(root||closed||!"map".equals(parser.getName()))throw refused();root=true;
                }else if(!root||closed)throw refused();
                if(parser.getDepth()==2&&source.key.equals(parser.getAttributeValue(null,"name"))){
                    if(seen||!"string".equals(parser.getName())||parser.getAttributeCount()!=1)throw refused();
                    seen=true;var value=new StringBuilder();
                    for(int part=parser.nextToken();;part=parser.nextToken()){
                        if(part==XmlPullParser.END_TAG&&parser.getDepth()==2&&"string".equals(parser.getName()))break;
                        if(part!=XmlPullParser.TEXT&&part!=XmlPullParser.CDSECT&&part!=XmlPullParser.ENTITY_REF&&part!=XmlPullParser.IGNORABLE_WHITESPACE)throw refused();
                        String text=parser.getText();if(text==null||text.length()>source.max-value.length())throw refused();value.append(text);
                    }
                    found=value.toString();
                }
            }else if(event==XmlPullParser.END_TAG&&parser.getDepth()==1){
                if(!root||closed||!"map".equals(parser.getName()))throw refused();closed=true;
            }else if((!root||closed||parser.getDepth()==1)&&event==XmlPullParser.TEXT&&!parser.isWhitespace())throw refused();
        }
        if(!root||!closed)throw refused();
        return found;
    }
    private static void exact(JSONObject x,String... keys)throws Exception{
        if(x==null||x.length()!=keys.length)throw refused();
        for(String key:keys)if(!x.has(key))throw refused();
    }
    private static long number(JSONObject x,String key,long min)throws Exception{
        Object raw=x.get(key);if(!(raw instanceof Number n))throw refused();
        long v=n.longValue();if(n.doubleValue()!=(double)v||v<min||v>MAX_INTEGER)throw refused();return v;
    }
    private static long add(long a,long b){long v=Math.addExact(a,b);if(v<0||v>MAX_INTEGER)throw refused();return v;}
    private static String text(JSONObject x,String key)throws Exception{
        Object v=x.get(key);if(!(v instanceof String s))throw refused();return s;
    }
    private static boolean flag(JSONObject x,String key)throws Exception{
        Object value=x.get(key);if(!(value instanceof Boolean b))throw refused();return b;
    }
    private static String member(JSONObject x,String key,Set<String> choices)throws Exception{
        String v=text(x,key);if(!choices.contains(v))throw refused();return v;
    }
    private static String tier(JSONObject row)throws Exception{
        String model=text(row,"model");
        if(!model.matches("[a-zA-Z0-9._:/-]{1,100}"))throw refused();
        if(flag(row,"officialProvider")){
            if(FLASH.contains(model))return "flash";if(PRO.contains(model))return "pro";
        }
        return "unpriced";
    }
    private record Group(String source,String status,String tier,boolean measured,long count,long input,long output,Long cacheHits){
        String key(){return source+":"+status+":"+tier+":"+measured+":"+(cacheHits!=null);}
        Map<String,Object> wire(){
            var group=new LinkedHashMap<String,Object>();group.put("source",source);group.put("status",status);group.put("tier",tier);
            group.put("measured",measured);group.put("count",count);group.put("input",input);group.put("output",output);group.put("cacheHits",cacheHits);
            return java.util.Collections.unmodifiableMap(group);
        }
        @Override public String toString(){return "P7InstallationUsageGroup[redacted]";}
    }
    /** Validate the exact shared ledger schema and sequence conservation,
     * then collapse pending receipts before any data crosses the WebView. */
    static java.util.List<Map<String,Object>> decodeLedger(JSONObject ledger)throws Exception{
        exact(ledger,"version","priceVersion","sequence","pending","groups");
        if(number(ledger,"version",1)!=1||!KanataP7NativeUsageQuery.PRICE_VERSION.equals(text(ledger,"priceVersion")))throw refused();
        long sequence=number(ledger,"sequence",0);
        var pending=ledger.getJSONArray("pending");var terminal=ledger.getJSONArray("groups");
        if(pending.length()>MAX_PENDING||terminal.length()>MAX_TERMINAL)throw refused();
        var seenSequences=new HashSet<Long>();var seenNonces=new HashSet<String>();
        var grouped=new LinkedHashMap<String,Group>();long count=pending.length();
        for(int i=0;i<terminal.length();i++){
            var row=terminal.getJSONObject(i);
            exact(row,"source","status","tier","measured","count","input","output","cacheHits");
            boolean measured=flag(row,"measured");long input=number(row,"input",0);
            Long hits=row.isNull("cacheHits")?null:number(row,"cacheHits",0);
            if(hits!=null&&(!measured||hits>input))throw refused();
            var group=new Group(member(row,"source",SOURCES),member(row,"status",TERMINAL),member(row,"tier",TIERS),
                    measured,number(row,"count",1),input,number(row,"output",0),hits);
            if(grouped.putIfAbsent(group.key(),group)!=null)throw refused();count=add(count,group.count());
        }
        if(count!=sequence)throw refused();
        for(int i=0;i<pending.length();i++){
            var row=pending.getJSONObject(i);
            exact(row,"sequence","nonce","source","model","officialProvider","startedAt","transport","estimatedInputTokens");
            long n=number(row,"sequence",1);String nonce=text(row,"nonce");
            if(n>sequence||!seenSequences.add(n)||!nonce.matches("[0-9a-f-]{36}")||!seenNonces.add(nonce))throw refused();
            number(row,"startedAt",0);member(row,"transport",Set.of("json","stream"));
            var group=new Group(member(row,"source",SOURCES),"pending",tier(row),false,1,number(row,"estimatedInputTokens",0),0,null);
            var previous=grouped.get(group.key());
            if(previous!=null)group=new Group(group.source(),group.status(),group.tier(),false,add(previous.count(),1),add(previous.input(),group.input()),0,null);
            grouped.put(group.key(),group);
        }
        if(grouped.size()>MAX_TERMINAL+9)throw refused();
        var out=new ArrayList<Map<String,Object>>();for(var group:grouped.values())out.add(group.wire());
        return java.util.List.copyOf(out);
    }
}
