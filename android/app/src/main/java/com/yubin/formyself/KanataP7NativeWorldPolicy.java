package com.yubin.formyself;

import java.util.Map;

/** Exact signed activity policy-only control. No provider/notification/simulation
 * execution, no renderer clock and no rewrite of role flags or schedules. */
final class KanataP7NativeWorldPolicy {
    enum Statement{
        READ("SELECT revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel FROM autonomy_policies WHERE world_id=?",false,1),
        INSERT("INSERT INTO autonomy_policies(world_id,revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel,extensions_json) VALUES(?,?,?,?,?,?,?,?,?)",true,9),
        UPDATE("UPDATE autonomy_policies SET daily_dialogue_limit=?,max_catch_up_hours=?,freedom=?,quiet_start_minute=?,quiet_end_minute=?,social_channel=?,revision=revision+1\n"
            +"  WHERE world_id=? AND revision=?",true,8);
        final String sql;final boolean write;final int arity;
        Statement(String sql,boolean write,int arity){this.sql=sql;this.write=write;this.arity=arity;}
    }
    interface Tx{
        Map<String,Object> one(Statement s,Object... args)throws Exception;
        int execute(Statement s,Object... args)throws Exception;
        KanataP7NativeActivityControl.World world(String id)throws Exception;
        void advance(String id,long revision,long watermark)throws Exception;
    }
    interface Guard{void check()throws Exception;}
    private static final long MAX=9007199254740991L;
    private KanataP7NativeWorldPolicy(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_WORLD_POLICY_CONTROL_REFUSED");}
    private static long integer(Map<String,Object> row,String key,long min,long max){Object v=row.get(key);need(v instanceof Long);long n=(Long)v;need(n>=min&&n<=max);return n;}
    record Fields(long daily,long catchup,String freedom,long quietStart,long quietEnd,String channel){
        Fields{need(daily>=0&&daily<=4&&catchup>=1&&catchup<=24&&quietStart>=0&&quietStart<=1439&&quietEnd>=0&&quietEnd<=1439
            &&java.util.Set.of("strict","standard","free","unrestricted").contains(freedom)&&java.util.Set.of("private","group").contains(channel));}
        Map<String,Object> wire(){return Map.of("dailyDialogueLimit",daily,"maxCatchUpHours",catchup,"freedom",freedom,"quietStartMinute",quietStart,"quietEndMinute",quietEnd,"socialChannel",channel);}
    }
    static final Fields DEFAULT=new Fields(0,3,"strict",1320,480,"private");
    record Projection(KanataP7NativeActivityControl.World world,long policyRevision,boolean persisted,Fields fields){
        Map<String,Object> wire(){return Map.of("world",world.wire(),"policyRevision",policyRevision,"persisted",persisted,"fields",fields.wire());}
    }
    record Receipt(boolean changed,Projection projection){
        Map<String,Object> wire(){return Map.of("changed",changed,"projection",projection.wire());}
    }
    static Projection read(Tx tx,Guard guard,String worldId)throws Exception{
        guard.check();var world=tx.world(worldId);need(worldId.equals(world.id()));
        guard.check();var row=tx.one(Statement.READ,worldId);
        if(row==null){guard.check();return new Projection(world,1,false,DEFAULT);}
        var freedom=row.get("freedom");var channel=row.get("social_channel");
        need(freedom instanceof String&&(channel==null||channel instanceof String));
        var fields=new Fields(integer(row,"daily_dialogue_limit",0,4),integer(row,"max_catch_up_hours",1,24),(String)freedom,
            integer(row,"quiet_start_minute",0,1439),integer(row,"quiet_end_minute",0,1439),channel==null?"private":(String)channel);
        guard.check();return new Projection(world,integer(row,"revision",1,MAX),true,fields);
    }
    static Receipt mutate(Tx tx,Guard guard,KanataP7NativeChatCommand.Request request,long now)throws Exception{
        need(request!=null&&request.kind()==KanataP7NativeChatCommand.Kind.SET_WORLD_POLICY&&request.conversationId()==null
            &&request.cursor()==null&&request.expectedRevision()>=1&&request.expectedRevision()<MAX&&request.text()!=null
            &&request.text().matches("[0-9]+,[0-9]+,[0-9]+,[0-9]+,[0-9]+")&&request.payload()!=null&&now>=0&&now<=MAX);
        String[] nums=request.text().split(",",-1),text=request.payload().split(",",-1);need(text.length==2);
        var fields=new Fields(Long.parseLong(nums[0]),Long.parseLong(nums[1]),text[0],Long.parseLong(nums[2]),Long.parseLong(nums[3]),text[1]);
        long revision=Long.parseLong(nums[4]);need(revision>=1&&revision<MAX);
        var before=read(tx,guard,request.worldId());var w=before.world();
        need(w.revision()==request.expectedRevision()&&before.policyRevision()==revision);
        if(before.fields().equals(fields)){guard.check();return new Receipt(false,before);}
        guard.check();
        if(before.persisted())need(tx.execute(Statement.UPDATE,fields.daily(),fields.catchup(),fields.freedom(),fields.quietStart(),fields.quietEnd(),fields.channel(),w.id(),revision)==1);
        else need(tx.execute(Statement.INSERT,w.id(),revision+1,fields.daily(),fields.catchup(),fields.freedom(),fields.quietStart(),fields.quietEnd(),fields.channel(),"{}")==1);
        long watermark=Math.max(now,w.watermark());guard.check();tx.advance(w.id(),w.revision(),watermark);
        var after=read(tx,guard,w.id());
        var expected=new Projection(new KanataP7NativeActivityControl.World(w.id(),w.revision()+1,w.timeZone(),watermark,w.autonomy(),w.proactive(),w.notifications()),revision+1,true,fields);
        need(expected.equals(after));guard.check();return new Receipt(true,after);
    }
}
