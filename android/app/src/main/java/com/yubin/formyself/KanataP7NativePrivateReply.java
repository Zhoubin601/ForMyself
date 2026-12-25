package com.yubin.formyself;

import java.util.Map;
import java.util.Objects;

/** Source-only, one-speaker synthetic reply rehearsal. No model/network,
 * history, memory, group chat or production authority is provided here.
 * A native session must own and consume the prepared plan before committing. */
final class KanataP7NativePrivateReply {
    static final String SYNTHETIC_RESPONSE = "原生回复专项：合成响应";
    private static final long MAX_SAFE = 9_007_199_254_740_991L;
    record Plan(String world, String conversation, long conversationRevision, String source,
                long sourceRevision, long sourceCreatedAt, String sourceText, String turnId,
                String speaker, String speakerName, long speakerRevision, KanataP7NativeDeferredReply.Claim deferredClaim) {
        @Override public String toString() { return "NativePrivateReplyPlan[redacted]"; }
    }
    record Receipt(String sourceId, String messageId, String speakerId) {
        @Override public String toString() { return "NativePrivateReplyReceipt[redacted]"; }
    }

    private KanataP7NativePrivateReply() {}
    private static void need(boolean accepted) {
        if (!accepted) throw new IllegalArgumentException("P7_PRIVATE_REPLY_REFUSED");
    }
    private static boolean matches(Map<String,Object> row, String key, Object value) {
        return row != null && Objects.equals(row.get(key), value);
    }
    private static long integer(Map<String,Object> row, String key, long min) {
        need(row != null);
        Object value = row.get(key);
        need(value instanceof Integer || value instanceof Long);
        long n = ((Number)value).longValue();
        need(n >= min && n <= MAX_SAFE);
        return n;
    }
    private static String text(Map<String,Object> row, String key, int max) {
        need(row != null);
        return KanataP7NativeChatCommand.requireText(row.get(key), max);
    }
    private static boolean live(Map<String,Object> row) {
        return matches(row,"status","complete") &&
                (row.get("deleted") == null || integer(row,"deleted",0) == 0);
    }

    static Plan prepare(KanataP7NativeTurnWrite.Transaction tx, KanataP7NativeTurnWrite.Guard guard,
                        String world, String conversation, String source) throws Exception {
        return prepare(tx,guard,world,conversation,source,null);
    }

