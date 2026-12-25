package com.yubin.formyself;

import org.junit.Test;
import java.util.HashMap;
import java.util.Map;
import static org.junit.Assert.*;

/** Unit-level guard and plan behavior. Actual SQLCipher commit/cold readback
 * remain separate Android instrumentation cases. */
public final class KanataP7NativePrivateReplyTest {
    private static Map<String,Object> row(Object... items) {
        Map<String,Object> result = new HashMap<>();
        for (int i = 0; i < items.length; i += 2) result.put((String) items[i], items[i+1]);
        return result;
    }

    private static final class Store implements KanataP7NativeTurnWrite.Transaction {
        long conversationRevision=1, speakerRevision=1;
        String source="source", name="character";
        boolean life, archived, extra, wrote;
        String deferredState;
        long deferredDue,deferredLease,deferredAttempt;
        Map<String,Object> reply;
        @Override public Map<String,Object> one(KanataP7NativeTurnWrite.Statement statement, Object... args) {
            return switch(statement) {
                case CONVERSATION -> row("id","c","world_id","w","type","private","revision",conversationRevision);
                case WORLD -> row("id","w","identity_id","u","archived",0L);
                case WORLD_IDENTITY -> row("id","u","world_id","w","display_name","user");
                case LATEST, NEWEST -> row("id",source,"revision",1L,"created_at",100L,
                        "status","complete","deleted",null,"sender_id","u");
                case REPLY_SOURCE -> reply != null && reply.get("id").equals(args[2]) ? reply :
                        row("id",source,"world_id","w","conversation_id","c","role","user","sender_type","user",
                                "sender_id","u","sender_name_snapshot","user","content","input","created_at",100L,
                                "revision",1L,"status","complete","turn_id","turn","deleted",null,
                                "reply_to_message_id",null,"reply_to_revision",null,"content_chunked",0L,"name_chunked",0L);
                case LIFE_SOURCE -> life ? row("grant_id","grant") : null;
                case MESSAGE_DETAIL -> row("part",extra ? "{\"extra\":true}" : "{}");
                case PENDING, IDENTITY -> null;
                case PRIOR -> deferredState==null?null:row("id","task","state",deferredState);
                case DEFERRED_HEADER -> deferredState==null?null:row("id","task","world_id","w","conversation_id","c","kind","reply",
                        "idempotency_key","deferred-reply-v1:source:1","source_revision",1L,"not_before",deferredDue,
                        "has_reply",1L,"source_count",1L,"state",deferredState,"lease_until",deferredLease,"attempt",deferredAttempt);
                case DEFERRED_LINK -> row("id","source","revision",1L);
                case COMPLETED -> reply == null ? null : row("id",reply.get("id"),"revision",1L,"sender_id","s");
                case SPEAKER -> row("id","s","name",name);
                case SPEAKER_HISTORY -> archived ? null : row("id",source,"revision",1L);
                case SPEAKER_REVISION -> row("revision",speakerRevision);
                default -> throw new AssertionError(statement);
            };
        }
        @Override public int execute(KanataP7NativeTurnWrite.Statement statement,Object... args) {
            if(statement==KanataP7NativeTurnWrite.Statement.DEFERRED_FINISH){
                assertTrue(wrote);assertEquals("running",deferredState);assertEquals("succeeded",args[0]);
                deferredState="succeeded";deferredLease=0;return 1;
            }
            assertEquals(KanataP7NativeTurnWrite.Statement.INSERT,statement);
            assertFalse(wrote);
            wrote=true;
            reply=row("id",args[0],"world_id",args[1],"conversation_id",args[2],"role",args[3],
                    "sender_type",args[4],"sender_id",args[5],"sender_name_snapshot",args[6],"content",args[7],
                    "created_at",args[8],"revision",1L,"status",args[10],"turn_id",args[11],
                    "deleted",null,"reply_to_message_id",args[14],"reply_to_revision",args[15],
                    "content_chunked",0L,"name_chunked",0L);
            return 1;
        }
    }

    @Test public void commitUsesPreparedScopeAndExactSyntheticSource() throws Exception {
        var store = new Store();
        var plan = KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source");
        assertFalse(store.wrote);
        assertEquals("input",plan.sourceText());
        var receipt=KanataP7NativePrivateReply.commit(store,()->{},plan);
        assertTrue(store.wrote);
        assertEquals("source",receipt.sourceId());
        assertEquals("s",receipt.speakerId());
        assertEquals(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE,store.reply.get("content"));
        assertEquals(receipt,KanataP7NativePrivateReply.verifyCold(store,()->{},"w","c","source"));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativePrivateReply.commit(store,()->{},plan));
    }

    @Test public void staleSourceSpeakerAndConversationRefuseBeforeWrites() throws Exception {
        for(int i=0;i<4;i++){
            var store=new Store();
            var plan=KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source");
            switch(i){
                case 0 -> store.source="changed";
                case 1 -> store.speakerRevision++;
                case 2 -> store.conversationRevision++;
                case 3 -> store.name="renamed";
            }
            assertThrows(IllegalArgumentException.class,()->KanataP7NativePrivateReply.commit(store,()->{},plan));
            assertFalse(store.wrote);
        }
    }

    @Test public void normalReplyCannotBypassDeferredTaskEvenAfterClaimOrCancellation() {
        for(String state:new String[]{"pending","running","cancelled","failed","succeeded"}){
            var store=new Store();store.deferredState=state;
            assertThrows(IllegalArgumentException.class,()->KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source"));
            assertFalse(store.wrote);
        }
    }

    @Test public void exactOwnedDeferredClaimCompletesReplyAndTaskInSameTransactionDecision()throws Exception{
        var store=new Store();long now=System.currentTimeMillis();
        store.deferredState="running";store.deferredDue=now-100;store.deferredLease=now+60000;store.deferredAttempt=1;
        var pending=new KanataP7NativeDeferredReply.Pending("w","c","task","source",1,store.deferredDue,now+120000);
        var claim=new KanataP7NativeDeferredReply.Claim(pending,store.deferredLease,1);
        var plan=KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source",claim);assertEquals(claim,plan.deferredClaim());
        assertThrows(IllegalArgumentException.class,()->KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source"));
        store.deferredAttempt=2;
        assertThrows(IllegalStateException.class,()->KanataP7NativePrivateReply.commit(store,()->{},plan));assertFalse(store.wrote);
        store.deferredAttempt=1;
        var receipt=KanataP7NativePrivateReply.commit(store,()->{},plan);assertTrue(store.wrote);
        assertEquals("succeeded",store.deferredState);assertEquals(0L,store.deferredLease);
        assertEquals(receipt.messageId(),store.reply.get("id"));
    }

    @Test public void noArchiveOrUnverifiedProvenanceIsAccepted() {
        for(int i=0;i<3;i++){
            var store=new Store();
            if(i==0)store.life=true;
            if(i==1)store.archived=true;
            if(i==2)store.extra=true;
            assertThrows(IllegalArgumentException.class,()->KanataP7NativePrivateReply.prepare(store,()->{},"w","c","source"));
            assertFalse(store.wrote);
        }
    }
}
