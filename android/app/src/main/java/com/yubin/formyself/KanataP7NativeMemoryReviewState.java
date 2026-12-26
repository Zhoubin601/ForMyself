package com.yubin.formyself;

import org.json.JSONObject;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;

/** Retained native conflict-review receipt. The page may show bounded
 * candidate content and exact conflict status, but no signature or owner
 * credential is exported to the renderer. Confirmation requires all pages. */
final class KanataP7NativeMemoryReviewState {
    private static final long MAX=9007199254740991L;
    record Scope(String world,String conversation,String actor){
        Scope{KanataP7NativeEventReview.id(world,128);KanataP7NativeEventReview.id(conversation,200);KanataP7NativeEventReview.id(actor,200);}
        JSONObject json()throws Exception{return new JSONObject().put("worldId",world).put("conversationId",conversation).put("instanceId",actor);}
        void check(JSONObject row)throws Exception{exact(row,"worldId","conversationId","instanceId");need(world.equals(id(row,"worldId",128))&&conversation.equals(id(row,"conversationId",200))&&actor.equals(id(row,"instanceId",200)));}
    }
    private final Scope scope;private final String id,ticket,state;private final long revision,deadline,conflicts,sourceCount;
    private final Map<String,Object> root;
    private List<Map<String,Object>> entries=List.of();
    private String cursor,after="",decision;private long unresolved=0,reviewed=0;private boolean nextPending;
    private KanataP7NativeMemoryReviewState(Scope scope,String id,String state,long revision,long deadline,long conflicts,long sourceCount,Map<String,Object> root){
        this.scope=scope;this.id=id;this.state=state;this.revision=revision;this.deadline=deadline;this.conflicts=conflicts;this.sourceCount=sourceCount;this.root=root;ticket=java.util.UUID.randomUUID().toString();
    }
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_MEMORY_REVIEW_STATE_REFUSED");}
    private static void exact(JSONObject row,String... fields){KanataP7NativeEventReview.exact(row,fields);}
    private static String text(JSONObject row,String k,int max)throws Exception{return KanataP7NativeEventReview.text(row,k,max);}
    private static String id(JSONObject row,String k,int max)throws Exception{return KanataP7NativeEventReview.id(text(row,k,max),max);}
    private static long n(JSONObject row,String k,long low,long high)throws Exception{return KanataP7NativeEventReview.number(row,k,low,high);}
    boolean matches(Scope other,String memory,String t,long now){return scope.equals(other)&&id.equals(memory)&&ticket.equals(t)&&now>=0&&now<deadline;}
    boolean current(long now){return now>=0&&now<deadline;}
    static JSONObject listRequest(Scope scope,String after)throws Exception{
        var request=new JSONObject().put("stage","list").put("scope",scope.json());
        if(after!=null)request.put("after",KanataP7NativeEventReview.id(after,200));return request;
    }
    static Map<String,Object> listed(JSONObject receipt,Scope scope,String after)throws Exception{
        boolean more=receipt.has("cursor");if(more)exact(receipt,"stage","scope","entries","cursor");else exact(receipt,"stage","scope","entries");
        need("list".equals(text(receipt,"stage",8)));scope.check(receipt.getJSONObject("scope"));
        var rows=receipt.getJSONArray("entries");need(rows.length()<=10);var wire=new ArrayList<Map<String,Object>>();
        String last=after==null?"":after;
        for(int i=0;i<rows.length();i++){
            var row=rows.getJSONObject(i);exact(row,"id","key","revision","sourceCount");String found=id(row,"id",200);need(found.compareTo(last)>0);last=found;
            wire.add(Map.of("id",found,"key",text(row,"key",4000),"revision",n(row,"revision",1,MAX-1),"sourceCount",n(row,"sourceCount",0,MAX)));
        }
        var result=new java.util.LinkedHashMap<String,Object>();result.put("worldId",scope.world());result.put("conversationId",scope.conversation());result.put("instanceId",scope.actor());result.put("entries",List.copyOf(wire));
        if(more){String found=id(receipt,"cursor",200);need(found.compareTo(after==null?"":after)>0&&found.compareTo(last)>=0);result.put("cursor",found);}return Map.copyOf(result);
    }
    static JSONObject inspectRequest(Scope scope,String memory)throws Exception{
        return new JSONObject().put("stage","inspect").put("scope",scope.json()).put("id",KanataP7NativeEventReview.id(memory,200));
    }
    static Map<String,Object> inspected(JSONObject receipt,Scope scope,String memory)throws Exception{
        exact(receipt,"stage","scope","id","revision","status","sourceCount","confirmed","redacted");
        need("inspect".equals(text(receipt,"stage",12)));scope.check(receipt.getJSONObject("scope"));need(memory.equals(id(receipt,"id",200)));
        String status=text(receipt,"status",12);need(Set.of("candidate","active","stale","deleted").contains(status)
            &&receipt.get("confirmed") instanceof Boolean&&receipt.get("redacted") instanceof Boolean);
        boolean confirmed=(Boolean)receipt.get("confirmed"),redacted=(Boolean)receipt.get("redacted");
        need((!confirmed||"active".equals(status))&&(!redacted||"deleted".equals(status)));
        return Map.of("worldId",scope.world(),"conversationId",scope.conversation(),"instanceId",scope.actor(),"memoryId",memory,
            "revision",n(receipt,"revision",1,MAX),"status",status,"sourceCount",n(receipt,"sourceCount",0,MAX),"confirmed",confirmed,"redacted",redacted);
    }
    static JSONObject previewRequest(Scope scope,String memory,long revision)throws Exception{
        KanataP7NativeEventReview.id(memory,200);need(revision>=1&&revision<MAX);
        return new JSONObject().put("stage","preview").put("scope",scope.json()).put("id",memory).put("revision",revision);
    }
    static KanataP7NativeMemoryReviewState begin(JSONObject receipt,Scope expected,String memory,long rev,long mono)throws Exception{
        if(receipt.has("cursor"))exact(receipt,"stage","state","root","entries","cursor");else exact(receipt,"stage","state","root","entries");
        need("preview".equals(text(receipt,"stage",8))&&mono>=0&&mono<=MAX-120000);
        var state=receipt.getJSONObject("state");exact(state,"ownerId","scope","plan");id(state,"ownerId",200);expected.check(state.getJSONObject("scope"));
        var plan=state.getJSONObject("plan");exact(plan,"worldId","instanceId","memoryId","revision","signature","count");
        need(expected.world().equals(id(plan,"worldId",128))&&expected.actor().equals(id(plan,"instanceId",200))&&memory.equals(id(plan,"memoryId",200))&&rev==n(plan,"revision",1,MAX-1)&&text(plan,"signature",64).matches("[0-9a-f]{64}"));
        var root=receipt.getJSONObject("root");exact(root,"id","key","content","layer","status","revision","sourceCount");
        need(memory.equals(id(root,"id",200))&&rev==n(root,"revision",1,MAX-1)&&"L3".equals(text(root,"layer",4))&&"candidate".equals(text(root,"status",12)));
        long sources=n(root,"sourceCount",0,MAX);
        var retained=new KanataP7NativeMemoryReviewState(expected,memory,state.toString(),rev,mono+120000,n(plan,"count",0,MAX),sources,
            Map.of("id",memory,"key",text(root,"key",4000),"content",text(root,"content",4000),"layer","L3","status","candidate","revision",rev,"sourceCount",sources));
        retained.acceptPage(receipt);return retained;
    }
    private void acceptPage(JSONObject receipt)throws Exception{
        var rows=receipt.getJSONArray("entries");need(rows.length()<=50);
        var out=new ArrayList<Map<String,Object>>();
        for(int i=0;i<rows.length();i++){
            var row=rows.getJSONObject(i);exact(row,"id","revision","status","resolved");
            String found=id(row,"id",200),status=text(row,"status",12);
            need(found.compareTo(after)>0&&Set.of("active","candidate","stale","deleted").contains(status)&&row.get("resolved") instanceof Boolean);
            after=found;reviewed++;boolean resolved=(Boolean)row.get("resolved");if(!resolved)unresolved++;
            out.add(Map.of("id",found,"status",status,"revision",n(row,"revision",1,MAX),"resolved",resolved));
        }
        need(unresolved<=conflicts&&reviewed<=MAX);entries=List.copyOf(out);
        if(receipt.has("cursor")){cursor=id(receipt,"cursor",200);need(rows.length()==50&&cursor.equals(after));}
        else{cursor=null;need(unresolved==conflicts);}
    }
    JSONObject nextRequest(long now)throws Exception{
        need(current(now)&&decision==null&&cursor!=null&&!nextPending);nextPending=true;
        return new JSONObject().put("stage","next").put("state",new JSONObject(state)).put("after",cursor);
    }
    void nextRecorded(JSONObject receipt,long now)throws Exception{
        need(current(now)&&nextPending&&decision==null);
        if(receipt.has("cursor"))exact(receipt,"stage","entries","cursor");else exact(receipt,"stage","entries");
        need("next".equals(text(receipt,"stage",8)));acceptPage(receipt);nextPending=false;
    }
    JSONObject confirmRequest(String choice,long now)throws Exception{
        need(current(now)&&decision==null&&!nextPending&&cursor==null&&unresolved==conflicts&&Set.of("adopt","dismiss").contains(choice));
        decision=choice;return new JSONObject().put("stage","confirm").put("state",new JSONObject(state)).put("decision",decision);
    }
    JSONObject outcomeRequest()throws Exception{
        need(decision!=null);return new JSONObject().put("stage","outcome").put("state",new JSONObject(state)).put("decision",decision);
    }
    Map<String,Object> result(JSONObject receipt,String stage)throws Exception{
        need(decision!=null);exact(receipt,"stage","scope","id","revision","status","sourceCount");need(stage.equals(text(receipt,"stage",12)));scope.check(receipt.getJSONObject("scope"));
        String status="adopt".equals(decision)?"active":"deleted";
        need(id.equals(id(receipt,"id",200))&&revision+1==n(receipt,"revision",2,MAX)&&status.equals(text(receipt,"status",12))&&sourceCount==n(receipt,"sourceCount",0,MAX));
        return Map.of("worldId",scope.world(),"conversationId",scope.conversation(),"instanceId",scope.actor(),"memoryId",id,"ticket",ticket,"revision",revision+1,"status",status,"sourceCount",sourceCount);
    }
    Map<String,Object> wire(){
        need(decision==null&&!nextPending);
        return Map.ofEntries(Map.entry("worldId",scope.world()),Map.entry("conversationId",scope.conversation()),Map.entry("instanceId",scope.actor()),
            Map.entry("memoryId",id),Map.entry("ticket",ticket),Map.entry("revision",revision),Map.entry("root",root),Map.entry("entries",entries),
            Map.entry("reviewedCount",reviewed),Map.entry("conflictCount",conflicts),Map.entry("more",cursor!=null));
    }
}
