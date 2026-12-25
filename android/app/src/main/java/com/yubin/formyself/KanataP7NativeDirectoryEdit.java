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
        CONVERSATION_RENAME("UPDATE conversations SET title=?,revision=revision+1 WHERE world_id=? AND id=? AND revision=? AND type IN ('private','group') AND EXISTS (SELECT 1 FROM worlds w WHERE w.id=conversations.world_id AND coalesce(w.archived,0)=0)", true, 4),
        OWNER_READ("SELECT user_id FROM dataset_metadata WHERE singleton=1", false, 0),
        WORLD_INSERT("INSERT INTO worlds(id,name,rules,revision,time_zone,created_at,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled,default_chat_mode,archived,identity_id,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)", true, 14),
        IDENTITY_INSERT("INSERT INTO world_identities(world_id,id,user_id,display_name,background,revision,extensions_json) VALUES(?,?,?,?,?,?,?)", true, 7),
        CREATED_WORLD_READ("SELECT w.id,w.name AS title,w.revision FROM worlds w JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.identity_id=i.id AND p.kind='user' AND p.instance_id IS NULL JOIN entity_ids ew ON ew.id=w.id AND ew.table_name='worlds' JOIN entity_ids ei ON ei.id=i.id AND ei.table_name='world_identities' WHERE w.id=? AND i.id=? AND i.user_id=? AND w.name=? AND w.time_zone=? AND w.created_at=? AND w.last_simulated_at=w.created_at AND w.rules='' AND w.revision=1 AND w.autonomy_enabled=0 AND w.proactive_enabled=0 AND w.notifications_enabled=0 AND w.default_chat_mode='daily' AND w.archived=0 AND w.extensions_json='{}' AND i.display_name='旅人' AND i.background='' AND i.revision=1 AND i.extensions_json='{}'", false, 6),
        ATTACH_WORLD_READ("SELECT i.id AS identity_id FROM worlds w JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.kind='user' AND p.identity_id=i.id WHERE w.id=? AND coalesce(w.archived,0)=0 AND i.user_id=(SELECT user_id FROM dataset_metadata WHERE singleton=1)", false, 1),
        ATTACH_CARD_READ("SELECT c.id,v.id AS version_id,substr(json_extract(v.definition_json,'$.name'),1,513) AS title FROM character_cards c JOIN card_versions v ON v.card_id=c.id AND v.id=c.current_version_id WHERE c.id=? AND v.id=? AND c.archived=0 AND json_type(v.definition_json,'$.name')='text'", false, 2),
        INSTANCE_INSERT("INSERT INTO character_instances(world_id,id,card_id,card_version_id,revision,overrides_json,mood,energy,location,autonomy_enabled,proactive_enabled,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", true, 12),
        PRIVATE_INSERT("INSERT INTO conversations(id,world_id,type,title,mode,revision,last_read_at,max_speakers,max_messages,reply_timing_enabled,reply_wait_ms,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)", true, 12),
        MEMBER_INSERT("INSERT INTO conversation_participants(world_id,conversation_id,participant_id,kind,ordinal) VALUES(?,?,?,?,?)", true, 5),
        ATTACHED_READ("SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id JOIN character_instances i ON i.world_id=w.id JOIN participants p ON p.world_id=w.id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id JOIN conversation_participants u ON u.world_id=w.id AND u.conversation_id=c.id AND u.participant_id=w.identity_id AND u.kind='user' AND u.ordinal=0 JOIN conversation_participants a ON a.world_id=w.id AND a.conversation_id=c.id AND a.participant_id=i.id AND a.kind='character' AND a.ordinal=1 JOIN entity_ids ei ON ei.id=i.id AND ei.table_name='character_instances' JOIN entity_ids ec ON ec.id=c.id AND ec.table_name='conversations' WHERE w.id=? AND i.id=? AND c.id=? AND i.card_id=? AND i.card_version_id=? AND c.title=? AND coalesce(w.archived,0)=0 AND i.revision=1 AND i.overrides_json='{}' AND i.mood='平静' AND i.energy=1 AND i.location='' AND i.autonomy_enabled=0 AND i.proactive_enabled=0 AND i.extensions_json='{}' AND c.type='private' AND c.mode='inherit' AND c.revision=1 AND c.last_read_at=0 AND c.max_speakers IS NULL AND c.max_messages IS NULL AND c.reply_timing_enabled IS NULL AND c.reply_wait_ms IS NULL AND c.extensions_json='{}' AND (SELECT count(*) FROM conversation_participants cp WHERE cp.world_id=w.id AND cp.conversation_id=c.id)=2 AND NOT EXISTS(SELECT 1 FROM messages m WHERE m.world_id=w.id AND m.conversation_id=c.id)", false, 6),
        GROUP_ACTOR_READ("SELECT i.id FROM character_instances i JOIN participants p ON p.world_id=i.world_id AND p.id=i.id AND p.kind='character' AND p.instance_id=i.id WHERE i.world_id=? AND i.id=?", false, 2),
        GROUP_CREATED_READ("SELECT c.id,c.title,c.revision FROM conversations c JOIN worlds w ON w.id=c.world_id JOIN entity_ids e ON e.id=c.id AND e.table_name='conversations' JOIN conversation_participants u ON u.world_id=w.id AND u.conversation_id=c.id AND u.participant_id=w.identity_id AND u.kind='user' AND u.ordinal=0 WHERE w.id=? AND c.id=? AND c.title=? AND coalesce(w.archived,0)=0 AND c.type='group' AND c.mode='inherit' AND c.revision=1 AND c.last_read_at=0 AND c.max_speakers IS NULL AND c.max_messages IS NULL AND c.reply_timing_enabled IS NULL AND c.reply_wait_ms IS NULL AND c.extensions_json='{}' AND (SELECT count(*) FROM conversation_participants p WHERE p.world_id=w.id AND p.conversation_id=c.id)=? AND NOT EXISTS(SELECT 1 FROM messages m WHERE m.world_id=w.id AND m.conversation_id=c.id)", false, 4),
        GROUP_MEMBER_READ("SELECT participant_id AS id FROM conversation_participants WHERE world_id=? AND conversation_id=? AND participant_id=? AND kind='character' AND ordinal=?", false, 4);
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
    // Reuses the exact world/identity repository INSERTs and schema-owned
    // entity and participant triggers. IDs and time come from native code, not JS.
    // This routine never inserts dataset_metadata or copies another world's data.
    static Entry createWorld(Transaction tx,Guard guard,String world,String identity,String title,String zone,long now)throws Exception{
        require(tx!=null&&guard!=null&&world!=null&&identity!=null&&!world.equals(identity)
                &&world.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")
                &&identity.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}"));
        title=token(title,200);zone=token(zone,128);
        require(!edgeSpace(title.codePointAt(0))&&!edgeSpace(title.codePointBefore(title.length()))
                &&title.codePoints().noneMatch(Character::isISOControl)
                &&java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(zone)
                &&now>=0&&now<=9007199254740991L);
        guard.check();
        var owner=tx.one(Statement.OWNER_READ);
        require(owner!=null&&owner.get("user_id") instanceof String);
        String user=(String)owner.get("user_id");
        require(user.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));
        guard.check();
        require(tx.execute(Statement.WORLD_INSERT,world,title,"",1L,zone,now,now,0L,0L,0L,"daily",0L,identity,"{}")==1);
        guard.check();
        require(tx.execute(Statement.IDENTITY_INSERT,world,identity,user,"旅人","",1L,"{}")==1);
        guard.check();
        var result=tx.one(Statement.CREATED_WORLD_READ,world,identity,user,title,zone,now);
        require(result!=null&&world.equals(result.get("id"))&&title.equals(result.get("title"))&&Long.valueOf(1).equals(result.get("revision")));
        guard.check();return new Entry(world,title,1);
    }
    // Equivalent to characterRepository.addInstance: new actor and private
    // conversation in the selected active world, with no copied experience.
    // The card version must still be the exact current nonarchived version
    // selected by the user; identity and title are derived inside the transaction.
    static Entry attachCard(Transaction tx,Guard guard,String world,String card,String version,String instance,String conversation)throws Exception{
        require(tx!=null&&guard!=null);
        require(token(world,128).matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"));
        for(String id:new String[]{card,version})require(token(id,200).matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));
        require(instance!=null&&conversation!=null&&!instance.equals(conversation)
                &&instance.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")
                &&conversation.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}"));
        guard.check();
        var owner=tx.one(Statement.ATTACH_WORLD_READ,world);
        require(owner!=null&&owner.get("identity_id") instanceof String);
        String identity=(String)owner.get("identity_id");
        require(identity.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));
        var chosen=tx.one(Statement.ATTACH_CARD_READ,card,version);
        require(chosen!=null&&card.equals(chosen.get("id"))&&version.equals(chosen.get("version_id"))&&chosen.get("title") instanceof String);
        String title=token((String)chosen.get("title"),512);
        guard.check();
        require(tx.execute(Statement.INSTANCE_INSERT,world,instance,card,version,1L,"{}","平静",1L,"",0L,0L,"{}")==1);
        guard.check();
        require(tx.execute(Statement.PRIVATE_INSERT,conversation,world,"private",title,"inherit",1L,0L,null,null,null,null,"{}")==1);
        guard.check();
        require(tx.execute(Statement.MEMBER_INSERT,world,conversation,identity,"user",0L)==1);
        guard.check();
        require(tx.execute(Statement.MEMBER_INSERT,world,conversation,instance,"character",1L)==1);
        guard.check();
        var result=tx.one(Statement.ATTACHED_READ,world,instance,conversation,card,version,title);
        require(result!=null&&conversation.equals(result.get("id"))&&title.equals(result.get("title"))&&Long.valueOf(1).equals(result.get("revision")));
        guard.check();
        return new Entry(conversation,title,1);
    }
    // Same M6 group defaults, identity + chosen same-world actors only.
    // All membership writes are inside the caller's pinned transaction. No
    // historical conversation is edited or copied. The bounded rehearsal
    // request allows at most 50 actors; release policy is unchanged.
    static Entry createGroup(Transaction tx,Guard guard,String world,String title,
            java.util.List<String> actors,String conversation)throws Exception{
        require(tx!=null&&guard!=null&&actors!=null&&actors.size()>=2&&actors.size()<=50
                &&conversation!=null&&conversation.matches("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}"));
        require(token(world,128).matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"));
        title=token(title,200);
        require(!edgeSpace(title.codePointAt(0))&&!edgeSpace(title.codePointBefore(title.length()))
                &&title.codePoints().noneMatch(Character::isISOControl));
        var selected=java.util.List.copyOf(actors);
        require(new java.util.HashSet<>(selected).size()==selected.size());
        guard.check();
        var owner=tx.one(Statement.ATTACH_WORLD_READ,world);
        require(owner!=null&&owner.get("identity_id") instanceof String);
        String identity=(String)owner.get("identity_id");
        require(identity.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")&&!selected.contains(identity));
        for(String id:selected){
            require(token(id,200).matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));
            guard.check();var row=tx.one(Statement.GROUP_ACTOR_READ,world,id);
            require(row!=null&&id.equals(row.get("id")));
        }
        guard.check();
        require(tx.execute(Statement.PRIVATE_INSERT,conversation,world,"group",title,"inherit",1L,0L,null,null,null,null,"{}")==1);
        guard.check();
        require(tx.execute(Statement.MEMBER_INSERT,world,conversation,identity,"user",0L)==1);
        for(int i=0;i<selected.size();i++){
            guard.check();require(tx.execute(Statement.MEMBER_INSERT,world,conversation,selected.get(i),"character",(long)i+1)==1);
        }
        guard.check();var result=tx.one(Statement.GROUP_CREATED_READ,world,conversation,title,(long)selected.size()+1);
        require(result!=null&&conversation.equals(result.get("id"))&&title.equals(result.get("title"))
                &&Long.valueOf(1).equals(result.get("revision")));
        for(int i=0;i<selected.size();i++){
            guard.check();var member=tx.one(Statement.GROUP_MEMBER_READ,world,conversation,selected.get(i),(long)i+1);
            require(member!=null&&selected.get(i).equals(member.get("id")));
        }
        guard.check();return new Entry(conversation,title,1);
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
