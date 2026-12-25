package com.yubin.formyself;

import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeWorldPolicyTest {
    static final String W="world-one";
    private static Map<String,Object> input(long wr,long pr,int daily){
        var dto=new java.util.LinkedHashMap<String,Object>();
        dto.put("type","setWorldPolicy");dto.put("worldId",W);dto.put("worldRevision",wr);dto.put("policyRevision",pr);
        dto.put("dailyDialogueLimit",daily);dto.put("maxCatchUpHours",6);dto.put("freedom","standard");
        dto.put("quietStartMinute",1320);dto.put("quietEndMinute",480);dto.put("socialChannel","group");return dto;
    }
    static final class Fake implements KanataP7NativeWorldPolicy.Tx{
        long wr=1,watermark=1000,pr=0,daily=0,catchup=3,qs=1320,qe=480;String freedom="strict",channel=null;int writes=0;
        public Map<String,Object> one(KanataP7NativeWorldPolicy.Statement s,Object... args){
            assertEquals(KanataP7NativeWorldPolicy.Statement.READ,s);assertEquals(W,args[0]);
            if(pr==0)return null;
            var row=new java.util.LinkedHashMap<String,Object>();
            row.put("revision",pr);row.put("daily_dialogue_limit",daily);row.put("max_catch_up_hours",catchup);
            row.put("freedom",freedom);row.put("quiet_start_minute",qs);row.put("quiet_end_minute",qe);
            if(channel!=null)row.put("social_channel",channel);return row;
        }
        public int execute(KanataP7NativeWorldPolicy.Statement s,Object... a){
            writes++;
            if(s==KanataP7NativeWorldPolicy.Statement.INSERT){assertEquals(W,a[0]);assertEquals("{}",a[8]);pr=(Long)a[1];daily=(Long)a[2];catchup=(Long)a[3];freedom=(String)a[4];qs=(Long)a[5];qe=(Long)a[6];channel=(String)a[7];}
            else if(s==KanataP7NativeWorldPolicy.Statement.UPDATE){assertEquals(W,a[6]);assertEquals(pr,a[7]);daily=(Long)a[0];catchup=(Long)a[1];freedom=(String)a[2];qs=(Long)a[3];qe=(Long)a[4];channel=(String)a[5];pr++;}
            else throw new AssertionError("unexpected");
            return 1;
        }
        public KanataP7NativeActivityControl.World world(String world){assertEquals(W,world);return new KanataP7NativeActivityControl.World(W,wr,"Asia/Shanghai",watermark,true,false,true);}
        public void advance(String world,long revision,long mark){assertEquals(W,world);assertEquals(wr,revision);wr++;watermark=mark;writes++;}
    }
    @Test public void defaultInsertCasSameNoopAndUpdatePreservingWorldFlags()throws Exception{
        var tx=new Fake();var original=KanataP7NativeWorldPolicy.read(tx,()->{},W);
        assertFalse(original.persisted());assertEquals(1L,original.policyRevision());
        assertEquals(new KanataP7NativeWorldPolicy.Fields(0,3,"strict",1320,480,"private"),original.fields());
        var first=KanataP7NativeWorldPolicy.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input(1,1,2)),2000);
        assertTrue(first.changed());assertTrue(first.projection().persisted());assertEquals(2L,first.projection().policyRevision());assertEquals(2L,tx.wr);
        assertEquals(2000L,tx.watermark);assertEquals(2L,tx.daily);
        int written=tx.writes;
        assertFalse(KanataP7NativeWorldPolicy.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input(2,2,2)),3000).changed());
        assertEquals(written,tx.writes);
        assertThrows(IllegalStateException.class,()->KanataP7NativeWorldPolicy.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input(1,1,4)),3000));
        var updated=KanataP7NativeWorldPolicy.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input(2,2,4)),3000);
        assertEquals(3L,updated.projection().policyRevision());assertEquals(3L,tx.wr);assertEquals(4L,tx.daily);
        assertTrue(updated.projection().world().autonomy());assertFalse(updated.projection().world().proactive());assertTrue(updated.projection().world().notifications());
    }
    @Test public void extrasBoundsAndRevocationRefuse()throws Exception{
        var extra=input(1,1,2);extra.put("now",1);
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(extra));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(input(1,1,5)));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(input(1,0,2)));
        var tx=new Fake();
        assertThrows(IllegalStateException.class,()->KanataP7NativeWorldPolicy.mutate(tx,()->{throw new IllegalStateException("revoked");},KanataP7NativeChatCommand.parse(input(1,1,2)),2000));
        assertEquals(0,tx.writes);
    }
}
