package com.yubin.formyself;

import java.util.Map;

/** Narrow world / actor flags. No renderer SQL, clock, provider, scheduling
 * or permission activation. All mutations are validated on the pinned worker. */
final class KanataP7NativeActivityControl {
    enum Statement {
        OWNER(KanataP7NativeDirectoryEdit.Statement.ATTACH_WORLD_READ.sql,false,1),
        WORLD("SELECT id,revision,time_zone,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled,\n"
              +"  coalesce(archived,0) AS archived FROM worlds WHERE id=?",false,1),
        ACTOR("SELECT id,revision,autonomy_enabled,proactive_enabled FROM character_instances\n"
              +"  WHERE world_id=? AND id=?",false,2),
        ACTOR_CAS("UPDATE character_instances SET autonomy_enabled=?,proactive_enabled=?,revision=revision+1\n"
              +"  WHERE world_id=? AND id=? AND revision=?",true,5),
        WORLD_BARRIER("UPDATE worlds SET revision=revision+1,last_simulated_at=?\n"
              +"  WHERE id=? AND revision=? AND coalesce(archived,0)=0",true,3),
        WORLD_CAS("UPDATE worlds SET autonomy_enabled=?,proactive_enabled=?,notifications_enabled=?,revision=revision+1,last_simulated_at=?\n"
              +"  WHERE id=? AND revision=? AND coalesce(archived,0)=0",true,6),
        CANCEL_ACTOR("UPDATE background_tasks SET state='cancelled',lease_until=0\n"
              +"  WHERE world_id=? AND instance_id=? AND kind='proactive' AND state IN ('pending','running')",true,2),
        CANCEL_WORLD("UPDATE background_tasks SET state='cancelled',lease_until=0 WHERE world_id=? AND kind='proactive' AND state IN ('pending','running')",true,1);
        final String sql;final boolean write;final int arity;
        Statement(String sql,boolean write,int arity){this.sql=sql;this.write=write;this.arity=arity;}
    }
    interface Transaction{Map<String,Object> one(Statement s,Object... args)throws Exception;int execute(Statement s,Object... args)throws Exception;}
    interface Guard{void check()throws Exception;}
    private static final long MAX=9007199254740991L;
    private KanataP7NativeActivityControl(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_ACTIVITY_CONTROL_REFUSED");}
    private static long integer(Map<String,Object> row,String key,long min){Object v=row.get(key);need(v instanceof Long);long n=(Long)v;need(n>=min&&n<=MAX);return n;}
    private static boolean flag(Map<String,Object> row,String key){long n=integer(row,key,0);need(n<=1);return n==1;}
    private static long bit(boolean value){return value?1L:0L;}
    record World(String id,long revision,String timeZone,long watermark,boolean autonomy,boolean proactive,boolean notifications){
        Map<String,Object> wire(){return Map.of("worldId",id,"worldRevision",revision,"timeZone",timeZone,"lastSimulatedAt",watermark,
                "autonomyEnabled",autonomy,"proactiveEnabled",proactive,"notificationsEnabled",notifications);}
        @Override public String toString(){return "ActivityWorld[redacted]";}
    }
    record Actor(String id,long revision,boolean autonomy,boolean proactive){
        Map<String,Object> wire(){return Map.of("id",id,"revision",revision,"autonomyEnabled",autonomy,"proactiveEnabled",proactive);}
        @Override public String toString(){return "ActivityActor[redacted]";}
    }
    record Projection(World world,Actor actor){
        Map<String,Object> wire(){return actor==null?Map.of("world",world.wire()):Map.of("world",world.wire(),"actor",actor.wire());}
    }
    record Receipt(boolean changed,Projection projection){
        Map<String,Object> wire(){return Map.of("changed",changed,"projection",projection.wire());}
    }
    static Projection read(Transaction tx,Guard guard,String world,String actor)throws Exception{
        need(tx!=null&&guard!=null&&world!=null&&world.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
                &&(actor==null||actor.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")));
        guard.check();var owner=tx.one(Statement.OWNER,world);need(owner!=null&&owner.get("identity_id") instanceof String);
        guard.check();var row=tx.one(Statement.WORLD,world);
        need(row!=null&&world.equals(row.get("id"))&&integer(row,"archived",0)==0&&row.get("time_zone") instanceof String);
        String zone=(String)row.get("time_zone");
        need(!zone.isBlank()&&zone.length()<=128&&java.util.Arrays.asList(java.util.TimeZone.getAvailableIDs()).contains(zone));
        var w=new World(world,integer(row,"revision",1),zone,integer(row,"last_simulated_at",0),
                flag(row,"autonomy_enabled"),flag(row,"proactive_enabled"),flag(row,"notifications_enabled"));
        Actor a=null;
        if(actor!=null){guard.check();var ar=tx.one(Statement.ACTOR,world,actor);
            need(ar!=null&&actor.equals(ar.get("id")));
            a=new Actor(actor,integer(ar,"revision",1),flag(ar,"autonomy_enabled"),flag(ar,"proactive_enabled"));}
        guard.check();return new Projection(w,a);
    }
    static Receipt mutate(Transaction tx,Guard guard,KanataP7NativeChatCommand.Request request,long now)throws Exception{
        need(request!=null&&now>=0&&now<=MAX&&request.expectedRevision()>=1&&request.expectedRevision()<MAX);
        boolean actor=request.kind()==KanataP7NativeChatCommand.Kind.SET_ACTOR_ACTIVITY;
        need(actor||request.kind()==KanataP7NativeChatCommand.Kind.SET_WORLD_ACTIVITY);
        need(request.cursor()==null&&request.text()!=null&&request.text().matches(actor?"[01]{2}":"[01]{3}")
                &&(actor?request.conversationId()!=null&&request.payload()!=null:request.conversationId()==null&&request.payload()==null));
        var before=read(tx,guard,request.worldId(),request.conversationId());var w=before.world();
        need(w.revision()==request.expectedRevision());
        boolean autonomy=request.text().charAt(0)=='1',proactive=request.text().charAt(1)=='1';
        Projection expected;
        if(actor){
            var a=before.actor();long revision=Long.parseLong(request.payload());need(a!=null&&revision>=1&&revision<MAX&&a.revision()==revision);
            if(a.autonomy()==autonomy&&a.proactive()==proactive)return new Receipt(false,before);
            long watermark=Math.max(w.watermark(),now);
            guard.check();need(tx.execute(Statement.ACTOR_CAS,bit(autonomy),bit(proactive),w.id(),a.id(),revision)==1);
            guard.check();if(!proactive)need(tx.execute(Statement.CANCEL_ACTOR,w.id(),a.id())>=0);
            guard.check();need(tx.execute(Statement.WORLD_BARRIER,watermark,w.id(),w.revision())==1);
            expected=new Projection(new World(w.id(),w.revision()+1,w.timeZone(),watermark,w.autonomy(),w.proactive(),w.notifications()),
                    new Actor(a.id(),a.revision()+1,autonomy,proactive));
        }else{
            boolean notifications=request.text().charAt(2)=='1';
            if(w.autonomy()==autonomy&&w.proactive()==proactive&&w.notifications()==notifications)return new Receipt(false,before);
            long watermark=w.autonomy()==autonomy?w.watermark():Math.max(w.watermark(),now);
            guard.check();need(tx.execute(Statement.WORLD_CAS,bit(autonomy),bit(proactive),bit(notifications),watermark,w.id(),w.revision())==1);
            guard.check();if(!proactive)need(tx.execute(Statement.CANCEL_WORLD,w.id())>=0);
            expected=new Projection(new World(w.id(),w.revision()+1,w.timeZone(),watermark,autonomy,proactive,notifications),null);
        }
        var after=read(tx,guard,w.id(),request.conversationId());need(expected.equals(after));guard.check();return new Receipt(true,after);
    }
}
