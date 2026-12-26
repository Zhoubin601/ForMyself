package com.yubin.formyself;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import org.json.JSONArray;

/** App-owned detached migration driver. Signed disposable stage only. No
 * production registration, fixture setup, password input or publication API.
 * The authenticated native owner retains the stage/source/fence and closes them
 * on its worker, even on interruption. No data traverses the regular app WebView. */
public final class KanataP7AppLegacyMigrationDriver {
    private static final String ASSET="kanata-app-legacy-migration-driver.js",HASH="kanata-app-legacy-migration-driver.sha256";
    private static final int MAX=2*1024*1024;
    private KanataP7AppLegacyMigrationDriver(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_APP_MIGRATION_DRIVER_REFUSED");}
    private static byte[] asset(Context host,String name,int limit)throws Exception {
        try(var in=host.getAssets().open(name)){byte[] bytes=in.readNBytes(limit+1);need(bytes.length>0&&bytes.length<=limit);return bytes;}
    }
    private static String digest(byte[] bytes)throws Exception{
        StringBuilder result=new StringBuilder(64);
        for(byte n:MessageDigest.getInstance("SHA-256").digest(bytes))result.append(String.format(java.util.Locale.ROOT,"%02x",n&255));
        return result.toString();
    }
    static void runSigned(Context host,Context companion,ExecutorService worker,
            KanataP7LegacyMigrationSnapshot source,KanataP7LegacyMigrationStage stage,char[] password,Runnable fence,Runnable revoke)throws Exception{
        KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(host,companion);
        need(Looper.myLooper()!=Looper.getMainLooper()&&worker!=null&&source!=null&&stage!=null&&password!=null&&fence!=null&&revoke!=null);
        byte[] script=asset(host,ASSET,MAX);
        String expected=new String(asset(host,HASH,65),StandardCharsets.US_ASCII).trim();
        need(expected.matches("[0-9a-f]{64}")&&expected.equals(digest(script)));
        var bridge=new Bridge(host,worker,source,stage,password,fence,revoke);
        var view=new AtomicReference<WebView>();
        var main=new Handler(Looper.getMainLooper());
        var created=new CompletableFuture<Boolean>();
        try{
            need(main.post(()->{
                if(!bridge.active.get()){created.complete(false);return;}
                try{
                    var web=new WebView(host);view.set(web);
                    var settings=web.getSettings();
                    settings.setJavaScriptEnabled(true);settings.setBlockNetworkLoads(true);
                    settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);
                    settings.setJavaScriptCanOpenWindowsAutomatically(false);
                    settings.setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                    web.setWebViewClient(new WebViewClient(){
                        @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                        @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                    });
                    web.addJavascriptInterface(bridge,"KanataAppLegacyMigration");
                    String html="<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                        +new String(script,StandardCharsets.UTF_8).replace("</script","<\\/script")+"</script>";
                    web.loadDataWithBaseURL("https://p7-migration.invalid/",html,"text/html","UTF-8",null);
                    created.complete(true);
                }catch(RuntimeException failure){created.complete(false);}
            }));
            need(Boolean.TRUE.equals(created.get(30,TimeUnit.SECONDS)));
            // Product migration is bounded by the actual source inventory and
            // foreground cancellation; do not apply the 180s disposable fixture limit.
            need("SEALED_UNPUBLISHED".equals(bridge.outcome.get(KanataP7NativeChatPlugin.productBuild(host)?7200:180,TimeUnit.SECONDS)));
        }finally{
            bridge.active.set(false);
            if(!"SEALED_UNPUBLISHED".equals(bridge.outcome.getNow("REFUSED")))revoke.run();
            var destroyed=new CompletableFuture<Boolean>();
            try{
            need(main.post(()->{
                try{
                    var web=view.getAndSet(null);
                    if(web!=null){web.removeJavascriptInterface("KanataAppLegacyMigration");web.stopLoading();web.destroy();}
                    destroyed.complete(true);
                }catch(RuntimeException refused){destroyed.complete(false);}
            }));
            need(Boolean.TRUE.equals(destroyed.get(30,TimeUnit.SECONDS)));
            }finally{
                try{worker.submit(()->{bridge.wipe();return null;}).get(30,TimeUnit.SECONDS);}
                finally{bridge.wipe();}
            }
        }
    }

