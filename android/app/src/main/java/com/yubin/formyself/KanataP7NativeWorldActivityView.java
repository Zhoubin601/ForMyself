package com.yubin.formyself;

import java.util.Map;
import java.util.List;

/** Owner-facing signed native world activity projection. Same fixed SQL as
 * the shared M5 event repository; ordinary mode cannot retrieve hidden rows
 * or raw private scenes. No writes, role context, provider or production grant. */
final class KanataP7NativeWorldActivityView {
    enum Statement{
        OWNER("SELECT i.id FROM worlds w JOIN world_identities i\n" +
            "  ON i.world_id=w.id AND i.id=w.identity_id JOIN dataset_metadata d\n" +
            "  ON d.singleton=1 AND d.user_id=i.user_id WHERE w.id=?",1),
        ORDER("WITH scope(world) AS (VALUES(?)) SELECT 1 AS missing FROM scope WHERE (SELECT count(*) FROM world_events WHERE world_id=scope.world)<>(SELECT count(*) FROM event_array_order WHERE world_id=scope.world) OR (SELECT count(*) FROM world_effects WHERE world_id=scope.world)<>(SELECT count(*) FROM effect_array_order WHERE world_id=scope.world) OR (SELECT count(*) FROM effect_baselines WHERE world_id=scope.world)<>(SELECT count(*) FROM baseline_array_order WHERE world_id=scope.world) LIMIT 1",1),
        ORDINARY("WITH scope(world,identity,before_ordinal) AS (VALUES(?,?,?))\n" +
            "  SELECT e.id,e.status,e.visibility,e.effective_at,e.revision,o.ordinal,\n" +
            "    substr(e.summary,1,2001) AS preview,\n" +
            "    0 AS private_scene,\n" +
            "    0 AS group_scene\n" +
            "  FROM scope JOIN event_array_order o ON o.world_id=scope.world\n" +
            "  JOIN world_events e ON e.world_id=o.world_id AND e.id=o.entity_id\n" +
            "  WHERE (scope.before_ordinal IS NULL OR o.ordinal<scope.before_ordinal)\n" +
            "    AND (e.visibility='public' OR EXISTS(SELECT 1 FROM event_participants p WHERE p.world_id=e.world_id AND p.event_id=e.id AND p.participant_id=scope.identity))\n" +
            "  ORDER BY o.ordinal DESC LIMIT 31",3),
        GOD("WITH scope(world,identity,before_ordinal) AS (VALUES(?,?,?))\n" +
            "  SELECT e.id,e.status,e.visibility,e.effective_at,e.revision,o.ordinal,\n" +
            "    substr(e.summary,1,2001) AS preview,\n" +
            "    EXISTS(SELECT 1 FROM task_result_events r JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id\n" +
            "  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id\n" +
            "  WHERE r.world_id=e.world_id AND r.event_id=e.id AND e.status='committed'\n" +
            "    AND t.kind='world' AND t.state='succeeded' AND json_type(t.metadata_json,'$.social')='object'\n" +
            "    AND c.type='character') AS private_scene,\n" +
            "    EXISTS(SELECT 1 FROM task_result_events r JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id\n" +
            "  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id\n" +
            "  JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id\n" +
            "  WHERE r.world_id=e.world_id AND r.event_id=e.id AND e.status='committed'\n" +
            "    AND t.kind='world' AND t.state='succeeded' AND json_type(t.metadata_json,'$.social')='object'\n" +
            "    AND c.type='group' AND p.kind='user' AND p.participant_id=scope.identity) AS group_scene\n" +
            "  FROM scope JOIN event_array_order o ON o.world_id=scope.world\n" +
            "  JOIN world_events e ON e.world_id=o.world_id AND e.id=o.entity_id\n" +
            "  WHERE (scope.before_ordinal IS NULL OR o.ordinal<scope.before_ordinal)\n" +
            "    \n" +
            "  ORDER BY o.ordinal DESC LIMIT 31",3),
        PRIVATE_SCENE("SELECT t.id,t.conversation_id FROM world_events e JOIN task_result_events r\n" +
            "  ON r.world_id=e.world_id AND r.event_id=e.id\n" +
            "  JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id\n" +
            "  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id\n" +
            "  WHERE e.world_id=? AND e.id=? AND e.status='committed' AND t.kind='world' AND t.state='succeeded'\n" +
            "    AND json_type(t.metadata_json,'$.social')='object' AND c.type='character' LIMIT 2",2),
        GROUP_SCENE("WITH scope(world,identity,event) AS (VALUES(?,?,?))\n" +
            "  SELECT t.id,t.conversation_id FROM scope JOIN world_events e ON e.world_id=scope.world AND e.id=scope.event\n" +
            "  JOIN task_result_events r ON r.world_id=e.world_id AND r.event_id=e.id\n" +
            "  JOIN background_tasks t ON t.world_id=r.world_id AND t.id=r.task_id\n" +
            "  JOIN conversations c ON c.world_id=t.world_id AND c.id=t.conversation_id\n" +
            "  JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id\n" +
            "  WHERE e.status='committed' AND t.kind='world' AND t.state='succeeded'\n" +
            "    AND json_type(t.metadata_json,'$.social')='object' AND c.type='group'\n" +
            "    AND p.kind='user' AND p.participant_id=scope.identity LIMIT 2",3),
        SCENE_MESSAGES("SELECT m.id,substr(m.sender_name_snapshot,1,257) AS sender_name_snapshot,substr(m.content,1,4001) AS preview,m.created_at\n" +
            "  FROM event_sources s JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id AND m.revision=s.message_revision\n" +
            "  JOIN task_sources ts ON ts.world_id=s.world_id AND ts.message_id=s.message_id AND ts.message_revision=s.message_revision\n" +
            "  WHERE s.world_id=? AND s.event_id=? AND ts.task_id=? AND m.conversation_id=?\n" +
            "    AND m.turn_id=ts.task_id AND m.batch_id=ts.task_id AND m.role='assistant' AND m.status='complete' AND coalesce(m.deleted,0)=0\n" +
            "  ORDER BY m.created_at,m.rowid LIMIT 3",4);

