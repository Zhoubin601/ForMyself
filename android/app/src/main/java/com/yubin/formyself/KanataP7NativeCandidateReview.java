package com.yubin.formyself;

import org.json.JSONObject;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** Native worker candidate projection and one-use explicit-review ticket.
 * Renderer never supplies the projected rule, current target state or plan. */
final class KanataP7NativeCandidateReview {
    private KanataP7NativeCandidateReview(){}
    private static final long MAX=9007199254740991L;
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_CANDIDATE_EVENT_REFUSED");}
    private static long integer(JSONObject value,String field,long min,long max)throws Exception{return KanataP7NativeEventReview.number(value,field,min,max);}
    private static String text(JSONObject value,String field,int max)throws Exception{return KanataP7NativeEventReview.text(value,field,max);}
    private static Object scalar(JSONObject value,String field)throws Exception{
        Object v=value.get(field);
        if(v instanceof String s){need(s.length()<=2000);return s;}
        need(v instanceof Number);Number n=(Number)v;need(Double.isFinite(n.doubleValue())&&Math.abs(n.doubleValue())<=MAX);return n;
    }
    record Effect(String targetType,String targetId,String path,String operation,Object value,long ruleVersion,long targetRevision,Object current){
        Effect{
            KanataP7NativeEventReview.id(targetId,200);need(ruleVersion==1&&targetRevision>=1&&targetRevision<=MAX);
            boolean actor="instance".equals(targetType),relationship="relationship".equals(targetType);
            need(actor||relationship);
            if(relationship)need(Set.of("dimensions.trust","dimensions.understanding").contains(path)&&"increment".equals(operation)&&value instanceof Number&&current instanceof Number);
            else if("state.energy".equals(path))need("increment".equals(operation)&&value instanceof Number&&current instanceof Number);
            else need(Set.of("state.location","state.mood").contains(path)&&"set".equals(operation)&&value instanceof String&&current instanceof String);
        }
        static Effect parse(JSONObject row)throws Exception{
            KanataP7NativeEventReview.exact(row,"targetType","targetId","path","operation","value","ruleVersion","targetRevision","current");
            return new Effect(text(row,"targetType",12),text(row,"targetId",200),text(row,"path",40),text(row,"operation",10),
                scalar(row,"value"),integer(row,"ruleVersion",1,1),integer(row,"targetRevision",1,MAX),scalar(row,"current"));
        }
        Map<String,Object> wire(){return Map.of("targetType",targetType,"targetId",targetId,"path",path,"operation",operation,
            "value",value,"ruleVersion",ruleVersion,"targetRevision",targetRevision,"current",current);}
    }
    record Projection(String worldId,String eventId,long revision,String summary,String visibility,long effectiveAt,String kind,
            Map<String,String> action,List<Effect> effects){
        Projection{
            KanataP7NativeEventReview.id(worldId,128);KanataP7NativeEventReview.id(eventId,200);
            need(revision>=1&&revision<MAX&&summary!=null&&summary.length()<=2000&&effectiveAt>=0&&effectiveAt<=MAX
                &&Set.of("private","public","participants").contains(visibility)&&Set.of("note","promise","move","rest","support","conflict").contains(kind));
            action=Map.copyOf(action);effects=List.copyOf(effects);
            need(action.keySet().stream().allMatch(Set.of("instanceId","relationshipId","location")::contains)&&effects.size()<=3);
            if(action.containsKey("instanceId"))KanataP7NativeEventReview.id(action.get("instanceId"),200);
            if(action.containsKey("relationshipId"))KanataP7NativeEventReview.id(action.get("relationshipId"),200);
            if(action.containsKey("location"))need(action.get("location").length()<=200);
            verifyRule(kind,action,effects);
        }
        Map<String,Object> wire(){
            var rows=new java.util.ArrayList<Map<String,Object>>();for(var effect:effects)rows.add(effect.wire());
            return Map.of("worldId",worldId,"eventId",eventId,"revision",revision,"summary",summary,"visibility",visibility,
                "effectiveAt",effectiveAt,"kind",kind,"action",action,"effects",List.copyOf(rows));
        }
        @Override public String toString(){return "CandidateProjection[redacted]";}
        static Projection parse(JSONObject outer)throws Exception{
            KanataP7NativeEventReview.exact(outer,"stage","projection");need("preview".equals(text(outer,"stage",8)));
            var row=outer.getJSONObject("projection");
            KanataP7NativeEventReview.exact(row,"worldId","eventId","revision","summary","visibility","effectiveAt","kind","action","effects");
            var action=row.getJSONObject("action");var fields=new java.util.LinkedHashMap<String,String>();
            for(String k:List.of("instanceId","relationshipId","location"))if(action.has(k))fields.put(k,text(action,k,200));
            need(action.length()==fields.size());var array=row.getJSONArray("effects");need(array.length()<=3);
            var effects=new java.util.ArrayList<Effect>();for(int i=0;i<array.length();i++)effects.add(Effect.parse(array.getJSONObject(i)));
            return new Projection(text(row,"worldId",128),text(row,"eventId",200),integer(row,"revision",1,MAX-1),text(row,"summary",2000),
                text(row,"visibility",12),integer(row,"effectiveAt",0,MAX),text(row,"kind",10),fields,effects);
        }
    }
    private static void rule(Effect e,String type,String id,String path,String operation,Object value){
        need(e.targetType.equals(type)&&e.targetId.equals(id)&&e.path.equals(path)&&e.operation.equals(operation));
        if(value instanceof Number n)need(e.value instanceof Number observed&&observed.doubleValue()==n.doubleValue());
        else need(value.equals(e.value));
    }
    private static void verifyRule(String kind,Map<String,String> action,List<Effect> effects){
        switch(kind){
            case "move"->{need(effects.size()==1&&action.containsKey("instanceId")&&action.containsKey("location")&&!action.get("location").isBlank());
                rule(effects.get(0),"instance",action.get("instanceId"),"state.location","set",action.get("location"));}
            case "rest"->{need(effects.size()==2&&action.containsKey("instanceId"));
                rule(effects.get(0),"instance",action.get("instanceId"),"state.energy","increment",0.1);
                rule(effects.get(1),"instance",action.get("instanceId"),"state.mood","set","放松");}
            case "support","conflict"->{boolean support=kind.equals("support");need((effects.size()==2||effects.size()==3)&&action.containsKey("relationshipId"));
                rule(effects.get(0),"relationship",action.get("relationshipId"),"dimensions.trust","increment",support?0.03:-0.03);
                rule(effects.get(1),"relationship",action.get("relationshipId"),"dimensions.understanding","increment",support?0.02:-0.01);
                if(effects.size()==3)rule(effects.get(2),"instance",effects.get(2).targetId,"state.mood","set",support?"安心":"紧张");}
            default->need(effects.isEmpty());
        }
    }
    record State(Projection projection,String ticket,long deadline){
        State{need(projection!=null&&deadline>0);KanataP7NativeEventReview.ticket(ticket);}
        void check(String world,String event,String key,long now){need(projection.worldId.equals(world)&&projection.eventId.equals(event)&&ticket.equals(key)&&now>=0&&now<deadline);}
        Map<String,Object> wire(){return Map.of("worldId",projection.worldId,"eventId",projection.eventId,"ticket",ticket,"projection",projection.wire());}
        @Override public String toString(){return "CandidateReview[redacted]";}
    }
}
