package com.yubin.formyself;

import java.util.Map;
import java.util.LinkedHashMap;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeActivityControlTest {
    private static final String W="world-one",A="actor-one";
    private static KanataP7NativeChatCommand.Request world(long rev,boolean autonomy,boolean proactive,boolean notifications){
        return KanataP7NativeChatCommand.parse(Map.of("type","setWorldActivity","worldId",W,"worldRevision",rev,
                "autonomyEnabled",autonomy,"proactiveEnabled",proactive,"notificationsEnabled",notifications));
    }
    private static KanataP7NativeChatCommand.Request actor(long worldRev,long actorRev,boolean autonomy,boolean proactive){
        return KanataP7NativeChatCommand.parse(Map.of("type","setActorActivity","worldId",W,"actorId",A,"worldRevision",worldRev,
                "actorRevision",actorRev,"autonomyEnabled",autonomy,"proactiveEnabled",proactive));
    }
    static final class Fake implements KanataP7NativeActivityControl.Transaction {
        long wr=1,ar=1,watermark=1000,wa=0,wp=0,wn=0,aa=0,ap=0,archived=0;
        int actorCancelled=0,worldCancelled=0,writes=0;
        boolean owner=true;
        public Map<String,Object> one(KanataP7NativeActivityControl.Statement s,Object... args){
            return switch(s){
                case OWNER->owner&&W.equals(args[0])?Map.of("identity_id","identity-one"):null;
                case WORLD->W.equals(args[0])?Map.of("id",W,"revision",wr,"time_zone","Asia/Shanghai","last_simulated_at",watermark,
                        "autonomy_enabled",wa,"proactive_enabled",wp,"notifications_enabled",wn,"archived",archived):null;
                case ACTOR->W.equals(args[0])&&A.equals(args[1])?Map.of("id",A,"revision",ar,"autonomy_enabled",aa,"proactive_enabled",ap):null;
                default->throw new AssertionError("unexpected read");
            };
        }
        public int execute(KanataP7NativeActivityControl.Statement s,Object... args){
            writes++;
            switch(s){
                case WORLD_CAS->{assertEquals(W,args[4]);assertEquals(wr,args[5]);wa=(Long)args[0];wp=(Long)args[1];wn=(Long)args[2];watermark=(Long)args[3];wr++;}
                case ACTOR_CAS->{assertEquals(W,args[2]);assertEquals(A,args[3]);assertEquals(ar,args[4]);aa=(Long)args[0];ap=(Long)args[1];ar++;}
                case WORLD_BARRIER->{assertEquals(W,args[1]);assertEquals(wr,args[2]);watermark=(Long)args[0];wr++;}
                case CANCEL_ACTOR->{assertEquals(W,args[0]);assertEquals(A,args[1]);actorCancelled++;}
                case CANCEL_WORLD->{assertEquals(W,args[0]);worldCancelled++;}
                default->throw new AssertionError("unexpected write");
            }
            return 1;
        }
    }
    @Test public void exactFlagsAndWatermarkWorldActorCasNoopAndCancellation()throws Exception{
        var tx=new Fake();
        var first=KanataP7NativeActivityControl.mutate(tx,()->{},world(1,true,true,false),2000);
        assertTrue(first.changed());assertEquals(2L,first.projection().world().revision());assertEquals(2000L,tx.watermark);
        var second=KanataP7NativeActivityControl.mutate(tx,()->{},actor(2,1,true,true),3000);
        assertTrue(second.changed());assertEquals(3L,tx.wr);assertEquals(2L,tx.ar);assertEquals(3000L,tx.watermark);
        int written=tx.writes;
        assertFalse(KanataP7NativeActivityControl.mutate(tx,()->{},actor(3,2,true,true),4000).changed());assertEquals(written,tx.writes);
        assertThrows(IllegalStateException.class,()->KanataP7NativeActivityControl.mutate(tx,()->{},actor(2,1,false,false),4000));
        assertEquals(written,tx.writes);
        var third=KanataP7NativeActivityControl.mutate(tx,()->{},actor(3,2,false,false),4000);
        assertTrue(third.changed());assertEquals(4L,tx.wr);assertEquals(3L,tx.ar);assertEquals(1,tx.actorCancelled);assertEquals(0,tx.worldCancelled);
        assertEquals(1L,tx.wa);assertEquals(1L,tx.wp);assertEquals(0L,tx.wn);
        var fourth=KanataP7NativeActivityControl.mutate(tx,()->{},world(4,true,false,true),5000);
        assertTrue(fourth.changed());assertEquals(4000L,tx.watermark);assertEquals(1,tx.worldCancelled);
        assertEquals(1L,tx.wn);assertEquals(3L,tx.ar);
    }
    @Test public void ownerArchivedForeignAndRevocationCannotStartMutation()throws Exception{
        var tx=new Fake();tx.owner=false;
        assertThrows(IllegalStateException.class,()->KanataP7NativeActivityControl.mutate(tx,()->{},world(1,true,false,true),2000));
        tx.owner=true;tx.archived=1;
        assertThrows(IllegalStateException.class,()->KanataP7NativeActivityControl.read(tx,()->{},W,A));
        tx.archived=0;
        assertThrows(IllegalStateException.class,()->KanataP7NativeActivityControl.read(tx,()->{},W,"foreign-actor"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeActivityControl.mutate(tx,()->{throw new IllegalStateException("revoked");},actor(1,1,true,false),2000));
        assertEquals(0,tx.writes);
    }
    @Test public void parserHasOnlyExactScopedBooleanFieldsAndNativeClock()throws Exception{
        assertEquals(KanataP7NativeChatCommand.Kind.SET_WORLD_ACTIVITY,world(1,true,false,true).kind());
        assertEquals("101",world(1,true,false,true).text());
        assertEquals("10",actor(1,2,true,false).text());assertEquals("2",actor(1,2,true,false).payload());
        for(var invalid:java.util.List.of(
                Map.of("type","inspectWorldActivity","worldId",W,"time",1),
                Map.of("type","inspectActorActivity","worldId",W,"actorId","invalid actor"),
                Map.of("type","setActorActivity","worldId",W,"actorId",A,"worldRevision",1L,"actorRevision",0L,"autonomyEnabled",true,"proactiveEnabled",false),
                Map.of("type","setWorldActivity","worldId",W,"worldRevision",1L,"autonomyEnabled",1,"proactiveEnabled",false,"notificationsEnabled",true),
                Map.of("type","setWorldActivity","worldId",W,"worldRevision",1L,"autonomyEnabled",true,"proactiveEnabled",false,"notificationsEnabled",true,"now",1)))
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(invalid));
    }
}
