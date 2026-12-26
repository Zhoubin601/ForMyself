package com.yubin.formyself;

import android.content.Context;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Product foreground life insight. One explicit user action, native role/source
 * admission, scoped durable usage, native provider and independently verified
 * final body. Renderer receives only status and permitted final insight. */
final class KanataP7ProductLifeInsight {
    private KanataP7ProductLifeInsight(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_PRODUCT_LIFE_INSIGHT_REFUSED");}
    interface LifePlan {
        KanataP7NativeLifeBindingQuery.Scope scope();
        String turn();
        List<Map<String,Object>> prompt()throws Exception;
        KanataP7NativeScopedWrite write(KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt attempt,BooleanSupplier live);
        boolean verify(Context c,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception;
        String finish(Context c,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String text)throws Exception;
    }
    record Admission(String status,LifePlan plan){}
    private record Weight(KanataP7NativeWeightInsight.Plan p) implements LifePlan{
        public KanataP7NativeLifeBindingQuery.Scope scope(){return p.scope();}
        public String turn(){return p.turnId();}
        public List<Map<String,Object>> prompt()throws Exception{return KanataP7NativeWeightInsight.prompt(p);}
        public KanataP7NativeScopedWrite write(KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt a,BooleanSupplier live){return new KanataP7NativeWeightInsight.Write(p,before,a,live);}
        public boolean verify(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g)throws Exception{return KanataP7NativeWeightInsight.verifyDispatch(c,db,cat,g,p);}
        public String finish(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g,String text)throws Exception{return KanataP7NativeWeightInsight.finish(c,db,cat,g,p,text);}
    }
    private record Additional(KanataP7NativeAdditionalLifeInsight.Plan p) implements LifePlan{
        public KanataP7NativeLifeBindingQuery.Scope scope(){return p.scope();}
        public String turn(){return p.turnId();}
        public List<Map<String,Object>> prompt()throws Exception{return KanataP7NativeAdditionalLifeInsight.prompt(p);}
        public KanataP7NativeScopedWrite write(KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt a,BooleanSupplier live){return new KanataP7NativeAdditionalLifeInsight.Write(p,before,a,live);}
        public boolean verify(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g)throws Exception{return KanataP7NativeAdditionalLifeInsight.verifyDispatch(c,db,cat,g,p);}
        public String finish(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g,String text)throws Exception{return KanataP7NativeAdditionalLifeInsight.finish(c,db,cat,g,p,text);}
    }
    private record Recurring(KanataP7NativeRecurringLifeInsight.Plan p) implements LifePlan{
        public KanataP7NativeLifeBindingQuery.Scope scope(){return p.scope();}
        public String turn(){return p.turnId();}
        public List<Map<String,Object>> prompt()throws Exception{return KanataP7NativeRecurringLifeInsight.prompt(p);}
        public KanataP7NativeScopedWrite write(KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt a,BooleanSupplier live){return new KanataP7NativeRecurringLifeInsight.Write(p,before,a,live);}
        public boolean verify(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g)throws Exception{return KanataP7NativeRecurringLifeInsight.verifyDispatch(c,db,cat,g,p);}
        public String finish(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g,String text)throws Exception{return KanataP7NativeRecurringLifeInsight.finish(c,db,cat,g,p,text);}
    }
    private record Aggregate(KanataP7NativeAggregateLifeInsight.Plan p) implements LifePlan{
        public KanataP7NativeLifeBindingQuery.Scope scope(){return p.anchor();}
        public String turn(){return p.turnId();}
        public List<Map<String,Object>> prompt()throws Exception{return KanataP7NativeAggregateLifeInsight.prompt(p);}
        public KanataP7NativeScopedWrite write(KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt a,BooleanSupplier live){return new KanataP7NativeAggregateLifeInsight.Write(p,before,a,live);}
        public boolean verify(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g)throws Exception{return KanataP7NativeAggregateLifeInsight.verifyDispatch(c,db,cat,g,p);}
        public String finish(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g,String text)throws Exception{return KanataP7NativeAggregateLifeInsight.finish(c,db,cat,g,p,text);}
    }
    private static JSONObject catalog(Context c)throws Exception{
        try(var in=c.getAssets().open("kanata-sqlite-catalog.json")){return new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
    }
    private static Admission prepare(Context c,SQLiteDatabase db,JSONObject cat,KanataP7NativeTurnWrite.Guard g,String module)throws Exception{
        return switch(module){
            case "weight"->{var a=KanataP7NativeWeightInsight.prepare(c,db,cat,g);yield new Admission(a.status(),a.plan()==null?null:new Weight(a.plan()));}
            case "mood","savings"->{var a=KanataP7NativeAdditionalLifeInsight.prepare(c,db,cat,g,"mood".equals(module)?KanataP7NativeAdditionalLifeSource.Module.MOOD:KanataP7NativeAdditionalLifeSource.Module.SAVINGS);yield new Admission(a.status(),a.plan()==null?null:new Additional(a.plan()));}
            case "schedule","todo"->{var a=KanataP7NativeRecurringLifeInsight.prepare(c,db,cat,g,"schedule".equals(module)?KanataP7NativeRecurringLifeSource.Module.SCHEDULE:KanataP7NativeRecurringLifeSource.Module.TODO);yield new Admission(a.status(),a.plan()==null?null:new Recurring(a.plan()));}
            case "home","reports"->{var a=KanataP7NativeAggregateLifeInsight.prepare(c,db,cat,g,module);yield new Admission(a.status(),a.plan()==null?null:new Aggregate(a.plan()));}
            default->throw new IllegalArgumentException("P7_PRODUCT_LIFE_MODULE_REFUSED");
        };
    }
    private static Map<String,Object> outcome(String module,String status){return Map.of("moduleId",module,"status",status);}
    static Map<String,Object> run(Context c,Context assets,KanataDurableTxControl.ProductActiveConversationSession session,
            String module,String lease,long revision,BooleanSupplier live,long deadline)throws Exception{
        need(session!=null&&session.owns(c,assets)&&live.getAsBoolean()&&lease!=null);
        var cat=catalog(c);
        var admitted=(Admission)session.backup((db,g)->prepare(c,db,cat,g,module));
        need(admitted!=null&&live.getAsBoolean());
        if(admitted.plan()==null)return outcome(module,admitted.status());
        var plan=admitted.plan();var s=plan.scope();need(s.read()&&s.role()!=null&&s.conversationId()!=null);
        String scope=KanataP7NativeProviderRequestPlan.scopeId("life-insight",module,s.role().worldId(),s.conversationId(),s.role().instanceId(),plan.turn());
        var auth=KanataP7NativeProviderCredentialSource.forProductIntegration(c,assets,session,()->session.providerScope(lease,scope,revision));
        final KanataP7NativeProviderRequestPlan.Binding binding;
        try{binding=auth.readRuntime();}catch(Exception refused){return outcome(module,"provider-unavailable");}
        var endpoint=java.net.URI.create(binding.endpoint());need(endpoint.getHost()!=null&&!endpoint.getHost().endsWith(".invalid")&&!"p7-offline-rehearsal".equals(binding.model()));
        boolean official="api.deepseek.com".equalsIgnoreCase(endpoint.getHost())&&(endpoint.getPort()==-1||endpoint.getPort()==443);
        var messages=new ArrayList<Map<String,String>>();var joined=new StringBuilder();
        for(var row:plan.prompt()){
            need(row.keySet().equals(Set.of("role","content"))&&row.get("role") instanceof String&&row.get("content") instanceof String);
            if(!messages.isEmpty())joined.append('\n');
            joined.append((String)row.get("content"));messages.add(Map.of("role",(String)row.get("role"),"content",(String)row.get("content")));
        }
        long input=joined.toString().getBytes(StandardCharsets.UTF_8).length;need(input>0&&input<=128000&&live.getAsBoolean());
        String id="attempt-"+java.util.UUID.randomUUID();long start=System.currentTimeMillis();
        var pending=new KanataP7NativeProviderAttempt.Attempt(id,binding.model(),official,start,null,"json","pending","","",null,input,0);
        session.executeScopedWriteRehearsal(assets,plan.write(null,pending,live));
        var pin=new KanataP7NativeProviderRequestPlan.Pending(id,binding.model(),official,"json",input);
        var gate=new KanataP7NativeProviderRequestPlan.Gate(binding);
        byte[] body=new byte[2*1024*1024];int[] used={0},http={0};String[] contentType={""};
        String error="";
        KanataP7NativeProviderTerminal.Receipt receipt=null;
        try{
            boolean ready=Boolean.TRUE.equals(session.backup((db,g)->plan.verify(c,db,cat,g)));
            if(!ready)error="P7_LIFE_SOURCE_CHANGED";
            else{
                var permit=gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.LIFE_INSIGHT,binding,pin,null,id,List.copyOf(messages),()->live.getAsBoolean()&&auth.current(binding));
                var guard=new KanataP7NativeProviderExchange.Current(){
                    public KanataP7NativeProviderRequestPlan.Binding binding(){return auth.current(binding)?binding:null;}
                    public KanataP7NativeProviderRequestPlan.Pending pending(){return pin;}
                    public boolean live(){return live.getAsBoolean();}
                };
                var transport=new KanataP7NativeOkHttpTransport();
                var checked=(KanataP7NativeProviderExchange.Transport)(request,key,payload,timeout,cancel)->{
                    need(live.getAsBoolean()&&auth.current(binding)&&Boolean.TRUE.equals(session.backup((db,g)->plan.verify(c,db,cat,g))));
                    return transport.open(request,key,payload,timeout,cancel);
                };
                var sink=new KanataP7NativeProviderExchange.Sink(){
                    public void headers(int code,String type){need(http[0]==0);http[0]=code;contentType[0]=type;}
                    public void chunk(byte[] bytes){try{need(used[0]+bytes.length<=body.length);System.arraycopy(bytes,0,body,used[0],bytes.length);used[0]+=bytes.length;}finally{Arrays.fill(bytes,(byte)0);}}
                };
                long remaining=Math.min(120_000L,deadline-android.os.SystemClock.elapsedRealtime());
                need(remaining>0);
                try{KanataP7NativeProviderExchange.execute(permit,binding,pin,guard,auth::withKey,checked,new KanataP7NativeProviderExchange.Cancellation(),sink,remaining);}
                catch(Exception refused){String code=refused.getMessage();error=code!=null&&code.matches("[A-Z0-9_]{1,96}")?code:"P7_PROVIDER_NATIVE_TRANSPORT_REFUSED";}
                byte[] raw=Arrays.copyOf(body,used[0]);
                try{receipt=KanataP7NativeProviderTerminal.observe(id,false,http[0],contentType[0],raw);}
                finally{Arrays.fill(raw,(byte)0);}
                if(error.isEmpty())error=receipt.error();
            }
        }catch(Exception refused){error="P7_LIFE_DISPATCH_REFUSED";}
        finally{gate.retire();Arrays.fill(body,(byte)0);}
        if(!live.getAsBoolean())throw new IllegalStateException("P7_PRODUCT_LIFE_INSIGHT_REVOKED");
        boolean success=error.isEmpty()&&receipt!=null&&receipt.succeeded();
        if(!success&&error.isEmpty())error="P7_PROVIDER_NATIVE_TRANSPORT_REFUSED";
        var terminal=new KanataP7NativeProviderAttempt.Attempt(id,binding.model(),official,start,Math.max(start,System.currentTimeMillis()),"json",
                success?"succeeded":"failed",success?"":error,receipt==null?"":receipt.reason(),receipt==null?null:receipt.usage(),input,receipt==null?0:receipt.outputBytes());
        session.executeScopedWriteRehearsal(assets,plan.write(pending,terminal,live));
        if(!success)return outcome(module,"failed");
        need(auth.current(binding)&&live.getAsBoolean());
        final String candidate=receipt.content();
        String result=(String)session.backup((db,g)->plan.finish(c,db,cat,g,candidate));
        need(result!=null&&!result.isBlank()&&live.getAsBoolean());
        return Map.of("moduleId",module,"status","succeeded","body",result);
    }
}
