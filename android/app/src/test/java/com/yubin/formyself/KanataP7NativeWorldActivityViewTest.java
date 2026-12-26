package com.yubin.formyself;

import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public final class KanataP7NativeWorldActivityViewTest {
    private static final String W="world-one";
    private static KanataP7NativeChatCommand.Request req(String type,String mode){
        return KanataP7NativeChatCommand.parse(type.equals("listWorldActivity")?Map.of("type",type,"mode",mode,"worldId",W):
            Map.of("type",type,"mode",mode,"worldId",W,"eventId","event-one"));
    }
    private static Map<String,Object> row(long ordinal,boolean privateScene,boolean groupScene){
        return Map.of("id","event-"+ordinal,"status","committed","visibility","private","effective_at",100L,"revision",1L,
            "ordinal",ordinal,"preview","😀".repeat(2001),"private_scene",privateScene?1L:0L,"group_scene",groupScene?1L:0L);
    }
    @Test public void nativeCommandsAcceptOnlyExactScopedGodSceneAndSafeCursor(){
        assertEquals("ordinary",req("listWorldActivity","ordinary").text());
        assertEquals("god",req("inspectPrivateActivityScene","god").text());
        assertEquals("30",KanataP7NativeChatCommand.parse(Map.of("type","listWorldActivity","mode","god","worldId",W,"before",30)).cursor());
        for(var bad:List.of(Map.of("type","listWorldActivity","worldId",W,"mode","all"),
            Map.of("type","listWorldActivity","worldId",W,"mode","god","before",-1),Map.of("type","listWorldActivity","worldId",W,"mode","god","before",0.5),
            Map.of("type","inspectPrivateActivityScene","worldId",W,"mode","ordinary","eventId","event-one"),
            Map.of("type","inspectGroupActivityLink","worldId",W,"mode","god","eventId","event-one","conversationId","forged")))
            assertThrows(IllegalArgumentException.class,()->KanataP7NativeChatCommand.parse(bad));
    }
    @Test public void exactOrdinaryQueryNeverUsesGodQueryAndTruncatedCursorIsBounded()throws Exception{
        var asked=new ArrayList<KanataP7NativeWorldActivityView.Statement>();
        KanataP7NativeWorldActivityView.Tx tx=(statement,args)->{
            asked.add(statement);
            return switch(statement){
                case OWNER->List.of(Map.of("id","identity-one"));
                case ORDER->List.of();
                case ORDINARY->{assertEquals(W,args[0]);assertEquals("identity-one",args[1]);assertNull(args[2]);
                    var list=new ArrayList<Map<String,Object>>();for(long i=50;i>=20;i--)list.add(row(i,false,false));yield list;}
                default->throw new AssertionError(statement);
            };
        };
        var page=KanataP7NativeWorldActivityView.list(tx,()->{},req("listWorldActivity","ordinary"));
        assertEquals(21L,page.get("before"));
        var entries=(List<?>)page.get("entries");assertEquals(30,entries.size());
        var first=(Map<?,?>)entries.get(0);assertTrue((Boolean)first.get("truncated"));assertEquals("😀".repeat(2000),first.get("summary"));
        assertEquals(List.of(KanataP7NativeWorldActivityView.Statement.OWNER,KanataP7NativeWorldActivityView.Statement.ORDER,KanataP7NativeWorldActivityView.Statement.ORDINARY),asked);
    }
    @Test public void nativeReadRefusesOrdinarySceneFlagsAmbiguousRowsCorruptOrderOrRevokedGuard(){
        for(int scenario=0;scenario<4;scenario++){
            final int kind=scenario;
            KanataP7NativeWorldActivityView.Tx tx=(statement,args)->switch(statement){
                case OWNER->kind==2?List.of():List.of(Map.of("id","identity-one"));
                case ORDER->kind==3?List.of(Map.of("missing",1L)):List.of();
                case ORDINARY->kind==0?List.of(row(2,true,false)):List.of(row(2,false,false),row(2,false,false));
                default->throw new AssertionError(statement);
            };
            assertThrows(IllegalStateException.class,()->KanataP7NativeWorldActivityView.list(tx,()->{},req("listWorldActivity","ordinary")));
        }
        assertThrows(IllegalStateException.class,()->KanataP7NativeWorldActivityView.list((s,a)->{throw new AssertionError("queried after revocation");},
            ()->{throw new IllegalStateException("revoked");},req("listWorldActivity","god")));
    }
    @Test public void onlyTwoCurrentSourceRowsAllowSceneOrGroupLink()throws Exception{
        final boolean[] deleted={false};final boolean[] group={false};
        KanataP7NativeWorldActivityView.Tx tx=(statement,args)->switch(statement){
            case OWNER->List.of(Map.of("id","identity-one"));
            case ORDER->List.of();
            case PRIVATE_SCENE->{assertFalse(group[0]);assertEquals("event-one",args[1]);yield List.of(Map.of("id","task-one","conversation_id","private-one"));}
            case GROUP_SCENE->{assertTrue(group[0]);assertEquals("identity-one",args[1]);assertEquals("event-one",args[2]);yield List.of(Map.of("id","task-one","conversation_id","group-one"));}
            case SCENE_MESSAGES->{assertEquals("task-one",args[2]);assertEquals(group[0]?"group-one":"private-one",args[3]);
                var one=Map.<String,Object>of("id","message-one","sender_name_snapshot","role-one","preview","private-one","created_at",1L);
                var two=Map.<String,Object>of("id","message-two","sender_name_snapshot","role-two","preview","private-two","created_at",2L);
                yield deleted[0]?List.of(one):List.of(one,two);}
            default->throw new AssertionError(statement);
        };
        var scene=KanataP7NativeWorldActivityView.scene(tx,()->{},req("inspectPrivateActivityScene","god"));
        assertEquals(2,((List<?>)scene.get("entries")).size());
        deleted[0]=true;assertThrows(IllegalStateException.class,()->KanataP7NativeWorldActivityView.scene(tx,()->{},req("inspectPrivateActivityScene","god")));
        group[0]=true;deleted[0]=false;
        var link=KanataP7NativeWorldActivityView.group(tx,()->{},req("inspectGroupActivityLink","god"));
        assertEquals("group-one",link.get("conversationId"));assertFalse(link.containsKey("entries"));
        deleted[0]=true;assertThrows(IllegalStateException.class,()->KanataP7NativeWorldActivityView.group(tx,()->{},req("inspectGroupActivityLink","god")));
    }
}