    static Plan prepare(KanataP7NativeTurnWrite.Transaction tx, KanataP7NativeTurnWrite.Guard guard,
                        String world,String conversation,String source,KanataP7NativeDeferredReply.Claim claim)throws Exception{
        need(tx != null && guard != null);
        KanataP7NativeChatCommand.requireText(source,128);
        var context = KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
        var conv = tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation);
        need(matches(conv,"type","private"));
        var latest = tx.one(KanataP7NativeTurnWrite.Statement.NEWEST,world,conversation);
        var user = tx.one(KanataP7NativeTurnWrite.Statement.LATEST,world,conversation,"user");
        need(live(latest) && live(user) && matches(latest,"id",source) && matches(user,"id",source)
                && matches(user,"sender_id",context.senderId()));
        long rev = integer(user,"revision",1);
        long at = integer(user,"created_at",0);
        need(at < MAX_SAFE && integer(latest,"revision",1) == rev && integer(latest,"created_at",0) == at);
        var message = tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,source);
        need(live(message) && matches(message,"id",source) && matches(message,"world_id",world)
                && matches(message,"conversation_id",conversation) && matches(message,"role","user")
                && matches(message,"sender_type","user") && matches(message,"sender_id",context.senderId())
                && integer(message,"revision",1) == rev && integer(message,"created_at",0) == at
                && integer(message,"content_chunked",0) == 0 && message.get("reply_to_message_id") == null
                && message.get("reply_to_revision") == null);
        // This intentionally covers only a fresh source with no extra provenance.
        // Full-context completion must use the existing M5 knowledge/life proof.
        need(tx.one(KanataP7NativeTurnWrite.Statement.LIFE_SOURCE,world,source,"",0L,"",2) == null);
        need(matches(tx.one(KanataP7NativeTurnWrite.Statement.MESSAGE_DETAIL,"extensions",1,world,conversation,source,rev),
                "part","{}"));
        need(tx.one(KanataP7NativeTurnWrite.Statement.PENDING,world,conversation) == null);
        if(claim==null){
            // A deferred source of this exact revision requires its own
            // authenticated claim, even when no longer in pending state.
            need(tx.one(KanataP7NativeTurnWrite.Statement.PRIOR,world,conversation,
                    KanataP7NativeDeferredReply.sourceKey(source,rev))==null);
        }else KanataP7NativeDeferredReply.requireRunning(tx,guard,claim,world,conversation,source,rev,System.currentTimeMillis());
        need(tx.one(KanataP7NativeTurnWrite.Statement.COMPLETED,world,conversation,source,2) == null);
        var member = tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER,world,conversation,-1,2);
        String speaker = text(member,"id",128);
        String name = text(member,"name",256);
        need(name.indexOf('\0') < 0);
        var visible = tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER_HISTORY,world,conversation,speaker,1);
        need(matches(visible,"id",source) && integer(visible,"revision",1)==rev);
        var speakerRevision = tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER_REVISION,world,speaker);
        guard.check();
        return new Plan(world,conversation,context.conversationRevision(),source,rev,at,
                text(message,"content",4096),text(message,"turn_id",128),speaker,name,
                integer(speakerRevision,"revision",1),claim);
    }

    /** The response is fixed synthetic text; no renderer response can enter this method. */
    static Receipt commit(KanataP7NativeTurnWrite.Transaction tx, KanataP7NativeTurnWrite.Guard guard,
                          Plan expected) throws Exception {
        need(expected != null);
        Plan now = prepare(tx,guard,expected.world(),expected.conversation(),expected.source(),expected.deferredClaim());
        need(expected.equals(now));
        String id = java.util.UUID.randomUUID().toString(), batch = java.util.UUID.randomUUID().toString();
        long at = Math.max(System.currentTimeMillis(),now.sourceCreatedAt()+1);
        need(at >= 0 && at <= MAX_SAFE && tx.one(KanataP7NativeTurnWrite.Statement.IDENTITY,id) == null);
        guard.check();
        need(tx.execute(KanataP7NativeTurnWrite.Statement.INSERT,id,now.world(),now.conversation(),
                "assistant","character",now.speaker(),now.speakerName(),SYNTHETIC_RESPONSE,at,1,"complete",
                now.turnId(),batch,null,now.source(),now.sourceRevision(),"{}") == 1);
        Receipt receipt = verifyCold(tx,guard,now.world(),now.conversation(),now.source());
        need(receipt.messageId().equals(id) && receipt.speakerId().equals(now.speaker()));
        if(now.deferredClaim()!=null) KanataP7NativeDeferredReply.finish(tx,guard,now.deferredClaim(),true,receipt.messageId());
        guard.check();
        return receipt;
    }

    static Receipt verifyCold(KanataP7NativeTurnWrite.Transaction tx, KanataP7NativeTurnWrite.Guard guard,
                              String world, String conversation, String source) throws Exception {
        guard.check();
        KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
        need(matches(tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation),"type","private"));
        var sourceRow = tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,source);
        need(live(sourceRow) && matches(sourceRow,"id",source) && matches(sourceRow,"role","user"));
        var member = tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER,world,conversation,-1,2);
        String speaker = text(member,"id",128);
        var reply = tx.one(KanataP7NativeTurnWrite.Statement.COMPLETED,world,conversation,source,2);
        String id = text(reply,"id",128);
        need(matches(reply,"sender_id",speaker) && integer(reply,"revision",1)==1);
        var row = tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,id);
        need(live(row) && matches(row,"world_id",world) && matches(row,"conversation_id",conversation)
                && matches(row,"role","assistant") && matches(row,"sender_type","character")
                && matches(row,"sender_id",speaker) && matches(row,"sender_name_snapshot",text(member,"name",256))
                && integer(row,"name_chunked",0)==0 && integer(row,"content_chunked",0)==0
                && matches(row,"content",SYNTHETIC_RESPONSE) && matches(row,"reply_to_message_id",source)
                && integer(row,"reply_to_revision",1)==integer(sourceRow,"revision",1)
                && matches(row,"turn_id",sourceRow.get("turn_id"))
                && integer(row,"created_at",0)>integer(sourceRow,"created_at",0));
        need(tx.one(KanataP7NativeTurnWrite.Statement.LIFE_SOURCE,world,id,"",0L,"",2)==null);
        guard.check();
        return new Receipt(source,id,speaker);
    }
}
