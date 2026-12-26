package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.FutureTask;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;

/** Offline, signed ordinary-package card import rehearsal. No renderer registration,
 * no authority to select a file or open a database. Caller owns the transaction. */
public final class KanataP7NativeCardImportRehearsal {
    private static final int MAX_BYTES=8*1024*1024, CHUNK=196608, MAX_CHARS=2*1024*1024;
    private static final String LARGE_VERSION="accb231ee0d1bdd5b63045696be79007922891e27b39880a9953fad68a916ffb";
    private static final String EXTENDED_VERSION="776261b5b8702878ca9cfb4aff275644de36f6b66a3bf82acac191a4b47bb212";
    private static final int LARGE_ARGS=82, LARGE_CHARS=20_000_000, EXTENDED_ARGS=124, EXTENDED_CHARS=30_001_000;
    private static final String REFUSED="{\"ok\":false}";
    private static final java.util.Set<String> IDS=java.util.Set.of(
        "776261b5b8702878ca9cfb4aff275644de36f6b66a3bf82acac191a4b47bb212",
        "2b68808c9b60912240847106e7ff12a903ae2ba8ca7461a9e0f9eb9d3081cde1",
        "2bcebfe23d4c41f4d51ff019eeb5de2671a78d721a58cd10e15393e123fd5961",
        "3967f4d9456101027cf542c0f9757e6b8c91b3f681cb5fdd12f6933f3b5d6726",
        "432878c35cfc31fa24ec9c61c84663fb5cc3bb4d9320387de27c2073f3300afe",
        "459ce3840869f8728bf8294f18eb8a244617563054c5bdf6a814b5d1b5f1c1f6",
        "7125ef2efb53602ac14c028e933925eb7c8b91739773143b05f226829105f4a7",
        "8179fdd8eb9ce21a8c6d5fe96c878247365335b6f9dc880e020dadcad3019365",
        "a3bf2f88ae4a10c2bd5201b48ef9e588b24ff49567f96052ae2bf5d49ded0bb7",
        "accb231ee0d1bdd5b63045696be79007922891e27b39880a9953fad68a916ffb",
        "aed074814561b799cdbf1b23403eb4db6bab59a27c5bee60936b2a2a222f7c96",
        "c29479d5127fc70cbcdbbdbc4450718c6d560f827ba659f5b1776162f0e90cc4",
        "ce4e3d3ea324dd75769f34c87bef93e6a423d5803c08483cc92ba786158c0a17",
        "d57eddb4b7a158c0966c9d147097c555126b38df9e3c4efe96a07e116375c439",
        "eb0ad0955753ec6e8cf4b9d10a4161c5114711ad122582a8974f0c73e6402355",
        "efcb369ac66142faed459db2c55e396ea97d1098e59be896ac82f57589f61483",
        "f0edc2a8a35b45bcdd06e1983736044ed62c42f16c44a3c3ca20d220af8d6718");
    private record Call(String json,CompletableFuture<String> answer){}
    record Receipt(String cardId,String versionId,String originalVersionId,long revision,boolean archived,String sourceDigest){}
    // Rehearsal input is a native-selected immutable snapshot, not a renderer path.
    record Request(byte[] bytes,String fileName,String mimeType,String expectedHead,String expectedDb) {
        Request(byte[] bytes,String fileName,String mimeType){this(bytes,fileName,mimeType,null,null);}
        Request {
            if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES||fileName==null||fileName.length()>200
                    ||mimeType==null||mimeType.length()>80
                    ||(expectedHead==null)!=(expectedDb==null)
                    ||(expectedHead!=null&&(!expectedHead.matches("[0-9a-f]{64}")||!expectedDb.matches("[0-9a-f]{64}"))))throw refused();
            bytes=bytes.clone();
        }
        @Override public byte[] bytes(){return bytes.clone();}
        int byteLength(){return bytes.length;}
        @Override public String toString(){return "P7CardImportRequest[redacted]";}
    }
    // A system-picked input only. The native lifecycle session must check
    // the exact pre-picker head/database pin under its control lock before
    // opening any writable connection, not just during the earlier read.
    static final class Write implements KanataP7NativeScopedWrite{
        private final Context assets;
        private final Request request;
        private final java.util.function.BooleanSupplier current;
        private Receipt receipt;
        Write(Context assets,Request request,java.util.function.BooleanSupplier current){
            if(assets==null||request==null||request.expectedHead()==null||request.expectedDb()==null||current==null)throw refused();
            this.assets=assets;this.request=request;this.current=current;
        }
        String expectedHead(){return request.expectedHead();}
        String expectedDb(){return request.expectedDb();}
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            if(receipt!=null||!current.getAsBoolean())throw refused();
            receipt=commitPinned(context,assets,db,catalog,guard,request);
        }
        Receipt receipt(){if(receipt==null)throw refused();return receipt;}
    }
    private KanataP7NativeCardImportRehearsal(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_CARD_IMPORT_NATIVE_REFUSED");}
    private static String ok(Object value)throws Exception{return new JSONObject().put("ok",true).put("value",value).toString();}
    private static void onMain(Runnable action)throws Exception{
        if(Looper.myLooper()==Looper.getMainLooper())throw refused();
        var task=new FutureTask<Void>(action,null);
        if(!new Handler(Looper.getMainLooper()).post(task))throw refused();
        try{task.get(30,TimeUnit.SECONDS);}catch(Exception e){task.cancel(false);throw e;}
    }
    static Receipt commitPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
                               KanataP7NativeTurnWrite.Guard guard,Request input)throws Exception{
        if(input==null||db.isReadOnly()||!db.inTransaction())throw refused();
        if(!(KanataP7NativeChatPlugin.productBuild(host)&&assets==host.getApplicationContext())){
            if(!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL)throw refused();
            KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
        }
        guard.check();
        final long started=SystemClock.elapsedRealtime();
        String progress="START";
        stage(progress,started,input.byteLength(),0,0);
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-card.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-native-card-statements.json")){
            var allow=new JSONArray(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            var actual=new java.util.HashSet<String>();
            for(int i=0;i<allow.length();i++)if(!actual.add(allow.getString(i)))throw refused();
            if(!actual.equals(IDS))throw refused();
        }
        if(script.length()>MAX_CHARS)throw refused();
        String encoded=android.util.Base64.encodeToString(input.bytes(),android.util.Base64.NO_WRAP);
        String digest=KanataDurableTxControl.sha256Hex(encoded.getBytes(StandardCharsets.US_ASCII));
        progress="SOURCE_ENCODED";stage(progress,started,input.byteLength(),0,0);
        var scope=new JSONObject().put("mode","card-import-rehearsal").put("byteLength",input.byteLength())
                .put("fileName",input.fileName()).put("mimeType",input.mimeType())
                .put("sourceDigest",digest).put("operationKey",java.util.UUID.randomUUID().toString())
                .put("now",System.currentTimeMillis());
        var bridge=new Bridge();
        var view=new AtomicReference<WebView>();
        long deadline=SystemClock.elapsedRealtime()+180000L;
        try{
            onMain(()->{
                WebView web=new WebView(host);
                view.set(web);
                var settings=web.getSettings();
                settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7CardImportFixture");
                web.loadDataWithBaseURL("https://p7-card.invalid/",
                    "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                         +script.replace("</script","<\\/script")+"</script>","text/html","UTF-8",null);
            });
            boolean issued=false; int offset=0,queries=0,calls=0;
            JSONArray pendingLarge=null;String pendingId=null;int pendingArgs=0,pendingLimit=0;long pendingChars=0;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();
                Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);
                if(call==null)continue;
                try{
                    if(++calls>10000)throw refused();
                    var request=new JSONObject(call.json()); String op=request.getString("op");
                    if("scope".equals(op)&&!issued&&request.length()==1){
                        issued=true;progress="BRIDGE_READY";stage(progress,started,input.byteLength(),calls,queries);
                        call.answer().complete(ok(scope));continue;
                    }
                    if(!issued)throw refused();
                    if(pendingLarge!=null&&!("largeArg".equals(op)||"finishLarge".equals(op)))throw refused();
                    if("current".equals(op)&&request.length()==1){
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("sourceChunk".equals(op)&&request.length()==3&&offset<encoded.length()){
                        int count=Math.min(CHUNK,encoded.length()-offset);
                        if(request.getInt("offset")!=offset||request.getInt("count")!=count)throw refused();
                        var part=encoded.substring(offset,offset+count);offset+=count;
                        guard.check();call.answer().complete(ok(part));
                        if(offset==encoded.length()){progress="SOURCE_TRANSFERRED";stage(progress,started,input.byteLength(),calls,queries);}
                    }else if("beginLarge".equals(op)&&request.length()==2&&offset==encoded.length()&&pendingLarge==null){
                        String id=request.getString("id");
                        var entry=catalog.getJSONObject("statements").getJSONObject(id);
                        if(!LARGE_VERSION.equals(id)&&!EXTENDED_VERSION.equals(id))throw refused();
                        int arity=EXTENDED_VERSION.equals(id)?EXTENDED_ARGS:LARGE_ARGS;
                        if(!"business".equals(entry.getString("phase"))||!"write".equals(entry.getString("mode"))||entry.getInt("arity")!=arity)throw refused();
                        pendingId=id;pendingArgs=arity;pendingLimit=EXTENDED_VERSION.equals(id)?EXTENDED_CHARS:LARGE_CHARS;
                        pendingLarge=new JSONArray();pendingChars=0;
                        progress="VERSION_BIND_START";stage(progress,started,input.byteLength(),calls,queries);guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("largeArg".equals(op)&&request.length()==3&&pendingLarge!=null){
                        int index=pendingLarge.length();Object value=request.get("value");
                        if(index>=pendingArgs||request.getInt("index")!=index)throw refused();
                        // Only a fixed 82/124-argument version insert. One
                        // repository chunk per bridge call, no arbitrary SQL.
                        if(index==2){
                            if(!(value instanceof Number n)||n.longValue()<1||n.doubleValue()!=n.longValue())throw refused();
                        }else if(value instanceof String text){
                            if(text.length()>(index<4?200:250000))throw refused();
                            pendingChars+=text.length();
                        }else if(value!=JSONObject.NULL||index<4)throw refused();
                        if(pendingChars>pendingLimit)throw refused();
                        pendingLarge.put(value);guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("finishLarge".equals(op)&&request.length()==1&&pendingLarge!=null&&pendingLarge.length()==pendingArgs){
                        guard.check();
                        progress="VERSION_WRITE_START";stage(progress,started,input.byteLength(),calls,queries);
                        int affected=execute(db,catalog,pendingId,pendingLarge);
                        progress="VERSION_WRITE_DONE";stage(progress,started,input.byteLength(),calls,queries);
                        pendingLarge=null;pendingId=null;pendingArgs=0;pendingLimit=0;pendingChars=0;
                        guard.check();call.answer().complete(ok(new JSONObject().put("affectedRows",affected)));
                    }else if(("query".equals(op)||"execute".equals(op))&&request.length()==3&&offset==encoded.length()){
                        String id=request.getString("id");
                        if(!IDS.contains(id)||LARGE_VERSION.equals(id)||EXTENDED_VERSION.equals(id))throw refused();
                        guard.check();
                        Object result;
                        if("query".equals(op)){queries++;result=query(db,catalog,id,request.getJSONArray("args"));
                            if(queries==1||queries%32==0){progress="QUERY_PROGRESS";stage(progress,started,input.byteLength(),calls,queries);}}
                        else result=new JSONObject().put("affectedRows",execute(db,catalog,id,request.getJSONArray("args")));
                        guard.check();call.answer().complete(ok(result));
                    }else if("finish".equals(op)&&request.length()==2&&offset==encoded.length()&&queries>0){
                        progress="RECEIPT_VERIFY_START";stage(progress,started,input.byteLength(),calls,queries);
                        var receipt=verifyReceipt(db,request.getJSONObject("receipt"),encoded,digest);
                        progress="RECEIPT_VERIFIED";stage(progress,started,input.byteLength(),calls,queries);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return receipt;
                    }else throw refused();
                }catch(Exception e){stage("REFUSED_AFTER_"+progress,started,input.byteLength(),calls,queries);call.answer().complete(REFUSED);throw refused();}
            }
            stage("TIMEOUT_AFTER_"+progress,started,input.byteLength(),calls,queries);
            throw new IllegalStateException("P7_CARD_IMPORT_NATIVE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending;(pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            onMain(()->{WebView web=view.getAndSet(null);if(web!=null){
                web.removeJavascriptInterface("P7CardImportFixture");web.stopLoading();web.destroy();
            }});
        }
    }
    // Fixed signed rehearsal stages only; do not log card IDs, content,
    // passwords, paths, provider errors or keys. PSS is an app-process sample
    // (not a peak or a sum of WebView renderer processes).
    private static void stage(String stage,long started,int bytes,int calls,int queries){
        android.util.Log.i("P7CardStage","stage="+stage+" elapsedMs="+(SystemClock.elapsedRealtime()-started)
            +" bytes="+bytes+" calls="+calls+" queries="+queries+" appPssKiB="+android.os.Debug.getPss());
    }
    // Independent native readback of both current and original source identity.
    private static Receipt verifyReceipt(SQLiteDatabase db,JSONObject value,String encoded,String digest)throws Exception{
        if(value.length()!=6||!digest.equals(value.getString("sourceDigest")))throw refused();
        String card=value.getString("cardId"),version=value.getString("versionId"),original=value.getString("originalVersionId");
        long revision=value.getLong("revision"); boolean archived=value.getBoolean("archived");
        for(String id:new String[]{card,version,original})if(id.isBlank()||id.length()>200)throw refused();
        if(revision<1)throw refused();
        try(var cursor=db.rawQuery("SELECT c.archived,v.revision,o.revision, length(json_extract(v.imported_json,'$.sourceBase64')), length(json_extract(o.imported_json,'$.sourceBase64')) FROM character_cards c JOIN card_versions v ON v.card_id=c.id AND v.id=c.current_version_id JOIN card_versions o ON o.card_id=c.id AND o.id=? WHERE c.id=? AND v.id=?",new Object[]{original,card,version})){
            if(!cursor.moveToFirst()||cursor.getInt(0)!=(archived?1:0)||cursor.getLong(1)!=revision||cursor.getLong(2)!=1
                    ||cursor.getLong(3)!=encoded.length()||cursor.getLong(4)!=encoded.length()||cursor.moveToNext())throw refused();
        }
        // Original and current may be the same immutable version. Scan once
        // in that case; use safe bounded native cursor chunks, not one huge row.
        // Canonical base64 is ASCII and at most 512 KiB per native cursor
        // row here. The independent exact comparison is unchanged; fewer
        // JSON extractions avoid rescanning the entire stored image.
        final int verifyChunk=524288;
        for(String id:original.equals(version)?new String[]{original}:new String[]{original,version})for(int at=0;at<encoded.length();at+=verifyChunk){
            int count=Math.min(verifyChunk,encoded.length()-at);
            try(var cursor=db.rawQuery("SELECT substr(json_extract(imported_json,'$.sourceBase64'),?,?) FROM card_versions WHERE card_id=? AND id=?",new Object[]{at+1,count,card,id})){
                if(!cursor.moveToFirst()||!encoded.substring(at,at+count).equals(cursor.getString(0))||cursor.moveToNext())throw refused();
            }
        }
        return new Receipt(card,version,original,revision,archived,digest);
    }
    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,String id,JSONArray parameters) throws Exception {
        if((!db.isReadOnly() && !db.inTransaction()) || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
        JSONObject entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase")) || !"query".equals(entry.getString("mode"))
                || entry.getInt("arity")!=parameters.length())throw refused();
        Object[] args=new Object[parameters.length()];
        for(int i=0;i<args.length;i++){
            Object value=parameters.get(i);
            if(value==JSONObject.NULL)args[i]=null;
            else if(value instanceof String text && text.length()<=350000)args[i]=text;
            else if(value instanceof Number number && Double.isFinite(number.doubleValue())
                    && Math.abs(number.doubleValue())<=9_007_199_254_740_991d)args[i]=number;
            else throw refused();
        }
        JSONArray rows=new JSONArray();
        long units=0;
        try(Cursor cursor=db.rawQuery(entry.getString("sql"),args)){
            if(cursor.getColumnCount()>64)throw refused();
            while(cursor.moveToNext()){
                if(rows.length()>=128)throw refused();
                JSONObject row=new JSONObject();
                for(int i=0;i<cursor.getColumnCount();i++){
                    Object value=switch(cursor.getType(i)){
                        case Cursor.FIELD_TYPE_NULL->JSONObject.NULL;
                        case Cursor.FIELD_TYPE_INTEGER->cursor.getLong(i);
                        case Cursor.FIELD_TYPE_FLOAT->cursor.getDouble(i);
                        case Cursor.FIELD_TYPE_STRING->cursor.getString(i);
                        default->throw refused();
                    };
                    if(value instanceof String text){
                        if(text.length()>350000)throw refused();
                        units+=text.length();
                    }
                    if(units>MAX_CHARS)throw refused();
                    row.put(cursor.getColumnName(i),value);
                }
                rows.put(row);
            }
        }
        return rows;
    }

    private static int execute(SQLiteDatabase db,JSONObject catalog,String id,JSONArray args)throws Exception{
        if(db.isReadOnly()||!db.inTransaction()||!IDS.contains(id)||args.length()>128)throw refused();
        var entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase"))||entry.getInt("arity")!=args.length())throw refused();
        String mode=entry.getString("mode"),sql=entry.getString("sql");
        if(!"write".equals(mode))throw refused();
        try(var statement=db.compileStatement(sql)){
            for(int i=0;i<args.length();i++){
                Object value=args.get(i);
                if(value==JSONObject.NULL)statement.bindNull(i+1);
                else if(value instanceof String text&&text.length()<=350000)statement.bindString(i+1,text);
                else if(value instanceof Number number&&Double.isFinite(number.doubleValue())
                        &&Math.abs(number.doubleValue())<=9_007_199_254_740_991d){
                    if(number.doubleValue()==number.longValue())statement.bindLong(i+1,number.longValue());
                    else statement.bindDouble(i+1,number.doubleValue());
                }else throw refused();
            }
            return statement.executeUpdateDelete();
        }
    }

    public static final class Bridge{
        private final AtomicBoolean open=new AtomicBoolean(true);
        private final ArrayBlockingQueue<Call> queue=new ArrayBlockingQueue<>(1);
        @JavascriptInterface public String invoke(String json){
            if(!open.get() || json==null || json.length()>MAX_CHARS)return REFUSED;
            var call=new Call(json,new CompletableFuture<>());
            if(!queue.offer(call))return REFUSED;
            try{return call.answer().get(60,TimeUnit.SECONDS);}
            catch(Exception refused){return REFUSED;}
        }
    }
}
