package com.yubin.formyself;

import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Fixed, typed native source-turn transaction. No caller-supplied SQL, credentials,
 * or database path. The owning worker must supply one transaction and recheck the
 * exact native Auth/installation/connection/write lease before COMMIT.
 * Not a bridge registration or a source of authorization.
 */
final class KanataP7NativeTurnWrite {
    private static final long MAX_SAFE = 9_007_199_254_740_991L;
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}");
    record Deferred(String id, long notBefore, long expiresAt, boolean activityDelay) {
        @Override public String toString() { return "Deferred[redacted]"; }
    }
    record Turn(String world, String conversation, long conversationRevision,
                String sender, String senderName, String source, long sourceRevision,
                boolean retry, String text, String turnId, long createdAt,
                String replyTo, Long replyRevision, Deferred deferred) {
        @Override public String toString() { return "NativeTurn[redacted]"; }
    }
    record TurnContext(String senderId, String senderName, long conversationRevision) {
        @Override public String toString() { return "NativeTurnContext[redacted]"; }
    }
    record Receipt(String sourceId, long sourceRevision, String pendingId) {
        @Override public String toString() { return "NativeTurnReceipt[redacted]"; }
    }
    // SHA-256 IDs of the existing canonical business catalog. These names are
    // internal typed operations, not SQL or IDs received from the renderer.
    enum Statement {
        CONVERSATION("223fe1bad3bdcf9283798084bbcdd6a096a330d28754de5f4bc7dab8f6214de5", false, 2),
        STATE("7bf8b7873c5007cf713d0c6e69fd748e26b8366c34fc86ea084b40b873eed9bb", false, 3),
        LATEST("9b029370eda3ba60af41b057cea67d478a96bd772a231c2fea4eac7221898c59", false, 3),
        NEWEST("293ab54ca23dba85d31ed7202996cb829f766a0832b7e38bd9acc7310f6c31ce", false, 2),
        REPLY_SOURCE("2a6e11244b27a5e9db9acc67829cc9c209aef6e196a480dd82d9aadbce28d6d8", false, 3),
        SPEAKER("00bba0f1decabbdc2ac647973969dd80911deb9c879f86c46a59ddb1ec83ebb8", false, 4),
        SPEAKER_HISTORY("c1a1ab64155406873557f6577be92f8a385ac8686faf335063031db3d3172123", false, 4),
        SPEAKER_REVISION("a685ebdedeba7bc3ecc6746e4f9822438f593afade2054905fd67e3f042b1cee", false, 2),
        COMPLETED("e9413a59326d9c8260cff978ddea59f7bf1749651008916784c2863d202a08c5", false, 4),
        LIFE_SOURCE("4f2782fc4162846b6c410a20cb9b9850613cdcac59249508f5454071b0487a5e", false, 6),
        MESSAGE_DETAIL("4f8095d0fc515c32cd0e3d1e5ea9b10799fb8240b18395dd3b3e3a6b9b0e3b17", false, 6),
        IDENTITY("5972fcc2075c0ad6f1b3cb7f047ce96d44b44a9ced84eb1047866e06552758a1", false, 1),
        WORLD("2b3cf95d50a879517a25e9f8f20aefaf42c5ee3463925388b344f7ff5497aa47", false, 1),
        WORLD_IDENTITY("6afeee80b93675f32a4c0bda1fdee226f59c1e92351f5afce579e652a5ee8171", false, 2),
        INSERT("e64c7b72ab3710f480218c9426b3cd19d0e304710cc0bf9bfc117fe3abc86f8b", true, 17),
        PENDING("24f56019dd9deaca35d82f123a39beccff3715eb7e206ff9bfb53e3310d03b68", false, 2),
        PRIOR("85ddecb5423fcd9856acf82f738a53dff8e411c84d7075a53be25bb3048f329a", false, 3),
        CANCEL("8bc4d0c6f64820f8cdb0f17c8a51ac82c63a719b279322037f77698d3c3cddf1", true, 2),
        SUPERSEDED("4184c5b0c8e31d59e0b541299a82e5f54ff938baf993dba2f30be9cb91a80937", true, 3),
        CREATE("2d650052fc9b34a45a1b2e1f23a1376c8dff73b4f36c78b6dae5f886bea577e5", true, 10),
        SOURCE("0058b11ce43ad424c6a3c390cdc9bd5f0e24f33c04477f0b29cc1850e3ce13ec", true, 4),
        RESCHEDULE("41b362c273245f0a7d1fef70f9bff7b94826b95e8dd309b0fb9b5d5f36dc994f", true, 6),
        DEFERRED_ABANDON("9536c3b0e7accbf7fd56b3a29bafdd6510c4936f639fb0600e03860cae1ef9ca", true, 3),
        DEFERRED_EXPIRE_LEASE("0cd91c14e08c6f2aa147c4767b1c41b01d35f8cd8cd8de69c1320822cc128436", true, 3),
        DEFERRED_CLAIM("51750045ebc3432e6c269cfe86fb349fe68e118d5200c892658205bfacc7cd22", true, 4),
        DEFERRED_FINISH("cbb3398eb289b722eae1e1aeaace1aff1c17479669198913c52ffa02b8bc364b", true, 5),
        DEFERRED_HEADER("4558b1559f559c5c365b3f6a93cbcc1461fee1034c6aa9227d00b97db2e1f308", false, 2),
        DEFERRED_LINK("98d07428524f13289a6abc7d14c959f4e95fc680777da2be9a9633121c7c2b10", false, 4);
        final String catalogId;
        final boolean write;
        final int arity;
        Statement(String catalogId, boolean write, int arity) {
            this.catalogId = catalogId; this.write = write; this.arity = arity;
        }
    }
    interface Transaction {
        // Returns null or exactly one row; refuses more than one row.
        Map<String, Object> one(Statement statement, Object... args) throws Exception;
        int execute(Statement statement, Object... args) throws Exception;
    }
    @FunctionalInterface interface Guard { void check() throws Exception; }

    private KanataP7NativeTurnWrite() {}
    private static void require(boolean b) {
        if (!b) throw new IllegalArgumentException("P7_NATIVE_TURN_REFUSED");
    }
    private static boolean id(String s) { return s != null && ID.matcher(s).matches(); }
    private static boolean number(long n, long min) { return min <= n && n <= MAX_SAFE; }
    private static boolean blankOrTooLong(String s, int max) {
        try { KanataP7NativeChatCommand.requireText(s, max); return false; }
        catch (IllegalArgumentException refused) { return true; }
    }
    private static long integer(Map<String,Object> row, String key) {
        var value = row.get(key);
        require(value instanceof Integer || value instanceof Long);
        return ((Number)value).longValue();
    }
    private static boolean equal(Map<String,Object> row, String key, Object value) {
        return row != null && Objects.equals(row.get(key), value);
    }
    private static boolean live(Map<String,Object> row) {
        return row != null && equal(row, "status", "complete")
                && (row.get("deleted") == null || integer(row, "deleted") == 0);
    }
    private static boolean current(Map<String,Object> row, Turn t) {
        return live(row) && equal(row,"id",t.source()) && equal(row,"sender_id",t.sender())
                && integer(row,"revision")==t.sourceRevision();
    }

    static void validate(Turn t) {
        require(t != null && id(t.world()) && id(t.conversation()) && id(t.sender())
                && id(t.source()) && number(t.conversationRevision(),1)
                && number(t.sourceRevision(),1) && !blankOrTooLong(t.senderName(),262144));
        if (t.retry()) {
            // Retry references the already committed source; it cannot replace its bytes.
            require(t.text()==null && t.turnId()==null && t.createdAt()==0
                    && t.replyTo()==null && t.replyRevision()==null);
        } else {
            require(t.sourceRevision()==1 && id(t.turnId()) && number(t.createdAt(),0)
                    && !blankOrTooLong(t.text(),8000));
            require((t.replyTo()==null && t.replyRevision()==null)
                    || (id(t.replyTo()) && !t.replyTo().equals(t.source()) && t.replyRevision()!=null
                        && number(t.replyRevision(),1)));
        }
        var d=t.deferred();
        if(d!=null) require(id(d.id()) && number(d.notBefore(),0)
                && number(d.expiresAt(),d.notBefore()));
    }

    /** Current scoped context, never grants write authority. Re-read inside save. */
    static TurnContext context(Transaction tx, Guard guard, String world, String conversation) throws Exception {
        require(tx!=null && guard!=null && id(world) && id(conversation));
        guard.check();
        var c=tx.one(Statement.CONVERSATION,world,conversation);
        require(equal(c,"world_id",world) && equal(c,"id",conversation)
                && ("private".equals(c.get("type")) || "group".equals(c.get("type")))
                && number(integer(c,"revision"),1));
        var w=tx.one(Statement.WORLD,world);
        require(equal(w,"id",world) && w.get("identity_id") instanceof String
                && id((String)w.get("identity_id"))
                && (w.get("archived")==null || integer(w,"archived")==0));
        String sender=(String)w.get("identity_id");
        var i=tx.one(Statement.WORLD_IDENTITY,world,sender);
        require(equal(i,"world_id",world) && equal(i,"id",sender)
                && i.get("display_name") instanceof String && !blankOrTooLong((String)i.get("display_name"),262144));
        guard.check();
        return new TurnContext(sender,(String)i.get("display_name"),integer(c,"revision"));
    }

    /** Renderer command -> native-owned source turn. Must run in the same pinned
     * write transaction as save; no sender, revision, ID, clock or retry comes from JS.
     * This persists the source message, not an AI reply or deferred work. */
    static Map<String, Object> saveFresh(Transaction tx, Guard guard,
            KanataP7NativeChatCommand.Request request) throws Exception {
        require(request != null && request.kind() == KanataP7NativeChatCommand.Kind.SEND_MESSAGE);
        var checked = KanataP7NativeChatCommand.parse(Map.of("type", "sendMessage",
                "worldId", request.worldId(), "conversationId", request.conversationId(), "text", request.text()));
        require(!blankOrTooLong(checked.text(), 8000));
        var receipt=saveFreshImmediate(tx,guard,checked.worldId(),checked.conversationId(),checked.text());
        return Map.of("state", "OK", "data", Map.of("worldId", checked.worldId(),
                "conversationId", checked.conversationId(), "messageId", receipt.sourceId()));
    }

    /** Native read-only reservation; the renderer cannot nominate the ID,
     * sender, revision or clock. All writes still use save() in a transaction. */
    static Turn prepareFreshImmediate(Transaction tx,Guard guard,String world,String conversation,String text)throws Exception{
        require(!blankOrTooLong(text,4000));
        var turn=freshTurn(tx,guard,world,conversation,text,null);
        validate(turn);
        return turn;
    }

    /** Positive evidence only, never treat missing/deleted as proof of rollback. */
    static boolean inspectPreparedSource(Transaction tx,Guard guard,String world,String conversation,String source)throws Exception{
        require(id(world)&&id(conversation)&&id(source));guard.check();
        // Verify the same live world and conversation before inspecting a row.
        var owner=context(tx,guard,world,conversation);
        // STATE is fixed composite-scope SQL; it returns id/revision/status/sender only.
        var row=tx.one(Statement.STATE,world,conversation,source);
        boolean present=live(row)&&equal(row,"id",source)&&equal(row,"sender_id",owner.senderId())&&number(integer(row,"revision"),1);
        guard.check();return present;
    }

    static Receipt saveFreshImmediate(Transaction tx,Guard guard,String world,String conversation,String text)throws Exception{
        require(!blankOrTooLong(text,8000));
        var turn=freshTurn(tx,guard,world,conversation,text,null);
        var receipt=save(tx,guard,turn);
        require(receipt.sourceId().equals(turn.source())&&receipt.sourceRevision()==1&&receipt.pendingId()==null);
        return receipt;
    }

    // Test and future signed host take a bounded explicit wait; actual system
    // clock, source/task IDs and source ownership are native, never JS.
    // This entry is not a registered command or scheduler.
    static Receipt saveFreshDeferred(Transaction tx,Guard guard,String world,String conversation,String text,long delayMs)throws Exception{
        return saveFreshDeferred(tx,guard,world,conversation,text,delayMs,false,System.currentTimeMillis());
    }

    static Receipt saveFreshDeferred(Transaction tx,Guard guard,String world,String conversation,String text,long delayMs,boolean activity,long now)throws Exception{
        require(delayMs>=1000&&delayMs<=30000&&!blankOrTooLong(text,8000));
        require(number(now,0)&&now<=MAX_SAFE-7200000L);
        var deferred=new Deferred("deferred-"+java.util.UUID.randomUUID(),now+delayMs,now+7200000L,activity);
        var turn=freshTurn(tx,guard,world,conversation,text,deferred);
        var receipt=save(tx,guard,turn);
        require(receipt.sourceId().equals(turn.source())&&receipt.sourceRevision()==1&&deferred.id().equals(receipt.pendingId()));
        return receipt;
    }

    // The same authenticated transaction just inserted this exact fresh
    // source. Group speaker selection can then observe it before publishing
    // a task. Reuse the existing no-reinsert retry shape, but require that
    // no prior task exists and the source is still the newest live row.
    static Receipt scheduleFreshExisting(Transaction tx,Guard guard,String world,String conversation,Receipt source,long delay,long now)throws Exception{
        require(source!=null&&source.pendingId()==null&&source.sourceRevision()==1&&id(source.sourceId())
                &&delay>=1000&&delay<=30000&&number(now,0)&&now<=MAX_SAFE-7200000L);
        var owner=context(tx,guard,world,conversation);
        require(equal(tx.one(Statement.CONVERSATION,world,conversation),"type","group"));
        var newest=tx.one(Statement.NEWEST,world,conversation);
        require(newest!=null&&live(newest)&&source.sourceId().equals(newest.get("id"))&&owner.senderId().equals(newest.get("sender_id"))&&integer(newest,"revision")==1
                &&tx.one(Statement.PRIOR,world,conversation,"deferred-reply-v1:"+source.sourceId()+":1")==null);
        var d=new Deferred("deferred-"+java.util.UUID.randomUUID(),now+delay,now+7200000L,true);
        var turn=new Turn(world,conversation,owner.conversationRevision(),owner.senderId(),owner.senderName(),source.sourceId(),1,true,
                null,null,0,null,null,d);
        var saved=save(tx,guard,turn);
        require(source.sourceId().equals(saved.sourceId())&&saved.sourceRevision()==1&&d.id().equals(saved.pendingId()));return saved;
    }

    private static Turn freshTurn(Transaction tx,Guard guard,String world,String conversation,String text,Deferred deferred)throws Exception{
        var scope = context(tx, guard, world, conversation);
        long createdAt = System.currentTimeMillis();
        for (String role : new String[]{"user", "assistant"}) {
            var latest = tx.one(Statement.LATEST, world, conversation, role);
            if (latest != null) {
                long at = integer(latest, "created_at");
                require(number(at, 0) && at < MAX_SAFE);
                createdAt = Math.max(createdAt, at + 1);
            }
        }
        require(number(createdAt, 0));
        guard.check();
        return new Turn(world,conversation,scope.conversationRevision(),
                scope.senderId(),scope.senderName(),java.util.UUID.randomUUID().toString(),1,false,
                text,java.util.UUID.randomUUID().toString(),createdAt,null,null,deferred);
    }

    /** Called only inside one real write transaction. Refusal must roll back all steps. */
    static Receipt save(Transaction tx, Guard guard, Turn t) throws Exception {
        validate(t);
        var currentContext=context(tx,guard,t.world(),t.conversation());
        require(currentContext.senderId().equals(t.sender()) && currentContext.senderName().equals(t.senderName())
                && currentContext.conversationRevision()==t.conversationRevision());
        var latest=tx.one(Statement.LATEST,t.world(),t.conversation(),"user");
        if(t.retry()) {
            require(current(latest,t));
        } else {
            // New IDs that already exist are ambiguous; reconcile read-only rather
            // than auto-replay. Preserve global registry and scoped owner checks.
            require(tx.one(Statement.IDENTITY,t.source())==null);
            var assistant=tx.one(Statement.LATEST,t.world(),t.conversation(),"assistant");
            require((latest==null || integer(latest,"created_at")<t.createdAt())
                    && (assistant==null || integer(assistant,"created_at")<t.createdAt()));
            if(t.replyTo()!=null) {
                var reply=tx.one(Statement.STATE,t.world(),t.conversation(),t.replyTo());
                require(live(reply) && integer(reply,"revision")==t.replyRevision());
            }
            guard.check();
            require(tx.execute(Statement.INSERT,t.source(),t.world(),t.conversation(),"user","user",
                    t.sender(),t.senderName(),t.text(),t.createdAt(),1,"complete",t.turnId(),t.turnId(),
                    null,t.replyTo(),t.replyRevision(),"{}")==1);
        }
        require(current(tx.one(Statement.LATEST,t.world(),t.conversation(),"user"),t));
        guard.check();
        var d=t.deferred();
        String pending=null;
        if(d==null) {
            tx.execute(Statement.CANCEL,t.world(),t.conversation());
        } else {
            tx.execute(Statement.SUPERSEDED,t.world(),t.conversation(),t.source());
            var key="deferred-reply-v1:"+t.source()+":"+t.sourceRevision();
            var prior=tx.one(Statement.PRIOR,t.world(),t.conversation(),key);
            String metadata="{\"deferredReply\":{\"activityDelay\":"+d.activityDelay()+"}}";
            if(prior==null) {
                require(tx.execute(Statement.CREATE,d.id(),t.world(),t.conversation(),key,t.sourceRevision(),
                        d.notBefore(),t.source(),t.sourceRevision(),d.expiresAt(),metadata)==1);
                require(tx.execute(Statement.SOURCE,t.world(),d.id(),t.source(),t.sourceRevision())==1);
            } else if(t.retry() && ("failed".equals(prior.get("state")) || "cancelled".equals(prior.get("state")))) {
                require(prior.get("id") instanceof String priorId && id(priorId));
                require(tx.execute(Statement.RESCHEDULE,d.notBefore(),d.expiresAt(),metadata,
                        t.world(),t.conversation(),prior.get("id"))==1);
            }
            var row=tx.one(Statement.PENDING,t.world(),t.conversation());
            if(row!=null) {
                require(row.get("id") instanceof String pendingId && id(pendingId));
                require(equal(row,"deferred_message_id",t.source())
                        && integer(row,"deferred_revision")==t.sourceRevision());
                pending=(String)row.get("id");
            }
        }
        guard.check();
        return new Receipt(t.source(),t.sourceRevision(),pending);
    }
}
