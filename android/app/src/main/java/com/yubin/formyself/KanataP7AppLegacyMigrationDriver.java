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
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,companion);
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
            need("SEALED_UNPUBLISHED".equals(bridge.outcome.get(180,TimeUnit.SECONDS)));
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
        private int sourceCursor;
        private static final int CHUNK=64*1024;
        Bridge(Context host,ExecutorService worker,KanataP7LegacyMigrationSnapshot source,KanataP7LegacyMigrationStage stage,char[] password,Runnable fence,Runnable revoke){
            this.host=host;this.worker=worker;this.source=source;this.stage=stage;this.password=password.clone();this.fence=fence;this.revoke=revoke;
        }
        void wipe(){Arrays.fill(password,'\0');clearSource();}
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
            sourceBytes=null;sourceTicket=null;sourceCursor=0;
        }
        private synchronized JSONObject openSource(byte[] bytes,JSONObject metadata)throws Exception{
            need(sourceBytes==null&&sourceTicket==null&&bytes!=null&&bytes.length>0&&bytes.length<=MAX);
            current();String ticket=java.util.UUID.randomUUID().toString();
            var response=metadata.put("ticket",ticket).put("bytes",bytes.length).put("sha256",digest(bytes));
            current();sourceBytes=bytes;sourceTicket=ticket;sourceCursor=0;return response;
        }
        private void requireTicket(JSONObject request)throws Exception{
            need(sourceBytes!=null&&sourceTicket!=null&&sourceTicket.equals(request.get("ticket")));
        }
        private static int exactInt(JSONObject request,String name)throws Exception{
            Object value=request.get(name);need(value instanceof Integer||value instanceof Long);
            long n=((Number)value).longValue();need(n>=0&&n<=MAX);return (int)n;
        }
        private String dispatch(JSONObject request)throws Exception{
            current();
            Object raw=request.get("op");need(raw instanceof String);
            if(sourceBytes!=null)need(Set.of("source-chunk","source-finish","source-cancel","current","fail").contains(raw));
            switch((String)raw){
                case "current":exact(request,"op");return ok(JSONObject.NULL);
                case "header-open":{
                    exact(request,"op");need(sourceBytes==null);byte[] bytes=source.readHeader(password);
                    boolean transferred=false;
                    try{
                        var response=openSource(bytes,new JSONObject().put("primaryFingerprint",source.primaryFingerprint()).put("dataset",source.dataset())
                            .put("version",source.version()).put("archiveCount",source.archiveKeys().size()));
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
                    synchronized(this){exact(request,"op","ticket");requireTicket(request);need(sourceCursor==sourceBytes.length);clearSource();return ok(JSONObject.NULL);}
                }
                case "source-cancel":{
                    synchronized(this){exact(request,"op","ticket");requireTicket(request);clearSource();return ok(JSONObject.NULL);}
                }
                case "verify-source":exact(request,"op");source.verifyAll();current();return ok(new JSONObject().put("primaryFingerprint",source.primaryFingerprint()).put("archiveCount",source.archiveKeys().size()));
                case "begin":exact(request,"op");stage.begin();return ok(JSONObject.NULL);
                case "commit":exact(request,"op");stage.commit();return ok(JSONObject.NULL);
                case "rollback":exact(request,"op");stage.rollback();return ok(JSONObject.NULL);
                case "query":case "execute":{
                    exact(request,"op","id","args");String id=hash(request,"id");Object args=request.get("args");need(args instanceof JSONArray);
                    return ok("query".equals(raw)?stage.query(id,(JSONArray)args):stage.execute(id,(JSONArray)args));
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