        final String sql;final int arity;Statement(String sql,int arity){this.sql=sql;this.arity=arity;}
    }
    interface Tx{List<Map<String,Object>> query(Statement statement,Object... args)throws Exception;}
    interface Guard{void check()throws Exception;}
    private static final long MAX=9007199254740991L;
    private KanataP7NativeWorldActivityView(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_WORLD_ACTIVITY_VIEW_REFUSED");}
    private static String id(Object value,int max){need(value instanceof String);String s=(String)value;
        need(s.length()<=max&&s.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}"));return s;}
    private static long integer(Map<String,Object> row,String key,long min,long max){Object v=row.get(key);need(v instanceof Long);long n=(Long)v;need(n>=min&&n<=max);return n;}
    private static String text(Map<String,Object> row,String key){Object v=row.get(key);need(v instanceof String);return (String)v;}
    static String identity(Tx tx,Guard guard,String world)throws Exception{
        id(world,128);guard.check();var owners=tx.query(Statement.OWNER,world);need(owners.size()==1);
        String identity=id(owners.get(0).get("id"),200);guard.check();need(tx.query(Statement.ORDER,world).isEmpty());guard.check();return identity;
    }
    static Map<String,Object> list(Tx tx,Guard guard,KanataP7NativeChatCommand.Request req)throws Exception{
        need(req!=null&&req.kind()==KanataP7NativeChatCommand.Kind.LIST_WORLD_ACTIVITY&&req.conversationId()==null
            &&req.payload()==null&&req.expectedRevision()==0&&java.util.Set.of("ordinary","god").contains(req.text()));
        String world=req.worldId(),mode=req.text(),identity=identity(tx,guard,world);boolean god="god".equals(mode);
        Long before=req.cursor()==null?null:Long.parseLong(req.cursor());need(before==null||before>=0&&before<=MAX);
        guard.check();var rows=tx.query(god?Statement.GOD:Statement.ORDINARY,world,identity,before);
        need(rows.size()<=31);long last=before==null?MAX+1:before;long cursor=-1;
        var seen=new java.util.HashSet<String>();var entries=new java.util.ArrayList<Map<String,Object>>();
        for(var row:rows){
            String id=id(row.get("id"),200);need(seen.add(id));
            long ordinal=integer(row,"ordinal",0,MAX);need(ordinal<last);last=ordinal;
            if(entries.size()>=30)continue;
            String status=text(row,"status"),visibility=text(row,"visibility"),summary=text(row,"preview");
            need(java.util.Set.of("candidate","committed","revoked","needsReview").contains(status)
                &&java.util.Set.of("public","private","participants").contains(visibility)
                &&summary.codePointCount(0,summary.length())<=2001);
            boolean privateScene=integer(row,"private_scene",0,1)==1,groupScene=integer(row,"group_scene",0,1)==1;
            need(god||!privateScene&&!groupScene);need(!(privateScene&&groupScene));
            boolean truncated=summary.codePointCount(0,summary.length())>2000;
            if(truncated)summary=summary.substring(0,summary.offsetByCodePoints(0,2000));
            entries.add(Map.of("id",id,"status",status,"visibility",visibility,"effectiveAt",integer(row,"effective_at",0,MAX),
                "revision",integer(row,"revision",1,MAX),"summary",summary,"truncated",truncated,"privateScene",privateScene,"groupScene",groupScene));
            cursor=ordinal;
        }
        guard.check();
        return rows.size()>30?Map.of("worldId",world,"mode",mode,"entries",List.copyOf(entries),"before",cursor):
            Map.of("worldId",world,"mode",mode,"entries",List.copyOf(entries));
    }
    static Map<String,Object> scene(Tx tx,Guard guard,KanataP7NativeChatCommand.Request req)throws Exception{
        need(req!=null&&req.kind()==KanataP7NativeChatCommand.Kind.INSPECT_PRIVATE_ACTIVITY_SCENE&&"god".equals(req.text())
            &&req.cursor()==null&&req.payload()==null&&req.expectedRevision()==0);
        String world=req.worldId(),event=id(req.conversationId(),200);identity(tx,guard,world);
        guard.check();var tasks=tx.query(Statement.PRIVATE_SCENE,world,event);need(tasks.size()==1);
        var task=tasks.get(0);String taskId=id(task.get("id"),200),conversation=id(task.get("conversation_id"),200);
        guard.check();var messages=tx.query(Statement.SCENE_MESSAGES,world,event,taskId,conversation);need(messages.size()==2);
        var entries=new java.util.ArrayList<Map<String,Object>>();var seen=new java.util.HashSet<String>();
        for(var row:messages){
            String id=id(row.get("id"),200),sender=text(row,"sender_name_snapshot"),content=text(row,"preview");
            need(seen.add(id)&&sender.codePointCount(0,sender.length())<=256&&content.codePointCount(0,content.length())<=4000);
            entries.add(Map.of("id",id,"senderName",sender,"content",content,"createdAt",integer(row,"created_at",0,MAX)));
        }
        guard.check();return Map.of("worldId",world,"mode","god","eventId",event,"entries",List.copyOf(entries));
    }
    static Map<String,Object> group(Tx tx,Guard guard,KanataP7NativeChatCommand.Request req)throws Exception{
        need(req!=null&&req.kind()==KanataP7NativeChatCommand.Kind.INSPECT_GROUP_ACTIVITY_LINK&&"god".equals(req.text())
            &&req.cursor()==null&&req.payload()==null&&req.expectedRevision()==0);
        String world=req.worldId(),event=id(req.conversationId(),200),identity=identity(tx,guard,world);
        guard.check();var tasks=tx.query(Statement.GROUP_SCENE,world,identity,event);need(tasks.size()==1);
        var task=tasks.get(0);String taskId=id(task.get("id"),200),conversation=id(task.get("conversation_id"),128);
        guard.check();need(tx.query(Statement.SCENE_MESSAGES,world,event,taskId,conversation).size()==2);
        guard.check();return Map.of("worldId",world,"mode","god","eventId",event,"conversationId",conversation);
    }
}
