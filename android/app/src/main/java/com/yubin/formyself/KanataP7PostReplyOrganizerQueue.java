package com.yubin.formyself;

import java.util.ArrayDeque;

/** Worker-confined, bounded one-use receipts from actual committed replies.
 * Renderer can elect only an already-committed source, never a role, actor,
 * prompt or arbitrary organizer result. On lock the volatile queue is cleared;
 * the next actual reply will re-evaluate durable memory policy and sources. */
final class KanataP7PostReplyOrganizerQueue {
    record Scope(String world,String conversation,String source,String actor,String reply){
        Scope{
            for(String id:new String[]{world,conversation,source,actor,reply})
                if(id==null||!id.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"))throw new IllegalArgumentException("P7_POST_REPLY_SCOPE_REFUSED");
        }
        @Override public String toString(){return "PostReplyOrganizerScope[redacted]";}
    }
    record Claim(Scope scope,int remaining){}
    private final ArrayDeque<Scope> pending=new ArrayDeque<>(),seen=new ArrayDeque<>();
    private static boolean matches(Scope scope,String world,String conversation,String source){
        return scope.world.equals(world)&&scope.conversation.equals(conversation)&&scope.source.equals(source);
    }
    void offer(Scope scope){
        if(scope==null)throw new IllegalArgumentException("P7_POST_REPLY_SCOPE_REFUSED");
        if(seen.stream().anyMatch(s->s.reply.equals(scope.reply)))return;
        // If a real source revision produces a different committed reply,
        // replace only an unconsumed older role receipt; fresh policy/rows
        // will be evaluated by native stages. Exact reply IDs never replay.
        pending.removeIf(s->matches(s,scope.world,scope.conversation,scope.source)&&s.actor.equals(scope.actor));
        // The durable history is untouched; the next committed reply can
        // reevaluate an older dropped scope. Never replay ambiguous writes.
        if(pending.size()>=16)pending.removeFirst();
        if(seen.size()>=64)seen.removeFirst();
        seen.addLast(scope);pending.addLast(scope);
    }
    Claim take(String world,String conversation,String source){
        Scope found=null;
        var iterator=pending.iterator();
        while(iterator.hasNext()){
            var candidate=iterator.next();
            if(matches(candidate,world,conversation,source)){found=candidate;iterator.remove();break;}
        }
        if(found==null)return new Claim(null,0);
        int remaining=0;for(var candidate:pending)if(matches(candidate,world,conversation,source))remaining++;
        if(remaining>=8)throw new IllegalStateException("P7_POST_REPLY_SCOPE_REFUSED");
        return new Claim(found,remaining);
    }
    void clear(){pending.clear();seen.clear();}
}
