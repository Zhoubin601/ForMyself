package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.os.SystemClock;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.FutureTask;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import net.zetetic.database.sqlcipher.SQLiteDatabase;

/** Signed disposable ordinary rehearsal only. A detached offline WebView runs the
 * exact existing M5 context builder. The database remains on the authenticated
 * native worker under its stable lock, before/after digest and read-only key.
 * This broad fixed query-ID bridge is NOT registered in ordinary application
 * WebView, does not accept SQL, and is not production authorization. */
public final class KanataP7NativeReplyContextRehearsal {
    record Proof(String fingerprint,int history,int prompt,int memories,int events,int queries,String replyId,
                 java.util.List<java.util.Map<String,String>> promptMessages) {
        @Override public String toString(){return "P7FullReplyProof[redacted]";}
    }
    record UiPrepared(KanataP7NativePrivateReply.Plan plan, Proof proof) {
        @Override public String toString(){return "P7UiPreparedReply[redacted]";}
    }
    record GroupProof(String fingerprint,java.util.List<String> speakers,int queries,String planJson) {
        @Override public String toString(){return "P7GroupProof[redacted]";}
    }
    record GroupFixtureWrite(String world,String conversation,String source,GroupProof expected,KanataP7NativeDeferredReply.Claim deferredClaim) {
        GroupFixtureWrite(String world,String conversation,String source,GroupProof expected){this(world,conversation,source,expected,null);}
        @Override public String toString(){return "P7GroupFixtureWrite[redacted]";}
    }
    record GroupBatch(GroupProof plan,java.util.List<String> replies) {}
    record GroupRoleRequest(GroupFixtureWrite selected,java.util.List<String> prefix) {}
    record GroupRolePrepared(GroupRoleRequest request,String speaker,String fingerprint,java.util.List<java.util.Map<String,String>> messages) { @Override public String toString(){return "P7GroupRolePrepared[redacted]";} }
    record GroupRoleWrite(GroupRolePrepared prepared,String response,KanataP7NativeProviderAttempt.Attempt before,KanataP7NativeProviderAttempt.Attempt attempt) {
        GroupRoleWrite(GroupRolePrepared prepared,String response){this(prepared,response,null,null);}
        @Override public String toString(){return "P7GroupRoleWrite[redacted]";}
    }
    record GroupRoleReceipt(String speaker,String messageId) {}
    private record GroupScope(String world,String conversation,long conversationRevision,String source,
                              long sourceRevision,String turnId,String sourceHash) {}
    private record Call(String json, CompletableFuture<String> answer) {}
    private static final int MAX_REPLY_CHARS=2*1024*1024;
    private static final String REFUSED="{\"ok\":false}";
    private KanataP7NativeReplyContextRehearsal() {}

