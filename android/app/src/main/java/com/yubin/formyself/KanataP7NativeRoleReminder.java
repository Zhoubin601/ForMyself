package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import org.json.JSONArray;
import java.util.List;
import java.util.Map;

/** Native helper for the signed ordinary rehearsal only. It creates a
 * minimal prompt from the already authorized style projection; no life
 * records, conversation history or memory are read. The surrounding worker
 * must own the one-use ticket, deadline, attempt state and native transaction. */
final class KanataP7NativeRoleReminder {
    private static final Map<String,List<String>> TEMPLATES=Map.of(
        "mood",List.of("给今天留下一点真实的感受吧。","今天辛苦了，记得照顾自己的心情。","慢下来，给自己一点记录心情的时间。"),
        "weight",List.of("保持相同时间记录，趋势会更有参考价值。","记得今天的记录，不必急于评价自己。","按自己的节奏，坚持记录就好。"),
        "savings",List.of("一点点积累，也是在向目标靠近。","今天也抽一点时间看看计划吧。","稳稳地向目标前进，别忘记记录。"));
    private KanataP7NativeRoleReminder(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_ROLE_REMINDER_REFUSED");}
    static boolean supports(String module){return module!=null&&TEMPLATES.containsKey(module);}
    record Plan(KanataP7NativeLifeBindingQuery.Scope scope,String turnId){
        Plan{
            if(scope==null||!"ready".equals(scope.status())||!scope.read()||scope.role()==null
                ||!supports(scope.module())||turnId==null||!turnId.matches("reminder-[0-9a-f-]{36}"))throw refused();
        }
        @Override public String toString(){return "P7ReminderPlan[redacted]";}
    }
    record Admission(String status,Plan plan){}
    // The durable writer accepts only these closed, typed life operations.
    // No renderer-controlled SQL or arbitrary transaction callback.
    sealed interface ScopedWrite permits Write, KanataP7NativeWeightInsight.Write, KanataP7NativeAdditionalLifeInsight.Write, KanataP7NativeRecurringLifeInsight.Write, KanataP7NativeAggregateLifeInsight.Write, KanataP7NativeRoleControls.Write{
        java.util.function.BooleanSupplier current();
        void record(android.content.Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception;
    }
    record Write(Plan plan,KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt attempt,java.util.function.BooleanSupplier current) implements ScopedWrite{
        Write{if(plan==null||attempt==null||current==null)throw refused();}
        @Override public void record(android.content.Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            recordPinned(db,catalog,guard,plan,before,attempt);
        }
        @Override public String toString(){return "P7ReminderWrite[redacted]";}
    }
    static Admission prepare(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,String module)throws Exception{
        if(!supports(module))throw refused();
        guard.check();
        var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,module);
        guard.check();
        if(!"ready".equals(scope.status()))return new Admission(scope.status(),null);
        return new Admission("ready",new Plan(scope,"reminder-"+java.util.UUID.randomUUID()));
    }
    static List<Map<String,Object>> prompt(Plan plan)throws Exception{
        var templates=TEMPLATES.get(plan.scope().module());
        var choices=new JSONArray();
        for(int i=0;i<templates.size();i++)choices.put(new JSONObject().put("number",i+1).put("text",templates.get(i)));
        String task=new JSONObject().put("style",plan.scope().speechStyle()).put("choices",choices).toString();
        return List.of(Map.of("role","system","content","根据角色语言风格选择最合适的普通提醒。仅输出一个选项数字 1、2 或 3，不生成额外文案。"),
            Map.of("role","user","content",task));
    }
    // Pending must prove current authority including the ABA binding revision.
    // Terminal only settles the exact persisted pending receipt; a revocation
    // after dispatch must not erase usage or authorize new input or display.
    static void recordPinned(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Plan plan,
            KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt attempt)throws Exception{
        if(plan==null||attempt==null)throw refused();
        guard.check();var current=plan.scope();
        if("pending".equals(attempt.status())&&!current.equals(KanataP7NativeLifeBindingQuery.readScopeForCommit(db,catalog,current.module(),guard)))throw refused();
        var role=current.role();
        KanataP7NativeProviderAttempt.recordScoped(db,catalog,guard,
            new KanataP7NativeProviderAttempt.Scope(role.worldId(),current.conversationId(),role.instanceId(),plan.turnId(),KanataP7NativeProviderAttempt.Purpose.LIFE),before,attempt);
        guard.check();
    }
    // A separate authenticated read after durable pending, before dispatch.
    static boolean verifyDispatch(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Plan plan)throws Exception{
        if(plan==null)throw refused();
        guard.check();boolean allowed=plan.scope().equals(KanataP7NativeLifeBindingQuery.readScope(db,catalog,plan.scope().module()));
        guard.check();return allowed;
    }
    // Before displaying a successful model selection, reverify the exact scope
    // in a fresh authenticated read. Only one digit is accepted, and the
    // renderer never receives untrusted model output as a reminder body.
    static String finish(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,Plan plan,String selection)throws Exception{
        if(plan==null||selection==null||!selection.trim().matches("[123]"))throw refused();
        guard.check();if(!plan.scope().equals(KanataP7NativeLifeBindingQuery.readScope(db,catalog,plan.scope().module())))throw refused();
        String text=TEMPLATES.get(plan.scope().module()).get(Integer.parseInt(selection.trim())-1);
        guard.check();return text;
    }
}
