package com.yubin.formyself;

import java.util.Map;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeCandidateReviewTest {
    private static final String W="world-one",E="event-one",ACTOR="actor-one",T="00000000-0000-4000-8000-000000000001";
    private static KanataP7NativeCandidateReview.Effect move(String target,String destination){
        return new KanataP7NativeCandidateReview.Effect("instance",target,"state.location","set",destination,1,2,"old");
    }
    private static KanataP7NativeCandidateReview.Projection preview(List<KanataP7NativeCandidateReview.Effect> effects){
        return new KanataP7NativeCandidateReview.Projection(W,E,1,"synthetic","private",100,"move",Map.of("instanceId",ACTOR,"location","new"),effects);
    }
    @Test public void knownRuleAndActualTargetRevisionRequired(){
        var projection=preview(List.of(move(ACTOR,"new")));
        var state=new KanataP7NativeCandidateReview.State(projection,T,100);
        assertEquals(1L,projection.revision());assertEquals(T,state.wire().get("ticket"));
        state.check(W,E,T,99);
        assertThrows(IllegalStateException.class,()->state.check(W,E,T,100));
        assertThrows(IllegalStateException.class,()->state.check("other-world",E,T,99));
        assertThrows(IllegalStateException.class,()->preview(List.of(move("foreign-actor","new"))));
        assertThrows(IllegalStateException.class,()->preview(List.of(move(ACTOR,"forged"))));
        assertThrows(IllegalStateException.class,()->preview(List.of()));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeCandidateReview.Effect("instance",ACTOR,"state.location","increment",1,1,2,"old"));
    }
    @Test public void commandCarriesNoCandidateProjectionOrRuleOverrides(){
        var req=Map.of("type","previewCandidateEvent","worldId",W,"eventId",E,"mode","god","revision",1);
        var p=KanataP7NativeChatCommand.parse(req);assertEquals(1L,p.expectedRevision());assertEquals(KanataP7NativeChatCommand.Kind.PREVIEW_CANDIDATE_EVENT,p.kind());
        var c=KanataP7NativeChatCommand.parse(Map.of("type","confirmCandidateEvent","worldId",W,"eventId",E,"mode","god","ticket",T));
        assertEquals(KanataP7NativeChatCommand.Kind.CONFIRM_CANDIDATE_EVENT,c.kind());assertEquals(T,c.text());
        for(var bad:List.of(Map.of("type","previewCandidateEvent","worldId",W,"eventId",E,"mode","ordinary","revision",1),
            Map.of("type","previewCandidateEvent","worldId",W,"eventId",E,"mode","god","revision",0),
            Map.of("type","confirmCandidateEvent","worldId",W,"eventId",E,"mode","god","ticket",T,"rules","forged"),
            Map.of("type","confirmCandidateEvent","worldId",W,"eventId",E,"mode","god","ticket","forged")))
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(bad));
    }
}