    private static void requireRehearsal(Context host, Context assets) throws Exception {
        if (!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL) throw refused();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,assets);
    }

    // Actual product path requires the app-owned authenticated SQLite worker.
    // Keep the companion-only fixture methods unchanged.
    static void requireBusiness(Context host,Context assets,KanataDurableTxControl.NativeReplySession session)throws Exception{
        if(session instanceof KanataDurableTxControl.ProductActiveConversationSession product){
            if(!product.owns(host,assets))throw refused();
        }else requireRehearsal(host,assets);
    }
    private static void requirePinnedBusiness(Context host,Context assets)throws Exception{
        if(!(KanataP7NativeChatPlugin.productBuild(host)&&host.getApplicationContext()==assets))requireRehearsal(host,assets);
    }

    // Same signed offline computation can be owned by the actual foreground
    // native host's single worker. No InstrumentationRegistry dependency in
    // application code. Never synchronously wait from Android's main thread.
    private static void runOnMain(Runnable action) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw refused();
        var task = new FutureTask<Void>(action,null);
        if (!new Handler(Looper.getMainLooper()).post(task)) throw refused();
        try { task.get(30,TimeUnit.SECONDS); }
        catch (Exception refused) { task.cancel(false); throw refused; }
    }

    static Proof read(Context host, Context assets, KanataDurableTxControl.NativeReplySession session,
                      String world, String conversation, String source) throws Exception {
        requireRehearsal(host,assets);
        String script;
        JSONObject catalog;
        try (var in=assets.getAssets().open("kanata-p7-native-reply-context-device.js")) {
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try (var in=host.getAssets().open("kanata-sqlite-catalog.json")) {
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(session==null || script.length()>MAX_REPLY_CHARS)throw refused();
        return (Proof)session.backup((db,guard)->{
            if(!db.isReadOnly() || db.inTransaction())throw refused();
            var plan=KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                    guard,world,conversation,source);
            return runPinned(host,db,guard,catalog,plan,script,null);
        });
    }

    static Proof commit(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                        KanataP7NativePrivateReply.Plan plan,String expectedFingerprint)throws Exception{
        requireRehearsal(host,assets);
        if(session==null || plan==null || expectedFingerprint==null || !expectedFingerprint.matches("[0-9a-f]{64}"))throw refused();
        String script;
        JSONObject catalog;
        try(var in=assets.getAssets().open("kanata-p7-native-reply-context-device.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        return (Proof)session.commitFullReplyRehearsal(plan,(db,guard,owned)->
                runPinned(host,db,guard,catalog,owned,script,expectedFingerprint));
    }

    // Main host only: the returned bounded prompt belongs to an authenticated
    // private-conversation source. The plan is retained privately on the worker.
    static UiPrepared prepareUi(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                String world,String conversation,String source)throws Exception{
        return prepareUi(host,assets,session,world,conversation,source,null);
    }

    static UiPrepared prepareUi(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                String world,String conversation,String source,KanataP7NativeDeferredReply.Claim claim)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null)throw refused();
        var plan=session.preparePrivateReply(world,conversation,source,claim);
        String script;
        JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        Proof proof=(Proof)session.backup((db,guard)->{
            var actual=KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                    guard,world,conversation,source,claim);
            if(!plan.equals(actual))throw refused();
            return runPinned(host,db,guard,catalog,actual,script,null,true,null);
        });
        if(proof.promptMessages()==null||proof.promptMessages().isEmpty())throw refused();
        return new UiPrepared(plan,proof);
    }

    static void recordUiUsage(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                              UiPrepared prepared,KanataP7NativeProviderAttempt.Attempt before,
                              KanataP7NativeProviderAttempt.Attempt attempt)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null||prepared==null||prepared.plan()==null||attempt==null||before!=null||!"pending".equals(attempt.status()))throw refused();
        JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(!Boolean.TRUE.equals(session.writeFullReplyUsageRehearsal(prepared.plan(),(db,guard,owned)->{
            KanataP7NativeProviderAttempt.record(db,catalog,guard,owned,null,attempt);
            return Boolean.TRUE;
        })))throw refused();
    }

    // A paid request is still not admitted by the pending receipt itself.
    // Read the exact durable receipt and recompute the complete prompt in the
    // authenticated, pinned read-only DB after persistence and before transport.
    static boolean verifyUiDispatch(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                    UiPrepared prepared,KanataP7NativeProviderAttempt.Attempt pending)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null||prepared==null||pending==null||prepared.plan()==null||prepared.proof()==null)throw refused();
        String script;JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        var plan=prepared.plan();
        return Boolean.TRUE.equals(session.backup((db,guard)->{
            KanataP7NativeProviderAttempt.verifyPending(db,catalog,guard,
                new KanataP7NativeProviderAttempt.Scope(plan.world(),plan.conversation(),plan.speaker(),plan.turnId()),pending);
            try{
                var actual=KanataP7NativePrivateReply.prepare(KanataP7NativeTurnSqlTransaction.observe(db,catalog),guard,plan.world(),plan.conversation(),plan.source(),plan.deferredClaim());
                if(!plan.equals(actual))return Boolean.FALSE;
                var proof=runPinned(host,db,guard,catalog,actual,script,null,true,null);
                guard.check();return prepared.proof().fingerprint().equals(proof.fingerprint())
                    &&prepared.proof().promptMessages().equals(proof.promptMessages());
            }catch(IllegalArgumentException|IllegalStateException changed){
                guard.check();
                if(staleContext(changed))return Boolean.FALSE;
                throw changed;
            }
        }));
    }

    private static boolean staleContext(RuntimeException changed){
        String code=changed.getMessage();
        return "P7_PRIVATE_REPLY_REFUSED".equals(code)||"P7_REPLY_CONTEXT_NATIVE_REFUSED".equals(code)
                ||"P7_GROUP_PLAN_REFUSED".equals(code)||"P7_GROUP_LIMITS_REFUSED".equals(code)
                ||"P7_DEFERRED_REPLY_REFUSED".equals(code)||"KANATA_REPLY_CONTEXT_STALE".equals(code);
    }

    // Caller must first consume its authenticated one-use ticket and prove the
    // provider attempt was finalized successfully. No renderer SQL, sender,
    // password, fingerprint, scope substitutions, or raw key are accepted here.
    static Proof commitUi(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                          UiPrepared prepared,String responseContent)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null||prepared==null||prepared.proof()==null||prepared.plan()==null||
                prepared.proof().promptMessages()==null)throw refused();
        KanataP7NativeChatCommand.requireText(responseContent,4000);
        String script;
        JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        return (Proof)session.commitFullReplyRehearsal(prepared.plan(),(db,guard,owned)->{
            var proof=runPinned(host,db,guard,catalog,owned,script,prepared.proof().fingerprint(),true,responseContent);
            if(owned.deferredClaim()!=null){
                if(proof.replyId()==null)throw refused();
                KanataP7NativeDeferredReply.finish(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,owned.deferredClaim(),true,proof.replyId());
            }
            return proof;
        });
    }

    // Native-only observation: the ordinary renderer has no group plan command.
    // All selection and proof computation remain on the pinned read-only worker.
    static GroupProof readGroupPlan(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                    String world,String conversation,String source)throws Exception{
        return readGroupPlan(host,assets,session,world,conversation,source,null);
    }
    static GroupProof readGroupPlan(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                    String world,String conversation,String source,KanataP7NativeDeferredReply.Claim claim)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null)throw refused();
        String script;
        JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        return (GroupProof)session.backup((db,guard)->{
            if(!db.isReadOnly()||db.inTransaction())throw refused();
            var group=groupScope(db,guard,catalog,world,conversation,source,source,claim);
            return runPinnedInternal(host,db,guard,catalog,null,script,null,false,null,group,null);
        });
    }

    // Only configured group send may use this query-only plan against the
    // fresh source inside its owning write transaction. The detached asset
    // remains noncommitting and native rejects every execute call. No
    // provider, prompt or writer capability is exposed to the renderer.
    static GroupProof timingGroupPlanPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
                                            KanataP7NativeTurnWrite.Guard guard,String world,String conversation,String source)throws Exception{
        if(!(KanataP7NativeChatPlugin.productBuild(host)&&host.getApplicationContext()==assets))requireRehearsal(host,assets);
        if(db==null||db.isReadOnly()||!db.inTransaction())throw refused();
        var group=groupScope(db,guard,catalog,world,conversation,source,source,null);
        String script;try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        var result=(GroupProof)runPinnedInternal(host,db,guard,catalog,null,script,null,false,null,group,null,true);
        guard.check();return result;
    }

    private static GroupScope groupScope(SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                         JSONObject catalog,String world,String conversation,String source,String expectedNewest,KanataP7NativeDeferredReply.Claim claim)throws Exception{
            var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
            var c=KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
            var row=tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation);
            var newest=tx.one(KanataP7NativeTurnWrite.Statement.NEWEST,world,conversation);
            var latest=tx.one(KanataP7NativeTurnWrite.Statement.LATEST,world,conversation,"user");
            var saved=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,source);
            if(!"group".equals(row.get("type"))||latest==null||newest==null||saved==null||!expectedNewest.equals(newest.get("id"))||!source.equals(latest.get("id"))
                    ||!source.equals(saved.get("id"))||!"user".equals(saved.get("role"))
                    ||!"complete".equals(saved.get("status"))||!c.senderId().equals(saved.get("sender_id"))
                    ||!world.equals(saved.get("world_id"))||!conversation.equals(saved.get("conversation_id"))
                    ||!(saved.get("revision") instanceof Number revision)||revision.longValue()<1
                    ||!saved.get("revision").equals(latest.get("revision"))
                    ||!(saved.get("content_chunked") instanceof Number chunks)||chunks.intValue()!=0
                    ||!(saved.get("content") instanceof String body)||body.isBlank()||body.length()>8000
                    ||!(saved.get("turn_id") instanceof String turn)||turn.isBlank())throw refused();
            if(claim==null){
                if(tx.one(KanataP7NativeTurnWrite.Statement.PENDING,world,conversation)!=null
                        ||tx.one(KanataP7NativeTurnWrite.Statement.PRIOR,world,conversation,
                            KanataP7NativeDeferredReply.sourceKey(source,revision.longValue()))!=null)throw refused();
            }else KanataP7NativeDeferredReply.requireGroupClaim(tx,guard,claim,world,conversation,source,revision.longValue(),expectedNewest,System.currentTimeMillis());
            guard.check();
            return new GroupScope(world,conversation,c.conversationRevision(),source,revision.longValue(),turn,
                    KanataDurableTxControl.sha256Hex(body.getBytes(StandardCharsets.UTF_8)));
    }

    // Disposable signed ordinary rehearsal only; caller owns the same guarded
    // native transaction for every role. No network call or arbitrary provider text.
    static GroupBatch commitGroupPinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
                                        KanataP7NativeTurnWrite.Guard guard,GroupFixtureWrite write)throws Exception{
        requireRehearsal(host,assets);
        if(write==null||write.expected()==null||write.deferredClaim()!=null||db.isReadOnly()||!db.inTransaction())throw refused();
        String script;
        try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){
            script=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        var group=groupScope(db,guard,catalog,write.world(),write.conversation(),write.source(),write.source(),null);
        var result=(GroupBatch)runPinnedInternal(host,db,guard,catalog,null,script,write.expected().fingerprint(),false,null,group,null);
        if(!write.expected().fingerprint().equals(result.plan().fingerprint())
                ||!write.expected().speakers().equals(result.plan().speakers()))throw refused();
        guard.check();
        return result;
    }

    // Trusted worker retains selected plan and exact completed prefix.
    // The read returns a bounded prompt but is not a provider or write grant.
    static GroupRolePrepared prepareGroupRole(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                               GroupRoleRequest role)throws Exception{
        requireBusiness(host,assets,session);
        JSONObject catalog;try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        return (GroupRolePrepared)session.backup((db,guard)->runGroupRole(host,db,catalog,guard,role,null,null));
    }

    static boolean verifyGroupDispatch(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                                       GroupRolePrepared prepared,KanataP7NativeProviderAttempt.Attempt pending)throws Exception{
        requireBusiness(host,assets,session);
        if(session==null||prepared==null||pending==null)throw refused();
        JSONObject catalog;try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        var selected=prepared.request().selected();
        String turn=new JSONObject(selected.expected().planJson()).getString("turnId");
        return Boolean.TRUE.equals(session.backup((db,guard)->{
            KanataP7NativeProviderAttempt.verifyPending(db,catalog,guard,
                    new KanataP7NativeProviderAttempt.Scope(selected.world(),selected.conversation(),prepared.speaker(),turn),pending);
            try{
                var actual=(GroupRolePrepared)runGroupRole(host,db,catalog,guard,prepared.request(),null,null);
                guard.check();return actual.speaker().equals(prepared.speaker())&&actual.fingerprint().equals(prepared.fingerprint())
                    &&actual.messages().equals(prepared.messages());
            }catch(IllegalArgumentException|IllegalStateException changed){
                guard.check();if(staleContext(changed))return Boolean.FALSE;throw changed;
            }
        }));
    }

    static GroupRoleReceipt commitGroupRolePinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
                                                   KanataP7NativeTurnWrite.Guard guard,GroupRoleWrite write)throws Exception{
        requirePinnedBusiness(host,assets);
        if(write==null||write.prepared()==null||write.attempt()!=null||write.before()!=null||!db.inTransaction()||db.isReadOnly())throw refused();
        KanataP7NativeChatCommand.requireText(write.response(),4000);
        var result=(GroupRoleReceipt)runGroupRole(host,db,catalog,guard,write.prepared().request(),write.prepared().fingerprint(),write.response());
        if(!result.speaker().equals(write.prepared().speaker()))throw refused();
        var selected=write.prepared().request().selected();
        // Only the last selected speaker completes the scheduled task. This
        // uses the same real SQLCipher transaction as its assistant write.
        if(selected.deferredClaim()!=null&&write.prepared().request().prefix().size()+1==selected.expected().speakers().size())
            KanataP7NativeDeferredReply.finish(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,selected.deferredClaim(),true,result.messageId());
        guard.check();return result;
    }

    static Object recordGroupRoleUsagePinned(Context host,Context assets,SQLiteDatabase db,JSONObject catalog,
                                             KanataP7NativeTurnWrite.Guard guard,GroupRoleWrite write)throws Exception{
        requirePinnedBusiness(host,assets);
        if(write==null||write.prepared()==null||write.response()!=null||write.attempt()==null||!db.inTransaction()||db.isReadOnly())throw refused();
        var prepared=write.prepared();
        // New pending requires the exact current group proof. A terminal
        // receipt settles only the old, exact persisted row, even if a role,
        // group policy or source changed after dispatch.
        if("pending".equals(write.attempt().status())){
            var actual=(GroupRolePrepared)runGroupRole(host,db,catalog,guard,prepared.request(),null,null);
            if(!actual.speaker().equals(prepared.speaker())||!actual.fingerprint().equals(prepared.fingerprint()))throw refused();
        }
        var selected=prepared.request().selected();
        String turn=new JSONObject(selected.expected().planJson()).getString("turnId");
        KanataP7NativeProviderAttempt.recordScoped(db,catalog,guard,
                new KanataP7NativeProviderAttempt.Scope(selected.world(),selected.conversation(),prepared.speaker(),turn),write.before(),write.attempt());
        return Boolean.TRUE;
    }

    private static Object runGroupRole(Context host,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                                       GroupRoleRequest role,String fingerprint,String response)throws Exception{
        if(role==null||role.selected()==null||role.selected().expected()==null||role.prefix()==null
                ||role.prefix().size()>=role.selected().expected().speakers().size())throw refused();
        var selected=role.selected();
        String newest=role.prefix().isEmpty()?selected.source():role.prefix().get(role.prefix().size()-1);
        var group=groupScope(db,guard,catalog,selected.world(),selected.conversation(),selected.source(),newest,selected.deferredClaim());
        var proof=validateGroupPlan(db,catalog,guard,group,new JSONObject(selected.expected().planJson()),1);
        if(!proof.fingerprint().equals(selected.expected().fingerprint())||!proof.speakers().equals(selected.expected().speakers()))throw refused();
        String script;try(var in=host.getAssets().open("kanata-sqlite-native-reply.js")){script=new String(in.readAllBytes(),StandardCharsets.UTF_8);}
        if(script.length()>MAX_REPLY_CHARS)throw refused();
        return runPinnedInternal(host,db,guard,catalog,null,script,fingerprint,false,response,group,role);
    }

    private static GroupBatch validateGroupBatch(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                                                 GroupScope scope,JSONObject batch,int queries,String seed,String expected)throws Exception{
        if(batch.length()!=2)throw refused();
        var proof=validateGroupPlan(db,catalog,guard,scope,batch.getJSONObject("plan"),queries);
        if(!expected.equals(proof.fingerprint()))throw refused();
        var rows=batch.getJSONArray("replies");
        if(rows.length()!=proof.speakers().size())throw refused();
        var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
        var ids=new java.util.ArrayList<String>();
        long previous=-1;
        for(int i=0;i<rows.length();i++){
            var item=rows.getJSONObject(i);String speaker=proof.speakers().get(i),id="message-batch-"+seed+"-"+i+"-0";
            if(item.length()!=3||!speaker.equals(item.getString("speakerId"))||!id.equals(item.getString("messageId"))
                    ||!item.getString("contextFingerprint").matches("[0-9a-f]{64}"))throw refused();
            var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,scope.world(),scope.conversation(),id);
            if(row==null||!speaker.equals(row.get("sender_id"))||!"assistant".equals(row.get("role"))
                    ||!"character".equals(row.get("sender_type"))||!"complete".equals(row.get("status"))
                    ||!Long.valueOf(1).equals(row.get("revision"))||!scope.source().equals(row.get("reply_to_message_id"))
                    ||!Long.valueOf(scope.sourceRevision()).equals(row.get("reply_to_revision"))||!scope.turnId().equals(row.get("turn_id"))
                    ||!("群聊原生专项合成回复 "+(i+1)).equals(row.get("content"))
                    ||!(row.get("created_at") instanceof Number at)||at.longValue()<=previous)throw refused();
            previous=at.longValue();ids.add(id);guard.check();
        }
        return new GroupBatch(proof,java.util.List.copyOf(ids));
    }

    private static GroupProof validateGroupPlan(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,GroupScope scope,
                                                JSONObject plan,int queries)throws Exception{
        if(plan.length()!=12||queries<1||!scope.world().equals(plan.getString("worldId"))
                ||!scope.conversation().equals(plan.getString("conversationId"))
                ||!scope.source().equals(plan.getString("sourceId"))
                ||scope.conversationRevision()!=plan.getLong("conversationRevision")
                ||scope.sourceRevision()!=plan.getLong("sourceRevision")
                ||!scope.turnId().equals(plan.getString("turnId"))
                ||!scope.sourceHash().equals(plan.getString("sourceTextHash")))throw refused();
        String proof=plan.getString("fingerprint");
        if(!proof.matches("[0-9a-f]{64}"))throw refused();
        int max=bounded(plan,"maxSpeakers",1,8),messages=bounded(plan,"maxMessages",max,32);
        var policy=KanataP7NativeGroupLimits.read(db,catalog,guard,scope.world(),scope.conversation());
        if(policy.revision()!=scope.conversationRevision()||policy.maxSpeakers()!=max||policy.maxMessages()!=messages)throw refused();
        var list=plan.getJSONArray("speakers");
        if(list.length()<1||list.length()>max)throw refused();
        var speakers=new java.util.ArrayList<String>();
        // Exact canonical conversationAccess catalog entry; independently
        // reject non-members even if detached computation returns their IDs.
        String memberSql="SELECT c.type FROM conversations c JOIN conversation_participants p\n"
                +"  ON p.world_id=c.world_id AND p.conversation_id=c.id\n"
                +"  WHERE c.world_id=? AND c.id=? AND p.participant_id=? AND p.kind='character'";
        String memberId=KanataDurableTxControl.sha256Hex(memberSql.getBytes(StandardCharsets.UTF_8));
        if(!memberSql.equals(catalog.getJSONObject("statements").getJSONObject(memberId).getString("sql")))throw refused();
        for(int i=0;i<list.length();i++){
            String speaker=KanataP7NativeChatCommand.requireText(list.get(i),128);
            if(speakers.contains(speaker))throw refused();
            var rows=query(db,catalog,memberId,new JSONArray().put(scope.world()).put(scope.conversation()).put(speaker));
            if(rows.length()!=1||!"group".equals(rows.getJSONObject(0).getString("type")))throw refused();
            speakers.add(speaker);
        }
        return new GroupProof(proof,java.util.List.copyOf(speakers),queries,plan.toString());
    }

    private static Proof runPinned(Context host,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                   JSONObject catalog,KanataP7NativePrivateReply.Plan plan,String script,
                                   String expectedFingerprint) throws Exception {
        return runPinned(host,db,guard,catalog,plan,script,expectedFingerprint,false,null);
    }

    private static Proof runPinned(Context host,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                   JSONObject catalog,KanataP7NativePrivateReply.Plan plan,String script,
                                   String expectedFingerprint,boolean ui,String responseContent) throws Exception {
        return (Proof)runPinnedInternal(host,db,guard,catalog,plan,script,expectedFingerprint,ui,responseContent,null,null);
    }

    private static Object runPinnedInternal(Context host,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                   JSONObject catalog,KanataP7NativePrivateReply.Plan plan,String script,
                                   String expectedFingerprint,boolean ui,String responseContent,GroupScope group,GroupRoleRequest role) throws Exception {
        return runPinnedInternal(host,db,guard,catalog,plan,script,expectedFingerprint,ui,responseContent,group,role,false);
    }
    private static Object runPinnedInternal(Context host,SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,
                                   JSONObject catalog,KanataP7NativePrivateReply.Plan plan,String script,
                                   String expectedFingerprint,boolean ui,String responseContent,GroupScope group,GroupRoleRequest role,
                                   boolean timingOnly) throws Exception {
        boolean committing=expectedFingerprint!=null;
        if(timingOnly&&(committing||group==null||role!=null||plan!=null||ui||responseContent!=null||db.isReadOnly()||!db.inTransaction()))throw refused();
        if(group!=null?(plan!=null||ui||(responseContent!=null&&role==null)):(plan==null||role!=null))throw refused();
        if(role!=null&&committing&&responseContent==null)throw refused();
        if(ui&&committing&&responseContent==null)throw refused();
        if(!timingOnly&&(committing ? db.isReadOnly()||!db.inTransaction() :
                role!=null ? (db.isReadOnly()==db.inTransaction()) : !db.isReadOnly()||db.inTransaction()))throw refused();
        String seed=committing?java.util.UUID.randomUUID().toString():"";
        long createdAt=committing?(group!=null?System.currentTimeMillis():Math.max(System.currentTimeMillis(),plan.sourceCreatedAt()+1)):0L;
        var bridge=new Bridge();
        AtomicReference<WebView> view=new AtomicReference<>();
        final long deadline=SystemClock.elapsedRealtime()+180_000L;
        try {
            runOnMain(()->{
                WebView web=new WebView(host);
                view.set(web);
                var settings=web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,WebResourceRequest request){return true;}
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored,String url){return true;}
                });
                web.addJavascriptInterface(bridge,"P7ReplyContextFixture");
                web.loadDataWithBaseURL("https://p7-context.invalid/",
                        "<!doctype html><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                                +script.replace("</script","<\\/script")+"</script>",
                        "text/html","UTF-8",null);
            });
            int queries=0;
            boolean scopeIssued=false;
            while(SystemClock.elapsedRealtime()<deadline){
                guard.check();
                Call call=bridge.queue.poll(200,TimeUnit.MILLISECONDS);
                if(call==null)continue;
                try{
                    JSONObject request=new JSONObject(call.json());
                    String op=request.getString("op");
                    if("scope".equals(op)){
                        if(scopeIssued || request.length()!=1)throw refused();
                        scopeIssued=true;
                        if(group!=null){
                            var scope=new JSONObject().put("mode",committing?"group-commit-fixture":"group-plan").put("worldId",group.world())
                                    .put("conversationId",group.conversation()).put("sourceId",group.source())
                                    .put("sourceRevision",group.sourceRevision()).put("conversationRevision",group.conversationRevision());
                            if(committing)scope.put("expectedFingerprint",expectedFingerprint).put("replySeed",seed).put("replyCreatedAt",createdAt);
                            if(role!=null){
                                scope.put("mode",committing?"group-role-commit":"group-role-prepare");
                                scope.put("groupPlan",new JSONObject(role.selected().expected().planJson()));
                                var prefix=new JSONArray();for(int i=0;i<role.prefix().size();i++)
                                    prefix.put(new JSONObject().put("messageId",role.prefix().get(i)).put("speakerId",role.selected().expected().speakers().get(i)));
                                scope.put("groupPrefix",prefix);
                                if(committing)scope.put("responseContent",responseContent);
                            }
                            call.answer().complete(ok(scope));
                            continue;
                        }
                        var scope=new JSONObject().put("worldId",plan.world())
                                .put("conversationId",plan.conversation()).put("sourceId",plan.source())
                                .put("sourceRevision",plan.sourceRevision()).put("conversationRevision",plan.conversationRevision())
                                .put("speakerId",plan.speaker());
                        if(ui&&!committing)scope.put("mode","prepare-ui");
                        if(committing)scope.put("mode",ui?"commit-ui":"commit").put("expectedFingerprint",expectedFingerprint)
                                .put("replySeed",seed).put("replyCreatedAt",createdAt).put("turnId",plan.turnId());
                        if(ui&&committing)scope.put("responseContent",responseContent);
                        call.answer().complete(ok(scope));
                    }else if("current".equals(op) && request.length()==1 && scopeIssued){
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                    }else if("query".equals(op) && request.length()==3 && scopeIssued){
                        if(++queries>5000)throw refused();
                        JSONArray rows=query(db,catalog,request.getString("id"),request.getJSONArray("args"));
                        guard.check();call.answer().complete(ok(rows));
                    }else if("execute".equals(op) && request.length()==3 && scopeIssued && committing){
                        guard.check();
                        int changed=execute(db,catalog,request.getString("id"),request.getJSONArray("args"));
                        guard.check();call.answer().complete(ok(new JSONObject().put("affectedRows",changed)));
                    }else if(role!=null&&scopeIssued&&"finishGroupRole".equals(op)&&!committing&&request.length()==4){
                        String actor=role.selected().expected().speakers().get(role.prefix().size()),proof=request.getString("fingerprint");
                        if(!actor.equals(request.getString("speakerId"))||!proof.matches("[0-9a-f]{64}")||queries<1)throw refused();
                        var messages=request.getJSONArray("messages");
                        var prepared=new GroupRolePrepared(role,actor,proof,validatePrompt(messages,messages.length()));
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return prepared;
                    }else if(role!=null&&scopeIssued&&"finishGroupRoleCommit".equals(op)&&committing&&request.length()==5){
                        String actor=role.selected().expected().speakers().get(role.prefix().size()),id="message-batch-"+seed+"-0";
                        if(!actor.equals(request.getString("speakerId"))||!id.equals(request.getString("messageId"))
                                ||!expectedFingerprint.equals(request.getString("fingerprint"))||queries<1)throw refused();
                        var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
                        var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,group.world(),group.conversation(),id);
                        if(row==null||!actor.equals(row.get("sender_id"))||!"assistant".equals(row.get("role"))||!"complete".equals(row.get("status"))
                                ||!group.source().equals(row.get("reply_to_message_id"))||!Long.valueOf(group.sourceRevision()).equals(row.get("reply_to_revision"))
                                ||!group.turnId().equals(row.get("turn_id"))||!request.getString("normalizedContent").equals(row.get("content")))throw refused();
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return new GroupRoleReceipt(actor,id);
                    }else if("finishGroupBatch".equals(op)&&role==null&&group!=null&&committing&&request.length()==2&&scopeIssued){
                        var result=validateGroupBatch(db,catalog,guard,group,request.getJSONObject("batch"),queries,seed,expectedFingerprint);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));return result;
                    }else if("finishGroupPlan".equals(op)&&role==null&&group!=null&&!committing&&request.length()==2&&scopeIssued){
                        var proof=validateGroupPlan(db,catalog,guard,group,request.getJSONObject("plan"),queries);
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                        return proof;
                    }else if(group==null&&"finish".equals(op) && request.length()==(ui?(committing?10:9):(committing?9:8)) && scopeIssued){
                        String fingerprint=request.getString("fingerprint");
                        if(!fingerprint.matches("[0-9a-f]{64}") || !plan.source().equals(request.getString("sourceId"))
                                || !plan.speaker().equals(request.getString("speakerId")) || queries<1)throw refused();
                        int history=bounded(request,"historyCount",1,50), prompt=bounded(request,"promptCount",2,51);
                        int memories=bounded(request,"memoryCount",ui?0:1,250), events=bounded(request,"eventCount",ui?0:1,12);
                        String replyId=null;
                        java.util.List<java.util.Map<String,String>> promptMessages=null;
                        if(ui&&!committing) promptMessages=validatePrompt(request.getJSONArray("promptMessages"),prompt);
                        if(committing){
                            if(!expectedFingerprint.equals(fingerprint))throw refused();
                            replyId=request.getString("replyId");
                            if(!replyId.equals("message-batch-"+seed+"-0"))throw refused();
                            String verified=ui?verifyUiReply(db,catalog,guard,plan,request.getString("normalizedContent")):
                                    verifyFullReply(db,catalog,guard,plan.world(),plan.conversation(),plan.source());
                            if(!replyId.equals(verified))throw refused();
                        }
                        guard.check();call.answer().complete(ok(JSONObject.NULL));
                        return new Proof(fingerprint,history,prompt,memories,events,queries,replyId,promptMessages);
                    }else if("fail".equals(op) && request.length()==2){
                        String code=request.optString("code");
                        // Only a fixed sanitized status code may leave the test bridge.
                        throw new IllegalStateException(code.matches("[A-Z0-9_]{1,96}")?code:"P7_REPLY_CONTEXT_FIXTURE_FAILED");
                    }else throw refused();
                }catch(Exception failure){call.answer().complete(REFUSED);throw failure;}
            }
            throw new IllegalStateException("P7_REPLY_CONTEXT_FIXTURE_TIMEOUT");
        }finally{
            bridge.open.set(false);
            for(Call pending; (pending=bridge.queue.poll())!=null;)pending.answer().complete(REFUSED);
            runOnMain(()->{
                WebView web=view.getAndSet(null);
                if(web!=null){web.removeJavascriptInterface("P7ReplyContextFixture");web.stopLoading();web.destroy();}
            });
        }
    }

    private static JSONArray query(SQLiteDatabase db,JSONObject catalog,String id,JSONArray parameters) throws Exception {
        if((!db.isReadOnly() && !db.inTransaction()) || !id.matches("[0-9a-f]{64}") || parameters.length()>128)throw refused();
        JSONObject entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase")) || !"query".equals(entry.getString("mode"))
                || entry.getInt("arity")!=parameters.length())throw refused();
        Object[] args=new Object[parameters.length()];
        for(int i=0;i<args.length;i++){
            Object value=parameters.get(i);
            if(value==JSONObject.NULL)args[i]=null;
            else if(value instanceof String text && text.length()<=65536)args[i]=text;
            else if(value instanceof Number number && Double.isFinite(number.doubleValue())
                    && Math.abs(number.doubleValue())<=9_007_199_254_740_991d)args[i]=number;
            else throw refused();
        }
        JSONArray rows=new JSONArray();
        long units=0;
        try(Cursor cursor=db.rawQuery(entry.getString("sql"),args)){
            if(cursor.getColumnCount()>64)throw refused();
            while(cursor.moveToNext()){
                if(rows.length()>=128)throw refused();
                JSONObject row=new JSONObject();
                for(int i=0;i<cursor.getColumnCount();i++){
                    Object value=switch(cursor.getType(i)){
                        case Cursor.FIELD_TYPE_NULL->JSONObject.NULL;
                        case Cursor.FIELD_TYPE_INTEGER->cursor.getLong(i);
                        case Cursor.FIELD_TYPE_FLOAT->cursor.getDouble(i);
                        case Cursor.FIELD_TYPE_STRING->cursor.getString(i);
                        default->throw refused();
                    };
                    if(value instanceof String text){
                        if(text.length()>65536)throw refused();
                        units+=text.length();
                    }
                    if(units>MAX_REPLY_CHARS)throw refused();
                    row.put(cursor.getColumnName(i),value);
                }
                rows.put(row);
            }
        }
        return rows;
    }

    // Exact IDs of existing M5 insertReplyBatch and its transaction-local
    // provenance work set. This is signed instrumentation only, not a generic
    // WebView write API. All other writes and DDL are refused.
    private static final java.util.Set<String> REPLY_WRITES=java.util.Set.of(
            "34006875c57c9c8641c5e0af540483b58834d7438345c7623b798491cae8034c",
            "ef719c1acf98dff8e6d818a3fb7a5772cd6a4ceaa9528391832786b6c45bc00f",
            "a11563e7bf289b9c3b16b1ad75cfe806a1f791d70fe5badbb5d1d0840f524b58",
            "b67ff4ae1c4b83ed80b0348ba92073790c211eafb1120258113489e8bf6b1ad1",
            "9b7fe21bfcddd6c1d17be792e4367541d48d0ba0c9598cc1ac151be2e447b400",
            "bf951382a2e5f081f5273f2654ded96f603fb9c2feba73fb4f4641de60e9a8e0",
            "526cb97f4d5bd4201c6af7143384b91be5fbc1484462e0c5a4c7a1be99a272e3",
            "e64c7b72ab3710f480218c9426b3cd19d0e304710cc0bf9bfc117fe3abc86f8b");
    private static int execute(SQLiteDatabase db,JSONObject catalog,String id,JSONArray args)throws Exception{
        if(db.isReadOnly()||!db.inTransaction()||!REPLY_WRITES.contains(id)||args.length()>128)throw refused();
        var entry=catalog.getJSONObject("statements").getJSONObject(id);
        if(!"business".equals(entry.getString("phase"))||entry.getInt("arity")!=args.length())throw refused();
        String mode=entry.getString("mode"),sql=entry.getString("sql");
        if("ddl".equals(mode)&&args.length()==0){db.execSQL(sql);return 0;}
        if(!"write".equals(mode))throw refused();
        try(var statement=db.compileStatement(sql)){
            for(int i=0;i<args.length();i++){
                Object value=args.get(i);
                if(value==JSONObject.NULL)statement.bindNull(i+1);
                else if(value instanceof String text&&text.length()<=65536)statement.bindString(i+1,text);
                else if(value instanceof Number number&&Double.isFinite(number.doubleValue())
                        &&Math.abs(number.doubleValue())<=9_007_199_254_740_991d){
                    if(number.doubleValue()==number.longValue())statement.bindLong(i+1,number.longValue());
                    else statement.bindDouble(i+1,number.doubleValue());
                }else throw refused();
            }
            return statement.executeUpdateDelete();
        }
    }

    static String coldReply(Context host,Context assets,KanataDurableTxControl.NativeReplySession session,
                            String world,String conversation,String source)throws Exception{
        requireRehearsal(host,assets);
        JSONObject catalog;
        try(var in=host.getAssets().open("kanata-sqlite-catalog.json")){
            catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        return (String)session.backup((db,guard)->verifyFullReply(db,catalog,guard,world,conversation,source));
    }

    private static String verifyFullReply(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                                          String world,String conversation,String source)throws Exception{
        guard.check();
        var tx=db.isReadOnly()?KanataP7NativeTurnSqlTransaction.observe(db,catalog):KanataP7NativeTurnSqlTransaction.bind(db,catalog);
        var context=KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
        var original=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,source);
        var member=tx.one(KanataP7NativeTurnWrite.Statement.SPEAKER,world,conversation,-1,2);
        var reply=tx.one(KanataP7NativeTurnWrite.Statement.COMPLETED,world,conversation,source,2);
        if(original==null||member==null||reply==null||!"user".equals(original.get("role"))
                ||!context.senderId().equals(original.get("sender_id"))||!"complete".equals(original.get("status"))
                ||!member.get("id").equals(reply.get("sender_id")))throw refused();
        String id=(String)reply.get("id");
        var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,id);
        if(row==null||!"assistant".equals(row.get("role"))||!"character".equals(row.get("sender_type"))
                ||!member.get("id").equals(row.get("sender_id"))||!source.equals(row.get("reply_to_message_id"))
                ||!original.get("revision").equals(row.get("reply_to_revision"))
                ||!original.get("turn_id").equals(row.get("turn_id"))
                ||!"原生完整上下文合成回复".equals(row.get("content")))throw refused();
        var link=tx.one(KanataP7NativeTurnWrite.Statement.LIFE_SOURCE,world,id,"",0L,"",2);
        String fingerprint="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        if(link==null||!"grant-one".equals(link.get("grant_id"))||!member.get("id").equals(link.get("instance_id"))
                ||!"todo".equals(link.get("module_id"))||!Long.valueOf(2).equals(link.get("grant_revision"))
                ||!fingerprint.equals(link.get("fingerprint")))throw refused();
        var extension=tx.one(KanataP7NativeTurnWrite.Statement.MESSAGE_DETAIL,"extensions",1,world,conversation,id,1);
        var tags=new JSONObject((String)extension.get("part")).getJSONArray("lifeSources");
        if(tags.length()!=1)throw refused();
        var tag=tags.getJSONObject(0);
        if(!"grant-one".equals(tag.getString("grantId"))||!member.get("id").equals(tag.getString("instanceId"))
                ||!"todo".equals(tag.getString("moduleId"))||tag.getLong("revision")!=2
                ||!fingerprint.equals(tag.getString("fingerprint")))throw refused();
        guard.check();
        return id;
    }

    private static java.util.List<java.util.Map<String,String>> validatePrompt(JSONArray rows,int count)throws Exception{
        if(rows.length()!=count||count<2||count>51)throw refused();
        int bytes=0;
        var out=new java.util.ArrayList<java.util.Map<String,String>>();
        for(int i=0;i<count;i++){
            var row=rows.getJSONObject(i);
            if(row.length()!=2||!(row.get("role") instanceof String)||!(row.get("content") instanceof String))throw refused();
            String role=row.getString("role"),content=row.getString("content");
            if(!java.util.Set.of("system","user","assistant").contains(role)||content.length()>128000)throw refused();
            bytes+=content.getBytes(StandardCharsets.UTF_8).length + (i==0?0:1);
            if(bytes>128000)throw refused();
            out.add(java.util.Map.of("role",role,"content",content));
        }
        if(!"system".equals(out.get(0).get("role")))throw refused();
        return java.util.List.copyOf(out);
    }

    private static String verifyUiReply(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                                        KanataP7NativePrivateReply.Plan plan,String expectedContent)throws Exception{
        KanataP7NativeChatCommand.requireText(expectedContent,4000);
        var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);
        var context=KanataP7NativeTurnWrite.context(tx,guard,plan.world(),plan.conversation());
        var source=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,plan.world(),plan.conversation(),plan.source());
        var completed=tx.one(KanataP7NativeTurnWrite.Statement.COMPLETED,plan.world(),plan.conversation(),plan.source(),2);
        if(source==null||completed==null||!context.senderId().equals(source.get("sender_id"))
                ||!plan.speaker().equals(completed.get("sender_id")))throw refused();
        var replyId=(String)completed.get("id");
        var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,plan.world(),plan.conversation(),replyId);
        if(row==null||!"assistant".equals(row.get("role"))||!"character".equals(row.get("sender_type"))
                ||!"complete".equals(row.get("status"))||!Long.valueOf(1).equals(row.get("revision"))
                ||!plan.speaker().equals(row.get("sender_id"))||!plan.source().equals(row.get("reply_to_message_id"))
                ||!Long.valueOf(plan.sourceRevision()).equals(row.get("reply_to_revision"))
                ||!plan.turnId().equals(row.get("turn_id"))||!expectedContent.equals(row.get("content")))throw refused();
        guard.check();
        return replyId;
    }

    private static int bounded(JSONObject row,String key,int min,int max)throws Exception{
        Object value=row.get(key);
        if(!(value instanceof Number number) || number.doubleValue()!=number.intValue()
                || number.intValue()<min || number.intValue()>max)throw refused();
        return number.intValue();
    }
    private static String ok(Object value)throws Exception{
        String json=new JSONObject().put("ok",true).put("value",value).toString();
        if(json.length()>MAX_REPLY_CHARS)throw refused();
        return json;
    }
    private static IllegalStateException refused(){return new IllegalStateException("P7_REPLY_CONTEXT_NATIVE_REFUSED");}
    public static final class Bridge{
        private final AtomicBoolean open=new AtomicBoolean(true);
        private final ArrayBlockingQueue<Call> queue=new ArrayBlockingQueue<>(1);
        @JavascriptInterface public String invoke(String json){
            if(!open.get() || json==null || json.length()>MAX_REPLY_CHARS)return REFUSED;
            var call=new Call(json,new CompletableFuture<>());
            if(!queue.offer(call))return REFUSED;
            try{return call.answer().get(60,TimeUnit.SECONDS);}
            catch(Exception refused){return REFUSED;}
        }
    }
}
