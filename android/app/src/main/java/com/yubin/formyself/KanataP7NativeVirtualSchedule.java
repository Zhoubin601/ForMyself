package com.yubin.formyself;

import java.util.Map;
import java.util.List;

/** Signed narrow actor schedule editor using exact M5 SQLite statements.
 * It never trusts renderer clock, identity, SQL or sibling schedule data. */
final class KanataP7NativeVirtualSchedule {
    enum Statement{
        LIST("SELECT id,revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id>? ORDER BY id LIMIT ?",false,4),
        ONE("SELECT id,revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id=?",false,3),
        DAYS("SELECT day FROM virtual_schedule_days WHERE world_id=? AND schedule_id=? ORDER BY day",false,2),
        COUNT("SELECT count(*) AS count FROM virtual_schedules WHERE world_id=?",false,1),
        OVERLAP("SELECT 1 AS conflict FROM virtual_schedules s JOIN virtual_schedule_days d\n"
            +"  ON d.world_id=s.world_id AND d.schedule_id=s.id WHERE s.world_id=? AND s.instance_id=? AND s.id<>? AND d.day=?\n"
            +"  AND s.start_minute<? AND ?<s.end_minute LIMIT 1",false,6),
        INSERT("INSERT INTO virtual_schedules(world_id,id,instance_id,start_minute,end_minute,location,activity,resting,revision,extensions_json) VALUES(?,?,?,?,?,?,?,?,?,?)",true,10),
        UPDATE("UPDATE virtual_schedules SET start_minute=?,end_minute=?,location=?,activity=?,resting=?,revision=revision+1\n"
            +"  WHERE world_id=? AND instance_id=? AND id=? AND revision=?",true,9),
        CLEAR_DAYS("DELETE FROM virtual_schedule_days WHERE world_id=? AND schedule_id=?",true,2),
        ADD_DAY("INSERT INTO virtual_schedule_days(world_id,schedule_id,day) VALUES(?,?,?)",true,3),
        DELETE("DELETE FROM virtual_schedules WHERE world_id=? AND instance_id=? AND id=? AND revision=?",true,4);
        final String sql;final boolean write;final int arity;
        Statement(String sql,boolean write,int arity){this.sql=sql;this.write=write;this.arity=arity;}
    }
    interface Tx{
        List<Map<String,Object>> query(Statement s,Object... args)throws Exception;
        int execute(Statement s,Object... args)throws Exception;
        KanataP7NativeActivityControl.Projection scope(String world,String actor)throws Exception;
        void advance(String world,long revision,long watermark)throws Exception;
    }
    interface Guard{void check()throws Exception;}
    private static final long MAX=9007199254740991L;
    private KanataP7NativeVirtualSchedule(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_VIRTUAL_SCHEDULE_CONTROL_REFUSED");}
    private static boolean id(String value){return value!=null&&value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}");}
    private static long integer(Map<String,Object> row,String key,long min,long max){Object v=row.get(key);need(v instanceof Long);long n=(Long)v;need(n>=min&&n<=max);return n;}
    private static String field(Object v){need(v instanceof String);String text=KanataP7NativeChatCommand.requireText(v,200);need(text.indexOf(0)<0&&text.codePoints().noneMatch(cp->cp>=0xd800&&cp<=0xdfff));return text;}
    record Fields(long mask,long start,long end,String location,String activity,boolean resting){
        Fields{need(mask>=1&&mask<=127&&start>=0&&start<1440&&end>start&&end<=1440);field(location);field(activity);}
        @Override public String toString(){return "ScheduleFields[redacted]";}
    }
    record Item(String id,long revision,Fields fields){
        Map<String,Object> wire(){return Map.of("id",id,"revision",revision,"daysMask",fields.mask(),"startMinute",fields.start(),"endMinute",fields.end(),
            "location",fields.location(),"activity",fields.activity(),"resting",fields.resting());}
        @Override public String toString(){return "ScheduleItem[redacted]";}
    }
    record Page(String world,String actor,long worldRevision,List<Item> entries,String cursor){
        Map<String,Object> wire(){var rows=new java.util.ArrayList<Map<String,Object>>();for(var entry:entries)rows.add(entry.wire());return cursor==null?Map.of("worldId",world,"actorId",actor,"worldRevision",worldRevision,"entries",rows):
                Map.of("worldId",world,"actorId",actor,"worldRevision",worldRevision,"entries",rows,"cursor",cursor);}
    }
    record Receipt(boolean changed,String world,String actor,long worldRevision,Item item,String deletedId){
        Map<String,Object> wire(){need((item==null)!=(deletedId==null));return item!=null?Map.of("changed",changed,"worldId",world,"actorId",actor,"worldRevision",worldRevision,"item",item.wire()):
                Map.of("changed",changed,"worldId",world,"actorId",actor,"worldRevision",worldRevision,"deletedId",deletedId);}
    }
    private static Item projection(Tx tx,Guard guard,String world,Map<String,Object> row)throws Exception{
        need(row.get("id") instanceof String&&id((String)row.get("id")));String schedule=(String)row.get("id");
        guard.check();var days=tx.query(Statement.DAYS,world,schedule);need(days.size()>=1&&days.size()<=7);
        long mask=0;for(var day:days){long bit=1L<<(integer(day,"day",1,7)-1);need((mask&bit)==0);mask|=bit;}
        return new Item(schedule,integer(row,"revision",1,MAX),new Fields(mask,integer(row,"start_minute",0,1439),integer(row,"end_minute",1,1440),
                field(row.get("location")),field(row.get("activity")),integer(row,"resting",0,1)==1));
    }
    private static Item one(Tx tx,Guard guard,String world,String actor,String schedule)throws Exception{
        guard.check();var rows=tx.query(Statement.ONE,world,actor,schedule);need(rows.size()==1);
        var item=projection(tx,guard,world,rows.get(0));need(schedule.equals(item.id()));return item;
    }
    static Page list(Tx tx,Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.LIST_ACTOR_SCHEDULES&&request.conversationId()!=null
            &&request.text()==null&&request.payload()==null&&request.expectedRevision()==0&&(request.cursor()==null||id(request.cursor())));
        String world=request.worldId(),actor=request.conversationId();guard.check();var scope=tx.scope(world,actor);
        guard.check();var rows=tx.query(Statement.LIST,world,actor,request.cursor()==null?"":request.cursor(),51L);need(rows.size()<=51);
        var entries=new java.util.ArrayList<Item>();String last=request.cursor()==null?"":request.cursor();
        for(var row:rows.subList(0,Math.min(50,rows.size()))){var entry=projection(tx,guard,world,row);need(entry.id().compareTo(last)>0);last=entry.id();entries.add(entry);}
        guard.check();return new Page(world,actor,scope.world().revision(),List.copyOf(entries),rows.size()==51?last:null);
    }
    static Map<String,Object> inspect(Tx tx,Guard guard,KanataP7NativeChatCommand.Request request)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.INSPECT_ACTOR_SCHEDULE&&request.conversationId()!=null
            &&request.text()==null&&request.payload()==null&&request.expectedRevision()==0&&id(request.cursor()));
        String world=request.worldId(),actor=request.conversationId();guard.check();var scope=tx.scope(world,actor);
        guard.check();var rows=tx.query(Statement.ONE,world,actor,request.cursor());need(rows.size()<=1);
        var data=new java.util.LinkedHashMap<String,Object>();data.put("worldId",world);data.put("actorId",actor);
        data.put("worldRevision",scope.world().revision());
        Item item=rows.isEmpty()?null:projection(tx,guard,world,rows.get(0));need(item==null||request.cursor().equals(item.id()));
        data.put("present",item!=null);if(item!=null)data.put("item",item.wire());
        guard.check();return Map.copyOf(data);
    }
    static Receipt mutate(Tx tx,Guard guard,KanataP7NativeChatCommand.Request request,long now,java.util.function.Supplier<String> nativeId)throws Exception{
        need(request!=null&&request.conversationId()!=null&&request.expectedRevision()>=1&&request.expectedRevision()<MAX&&now>=0&&now<=MAX&&nativeId!=null);
        boolean create=request.kind()==KanataP7NativeChatCommand.Kind.CREATE_ACTOR_SCHEDULE,delete=request.kind()==KanataP7NativeChatCommand.Kind.DELETE_ACTOR_SCHEDULE;
        need(create||delete||request.kind()==KanataP7NativeChatCommand.Kind.EDIT_ACTOR_SCHEDULE);
        need(create?request.cursor()==null:id(request.cursor()));
        String world=request.worldId(),actor=request.conversationId();
        guard.check();var scope=tx.scope(world,actor);need(scope.world().revision()==request.expectedRevision());
        String schedule=create?nativeId.get():request.cursor();need(id(schedule));
        Fields fields=null;long sr;
        if(delete){need(request.payload()==null&&request.text()!=null);sr=Long.parseLong(request.text());}
        else{
            need(request.text()!=null&&request.text().matches("[0-9]+,[0-9]+,[0-9]+,[01],[0-9]+")&&request.payload()!=null);
            String[] parts=request.text().split(",",-1);String value=request.payload();int separator=value.indexOf(0);
            need(separator>0&&separator==value.lastIndexOf(0)&&separator<value.length()-1);
            fields=new Fields(Long.parseLong(parts[0]),Long.parseLong(parts[1]),Long.parseLong(parts[2]),
                    value.substring(0,separator),value.substring(separator+1),"1".equals(parts[3]));sr=Long.parseLong(parts[4]);
        }
        need(create?sr==0:sr>=1&&sr<MAX);
        Item prior=create?null:one(tx,guard,world,actor,schedule);need(create||prior.revision()==sr);
        if(!create&&!delete&&prior.fields().equals(fields)){guard.check();return new Receipt(false,world,actor,scope.world().revision(),prior,null);}
        if(create){guard.check();var count=tx.query(Statement.COUNT,world);need(count.size()==1&&integer(count.get(0),"count",0,1000)<1000);}
        if(!delete){
            for(long day=1;day<=7;day++)if((fields.mask()&(1L<<(day-1)))!=0){
                guard.check();need(tx.query(Statement.OVERLAP,world,actor,schedule,day,fields.end(),fields.start()).isEmpty());
            }
            guard.check();if(create)need(tx.execute(Statement.INSERT,world,schedule,actor,fields.start(),fields.end(),fields.location(),fields.activity(),fields.resting()?1L:0L,1L,"{}")==1);
            else{
                need(tx.execute(Statement.UPDATE,fields.start(),fields.end(),fields.location(),fields.activity(),fields.resting()?1L:0L,world,actor,schedule,sr)==1);
                guard.check();need(tx.execute(Statement.CLEAR_DAYS,world,schedule)>=1);
            }
            for(long day=1;day<=7;day++)if((fields.mask()&(1L<<(day-1)))!=0){guard.check();need(tx.execute(Statement.ADD_DAY,world,schedule,day)==1);}
        }else{
            guard.check();need(tx.execute(Statement.CLEAR_DAYS,world,schedule)>=1);
            guard.check();need(tx.execute(Statement.DELETE,world,actor,schedule,sr)==1);
        }
        guard.check();long watermark=Math.max(now,scope.world().watermark());tx.advance(world,scope.world().revision(),watermark);
        guard.check();var after=tx.scope(world,actor);
        var w=scope.world();var expectedWorld=new KanataP7NativeActivityControl.World(world,w.revision()+1,w.timeZone(),watermark,w.autonomy(),w.proactive(),w.notifications());
        need(expectedWorld.equals(after.world())&&scope.actor().equals(after.actor()));
        if(delete){
            guard.check();need(tx.query(Statement.ONE,world,actor,schedule).isEmpty()&&tx.query(Statement.DAYS,world,schedule).isEmpty());
            guard.check();return new Receipt(true,world,actor,after.world().revision(),null,schedule);
        }
        Item item=one(tx,guard,world,actor,schedule);need(item.revision()==(create?1:sr+1)&&item.fields().equals(fields));
        guard.check();return new Receipt(true,world,actor,after.world().revision(),item,null);
    }
}
