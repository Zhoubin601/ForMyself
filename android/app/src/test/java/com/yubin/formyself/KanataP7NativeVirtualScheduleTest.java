package com.yubin.formyself;

import java.util.Map;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeVirtualScheduleTest {
    private static final String W="world-one",A="actor-one",ID="12345678-1234-4234-8234-123456789abc";
    private static Map<String,Object> input(String type,long wr,Long sr,long days,long start,long end){
        var dto=new java.util.LinkedHashMap<String,Object>();
        dto.put("type",type);dto.put("worldId",W);dto.put("actorId",A);dto.put("worldRevision",wr);
        if(sr!=null){dto.put("scheduleId",ID);dto.put("scheduleRevision",sr);}
        if(!"deleteActorSchedule".equals(type)){
            dto.put("daysMask",days);dto.put("startMinute",start);dto.put("endMinute",end);
            dto.put("location","合成地点");dto.put("activity","合成活动");dto.put("resting",false);
        }
        return dto;
    }
    static final class Fake implements KanataP7NativeVirtualSchedule.Tx {
        long wr=1,watermark=1000,sr=0,start=0,end=0;String location="",activity="";long resting=0;
        boolean exists=false,overlap=false,owner=true;int writes=0;
        final java.util.TreeSet<Long> days=new java.util.TreeSet<>();
        private Map<String,Object> row(){return Map.of("id",ID,"revision",sr,"start_minute",start,"end_minute",end,"location",location,"activity",activity,"resting",resting);}
        public List<Map<String,Object>> query(KanataP7NativeVirtualSchedule.Statement s,Object... args){
            assertEquals(W,args[0]);
            return switch(s){
                case LIST->{assertEquals(A,args[1]);assertEquals(51L,args[3]);yield exists?List.of(row()):List.of();}
                case ONE->{assertEquals(A,args[1]);yield exists&&ID.equals(args[2])?List.of(row()):List.of();}
                case DAYS->{assertEquals(ID,args[1]);var out=new java.util.ArrayList<Map<String,Object>>();for(long day:days)out.add(Map.of("day",day));yield out;}
                case COUNT->List.of(Map.of("count",exists?1L:0L));
                case OVERLAP->{assertEquals(A,args[1]);yield overlap?List.of(Map.of("conflict",1L)):List.of();}
                default->throw new AssertionError("unexpected query");
            };
        }
        public int execute(KanataP7NativeVirtualSchedule.Statement s,Object... a){
            writes++;
            switch(s){
                case INSERT->{assertEquals(W,a[0]);assertEquals(ID,a[1]);assertEquals(A,a[2]);assertEquals("{}",a[9]);exists=true;start=(Long)a[3];end=(Long)a[4];location=(String)a[5];activity=(String)a[6];resting=(Long)a[7];sr=(Long)a[8];}
                case UPDATE->{assertEquals(W,a[5]);assertEquals(A,a[6]);assertEquals(ID,a[7]);assertEquals(sr,a[8]);start=(Long)a[0];end=(Long)a[1];location=(String)a[2];activity=(String)a[3];resting=(Long)a[4];sr++;}
                case CLEAR_DAYS->{assertEquals(W,a[0]);assertEquals(ID,a[1]);int n=days.size();days.clear();return n;}
                case ADD_DAY->{assertEquals(W,a[0]);assertEquals(ID,a[1]);assertTrue(days.add((Long)a[2]));}
                case DELETE->{assertEquals(W,a[0]);assertEquals(A,a[1]);assertEquals(ID,a[2]);assertEquals(sr,a[3]);exists=false;}
                default->throw new AssertionError("unexpected write");
            }
            return 1;
        }
        public KanataP7NativeActivityControl.Projection scope(String world,String actor){
            if(!owner||!W.equals(world)||!A.equals(actor))throw new IllegalStateException("scope refused");
            return new KanataP7NativeActivityControl.Projection(new KanataP7NativeActivityControl.World(W,wr,"Asia/Shanghai",watermark,true,false,false),
                new KanataP7NativeActivityControl.Actor(A,1,true,false));
        }
        public void advance(String world,long rev,long mark){assertEquals(W,world);assertEquals(wr,rev);writes++;wr++;watermark=mark;}
    }
    @Test public void nativeScopedCreateEditDeleteAndReadbackCheck()throws Exception{
        var tx=new Fake();
        var create=KanataP7NativeChatCommand.parse(input("createActorSchedule",1,null,5,600,660));
        tx.overlap=true;assertThrows(IllegalStateException.class,()->KanataP7NativeVirtualSchedule.mutate(tx,()->{},create,2000,()->ID));
        assertEquals(0,tx.writes);tx.overlap=false;
        var first=KanataP7NativeVirtualSchedule.mutate(tx,()->{},create,2000,()->ID);
        assertEquals(2L,first.worldRevision());assertEquals(1L,first.item().revision());assertEquals(5L,first.item().fields().mask());
        assertEquals(java.util.Set.of(1L,3L),tx.days);assertEquals(2000L,tx.watermark);
        var list=KanataP7NativeChatCommand.parse(Map.of("type","listActorSchedules","worldId",W,"actorId",A));
        assertEquals(List.of(first.item()),KanataP7NativeVirtualSchedule.list(tx,()->{},list).entries());
        var inspect=KanataP7NativeChatCommand.parse(Map.of("type","inspectActorSchedule","worldId",W,"actorId",A,"scheduleId",ID));
        assertEquals(true,KanataP7NativeVirtualSchedule.inspect(tx,()->{},inspect).get("present"));
        assertThrows(IllegalStateException.class,()->KanataP7NativeVirtualSchedule.mutate(tx,()->{},create,3000,()->ID));
        var edit=KanataP7NativeChatCommand.parse(input("editActorSchedule",2,1L,2,610,670));
        var edited=KanataP7NativeVirtualSchedule.mutate(tx,()->{},edit,3000,()->ID);
        assertEquals(3L,edited.worldRevision());assertEquals(2L,edited.item().revision());assertEquals(java.util.Set.of(2L),tx.days);
        int writes=tx.writes;
        assertFalse(KanataP7NativeVirtualSchedule.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input("editActorSchedule",3,2L,2,610,670)),4000,()->ID).changed());
        assertEquals(writes,tx.writes);
        var deleted=KanataP7NativeVirtualSchedule.mutate(tx,()->{},KanataP7NativeChatCommand.parse(input("deleteActorSchedule",3,2L,0,0,0)),4000,()->ID);
        assertEquals(ID,deleted.deletedId());assertFalse(tx.exists);assertTrue(tx.days.isEmpty());assertEquals(4L,deleted.worldRevision());
        assertEquals(false,KanataP7NativeVirtualSchedule.inspect(tx,()->{},inspect).get("present"));
    }
    @Test public void parserRejectsClockInvalidFieldsAndForeignScope()throws Exception{
        var bad=input("createActorSchedule",1,null,1,600,660);bad.put("now",1);
        final var clockBad=bad;assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(clockBad));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(input("createActorSchedule",1,null,0,600,660)));
        assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(input("createActorSchedule",1,null,1,700,660)));
        bad=input("createActorSchedule",1,null,1,600,660);bad.put("activity","x\0y");
        final var nul=bad;assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(nul));
        var tx=new Fake();tx.owner=false;
        assertThrows(IllegalStateException.class,()->KanataP7NativeVirtualSchedule.mutate(tx,()->{},
            KanataP7NativeChatCommand.parse(input("createActorSchedule",1,null,1,600,660)),2000,()->ID));
        assertEquals(0,tx.writes);
    }
}
