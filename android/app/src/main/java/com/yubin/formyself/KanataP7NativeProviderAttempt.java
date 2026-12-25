package com.yubin.formyself;

import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import java.util.Set;

/** Bounded usage receipt, with scope supplied exclusively by the authenticated
 * native plan. No provider credential or prompt/response body is stored here.
 * Only signed ordinary rehearsal uses this; no production authority. */
final class KanataP7NativeProviderAttempt {
    private static final long MAX_SAFE=9_007_199_254_740_991L;
    private static final Set<String> KEYS=Set.of("id","model","officialProvider","startedAt","finishedAt",
            "transport","status","errorCode","finishReason","usage","estimatedInputTokens","estimatedOutputTokens");
    private static final Set<String> REASONS=Set.of("","stop","length","max_tokens","max_output_tokens",
            "tool_calls","content_filter","insufficient_system_resource");
    private static final String READ="a2b10dc9ffb528efbbd46934ce21eeaabba35a33c001c75d907d4ba0fea9e1b1";
    private static final String INSERT="d976cf95a2ae706c99c7ff0a99f1c6ae679f6900c9ecd65b1c09d05beeb1b7f0";
    private static final String FINALIZE="13a56d6aa4c491e3fdf75d69a236c24cfaf53feaae879899169a2bca9798ec3f";
    record Usage(long prompt,long completion,Long cacheHit) {}
    record Attempt(String id,String model,boolean official,long started,Long finished,String transport,String status,
                   String error,String reason,Usage usage,long input,long output) {
        @Override public String toString(){return "P7ProviderAttempt[redacted]";}
        boolean sameRequest(Attempt other){
            return other!=null&&id.equals(other.id)&&model.equals(other.model)&&official==other.official
                    &&started==other.started&&transport.equals(other.transport)&&input==other.input;
        }
    }
    private KanataP7NativeProviderAttempt(){}
    private static IllegalArgumentException refused(){return new IllegalArgumentException("P7_PROVIDER_ATTEMPT_REFUSED");}
    private static void need(boolean ok){if(!ok)throw refused();}
    private static String text(JSONObject row,String key,String pattern)throws Exception{
        Object value=row.get(key);
        need(value instanceof String && ((String)value).matches(pattern));
        return (String)value;
    }
    private static long integer(JSONObject row,String key,long max)throws Exception{
        Object value=row.get(key);
        need(value instanceof Number);
        var number=(Number)value;
        double d=number.doubleValue();
        need(Double.isFinite(d)&&d==number.longValue()&&d>=0&&d<=max);
        return number.longValue();
    }
    private static void exact(JSONObject row,Set<String> keys)throws Exception{
        need(row.length()==keys.size());
        for(String key:keys)need(row.has(key));
    }
    static Attempt parse(String json)throws Exception{
        need(json!=null&&json.length()<=2048);
        var row=new JSONObject(json);
        exact(row,KEYS);
        String id=text(row,"id","attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
        String model=text(row,"model","[a-zA-Z0-9._:/-]{1,100}");
        Object official=row.get("officialProvider");need(official instanceof Boolean);
        long started=integer(row,"startedAt",MAX_SAFE),input=integer(row,"estimatedInputTokens",128000);
        long output=integer(row,"estimatedOutputTokens",256000);
        String status=text(row,"status","pending|succeeded|failed");
        String transport=text(row,"transport","stream|json");
        String error=text(row,"errorCode","[A-Z0-9_]{0,96}");
        String reason=text(row,"finishReason","[a-z_]{0,64}");need(REASONS.contains(reason));
        Long finished=row.isNull("finishedAt")?null:integer(row,"finishedAt",MAX_SAFE);
        Usage usage=null;
        if(!row.isNull("usage")){
            JSONObject u=row.getJSONObject("usage");exact(u,Set.of("promptTokens","completionTokens","cacheHitTokens"));
            long prompt=integer(u,"promptTokens",MAX_SAFE),completion=integer(u,"completionTokens",MAX_SAFE);
            Long hit=u.isNull("cacheHitTokens")?null:integer(u,"cacheHitTokens",prompt);
            usage=new Usage(prompt,completion,hit);
        }
        if("pending".equals(status))need(finished==null&&usage==null&&output==0&&error.isEmpty()&&reason.isEmpty());
        else {
            need(finished!=null&&finished>=started);
            if("succeeded".equals(status))need(error.isEmpty()&&(reason.isEmpty()||"stop".equals(reason))&&output>0);
            else need(!error.isEmpty());
        }
        return new Attempt(id,model,(Boolean)official,started,finished,transport,status,error,reason,usage,input,output);
    }
    private static String statement(JSONObject catalog,String id,String mode,int arity)throws Exception{
        var entry=catalog.getJSONObject("statements").getJSONObject(id);
        need("business".equals(entry.getString("phase"))&&mode.equals(entry.getString("mode"))&&entry.getInt("arity")==arity);
        return entry.getString("sql");
    }
    private static int write(SQLiteDatabase db,JSONObject catalog,String id,Object... args)throws Exception{
        try(var cmd=db.compileStatement(statement(catalog,id,"write",args.length))){
            for(int i=0;i<args.length;i++){
                Object v=args[i];
                if(v==null)cmd.bindNull(i+1);
                else if(v instanceof String text)cmd.bindString(i+1,text);
                else if(v instanceof Number n)cmd.bindLong(i+1,n.longValue());
                else throw refused();
            }
            return cmd.executeUpdateDelete();
        }
    }
    enum Purpose {
        CHAT("chat"), LIFE("life");
        final String stored;
        Purpose(String stored){this.stored=stored;}
    }
    // Only native callers choose the typed purpose; the renderer's attempt
    // JSON has no purpose/world/actor/turn fields. Existing chat scopes retain
    // the exact original stored purpose.
    record Scope(String world,String conversation,String speaker,String turnId,Purpose purpose) {
        Scope(String world,String conversation,String speaker,String turnId){
            this(world,conversation,speaker,turnId,Purpose.CHAT);
        }
        Scope {if(purpose==null)throw refused();}
        @Override public String toString(){return "P7UsageScope[redacted]";}
    }
    private static void verify(SQLiteDatabase db,JSONObject catalog,Scope plan,Attempt attempt)throws Exception{
        try(var row=db.rawQuery(statement(catalog,READ,"query",2),new Object[]{plan.world(),attempt.id()})){
            need(row.moveToFirst());
            for(var pair:java.util.Map.of("world_id",plan.world(),"id",attempt.id(),"conversation_id",plan.conversation(),
                    "instance_id",plan.speaker(),"turn_id",plan.turnId(),"model",attempt.model(),"transport",attempt.transport(),
                    "status",attempt.status(),"purpose",plan.purpose().stored).entrySet())
                need(pair.getValue().equals(row.getString(row.getColumnIndexOrThrow(pair.getKey()))));
            need(row.getLong(row.getColumnIndexOrThrow("official_provider"))==(attempt.official()?1:0));
            need(row.getLong(row.getColumnIndexOrThrow("started_at"))==attempt.started());
            need(row.getLong(row.getColumnIndexOrThrow("estimated_input_tokens"))==attempt.input());
            need(row.getLong(row.getColumnIndexOrThrow("estimated_output_tokens"))==attempt.output());
            need(attempt.error().equals(row.getString(row.getColumnIndexOrThrow("error_code"))));
            need(attempt.reason().equals(row.getString(row.getColumnIndexOrThrow("finish_reason"))));
            need(equalLong(row,"finished_at",attempt.finished()));
            Usage usage=attempt.usage();
            need(equalLong(row,"prompt_tokens",usage==null?null:usage.prompt()));
            need(equalLong(row,"completion_tokens",usage==null?null:usage.completion()));
            need(equalLong(row,"cache_hit_tokens",usage==null?null:usage.cacheHit()));
            need(!row.moveToNext());
        }
    }
    // Read-only current session observation of the exact durable pending row.
    static void verifyPending(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Scope scope,Attempt attempt)throws Exception{
        need(db!=null&&db.isReadOnly()&&!db.inTransaction()&&scope!=null&&attempt!=null&&"pending".equals(attempt.status()));
        guard.check();verify(db,catalog,scope,attempt);guard.check();
    }
    private static boolean equalLong(android.database.Cursor row,String field,Long wanted){
        int col=row.getColumnIndexOrThrow(field);
        return wanted==null?row.isNull(col):!row.isNull(col)&&wanted==row.getLong(col);
    }
    static void record(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                       KanataP7NativePrivateReply.Plan plan,Attempt before,Attempt attempt)throws Exception{
        need(plan!=null);
        recordScoped(db,catalog,guard,new Scope(plan.world(),plan.conversation(),plan.speaker(),plan.turnId()),before,attempt);
    }
    // Scope is assembled by the native role owner after rechecking group plan,
    // exact completed prefix and full prompt fingerprint inside the transaction.
    static void recordScoped(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                             Scope plan,Attempt before,Attempt attempt)throws Exception{
        need(db!=null&&!db.isReadOnly()&&db.inTransaction()&&plan!=null&&attempt!=null);
        guard.check();
        if(before==null){
            need("pending".equals(attempt.status()));
            need(write(db,catalog,INSERT,plan.world(),attempt.id(),plan.conversation(),plan.speaker(),plan.turnId(),
                    attempt.model(),attempt.official()?1:0,attempt.started(),null,attempt.transport(),"pending","","",
                    attempt.input(),0L,null,null,null,plan.purpose().stored,"{}")==1);
        }else{
            need("pending".equals(before.status())&&! "pending".equals(attempt.status())&&before.sameRequest(attempt));
            verify(db,catalog,plan,before);
            Usage u=attempt.usage();
            need(write(db,catalog,FINALIZE,attempt.finished(),attempt.status(),attempt.error(),attempt.reason(),attempt.input(),
                    attempt.output(),u==null?null:u.prompt(),u==null?null:u.completion(),u==null?null:u.cacheHit(),
                    plan.world(),attempt.id())==1);
        }
        verify(db,catalog,plan,attempt);
        guard.check();
    }
}
