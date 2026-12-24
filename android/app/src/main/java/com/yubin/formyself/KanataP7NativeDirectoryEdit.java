package com.yubin.formyself;

import java.util.Map;

/** Native scoped title mutations, on an already authenticated pinned transaction.
 * No new lease, renderer transport, transaction commit, or production activation. */
final class KanataP7NativeDirectoryEdit {
    enum Kind { WORLD, CONVERSATION }
    enum Statement {
        WORLD_READ("SELECT id,name AS title,revision FROM worlds WHERE id=? AND coalesce(archived,0)=0", false, 1),
        CONVERSATION_READ("SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id WHERE c.world_id=? AND c.id=? AND coalesce(w.archived,0)=0 AND c.type IN ('private','group')", false, 2),
        WORLD_RENAME("UPDATE worlds SET name=?,revision=revision+1 WHERE id=? AND revision=? AND coalesce(archived,0)=0", true, 3),
        CONVERSATION_RENAME("UPDATE conversations SET title=?,revision=revision+1 WHERE world_id=? AND id=? AND revision=? AND type IN ('private','group') AND EXISTS (SELECT 1 FROM worlds w WHERE w.id=conversations.world_id AND coalesce(w.archived,0)=0)", true, 4);
        final String sql; final boolean write; final int arity;
        Statement(String sql, boolean write, int arity) { this.sql=sql; this.write=write; this.arity=arity; }
    }
    interface Transaction {
        Map<String,Object> one(Statement statement,Object... args)throws Exception;
        int execute(Statement statement,Object... args)throws Exception;
    }
    interface Guard { void check()throws Exception; }
    record Entry(String id,String title,long revision) {}
    record Request(Kind kind,String worldId,String conversationId,long expectedRevision,String title) {}
    private KanataP7NativeDirectoryEdit(){}
    private static void require(boolean valid){if(!valid)throw new IllegalStateException("P7_NATIVE_DIRECTORY_EDIT_REFUSED");}
    private static String token(String value,int max){
        KanataP7NativeChatCommand.requireText(value,max);
        require(value.indexOf(0)<0 && value.codePoints().noneMatch(c->c>=0xd800&&c<=0xdfff));
        return value;
    }
    private static boolean edgeSpace(int cp){return Character.isWhitespace(cp)||Character.isSpaceChar(cp)||cp==0xfeff;}
    private static Entry read(Transaction tx,Kind kind,String world,String conversation)throws Exception{
        boolean w=kind==Kind.WORLD;
        var row=w?tx.one(Statement.WORLD_READ,world):tx.one(Statement.CONVERSATION_READ,world,conversation);
        require(row!=null&&(w?world:conversation).equals(row.get("id"))
                &&row.get("title") instanceof String&&row.get("revision") instanceof Long);
        long revision=(Long)row.get("revision");require(revision>0&&revision<=9007199254740991L);
        return new Entry((String)row.get("id"),(String)row.get("title"),revision);
    }
    static Entry inspect(Transaction tx,Guard guard,Kind kind,String world,String conversation)throws Exception{
        require(tx!=null&&guard!=null&&kind!=null);
        token(world,128);
        if(kind==Kind.WORLD)require(conversation==null);
        else token(conversation,128);
        guard.check();var entry=read(tx,kind,world,conversation);
        require(entry.title.length()<=512);
        guard.check();return entry;
    }
    static Entry rename(Transaction tx,Guard guard,Request request)throws Exception{
        require(tx!=null&&guard!=null&&request!=null&&request.kind!=null);
        String world=token(request.worldId,128);
        boolean w=request.kind==Kind.WORLD;
        require(!w||request.conversationId==null);
        String conversation=w?null:token(request.conversationId,128);
        String title=token(request.title,200);
        require(!edgeSpace(title.codePointAt(0))&&!edgeSpace(title.codePointBefore(title.length()))
                &&title.codePoints().noneMatch(Character::isISOControl));
        require(request.expectedRevision>0&&request.expectedRevision<9007199254740991L);
        guard.check();
        var previous=read(tx,request.kind,world,conversation);
        require(previous.revision==request.expectedRevision);
        // Do not consume another revision for a repeated no-op; stale commands still refuse.
        require(!title.equals(previous.title));
        guard.check();
        int affected=w?tx.execute(Statement.WORLD_RENAME,title,world,previous.revision)
                :tx.execute(Statement.CONVERSATION_RENAME,title,world,conversation,previous.revision);
        require(affected==1);
        var current=read(tx,request.kind,world,conversation);
        require(current.revision==previous.revision+1&&current.title.equals(title));
        guard.check();
        return current;
    }
}