    public static final class Bridge{
        private final Context host;
        private final ExecutorService worker;
        private final KanataP7LegacyMigrationSnapshot source;
        private final KanataP7LegacyMigrationStage stage;
        private final char[] password;
        private final Runnable fence,revoke;
        private final AtomicBoolean active=new AtomicBoolean(true);
        private final CompletableFuture<String> outcome=new CompletableFuture<>();
        private byte[] sourceBytes;
        private String sourceTicket;
        private int sourceCursor,sourceQueryCount;
        private JSONArray queryRows;
        private String queryTicket;
        private int queryOffset;
        private byte[] argumentBytes;
        private int argumentOffset;
        private String argumentTicket,argumentId,argumentDigest;
        private static final int EXECUTE_ARGUMENT_MAX=4*1024*1024;
        private static final int CHUNK=64*1024;
        private static final int QUERY_GROUP_TARGET=1024*1024;
        private static final int QUERY_GROUP_MAX=4*1024*1024;
        Bridge(Context host,ExecutorService worker,KanataP7LegacyMigrationSnapshot source,KanataP7LegacyMigrationStage stage,char[] password,Runnable fence,Runnable revoke){
            this.host=host;this.worker=worker;this.source=source;this.stage=stage;this.password=password.clone();this.fence=fence;this.revoke=revoke;
        }
        synchronized void wipe(){Arrays.fill(password,'\0');clearSource();clearQuery();clearArguments();}
        @JavascriptInterface public String invoke(String input){
            if(input==null||input.length()>MAX||!active.get()||outcome.isDone())return refusal();
            try{return worker.submit(()->dispatch(new JSONObject(input))).get(30,TimeUnit.SECONDS);}
            catch(Exception denied){active.set(false);revoke.run();outcome.complete("REFUSED");return refusal();}
        }
        private static void exact(JSONObject request,String... names){
            var actual=new java.util.HashSet<String>();request.keys().forEachRemaining(actual::add);
            need(actual.equals(Set.of(names)));
        }
        private static String hash(JSONObject request,String name)throws Exception{
            Object v=request.get(name);need(v instanceof String&&((String)v).matches("[a-f0-9]{64}"));return (String)v;
        }
        private static String ok(Object value)throws Exception{
            String response=new JSONObject().put("ok",true).put("value",value).toString();
            need(response.length()<=MAX);return response;
        }
        private static String refusal(){return "{\"ok\":false,\"code\":\"P7_APP_MIGRATION_DRIVER_REFUSED\"}";}
        private void current(){
            need(active.get()&&!outcome.isDone());
            fence.run();
        }
        private void unpublished(){
            var root=KanataDurableTxControl.defaultControlRoot(host);
            need(!new java.io.File(root,"head.json").exists()&&!new java.io.File(root,"installation.json").exists()
                &&!new java.io.File(root,"generations").exists());
        }
        private synchronized void clearSource(){
            if(sourceBytes!=null)Arrays.fill(sourceBytes,(byte)0);
            sourceBytes=null;sourceTicket=null;sourceCursor=0;sourceQueryCount=0;
        }
        private synchronized void clearQuery(){
            queryRows=null;queryTicket=null;queryOffset=0;
        }
        private synchronized JSONObject openSource(byte[] bytes,JSONObject metadata)throws Exception{
            return openFrame(bytes,metadata,MAX);
        }
        private synchronized JSONObject openFrame(byte[] bytes,JSONObject metadata,int bound)throws Exception{
            need(sourceBytes==null&&sourceTicket==null&&bytes!=null&&bytes.length>0&&bytes.length<=bound);
            current();String ticket=java.util.UUID.randomUUID().toString();
            var response=metadata.put("ticket",ticket).put("bytes",bytes.length).put("sha256",digest(bytes));
            current();sourceBytes=bytes;sourceTicket=ticket;sourceCursor=0;return response;
        }
        private void requireTicket(JSONObject request)throws Exception{
            need(sourceBytes!=null&&sourceTicket!=null&&sourceTicket.equals(request.get("ticket")));
        }
        private static int exactInt(JSONObject request,String name)throws Exception{
            Object value=request.get(name);need(value instanceof Integer||value instanceof Long);
            long n=((Number)value).longValue();need(n>=0&&n<=QUERY_GROUP_MAX);return (int)n;
        }
        private synchronized void requireQueryTicket(JSONObject request)throws Exception{
            need(queryRows!=null&&queryTicket!=null&&queryTicket.equals(request.get("ticket")));
        }
        private synchronized String queryResult(JSONArray rows)throws Exception{
            need(sourceBytes==null&&queryRows==null&&rows.length()<=1025);
            // Estimate UTF-8 bytes conservatively before creating the old
            // whole response; small fixed-catalog queries keep the fast path.
            long estimated=32;
            for(int i=0;i<rows.length()&&estimated<=MAX;i++){
                byte[] encoded=rows.getJSONObject(i).toString().getBytes(StandardCharsets.UTF_8);
                try{estimated+=encoded.length+1L;}finally{Arrays.fill(encoded,(byte)0);}
            }
            current();
            if(estimated<=MAX)return ok(rows);
            need(rows.length()>0);
            queryTicket=java.util.UUID.randomUUID().toString();queryRows=rows;queryOffset=0;
            return ok(new JSONObject().put("framed",true).put("ticket",queryTicket).put("count",rows.length()));
        }
        private synchronized String nextQueryFrame(JSONObject request)throws Exception{
            exact(request,"op","ticket","offset");requireQueryTicket(request);
            int offset=exactInt(request,"offset");
            need(sourceBytes==null&&offset==queryOffset&&offset<queryRows.length());
            var selected=new java.util.ArrayList<byte[]>();
            int total=2; // Brackets plus row separators.
            byte[] bytes=null;boolean transferred=false;
            try{
                while(offset+selected.size()<queryRows.length()){
                    byte[] row=queryRows.getJSONObject(offset+selected.size()).toString().getBytes(StandardCharsets.UTF_8);
                    boolean kept=false;
                    try{
                        // Separately bounded source files retain their original
                        // limits. A single normalized SQL row can expand when
                        // its extension JSON is escaped for readback.
                        long projected=total+(selected.isEmpty()?0:1L)+row.length;
                        need(!selected.isEmpty()||projected<=QUERY_GROUP_MAX);
                        if(!selected.isEmpty()&&projected>QUERY_GROUP_TARGET)break;
                        total=(int)projected;selected.add(row);kept=true;
                    }finally{if(!kept)Arrays.fill(row,(byte)0);}
                }
                need(!selected.isEmpty()&&total<=QUERY_GROUP_MAX);
                bytes=new byte[total];int at=0;bytes[at++]='[';
                for(int i=0;i<selected.size();i++){
                    if(i>0)bytes[at++]=',';
                    byte[] row=selected.get(i);System.arraycopy(row,0,bytes,at,row.length);at+=row.length;
                }
                bytes[at++]=']';need(at==total);
                int count=selected.size();
                var metadata=new JSONObject().put("queryTicket",queryTicket).put("offset",offset).put("count",count);
                var receipt=openFrame(bytes,metadata,QUERY_GROUP_MAX);
                sourceQueryCount=count;transferred=true;return ok(receipt);
            }finally{
                for(byte[] row:selected)Arrays.fill(row,(byte)0);
                if(!transferred&&bytes!=null)Arrays.fill(bytes,(byte)0);
            }
        }
        private synchronized void clearArguments(){
            if(argumentBytes!=null)Arrays.fill(argumentBytes,(byte)0);
            argumentBytes=null;argumentOffset=0;argumentTicket=null;argumentId=null;argumentDigest=null;
        }
        private synchronized void requireArgumentTicket(JSONObject request)throws Exception{
            need(argumentBytes!=null&&argumentTicket!=null&&argumentTicket.equals(request.get("ticket")));
        }
        private synchronized String openArguments(JSONObject request)throws Exception{
            exact(request,"op","id","bytes","sha256");
            need(sourceBytes==null&&queryRows==null&&argumentBytes==null);
            String id=hash(request,"id"),expected=hash(request,"sha256");
            int size=exactInt(request,"bytes");need(size>0&&size<=EXECUTE_ARGUMENT_MAX);
            current();stage.requireFramedWrite(id);
            byte[] bytes=new byte[size];
            boolean transferred=false;
            try{
                String ticket=java.util.UUID.randomUUID().toString();
                current();argumentBytes=bytes;argumentOffset=0;argumentTicket=ticket;argumentId=id;argumentDigest=expected;
                transferred=true;return ok(new JSONObject().put("ticket",ticket));
            }finally{if(!transferred)Arrays.fill(bytes,(byte)0);}
        }
        private synchronized String appendArguments(JSONObject request)throws Exception{
            exact(request,"op","ticket","offset","length","data");requireArgumentTicket(request);
            int offset=exactInt(request,"offset"),length=exactInt(request,"length");
            need(offset==argumentOffset&&length>0&&length<=CHUNK&&length<=argumentBytes.length-offset);
            Object data=request.get("data");
            need(data instanceof String&&((String)data).length()==4*((length+2)/3));
            byte[] decoded=android.util.Base64.decode((String)data,android.util.Base64.NO_WRAP);
            try{
                need(decoded.length==length&&android.util.Base64.encodeToString(decoded,android.util.Base64.NO_WRAP).equals(data));
                current();System.arraycopy(decoded,0,argumentBytes,offset,length);argumentOffset+=length;
                return ok(new JSONObject().put("ticket",argumentTicket).put("offset",argumentOffset));
            }finally{Arrays.fill(decoded,(byte)0);}
        }
        private String finishArguments(JSONObject request)throws Exception{
            final JSONArray args;final String id;
            synchronized(this){
                exact(request,"op","ticket");requireArgumentTicket(request);
                try{
                    need(argumentOffset==argumentBytes.length&&argumentDigest.equals(digest(argumentBytes)));
                    String json=StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(argumentBytes)).toString();
                    org.json.JSONTokener tokener=new org.json.JSONTokener(json);
                    Object value=tokener.nextValue();need(value instanceof JSONArray&&tokener.nextClean()==0);
                    args=(JSONArray)value;need(args.length()<=128);id=argumentId;
                }finally{clearArguments();}
            }
            // No transfer monitor held during SQLite mutation; timeout/revoke
            // can still zero the remaining bridge state immediately.
            current();stage.requireFramedWrite(id);var result=stage.execute(id,args);
            android.util.Log.i("P7MigrationQuery","P7_MIGRATION_EXECUTE_FRAMED_APPLIED rows="+result.getInt("affectedRows"));
            return ok(result);
        }
        private String dispatch(JSONObject request)throws Exception{
            current();
            Object raw=request.get("op");need(raw instanceof String);
            if(sourceBytes!=null)need(Set.of("source-chunk","source-finish","source-cancel","current","fail").contains(raw));
            else if(queryRows!=null)need(Set.of("query-next","query-finish","query-cancel","current","fail").contains(raw));
            else if(argumentBytes!=null)need(Set.of("execute-chunk","execute-finish","execute-cancel","current","fail").contains(raw));
            switch((String)raw){
                case "current":exact(request,"op");return ok(JSONObject.NULL);
                case "header-open":{
                    exact(request,"op");need(sourceBytes==null);byte[] bytes=source.readHeader(password);
                    boolean transferred=false;
                    try{
                        var metadata=new JSONObject().put("primaryFingerprint",source.primaryFingerprint()).put("dataset",source.dataset())
                            .put("version",source.version()).put("archiveCount",source.archiveKeys().size());
                        boolean product=KanataP7NativeChatPlugin.productBuild(host);
                        if(product)metadata.put("primaryProfile","product-primary-v1");
                        var response=openFrame(bytes,metadata,product?KanataP7LegacyMigrationSnapshot.PRODUCT_MAX_PRIMARY_PLAINTEXT_BYTES:MAX);
                        transferred=true;return ok(response);
                    }finally{if(!transferred)Arrays.fill(bytes,(byte)0);}
                }
                case "archive-open":{
                    exact(request,"op","key");need(sourceBytes==null);String key=hash(request,"key");byte[] bytes=source.readArchive(key,password);
                    boolean transferred=false;
                    try{
                        var response=openSource(bytes,new JSONObject().put("primaryFingerprint",source.primaryFingerprint()).put("key",key));
                        transferred=true;return ok(response);
                    }finally{if(!transferred)Arrays.fill(bytes,(byte)0);}
                }
                case "source-chunk":{
                    synchronized(this){
                        exact(request,"op","ticket","offset","length");requireTicket(request);
                        int offset=exactInt(request,"offset"),length=exactInt(request,"length");
                        need(offset==sourceCursor&&length>0&&length<=CHUNK&&length<=sourceBytes.length-offset);
                        byte[] chunk=Arrays.copyOfRange(sourceBytes,offset,offset+length);
                        try{
                            current();String encoded=android.util.Base64.encodeToString(chunk,android.util.Base64.NO_WRAP);
                            sourceCursor+=length;return ok(new JSONObject().put("ticket",sourceTicket).put("offset",offset).put("data",encoded));
                        }finally{Arrays.fill(chunk,(byte)0);}
                    }
                }
                case "source-finish":{
                    synchronized(this){
                        exact(request,"op","ticket");requireTicket(request);need(sourceCursor==sourceBytes.length);
                        int completed=sourceQueryCount;
                        if(completed>0){need(queryRows!=null&&queryOffset+completed<=queryRows.length());for(int i=0;i<completed;i++)queryRows.put(queryOffset+i,JSONObject.NULL);queryOffset+=completed;}
                        clearSource();return ok(JSONObject.NULL);
                    }
                }
                case "source-cancel":{
                    synchronized(this){exact(request,"op","ticket");requireTicket(request);clearSource();return ok(JSONObject.NULL);}
                }
                case "query-next":return nextQueryFrame(request);
                case "query-finish":{
                    synchronized(this){exact(request,"op","ticket");requireQueryTicket(request);need(sourceBytes==null&&queryOffset==queryRows.length());android.util.Log.i("P7MigrationQuery","P7_MIGRATION_QUERY_FRAMED_READBACK rows="+queryOffset);clearQuery();return ok(JSONObject.NULL);}
                }
                case "query-cancel":{
                    synchronized(this){exact(request,"op","ticket");requireQueryTicket(request);need(sourceBytes==null);clearQuery();return ok(JSONObject.NULL);}
                }
                case "execute-open":return openArguments(request);
                case "execute-chunk":return appendArguments(request);
                case "execute-finish":return finishArguments(request);
                case "execute-cancel":{
                    synchronized(this){exact(request,"op","ticket");requireArgumentTicket(request);clearArguments();return ok(JSONObject.NULL);}
                }
                case "verify-source":exact(request,"op");source.verifyAll();current();return ok(new JSONObject().put("primaryFingerprint",source.primaryFingerprint()).put("archiveCount",source.archiveKeys().size()));
                case "begin":exact(request,"op");stage.begin();return ok(JSONObject.NULL);
                case "commit":exact(request,"op");stage.commit();return ok(JSONObject.NULL);
                case "rollback":exact(request,"op");stage.rollback();return ok(JSONObject.NULL);
                case "query":case "execute":{
                    exact(request,"op","id","args");String id=hash(request,"id");Object args=request.get("args");need(args instanceof JSONArray);
                    return "query".equals(raw)?queryResult(stage.query(id,(JSONArray)args)):ok(stage.execute(id,(JSONArray)args));
                }
                case "finish":{
                    exact(request,"op","sourceFingerprint","counts","verifiedTableCount");
                    String fp=hash(request,"sourceFingerprint");Object counts=request.get("counts"),tables=request.get("verifiedTableCount");
                    need(counts instanceof JSONObject&&(tables instanceof Integer||tables instanceof Long));
                    long n=((Number)tables).longValue();need(n>0&&n<=4096);
                    unpublished();source.verifyAll();stage.finish(fp,(JSONObject)counts,(int)n);
                    current();source.verifyAll();unpublished();outcome.complete("SEALED_UNPUBLISHED");return ok(JSONObject.NULL);
                }
                case "fail":
                    exact(request,"op","code");need(request.get("code") instanceof String&&request.getString("code").matches("[A-Z0-9_]{1,96}"));
                    active.set(false);revoke.run();outcome.complete("REFUSED");return ok(JSONObject.NULL);
                default:throw new IllegalStateException("P7_APP_MIGRATION_DRIVER_REFUSED");
            }
        }
    }
}
