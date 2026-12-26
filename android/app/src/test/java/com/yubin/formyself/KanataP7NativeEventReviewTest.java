package com.yubin.formyself;

import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeEventReviewTest {
    private static final String WORLD="world-one",EVENT="event-one",TICKET="00000000-0000-4000-8000-000000000001";
    private static KanataP7NativeEventReview.Plan plan(long revoke,long uncertain){
        return new KanataP7NativeEventReview.Plan(WORLD,EVENT,2,revoke,uncertain,new KanataP7NativeEventReview.Impact(2,1,1,0),"a".repeat(64));
    }
    private static KanataP7NativeEventReview.Entry entry(String id,String disposition){
        return new KanataP7NativeEventReview.Entry(id,2,100,"committed",disposition,1);
    }
    @Test public void allPagesMustBeReviewedBeforeOneUseConfirmation(){
        var p=plan(30,1);
        var rows=new ArrayList<KanataP7NativeEventReview.Entry>();rows.add(entry(EVENT,"revoke"));
        for(int i=1;i<30;i++)rows.add(entry("child-"+i,"revoke"));
        var first=new KanataP7NativeEventReview.Page(p,rows,"1:0000000000000000:0000000000000030");
        var state=KanataP7NativeEventReview.first(first,TICKET,100);
        assertFalse(state.complete());assertEquals(30L,state.wire(first).get("reviewedCount"));
        assertFalse(state.wire(first).containsKey("signature"));assertFalse(state.wire(first).containsKey("plan"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.decision(state,"keep-independent","corrected"));
        state.check(WORLD,EVENT,TICKET,99);
        assertThrows(IllegalStateException.class,()->state.check(WORLD,EVENT,TICKET,100));
        assertThrows(IllegalStateException.class,()->state.check("other-world",EVENT,TICKET,99));
        assertThrows(IllegalStateException.class,()->state.check(WORLD,EVENT,"forged",99));
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.next(state,new KanataP7NativeEventReview.Page(plan(30,2),List.of(entry("uncertain","uncertain")),null)));
        var finalPage=new KanataP7NativeEventReview.Page(p,List.of(entry("uncertain","uncertain")),null);
        var complete=KanataP7NativeEventReview.next(state,finalPage);assertTrue(complete.complete());
        assertEquals(31L,complete.wire(finalPage).get("reviewedCount"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.decision(complete,null,null));
        KanataP7NativeEventReview.decision(complete,"mark-needs-review","corrected");
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.decision(complete,"keep-independent"," "));
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.next(complete,finalPage));
    }
    @Test public void exactRootAndPageCountsAndUniqueEntriesAreRequired(){
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.first(new KanataP7NativeEventReview.Page(plan(1,0),List.of(entry("other","revoke")),null),TICKET,100));
        assertThrows(IllegalStateException.class,()->KanataP7NativeEventReview.first(new KanataP7NativeEventReview.Page(plan(2,0),List.of(entry(EVENT,"revoke")),null),TICKET,100));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeEventReview.Page(plan(2,0),List.of(entry(EVENT,"revoke"),entry(EVENT,"revoke")),null));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeEventReview.Page(plan(2,0),List.of(entry(EVENT,"revoke")),"not-a-cursor"));
    }
    @Test public void rendererNeverCarriesPlanSignatureAffectedCountsOrOpaqueSql(){
        var preview=Map.of("type","previewWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","god");
        assertEquals(KanataP7NativeChatCommand.Kind.PREVIEW_WORLD_EVENT_REVIEW,KanataP7NativeChatCommand.parse(preview).kind());
        var confirm=Map.of("type","confirmWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"decision","keep-independent","summary","合成修正");
        var command=KanataP7NativeChatCommand.parse(confirm);assertEquals(TICKET,command.text());assertEquals("keep-independent",command.cursor());assertEquals("合成修正",command.payload());
        var outcome=KanataP7NativeChatCommand.parse(Map.of("type","inspectWorldEventReviewOutcome","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"rootRevision",2,"correction",true));
        assertEquals(2L,outcome.expectedRevision());assertEquals("correct",outcome.cursor());
        for(var bad:List.of(Map.of("type","previewWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","ordinary"),
            Map.of("type","confirmWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"signature","forged"),
            Map.of("type","nextWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"before",30),
            Map.of("type","confirmWorldEventReview","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"decision","all"),
            Map.of("type","inspectWorldEventReviewOutcome","worldId",WORLD,"eventId",EVENT,"mode","god","ticket",TICKET,"rootRevision",0,"correction",true)))
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(bad));
    }
}
