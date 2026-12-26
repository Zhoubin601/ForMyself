package com.yubin.formyself;

import android.content.Context;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;

/** Native-only signed deferred source and claim lifecycle. Uses the exact
 * existing M2/P7 repository catalog. No renderer registration, background
 * provider, stale prompt, or automatic retry is granted by this foundation. */
final class KanataP7NativeDeferredReply {
    private static final long MAX=9007199254740991L,LEASE=120000L;
    private KanataP7NativeDeferredReply(){}
    enum Action { CLAIM,CLAIM_IMMEDIATE,CANCEL,FINISH_FAILED,FINISH_SUCCEEDED }
    record Pending(String world,String conversation,String id,String source,long sourceRevision,long notBefore,long expiresAt){
        @Override public String toString(){return "P7Deferred[redacted]";}
    }
    record Claim(Pending pending,long leaseUntil,long attempt,boolean immediate){
        Claim(Pending pending,long leaseUntil,long attempt){this(pending,leaseUntil,attempt,false);}
        @Override public String toString(){return "P7DeferredClaim[redacted]";}
    }
    private static IllegalStateException refused(){return new IllegalStateException("P7_DEFERRED_REPLY_REFUSED");}
    private static void need(boolean value){if(!value)throw refused();}
    private static boolean id(Object value){return value instanceof String s&&s.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}");}
    private static long integer(Map<String,Object> row,String key){
        Object value=row.get(key);need(value instanceof Integer||value instanceof Long);long n=((Number)value).longValue();need(n>=0&&n<=MAX);return n;
    }
    static String sourceKey(String source,long revision){return "deferred-reply-v1:"+source+":"+revision;}
    private static String key(Pending p){return sourceKey(p.source(),p.sourceRevision());}
    private static void validate(Pending p){
        need(p!=null&&id(p.world())&&id(p.conversation())&&id(p.id())&&id(p.source())
                &&p.sourceRevision()>=1&&p.sourceRevision()<=MAX&&p.notBefore()>=0&&p.expiresAt()>=p.notBefore()&&p.expiresAt()<=MAX);
    }
    static void chatScope(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
                             String world,String conversation)throws Exception{
        KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
        var row=tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation);
        need(row!=null&&java.util.Set.of("private","group").contains(row.get("type")));guard.check();
    }

    // Only public, bounded status of a scoped task leaves the native worker.
    // checkAt is a display/scheduling hint, never authority to claim.
    record View(String world,String conversation,String status,String source,long checkAt){
        Map<String,Object> wire(){
            return Map.of("worldId",world,"conversationId",conversation,"status",status,"sourceId",source,"checkAt",checkAt);
        }
        @Override public String toString(){return "P7DeferredView[redacted]";}
    }
    static View inspect(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
                        String world,String conversation)throws Exception{
        chatScope(tx,guard,world,conversation);
        var p=pending(tx,guard,world,conversation);
        if(p!=null){
            need("pending".equals(header(tx,p).get("state")));
            guard.check();return new View(world,conversation,"pending",p.source(),p.notBefore());
        }
        var latest=tx.one(KanataP7NativeTurnWrite.Statement.LATEST,world,conversation,"user");
        if(latest==null)return new View(world,conversation,"none","",0);
        need(id(latest.get("id")));String source=(String)latest.get("id");long rev=integer(latest,"revision");
        var prior=tx.one(KanataP7NativeTurnWrite.Statement.PRIOR,world,conversation,sourceKey(source,rev));
        if(prior==null)return new View(world,conversation,"none","",0);
        need(id(prior.get("id")));String task=(String)prior.get("id");
        var raw=tx.one(KanataP7NativeTurnWrite.Statement.DEFERRED_HEADER,world,task);need(raw!=null);
        long due=integer(raw,"not_before");
        var row=header(tx,new Pending(world,conversation,task,source,rev,due,MAX));
        String status=(String)row.get("state");need(java.util.Set.of("running","failed","cancelled","succeeded").contains(status)&&status.equals(prior.get("state")));
        long lease=integer(row,"lease_until");need("running".equals(status)?lease>0:lease==0);
        guard.check();return new View(world,conversation,status,source,lease);
    }

    static Pending pending(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,String world,String conversation)throws Exception{
        chatScope(tx,guard,world,conversation);guard.check();
        var row=tx.one(KanataP7NativeTurnWrite.Statement.PENDING,world,conversation);
        if(row==null)return null;
        need(id(row.get("id"))&&id(row.get("deferred_message_id")));
        var p=new Pending(world,conversation,(String)row.get("id"),(String)row.get("deferred_message_id"),
                integer(row,"deferred_revision"),integer(row,"not_before"),integer(row,"deferred_expires_at"));
        validate(p);guard.check();return p;
    }
    private static boolean liveSource(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Pending p)throws Exception{
        var owner=KanataP7NativeTurnWrite.context(tx,guard,p.world(),p.conversation());
        var latest=tx.one(KanataP7NativeTurnWrite.Statement.LATEST,p.world(),p.conversation(),"user");
        var newest=tx.one(KanataP7NativeTurnWrite.Statement.NEWEST,p.world(),p.conversation());
        return latest!=null&&newest!=null&&p.source().equals(latest.get("id"))&&p.source().equals(newest.get("id"))
                &&integer(latest,"revision")==p.sourceRevision()&&integer(newest,"revision")==p.sourceRevision()
                &&owner.senderId().equals(latest.get("sender_id"))&&"complete".equals(latest.get("status"))
                &&(latest.get("deleted")==null||integer(latest,"deleted")==0);
    }
    // Header and source relation are independently read from the existing
    // bounded catalog so a reclaimed task's old lease cannot be finalized.
    private static Map<String,Object> header(KanataP7NativeTurnWrite.Transaction tx,Pending p)throws Exception{
        var row=tx.one(KanataP7NativeTurnWrite.Statement.DEFERRED_HEADER,p.world(),p.id());
        need(row!=null&&p.world().equals(row.get("world_id"))&&p.id().equals(row.get("id"))&&p.conversation().equals(row.get("conversation_id"))
                &&"reply".equals(row.get("kind"))&&key(p).equals(row.get("idempotency_key"))&&integer(row,"source_revision")==p.sourceRevision()
                &&integer(row,"not_before")==p.notBefore()&&integer(row,"has_reply")==1&&integer(row,"source_count")==1);
        var link=tx.one(KanataP7NativeTurnWrite.Statement.DEFERRED_LINK,p.world(),p.id(),"",2L);
        need(link!=null&&p.source().equals(link.get("id"))&&integer(link,"revision")==p.sourceRevision());
        return row;
    }
    private static boolean state(KanataP7NativeTurnWrite.Transaction tx,Pending p,String expected)throws Exception{
        var row=tx.one(KanataP7NativeTurnWrite.Statement.PRIOR,p.world(),p.conversation(),key(p));
        return row!=null&&p.id().equals(row.get("id"))&&expected.equals(row.get("state"))
                &&expected.equals(header(tx,p).get("state"));
    }
    private static void abandon(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Pending p)throws Exception{
        guard.check();need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_ABANDON,p.world(),p.conversation(),p.id())==1);
        need(state(tx,p,"cancelled"));guard.check();
    }
    static boolean cancel(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Pending expected)throws Exception{
        validate(expected);need(expected.equals(pending(tx,guard,expected.world(),expected.conversation())));
        abandon(tx,guard,expected);return true;
    }
    // Clock is supplied by the native worker; the pure transaction method can
    // be exercised with fixed synthetic time. Never claim before due, never
    // reselect a running or expired lease, never dispatch a superseded source.
    static Claim claim(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Pending expected,long now)throws Exception{
        validate(expected);need(now>=0&&now<=MAX-LEASE);
        KanataP7NativeTurnWrite.context(tx,guard,expected.world(),expected.conversation());
        guard.check();tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_EXPIRE_LEASE,expected.world(),expected.conversation(),now);
        var current=pending(tx,guard,expected.world(),expected.conversation());
        if(!expected.equals(current))return null;
        if(current.expiresAt()<now||!liveSource(tx,guard,current)){abandon(tx,guard,current);return null;}
        if(current.notBefore()>now)return null;
        var prior=header(tx,current);long attempt=integer(prior,"attempt");need(attempt<MAX&&"pending".equals(prior.get("state")));
        guard.check();long until=now+LEASE;
        need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_CLAIM,until,current.world(),current.conversation(),current.id())==1);
        var after=header(tx,current);
        need("running".equals(after.get("state"))&&integer(after,"lease_until")==until&&integer(after,"attempt")==attempt+1);
        guard.check();return new Claim(current,until,attempt+1);
    }
    // Explicit "reply now" is not an accelerated automatic job: the
    // original pending task is cancelled by exact CAS and only this native
    // foreground worker retains the one-use new reply authority. A fresh
    // process sees cancelled, never independently replays it.
    static Claim claimImmediate(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
                                Pending expected,long now)throws Exception{
        validate(expected);need(now>=0&&now<=MAX-LEASE);
        chatScope(tx,guard,expected.world(),expected.conversation());
        var current=pending(tx,guard,expected.world(),expected.conversation());
        if(!expected.equals(current))return null;
        if(current.expiresAt()<now||!liveSource(tx,guard,current)){abandon(tx,guard,current);return null;}
        var before=header(tx,current);long attempt=integer(before,"attempt");
        need("pending".equals(before.get("state"))&&attempt<MAX);
        // Count this exact explicit claim even though the prior waiting task
        // ends cancelled. The two writes share one transaction, so a later
        // reschedule/cancellation cannot resurrect the old claim identity.
        guard.check();long until=now+LEASE;
        need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_CLAIM,until,current.world(),current.conversation(),current.id())==1);
        var running=header(tx,current);need("running".equals(running.get("state"))&&integer(running,"attempt")==attempt+1
                &&integer(running,"lease_until")==until);
        guard.check();need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_FINISH,"cancelled","",current.world(),current.conversation(),current.id())==1);
        var after=header(tx,current);need("cancelled".equals(after.get("state"))&&integer(after,"attempt")==attempt+1&&integer(after,"lease_until")==0);
        guard.check();return new Claim(current,until,attempt+1,true);
    }
    private static boolean currentClaimRow(Map<String,Object> row,Claim claim){
        return (claim.immediate()?"cancelled":"running").equals(row.get("state"))
                &&integer(row,"lease_until")== (claim.immediate()?0:claim.leaseUntil())
                &&integer(row,"attempt")==claim.attempt();
    }

    // A claimed deferred source cannot be prepared or dispatched by an
    // unrelated native reply. The original attempt/lease, source, scope, due
    // and foreground worker must remain current at each protected boundary.
    static void requireRunning(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
                               Claim claim,String world,String conversation,String source,long revision,long now)throws Exception{
        need(claim!=null&&claim.attempt()>0&&claim.attempt()<=MAX&&now>=0&&now<=MAX);
        var p=claim.pending();validate(p);
        need(p.world().equals(world)&&p.conversation().equals(conversation)&&p.source().equals(source)&&p.sourceRevision()==revision
                &&(claim.immediate()||p.notBefore()<=now)&&p.expiresAt()>=now&&claim.leaseUntil()>now&&claim.leaseUntil()<=MAX&&liveSource(tx,guard,p));
        var row=header(tx,p);
        need(currentClaimRow(row,claim));
        guard.check();
    }
    // Group speakers commit one at a time. The signed group plan separately
    // verifies the entire completed prefix; this rechecks the claimed task,
    // original user source, and actual last linked reply, not a renderer ID.
    static void requireGroupClaim(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,
                                  Claim claim,String world,String conversation,String source,long revision,String expectedNewest,long now)throws Exception{
        need(claim!=null&&claim.attempt()>0&&claim.attempt()<=MAX&&now>=0&&now<=MAX);
        var p=claim.pending();validate(p);
        need(p.world().equals(world)&&p.conversation().equals(conversation)&&p.source().equals(source)&&p.sourceRevision()==revision
                &&(claim.immediate()||p.notBefore()<=now)&&p.expiresAt()>=now&&claim.leaseUntil()>now&&claim.leaseUntil()<=MAX);
        var owner=KanataP7NativeTurnWrite.context(tx,guard,world,conversation);
        var conv=tx.one(KanataP7NativeTurnWrite.Statement.CONVERSATION,world,conversation);
        var latest=tx.one(KanataP7NativeTurnWrite.Statement.LATEST,world,conversation,"user");
        var newest=tx.one(KanataP7NativeTurnWrite.Statement.NEWEST,world,conversation);
        var original=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,source);
        need(conv!=null&&"group".equals(conv.get("type"))&&latest!=null&&newest!=null&&original!=null
                &&source.equals(latest.get("id"))&&revision==integer(latest,"revision")&&owner.senderId().equals(latest.get("sender_id"))
                &&expectedNewest.equals(newest.get("id"))&&"complete".equals(newest.get("status"))
                &&(newest.get("deleted")==null||integer(newest,"deleted")==0)
                &&source.equals(original.get("id"))&&world.equals(original.get("world_id"))&&conversation.equals(original.get("conversation_id"))
                &&"user".equals(original.get("role"))&&"user".equals(original.get("sender_type"))&&owner.senderId().equals(original.get("sender_id"))
                &&revision==integer(original,"revision")&&"complete".equals(original.get("status"))
                &&(original.get("deleted")==null||integer(original,"deleted")==0)&&id(original.get("turn_id")));
        if(expectedNewest.equals(source))need(integer(newest,"revision")==revision);
        else{
            var last=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,conversation,expectedNewest);
            need(last!=null&&expectedNewest.equals(last.get("id"))&&world.equals(last.get("world_id"))&&conversation.equals(last.get("conversation_id"))
                    &&"assistant".equals(last.get("role"))&&"character".equals(last.get("sender_type"))&&"complete".equals(last.get("status"))
                    &&(last.get("deleted")==null||integer(last,"deleted")==0)&&source.equals(last.get("reply_to_message_id"))
                    &&revision==integer(last,"reply_to_revision")&&original.get("turn_id").equals(last.get("turn_id"))
                    &&integer(last,"revision")==integer(newest,"revision"));
        }
        need(currentClaimRow(header(tx,p),claim));guard.check();
    }

    // Native-only task terminal. A successful claim MUST have an actual
    // written assistant row linked to the exact source/revision; renderer
    // text, a predicted ID, or an uncompleted attempt is insufficient.
    static void finish(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Claim claim,boolean success,String reply)throws Exception{
        finish(tx,guard,claim,success,reply,System.currentTimeMillis());
    }
    static void finish(KanataP7NativeTurnWrite.Transaction tx,KanataP7NativeTurnWrite.Guard guard,Claim claim,boolean success,String reply,long now)throws Exception{
        need(claim!=null&&claim.leaseUntil()>=0&&claim.leaseUntil()<=MAX&&claim.attempt()>0&&claim.attempt()<=MAX);
        var p=claim.pending();validate(p);chatScope(tx,guard,p.world(),p.conversation());
        var running=header(tx,p);
        need(currentClaimRow(running,claim));
        if(success){
            need(id(reply)&&now>=0&&(claim.immediate()||now>=p.notBefore())&&now<=p.expiresAt()&&now<claim.leaseUntil());
            var source=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,p.world(),p.conversation(),p.source());
            var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,p.world(),p.conversation(),reply);
            need(source!=null&&p.source().equals(source.get("id"))&&p.world().equals(source.get("world_id"))
                    &&p.conversation().equals(source.get("conversation_id"))&&"user".equals(source.get("role"))
                    &&integer(source,"revision")==p.sourceRevision()&&"complete".equals(source.get("status"))
                    &&(source.get("deleted")==null||integer(source,"deleted")==0)&&id(source.get("turn_id")));
            need(row!=null&&reply.equals(row.get("id"))&&"assistant".equals(row.get("role"))&&"complete".equals(row.get("status"))
                    &&p.world().equals(row.get("world_id"))&&p.conversation().equals(row.get("conversation_id"))
                    &&"character".equals(row.get("sender_type"))&&source.get("turn_id").equals(row.get("turn_id"))
                    &&p.source().equals(row.get("reply_to_message_id"))&&integer(row,"reply_to_revision")==p.sourceRevision()
                    &&(row.get("deleted")==null||integer(row,"deleted")==0));
        }else need(reply==null);
        // Immediate override's old pending task deliberately remains
        // cancelled, exactly as the repository's explicit manual reply rule.
        if(claim.immediate()){guard.check();return;}
        guard.check();String terminal=success?"succeeded":"failed";
        need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_FINISH,terminal,success?"":"DEFERRED_REPLY_FAILED",p.world(),p.conversation(),p.id())==1);
        var after=header(tx,p);need(terminal.equals(after.get("state"))&&integer(after,"lease_until")==0&&integer(after,"attempt")==claim.attempt());guard.check();
    }
    static final class FailureWrite implements KanataP7NativeScopedWrite{
        private final KanataP7NativePrivateReply.Plan plan;
        private final java.util.function.BooleanSupplier current;
        FailureWrite(KanataP7NativePrivateReply.Plan plan,java.util.function.BooleanSupplier current){
            need(plan!=null&&plan.deferredClaim()!=null&&current!=null);
            this.plan=plan;this.current=current;
        }
        KanataP7NativePrivateReply.Plan plan(){return plan;}
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&current.getAsBoolean());
            finish(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,plan.deferredClaim(),false,null);
        }
    }
    static final class GroupFailureWrite implements KanataP7NativeScopedWrite{
        private final KanataP7NativeReplyContextRehearsal.GroupFixtureWrite selected;
        private final java.util.function.BooleanSupplier current;
        GroupFailureWrite(KanataP7NativeReplyContextRehearsal.GroupFixtureWrite selected,java.util.function.BooleanSupplier current){
            need(selected!=null&&selected.deferredClaim()!=null&&current!=null);
            this.selected=selected;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&current.getAsBoolean());
            finish(KanataP7NativeTurnSqlTransaction.bind(db,catalog),guard,selected.deferredClaim(),false,null);
        }
    }
    static final class ExpireWrite implements KanataP7NativeScopedWrite{
        private final String world,conversation;
        private final View expected;
        private final java.util.function.BooleanSupplier current;
        ExpireWrite(View expected,java.util.function.BooleanSupplier current){
            need(expected!=null&&"running".equals(expected.status())&&id(expected.source())&&current!=null);
            this.world=expected.world();this.conversation=expected.conversation();this.expected=expected;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&current.getAsBoolean());
            var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);
            long now=System.currentTimeMillis();
            need(expected.equals(inspect(tx,guard,world,conversation))&&expected.checkAt()<=now);
            guard.check();need(tx.execute(KanataP7NativeTurnWrite.Statement.DEFERRED_EXPIRE_LEASE,world,conversation,now)>=1);
            var after=inspect(tx,guard,world,conversation);
            need("failed".equals(after.status())&&expected.source().equals(after.source()));guard.check();
        }
    }

    static final class SourceWrite implements KanataP7NativeScopedWrite{
        private final String world,conversation,text;
        private final long delayMs;
        private final java.util.function.BooleanSupplier current;
        private KanataP7NativeTurnWrite.Receipt receipt;
        SourceWrite(String world,String conversation,String text,long delayMs,java.util.function.BooleanSupplier current){
            need(id(world)&&id(conversation)&&text!=null&&delayMs>=1000&&delayMs<=30000&&current!=null);
            this.world=world;this.conversation=conversation;this.text=text;this.delayMs=delayMs;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&receipt==null&&current.getAsBoolean());
            var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);
            chatScope(tx,guard,world,conversation);
            receipt=KanataP7NativeTurnWrite.saveFreshDeferred(tx,guard,world,conversation,text,delayMs);
        }
        KanataP7NativeTurnWrite.Receipt receipt(){need(receipt!=null);return receipt;}
    }
    static final class ActionWrite implements KanataP7NativeScopedWrite{
        private final Action action;
        private final Pending expected;
        private final Claim ownedClaim;
        private final String reply;
        private final java.util.function.BooleanSupplier current;
        private boolean applied;
        private Claim claimed;
        ActionWrite(Action action,Pending expected,Claim ownedClaim,String reply,java.util.function.BooleanSupplier current){
            need(action!=null&&current!=null);
            if(action==Action.CLAIM||action==Action.CLAIM_IMMEDIATE||action==Action.CANCEL){validate(expected);need(ownedClaim==null&&reply==null);}
            else{need(expected==null&&ownedClaim!=null);validate(ownedClaim.pending());need(action==Action.FINISH_SUCCEEDED?id(reply):reply==null);}
            this.action=action;this.expected=expected;this.ownedClaim=ownedClaim;this.reply=reply;this.current=current;
        }
        @Override public java.util.function.BooleanSupplier current(){return current;}
        @Override public void record(Context context,SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard)throws Exception{
            need((BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL||KanataP7NativeChatPlugin.productBuild(context))&&context!=null&&"com.yubin.formyself".equals(context.getPackageName())&&!applied&&current.getAsBoolean());
            var tx=KanataP7NativeTurnSqlTransaction.bind(db,catalog);
            switch(action){
                case CLAIM -> claimed=claim(tx,guard,expected,System.currentTimeMillis());
                case CLAIM_IMMEDIATE -> claimed=claimImmediate(tx,guard,expected,System.currentTimeMillis());
                case CANCEL -> cancel(tx,guard,expected);
                case FINISH_FAILED,FINISH_SUCCEEDED -> finish(tx,guard,ownedClaim,action==Action.FINISH_SUCCEEDED,reply);
            }
            applied=true;
        }
        Claim claimed(){need(applied&&(action==Action.CLAIM||action==Action.CLAIM_IMMEDIATE));return claimed;}
        boolean applied(){return applied;}
    }
}
