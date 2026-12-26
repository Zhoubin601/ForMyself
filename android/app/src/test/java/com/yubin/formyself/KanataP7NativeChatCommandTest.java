package com.yubin.formyself;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeChatCommandTest {
    @Test public void exactReadAndSendPreserveBothScopeIdsAndText() {
        var read = KanataP7NativeChatCommand.parse(Map.of(
                "type", "readConversation", "worldId", "world-1", "conversationId", "shared"));
        assertEquals(KanataP7NativeChatCommand.Kind.READ_CONVERSATION, read.kind());
        assertEquals("world-1", read.worldId());
        assertEquals("shared", read.conversationId());
        assertNull(read.text());

        var send = KanataP7NativeChatCommand.parse(Map.of(
                "type", "sendMessage", "worldId", "world-2", "conversationId", "shared", "text", "  消息  "));
        assertEquals(KanataP7NativeChatCommand.Kind.SEND_MESSAGE, send.kind());
        assertEquals("world-2", send.worldId());
        assertEquals("shared", send.conversationId());
        assertEquals("  消息  ", send.text());
        assertEquals("P7NativeChatRequest[READ_CONVERSATION]", read.toString());
        assertEquals("P7NativeChatRequest[SEND_MESSAGE]", send.toString());
    }

    @Test public void rejectsOutOfContractShapesAndBounds() {
        assertInvalid(Map.of("type", "readConversation", "worldId", 1, "conversationId", "c"));
        assertInvalid(Map.of("type", "readConversation", "worldId", "w", "conversationId", "c", "text", "x"));
        assertInvalid(Map.of("type", "sendMessage", "worldId", "w", "conversationId", "c", "extra", "x"));
        assertInvalid(Map.of("type", "sendMessage", "worldId", "w", "conversationId", "c", "text", "\u00a0\ufeff"));
        assertInvalid(Map.of("type", "readConversation", "worldId", "w".repeat(129), "conversationId", "c"));
        assertInvalid(Map.of("type", "sendMessage", "worldId", "w", "conversationId", "c", "text", "x".repeat(16_001)));
        assertInvalid(Map.of("type", "listEverything", "worldId", "w", "conversationId", "c"));
    }

    @Test public void directoryCommandsAcceptOnlyScopedBoundedCursor() {
        var worlds = KanataP7NativeChatCommand.parse(Map.of("type", "listWorlds"));
        assertEquals(KanataP7NativeChatCommand.Kind.LIST_WORLDS, worlds.kind());
        assertNull(worlds.worldId());
        assertNull(worlds.cursor());
        var next = KanataP7NativeChatCommand.parse(Map.of("type", "listConversations", "worldId", "w", "cursor", "c"));
        assertEquals(KanataP7NativeChatCommand.Kind.LIST_CONVERSATIONS, next.kind());
        assertEquals("w", next.worldId());
        assertEquals("c", next.cursor());
        assertInvalid(Map.of("type", "listWorlds", "worldId", "w"));
        assertInvalid(Map.of("type", "listConversations", "cursor", "c"));
        assertInvalid(Map.of("type", "listWorlds", "cursor", ""));
        assertInvalid(Map.of("type", "listConversations", "worldId", "w", "limit", 1000));
    }

    @Test public void presetCommandsHaveNoRendererFieldsOrGenericWriterAuthority() {
        var inspect=KanataP7NativeChatCommand.parse(Map.of("type","inspectDefaultPreset"));
        var seed=KanataP7NativeChatCommand.parse(Map.of("type","initializeDefaultPreset"));
        assertEquals(KanataP7NativeChatCommand.Kind.INSPECT_DEFAULT_PRESET,inspect.kind());
        assertEquals(KanataP7NativeChatCommand.Kind.INITIALIZE_DEFAULT_PRESET,seed.kind());
        assertFalse(KanataP7NativeChatCommand.isWriting(seed));
        assertFalse(KanataP7NativeChatCommand.isDirectoryMutation(seed));
        assertInvalid(Map.of("type","initializeDefaultPreset","owner","foreign"));
        assertInvalid(Map.of("type","inspectDefaultPreset","sql","x"));
    }

    @Test public void syntheticReplyAcceptsOnlyExactSourceAndTicketWithoutAssistantBytes() {
        var prepare = KanataP7NativeChatCommand.parse(Map.of("type","prepareSyntheticReply","worldId","w",
                "conversationId","c","sourceId","source"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_SYNTHETIC_REPLY,prepare.kind());
        assertEquals("source",prepare.text());
        String ticket = "12345678-1234-1234-1234-123456789abc";
        var commit = KanataP7NativeChatCommand.parse(Map.of("type","commitSyntheticReply","worldId","w",
                "conversationId","c","ticket",ticket));
        assertEquals(KanataP7NativeChatCommand.Kind.COMMIT_SYNTHETIC_REPLY,commit.kind());
        assertEquals(ticket,commit.text());
        assertInvalid(Map.of("type","commitSyntheticReply","worldId","w","conversationId","c","ticket","forged"));
        assertInvalid(Map.of("type","commitSyntheticReply","worldId","w","conversationId","c","ticket",ticket,"text","fake"));
        assertInvalid(Map.of("type","prepareSyntheticReply","worldId","w","conversationId","c","sourceId","source","password","fake"));
    }

    @Test public void deferredCommandsAcceptScopeAndDelayButNeverCallerTaskLeaseOrAttempt(){
        var request=KanataP7NativeChatCommand.parse(Map.of("type","sendDeferredMessage","worldId","w","conversationId","c","text","wait","delayMs",1000L));
        assertEquals(KanataP7NativeChatCommand.Kind.SEND_DEFERRED_MESSAGE,request.kind());assertEquals(1000L,request.expectedRevision());
        assertTrue(KanataP7NativeChatCommand.isDeferredCommand(request));assertFalse(KanataP7NativeChatCommand.isWriting(request));
        for(Object delay:java.util.List.of(999,30001,1000.5,"1000",Double.NaN))
            assertInvalid(Map.of("type","sendDeferredMessage","worldId","w","conversationId","c","text","wait","delayMs",delay));
        assertInvalid(Map.of("type","sendDeferredMessage","worldId","w","conversationId","c","text","wait","delayMs",1000,"taskId","forged"));
        assertInvalid(Map.of("type","prepareDeferredFullReply","worldId","w","conversationId","c","sourceId","s","lease",1234));
        assertInvalid(Map.of("type","cancelDeferredReply","worldId","w","conversationId","c","sourceId","s","attempt",2));
        assertInvalid(Map.of("type","finishDeferredFailure","worldId","w","conversationId","c","ticket","forged"));
        var inspect=KanataP7NativeChatCommand.parse(Map.of("type","inspectDeferredReply","worldId","w","conversationId","c"));
        assertEquals(KanataP7NativeChatCommand.Kind.INSPECT_DEFERRED_REPLY,inspect.kind());
        var prepare=KanataP7NativeChatCommand.parse(Map.of("type","prepareDeferredFullReply","worldId","w","conversationId","c","sourceId","s"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_DEFERRED_FULL_REPLY,prepare.kind());
        var immediate=KanataP7NativeChatCommand.parse(Map.of("type","prepareImmediateDeferredReply","worldId","w","conversationId","c","sourceId","s"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_IMMEDIATE_DEFERRED_REPLY,immediate.kind());
        assertInvalid(Map.of("type","prepareImmediateDeferredReply","worldId","w","conversationId","c","sourceId","s","attempt",0));
        var cancel=KanataP7NativeChatCommand.parse(Map.of("type","cancelDeferredReply","worldId","w","conversationId","c","sourceId","s"));
        assertEquals(KanataP7NativeChatCommand.Kind.CANCEL_DEFERRED_REPLY,cancel.kind());
        var fail=KanataP7NativeChatCommand.parse(Map.of("type","finishDeferredFailure","worldId","w","conversationId","c","ticket","12345678-1234-1234-1234-123456789abc"));
        assertEquals(KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_FAILURE,fail.kind());
    }

    @Test public void groupDeferredCommandsDoNotAcceptCallerClaimOrPrefix(){
        var due=KanataP7NativeChatCommand.parse(Map.of("type","prepareDeferredGroupReply","worldId","w","conversationId","c","sourceId","s"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_DEFERRED_GROUP_REPLY,due.kind());
        var immediate=KanataP7NativeChatCommand.parse(Map.of("type","prepareImmediateDeferredGroupReply","worldId","w","conversationId","c","sourceId","s"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_IMMEDIATE_DEFERRED_GROUP_REPLY,immediate.kind());
        var fail=KanataP7NativeChatCommand.parse(Map.of("type","finishDeferredGroupFailure","worldId","w","conversationId","c","ticket","12345678-1234-1234-1234-123456789abc"));
        assertEquals(KanataP7NativeChatCommand.Kind.FINISH_DEFERRED_GROUP_FAILURE,fail.kind());
        assertInvalid(Map.of("type","prepareDeferredGroupReply","worldId","w","conversationId","c","sourceId","s","prefix","forged"));
        assertInvalid(Map.of("type","prepareImmediateDeferredGroupReply","worldId","w","conversationId","c","sourceId","s","attempt",1));
        assertInvalid(Map.of("type","finishDeferredGroupFailure","worldId","w","conversationId","c","ticket","forged"));
    }

    @Test public void timingPolicyAndConfiguredSendNeverTrustRendererActivityOrClock(){
        var inspect=KanataP7NativeChatCommand.parse(Map.of("type","inspectReplyTiming","worldId","w","conversationId","c"));
        assertEquals(KanataP7NativeChatCommand.Kind.INSPECT_REPLY_TIMING,inspect.kind());
        var set=KanataP7NativeChatCommand.parse(Map.of("type","setReplyTiming","worldId","w","conversationId","c","expectedRevision",2L,"enabled",true,"waitMs",30000));
        assertEquals(KanataP7NativeChatCommand.Kind.SET_REPLY_TIMING,set.kind());assertEquals(2L,set.expectedRevision());assertEquals("1",set.text());assertEquals("30000",set.payload());
        assertFalse(KanataP7NativeChatCommand.isWriting(set));
        for(Object wait:java.util.List.of(999,30001,1000.5,"1000"))assertInvalid(Map.of("type","setReplyTiming","worldId","w","conversationId","c","expectedRevision",2,"enabled",true,"waitMs",wait));
        var send=KanataP7NativeChatCommand.parse(Map.of("type","sendConfiguredMessage","worldId","w","conversationId","c","text","wait"));
        assertEquals(KanataP7NativeChatCommand.Kind.SEND_CONFIGURED_MESSAGE,send.kind());assertTrue(KanataP7NativeChatCommand.isReplyTiming(send));
        assertInvalid(Map.of("type","sendConfiguredMessage","worldId","w","conversationId","c","text","wait","busy",true));
        assertInvalid(Map.of("type","sendConfiguredMessage","worldId","w","conversationId","c","text","wait","clock",1));
    }

    @Test public void fullReplyAllowsOnlyScopedTicketAndBoundedProviderPayload(){
        String ticket="12345678-1234-1234-1234-123456789abc";
        var prepare=KanataP7NativeChatCommand.parse(Map.of("type","prepareFullReply","worldId","w","conversationId","c","sourceId","src"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_FULL_REPLY,prepare.kind());
        var attempt=KanataP7NativeChatCommand.parse(Map.of("type","recordFullReplyAttempt","worldId","w","conversationId","c","ticket",ticket,"attemptJson","{}"));
        assertEquals(KanataP7NativeChatCommand.Kind.RECORD_FULL_REPLY_ATTEMPT,attempt.kind());
        assertEquals("{}",attempt.payload());
        var commit=KanataP7NativeChatCommand.parse(Map.of("type","commitFullReply","worldId","w","conversationId","c","ticket",ticket,"responseContent","offline"));
        assertEquals(KanataP7NativeChatCommand.Kind.COMMIT_FULL_REPLY,commit.kind());
        assertEquals("offline",commit.payload());
        assertInvalid(Map.of("type","commitFullReply","worldId","w","conversationId","c","ticket",ticket,"responseContent","x".repeat(4001)));
        assertInvalid(Map.of("type","commitFullReply","worldId","w","conversationId","c","ticket",ticket,"responseContent","x","fingerprint","forged"));
        assertInvalid(Map.of("type","recordFullReplyAttempt","worldId","w","conversationId","c","ticket","invalid","attemptJson","{}"));
        assertEquals("P7NativeChatRequest[COMMIT_FULL_REPLY]",commit.toString());
    }

    @Test public void lifeBindingProjectionIsReadOnlyAndHasNoCallerScope(){
        for(String module:java.util.List.of("home","mood","weight","savings","schedule","todo","reports")){
            var request=KanataP7NativeChatCommand.parse(Map.of("type","inspectLifeBinding","moduleId",module));
            assertEquals(KanataP7NativeChatCommand.Kind.INSPECT_LIFE_BINDING,request.kind());
            assertEquals(module,request.text());assertNull(request.worldId());assertNull(request.conversationId());
            assertFalse(KanataP7NativeChatCommand.isWriting(request));
        }
        assertInvalid(Map.of("type","inspectLifeBinding","moduleId","global"));
        assertInvalid(Map.of("type","inspectLifeBinding","moduleId","mood","worldId","w"));
        assertInvalid(Map.of("type","inspectLifeBinding","moduleId","mood","password","secret"));
        assertInvalid(Map.of("type","inspectLifeBinding","moduleId",42));
    }

    @Test public void usageAggregateOnlyAdmitsFixedReadOnlyCommand(){
        var command=KanataP7NativeChatCommand.parse(Map.of("type","inspectUsageTotals"));
        assertEquals(KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS,command.kind());
        assertNull(command.worldId());assertNull(command.conversationId());assertNull(command.text());
        assertFalse(KanataP7NativeChatCommand.isWriting(command));
        assertInvalid(Map.of("type","inspectUsageTotals","worldId","forged"));
        assertInvalid(Map.of("type","inspectUsageTotals","limit",1));
        assertInvalid(Map.of("type","inspectUsageTotals","ownerId","forged"));
    }

    @Test public void roleReminderUsesOnlyOneAllowedModuleAndOpaqueTicket(){
        var prepare=KanataP7NativeChatCommand.parse(Map.of("type","prepareLifeReminder","moduleId","weight"));
        assertEquals(KanataP7NativeChatCommand.Kind.PREPARE_LIFE_REMINDER,prepare.kind());
        assertNull(prepare.worldId());assertEquals("weight",prepare.text());
        String ticket="12345678-1234-4234-8234-123456789abc";
        var record=KanataP7NativeChatCommand.parse(Map.of("type","recordLifeReminderAttempt","moduleId","weight","ticket",ticket,"attemptJson","{}"));
        assertTrue(KanataP7NativeChatCommand.isLifeReminder(record));assertEquals(ticket,record.cursor());assertEquals("{}",record.payload());
        var finish=KanataP7NativeChatCommand.parse(Map.of("type","finishLifeReminder","moduleId","weight","ticket",ticket,"selection","2"));
        assertEquals(KanataP7NativeChatCommand.Kind.FINISH_LIFE_REMINDER,finish.kind());
        assertFalse(KanataP7NativeChatCommand.isWriting(finish)); // guarded writer is a typed native operation only
        assertInvalid(Map.of("type","prepareLifeReminder","moduleId","todo"));
        assertInvalid(Map.of("type","prepareLifeReminder","moduleId","weight","worldId","forged"));
        assertInvalid(Map.of("type","recordLifeReminderAttempt","moduleId","weight","ticket","bad","attemptJson","{}"));
        assertInvalid(Map.of("type","recordLifeReminderAttempt","moduleId","weight","ticket",ticket,"attemptJson","{}","purpose","life"));
        assertInvalid(Map.of("type","finishLifeReminder","moduleId","weight","ticket",ticket,"selection","private body"));
    }

    private static void assertInvalid(Map<?, ?> input) {
        assertEquals("P7_NATIVE_CHAT_COMMAND_INVALID", assertThrows(IllegalArgumentException.class,
                () -> KanataP7NativeChatCommand.parse(input)).getMessage());
    }

    @Test public void actualOrganizerCommandCannotSupplyProviderOwnerTimeOrResultOrGainGenericWriter(){
        var contact=KanataP7NativeChatCommand.parse(Map.of("type","runActualOrganizer","kind","contact","worldId","world"));
        assertEquals(KanataP7NativeChatCommand.Kind.RUN_ACTUAL_ORGANIZER,contact.kind());
        assertEquals("world",contact.worldId());assertEquals("contact",contact.text());assertNull(contact.conversationId());assertNull(contact.payload());
        assertFalse(KanataP7NativeChatCommand.isWriting(contact));
        var memory=KanataP7NativeChatCommand.parse(Map.of("type","runActualOrganizer","kind","memory","worldId","world","conversationId","conversation","instanceId","actor"));
        assertEquals("conversation",memory.conversationId());assertEquals("actor",memory.payload());assertFalse(KanataP7NativeChatCommand.isWriting(memory));
        for(String key:new String[]{"now","ownerId","provider","prompt","response","attempt","instanceId"}){
            var forged=new java.util.HashMap<String,Object>(Map.of("type","runActualOrganizer","kind","contact","worldId","world"));forged.put(key,"forged");
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(forged));
        }
        for(var forged:java.util.List.of(Map.of("type","runActualOrganizer","kind","memory","worldId","world"),
                Map.of("type","runActualOrganizer","kind","summary","worldId","world","conversationId","conversation","instanceId","illegal actor"),
                Map.of("type","runActualOrganizer","kind","unknown","worldId","world"))){
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(forged));
        }
    }

    @Test public void socialForegroundCommandCannotSupplyWorldRevisionWatermarkBudgetActorOrProvider(){
        var scope=Map.of("type","runActualSocialWorld","worldId","world");
        var req=KanataP7NativeChatCommand.parse(scope);
        assertEquals(KanataP7NativeChatCommand.Kind.RUN_ACTUAL_SOCIAL_WORLD,req.kind());assertEquals("world",req.worldId());assertFalse(KanataP7NativeChatCommand.isWriting(req));
        for(String key:new String[]{"worldRevision","watermark","now","dailyDialogueLimit","actorId","ownerId","provider","prompt","response"}){
            var forged=new java.util.HashMap<String,Object>(scope);forged.put(key,"forged");
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(forged));
        }
    }

    @Test public void signedNativeProviderUiCommandsCarryOnlyOpaqueBindingAndExactAttempt(){
        String ticket="00000000-0000-4000-8000-000000000001",attempt="attempt-00000000-0000-4000-8000-000000000002";
        var runtime=Map.of("type","readNativeReplyProviderRuntime","worldId","w","conversationId","c","ticket",ticket);
        var read=KanataP7NativeChatCommand.parse(runtime);
        assertTrue(KanataP7NativeChatCommand.isProviderUiFixture(read));assertEquals(ticket,read.text());
        var dispatch=Map.of("type","dispatchNativeReplyProviderFixture","worldId","w","conversationId","c","ticket",ticket,"attemptId",attempt,"bindingJson","{}");
        var parsed=KanataP7NativeChatCommand.parse(dispatch);
        assertEquals(KanataP7NativeChatCommand.Kind.DISPATCH_NATIVE_REPLY_PROVIDER_FIXTURE,parsed.kind());
        assertEquals(attempt,parsed.cursor());assertEquals("{}",parsed.payload());
        for(String key:new String[]{"url","body","apiKey","headers","sessionId","model"}){
            var forged=new java.util.HashMap<String,Object>(dispatch);forged.put(key,"synthetic");assertInvalid(forged);
        }
        var oversized=new java.util.HashMap<String,Object>(dispatch);oversized.put("bindingJson","x".repeat(1025));assertInvalid(oversized);
        var invalid=new java.util.HashMap<String,Object>(dispatch);invalid.put("attemptId","not-a-receipt");assertInvalid(invalid);
    }
}
