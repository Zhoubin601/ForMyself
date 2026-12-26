package com.yubin.formyself;

import org.json.JSONObject;
import org.json.JSONArray;
import java.util.Map;
import java.util.List;
import java.util.Set;

/** Review metadata stays on the authenticated worker. Renderer sees a one-use
 * ticket/counts/bounded rows; only the worker passes the signed plan into the
 * detached SQLite domain. A user must reach the final page before confirming. */
final class KanataP7NativeEventReview {
    static final long MAX=9007199254740991L;
    private KanataP7NativeEventReview(){}
    static IllegalStateException refused(){return new IllegalStateException("P7_EVENT_MANAGEMENT_REFUSED");}
    static void need(boolean ok){if(!ok)throw refused();}
    static void exact(JSONObject value,String... names){
        need(value!=null&&value.length()==names.length);
        for(String k:names)need(value.has(k));
    }
    static long number(JSONObject value,String field,long min,long max)throws Exception{
        Object raw=value.get(field);need(raw instanceof Number);Number n=(Number)raw;
        long v=n.longValue();need(v>=min&&v<=max&&n.doubleValue()==(double)v);return v;
    }
    static String text(JSONObject value,String field,int max)throws Exception{
        Object raw=value.get(field);need(raw instanceof String);String s=(String)raw;need(s.length()<=max);return s;
    }
    static String id(String id,int max){need(id!=null&&id.length()<=max&&id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));return id;}
    static String ticket(String value){need(value!=null&&value.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"));return value;}
    static String cursor(String value){need(value!=null&&value.matches("0|1:[0-9]{16}:[0-9]{16}|2:[0-9]{16}"));return value;}
    record Impact(long revokeMemories,long additionalReviewMemories,long revokeRelationships,long additionalReviewRelationships){
        Impact{
            need(revokeMemories>=0&&additionalReviewMemories>=0&&revokeRelationships>=0&&additionalReviewRelationships>=0
                &&revokeMemories<=MAX-additionalReviewMemories&&revokeRelationships<=MAX-additionalReviewRelationships);
        }
        Map<String,Object> wire(){return Map.of("revokeMemories",revokeMemories,"additionalReviewMemories",additionalReviewMemories,
            "revokeRelationships",revokeRelationships,"additionalReviewRelationships",additionalReviewRelationships);}
        static Impact parse(JSONObject j)throws Exception{
            exact(j,"revokeMemories","additionalReviewMemories","revokeRelationships","additionalReviewRelationships");
            return new Impact(number(j,"revokeMemories",0,MAX),number(j,"additionalReviewMemories",0,MAX),number(j,"revokeRelationships",0,MAX),number(j,"additionalReviewRelationships",0,MAX));
        }
    }
    record Plan(String worldId,String eventId,long rootRevision,long revokeCount,long uncertainCount,Impact impact,String signature){
        Plan{
            id(worldId,128);id(eventId,200);
            need(rootRevision>=1&&rootRevision<MAX&&revokeCount>=1&&uncertainCount>=0&&revokeCount<=MAX-uncertainCount
                &&impact!=null&&signature!=null&&signature.matches("[a-f0-9]{64}"));
        }
        Map<String,Object> wire(){return Map.of("worldId",worldId,"eventId",eventId,"rootRevision",rootRevision,"revokeCount",revokeCount,
            "uncertainCount",uncertainCount,"impact",impact.wire(),"signature",signature);}
        static Plan parse(JSONObject j)throws Exception{
            exact(j,"worldId","eventId","rootRevision","revokeCount","uncertainCount","impact","signature");
            return new Plan(text(j,"worldId",128),text(j,"eventId",200),number(j,"rootRevision",1,MAX-1),number(j,"revokeCount",1,MAX),
                number(j,"uncertainCount",0,MAX),Impact.parse(j.getJSONObject("impact")),text(j,"signature",64));
        }
        @Override public String toString(){return "EventReviewPlan[redacted]";}
    }
    record Entry(String id,long revision,long effectiveAt,String status,String disposition,long effectCount){
        Entry{
            KanataP7NativeEventReview.id(id,200);need(revision>=1&&revision<=MAX&&effectiveAt>=0&&effectiveAt<=MAX&&effectCount>=0&&effectCount<=MAX
                &&Set.of("candidate","committed","revoked","needsReview").contains(status)&&Set.of("revoke","uncertain").contains(disposition));
        }
        Map<String,Object> wire(){return Map.of("id",id,"revision",revision,"effectiveAt",effectiveAt,"status",status,"disposition",disposition,"effectCount",effectCount);}
        static Entry parse(JSONObject j)throws Exception{
            exact(j,"id","revision","effectiveAt","status","disposition","effectCount");
            return new Entry(text(j,"id",200),number(j,"revision",1,MAX),number(j,"effectiveAt",0,MAX),text(j,"status",12),
                text(j,"disposition",10),number(j,"effectCount",0,MAX));
        }
    }
    record Page(Plan plan,List<Entry> entries,String after){
        Page{
            need(plan!=null&&entries!=null&&!entries.isEmpty()&&entries.size()<=30);
            entries=List.copyOf(entries);
            if(after!=null){cursor(after);need(entries.size()==30);}
            var unique=new java.util.HashSet<String>();for(var row:entries)need(unique.add(row.id()));
        }
        static Page parse(JSONObject j)throws Exception{
            exact(j,"stage","plan","entries","cursor");need("preview".equals(text(j,"stage",8)));
            Plan plan=Plan.parse(j.getJSONObject("plan"));JSONArray rows=j.getJSONArray("entries");
            need(rows.length()<=30);var list=new java.util.ArrayList<Entry>();
            for(int i=0;i<rows.length();i++)list.add(Entry.parse(rows.getJSONObject(i)));
            String after=null;
            if(!j.isNull("cursor")){
                var token=j.getJSONObject("cursor");exact(token,"plan","after");
                need(plan.equals(Plan.parse(token.getJSONObject("plan"))));after=cursor(text(token,"after",40));
            }
            return new Page(plan,list,after);
        }
    }
    record State(Plan plan,String ticket,long deadline,String after,long seenRevoke,long seenUncertain){
        State{
            need(plan!=null);KanataP7NativeEventReview.ticket(ticket);need(deadline>0&&seenRevoke>=0&&seenUncertain>=0&&seenRevoke<=plan.revokeCount&&seenUncertain<=plan.uncertainCount);
            if(after!=null){cursor(after);need(seenRevoke+seenUncertain<plan.revokeCount+plan.uncertainCount);}
            else need(seenRevoke==plan.revokeCount&&seenUncertain==plan.uncertainCount);
        }
        boolean complete(){return after==null;}
        void check(String world,String event,String key,long now){
            need(plan.worldId.equals(world)&&plan.eventId.equals(event)&&ticket.equals(key)&&now>=0&&now<deadline);
        }
        Map<String,Object> wire(Page page){
            need(plan.equals(page.plan)&&java.util.Objects.equals(after,page.after));
            var rows=new java.util.ArrayList<Map<String,Object>>();for(var entry:page.entries)rows.add(entry.wire());
            return Map.of("worldId",plan.worldId,"eventId",plan.eventId,"ticket",ticket,"rootRevision",plan.rootRevision,
                "revokeCount",plan.revokeCount,"uncertainCount",plan.uncertainCount,"impact",plan.impact.wire(),
                "entries",List.copyOf(rows),"more",after!=null,"reviewedCount",seenRevoke+seenUncertain);
        }
        JSONObject cursorJson()throws Exception{
            need(after!=null);
            return new JSONObject().put("plan",new JSONObject(plan.wire())).put("after",after);
        }
        @Override public String toString(){return "EventReviewState[redacted]";}
    }
    static State first(Page page,String key,long deadline){
        var root=page.entries.get(0);need(root.id.equals(page.plan.eventId)&&root.revision==page.plan.rootRevision&&root.disposition.equals("revoke")&&!root.status.equals("revoked"));
        return advance(null,page,key,deadline);
    }
    static State next(State prior,Page page){
        need(prior!=null&&!prior.complete()&&prior.plan.equals(page.plan)
            &&(page.after==null||page.after.compareTo(prior.after)>0));
        for(var row:page.entries)need(!row.id.equals(prior.plan.eventId));
        return advance(prior,page,prior.ticket,prior.deadline);
    }
    private static State advance(State prior,Page page,String key,long deadline){
        long revoke=prior==null?0:prior.seenRevoke,uncertain=prior==null?0:prior.seenUncertain;
        for(var row:page.entries)if(row.disposition.equals("revoke"))revoke++;else uncertain++;
        return new State(page.plan,key,deadline,page.after,revoke,uncertain);
    }
    static void decision(State state,String decision,String summary){
        need(state!=null&&state.complete()&&(decision==null||Set.of("keep-independent","mark-needs-review").contains(decision))
            &&(state.plan.uncertainCount==0||decision!=null));
        if(summary!=null)need(summary.length()<=2000&&!summary.isBlank()&&summary.equals(summary.trim())
            &&summary.indexOf(0)<0&&summary.codePoints().noneMatch(cp->cp>=0xd800&&cp<=0xdfff));
    }
}
