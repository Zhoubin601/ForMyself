package com.yubin.formyself;

import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7ProductActivePolicyTest {
    @Test public void nativeAppCandidateIsNotReleaseOrEitherFixture(){
        String app="com.yubin.formyself";
        assertTrue(KanataP7ProductActivePolicy.candidate(true,true,false,false,false,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(false,true,false,false,false,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(true,false,false,false,false,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(true,true,true,false,false,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(true,true,false,true,false,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(true,true,false,false,true,app));
        assertFalse(KanataP7ProductActivePolicy.candidate(true,true,false,false,false,app+".test"));
    }
    @Test public void onlyActualFinalizedReadyNotAnyVeto(){
        assertTrue(KanataP7ProductActivePolicy.ready(true,false,"READY","FINALIZED","FINALIZED"));
        assertFalse(KanataP7ProductActivePolicy.ready(true,true,"BLOCKED_ORDINARY_ACTIVE_REHEARSAL","P7_ORDINARY_ACTIVE_REHEARSAL_VETO","FINALIZED"));
        assertFalse(KanataP7ProductActivePolicy.ready(true,false,"READY","FINALIZED","PREPARED"));
        assertFalse(KanataP7ProductActivePolicy.ready(false,false,"READY","FINALIZED","FINALIZED"));
        assertFalse(KanataP7ProductActivePolicy.ready(true,true,"READY","FINALIZED","FINALIZED"));
    }
}
