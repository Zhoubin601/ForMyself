package com.yubin.formyself;

import android.os.Bundle;
import android.os.Process;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Actual previously exported file, authenticated native fresh predecessor,
 * two sealed images and a cold interrupted pre-HEAD verification. */
@RunWith(AndroidJUnit4.class)
public class KanataP7OrdinaryFreshRestoreStageTest {
    @Test public void freshRestoreStageAndColdVerification() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRestoreStageCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(cold?"P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO":"P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var dbFile=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String sourceHash=KanataDurableTxControl.sha256FileHex(dbFile);
        var backup=new File(context.getCacheDir(),"p7-fresh-export.kpb1");
        String backupHash=args.getString("p7ExportedSha");
        assertEquals(backupHash,KanataDurableTxControl.sha256FileHex(backup));
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"), conversation=fixture.getString("conversationId");
        String postSource=args.getString("p7FreshFullSourceId"), postReply=args.getString("p7FreshFullReplyId");
        String priorSource=args.getString("p7FreshSyntheticUiSourceId"), priorReply=args.getString("p7FreshSyntheticUiReplyId");
        KanataSqlitePlugin.closeAdmission();
        long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray();
        char[] wrong="wrong-fixture-password".toCharArray();
        char[] backupPassword="界面备份🙂-fixture-only".toCharArray();
        String stage;
        try {
            if(!cold) {
                var invoked=new AtomicBoolean(false);
                assertThrows(Exception.class,()->KanataDurableTxControl.stageFreshRestoreRehearsal(context,assets,
                        wrong,se,we,()->true,new FileInputStream(backup),backup.length(),backupHash,
                        (in,target,raw)->{invoked.set(true);return null;}));
                assertFalse(invoked.get());
                assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",KanataDurableTxControl.probe(context,root,null,null).reasonCode);
                var work=new File(context.getNoBackupFilesDir(),"p7-fresh-restore-stage-work");
                assertTrue(work.mkdir());
                var catalog=KanataM6PortableCatalog.load(assets);
                stage=KanataDurableTxControl.stageFreshRestoreRehearsal(context,assets,master,se,we,()->true,
                        new FileInputStream(backup),backup.length(),backupHash,(in,target,raw)->{
                            var decoded=KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(in,backupPassword,
                                    catalog,work,target,raw,new AtomicBoolean(false));
                            assertEquals(50,decoded.footerVerifiers.size());
                            assertTrue(decoded.totalBusinessRows>0);
                            return decoded.transcriptHex;
                        });
                assertThrows(Exception.class,()->KanataDurableTxControl.stageFreshRestoreRehearsal(context,assets,
                        master,se,we,()->true,new FileInputStream(backup),backup.length(),backupHash,
                        (in,target,raw)->{invoked.set(true);return null;}));
                assertFalse(invoked.get());
            } else stage=args.getString("p7FreshRestoreStageDigest");
            assertTrue(stage.matches("[a-f0-9]{64}"));
            var invoked=new AtomicBoolean(false);
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyFreshRestoreStageRehearsal(context,assets,
                    wrong,se,we,()->true,stage,(target,db)->invoked.set(true)));
            assertFalse(invoked.get());
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyFreshRestoreStageRehearsal(context,assets,
                    master,se,we,()->true,"0".repeat(64),(target,db)->invoked.set(true)));
            assertFalse(invoked.get());
            var verified=new java.util.HashSet<Boolean>();
            assertEquals(stage,KanataDurableTxControl.verifyFreshRestoreStageRehearsal(context,assets,master,se,we,()->true,
                    stage,(target,db)->{
                        assertTrue(db.isReadOnly());assertTrue(verified.add(target));
                        assertRow(db,world,conversation,priorSource,null,1);
                        assertRow(db,world,conversation,priorReply,priorSource,1);
                        assertRow(db,world,conversation,postSource,null,target?0:1);
                        assertRow(db,world,conversation,postReply,postSource,target?0:1);
                        assertEquals(args.getString("p7DeferredBackupDigest"),KanataP7OrdinaryDeferredBackupTest.verify(db,target));
                    }));
            assertEquals(java.util.Set.of(false,true),verified);
            // No stage path permits active native or general writers.
            assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true));
        }finally{java.util.Arrays.fill(master,'\0');java.util.Arrays.fill(wrong,'\0');java.util.Arrays.fill(backupPassword,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_STAGED_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(before.headRecord.activeGenerationId,after.headRecord.activeGenerationId);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(dbFile));
        assertEquals(backupHash,KanataDurableTxControl.sha256FileHex(backup));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();
        marker.putString("ordinaryFreshRestoreStagePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoreStageDigest",stage);
        marker.putString("ordinaryFreshRestoreStageCold",String.valueOf(cold));
        marker.putString("ordinaryFreshRestoreStageHead",after.headRecord.recordDigest);
        marker.putString("ordinaryFreshRestoreStageOriginalGen",after.headRecord.activeGenerationId);
        marker.putString("ordinaryFreshRestoreStageOriginalHash",sourceHash);
        instr.sendStatus(0,marker);
    }
    @Test public void freshRestoreDecisionAndColdReadback() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var phase=KanataDurableTxControl.FreshRestorePhase.valueOf(args.getString("p7FreshRestorePhase"));
        String expectedHead=args.getString("p7FreshRestoreExpectedHead"), stage=args.getString("p7FreshRestoreStageDigest");
        String genesisId=args.getString("p7FreshRestoreOriginalGen");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(expectedHead,before.headRecord.recordDigest);
        if(phase==KanataDurableTxControl.FreshRestorePhase.PREPARE) assertEquals(genesisId,before.headRecord.activeGenerationId);
        var dbFile=KanataDurableTxControl.generationDbFile(root,genesisId);
        String sourceHash=KanataDurableTxControl.sha256FileHex(dbFile);
        assertEquals(args.getString("p7FreshRestoreOriginalHash"),sourceHash);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String postSource=args.getString("p7FreshFullSourceId"),postReply=args.getString("p7FreshFullReplyId");
        String priorSource=args.getString("p7FreshSyntheticUiSourceId"),priorReply=args.getString("p7FreshSyntheticUiReplyId");
        KanataSqlitePlugin.closeAdmission();
        long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        var invoked=new AtomicBoolean(false);
        KanataDurableTxControl.FreshRestoreRead reader=phase==KanataDurableTxControl.FreshRestorePhase.READ_FINALIZED?
                (target,db)->{
                    assertTrue(invoked.compareAndSet(false,true));assertTrue(db.isReadOnly());
                    assertEquals("target".equals(args.getString("p7FreshRestoreDirection")),target);
                    assertRow(db,world,conversation,priorSource,null,1);
                    assertRow(db,world,conversation,priorReply,priorSource,1);
                    assertRow(db,world,conversation,postSource,null,target?0:1);
                    assertRow(db,world,conversation,postReply,postSource,target?0:1);
                        assertEquals(args.getString("p7DeferredBackupDigest"),KanataP7OrdinaryDeferredBackupTest.verify(db,target));
                }:null;
        KanataDurableTxControl.ControlRecord result;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoreRehearsal(context,assets,wrong,se,we,()->true,
                    expectedHead,stage,phase,reader));
            assertFalse(invoked.get());
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoreRehearsal(context,assets,master,se,we,()->true,
                    "0".repeat(64),stage,phase,reader));
            assertFalse(invoked.get());
            if(phase==KanataDurableTxControl.FreshRestorePhase.VERIFY){
                // DECISION is irreversible and cannot finalize before durable verification.
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoreRehearsal(context,assets,master,se,we,()->true,
                        expectedHead,stage,KanataDurableTxControl.FreshRestorePhase.FINALIZE,null));
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoreRehearsal(context,assets,master,se,we,()->true,
                        expectedHead,stage,"target".equals(args.getString("p7FreshRestoreDirection"))?
                                KanataDurableTxControl.FreshRestorePhase.DECIDE_PREVIOUS:
                                KanataDurableTxControl.FreshRestorePhase.DECIDE_TARGET,null));
            }
            assertEquals(expectedHead,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
            boolean throughUi="true".equals(args.getString("p7FreshRestoreActualRecoveryUi"));
            if(throughUi&&(phase==KanataDurableTxControl.FreshRestorePhase.DECIDE_TARGET
                    ||phase==KanataDurableTxControl.FreshRestorePhase.DECIDE_PREVIOUS
                    ||phase==KanataDurableTxControl.FreshRestorePhase.FINALIZE)){
                result=KanataP7OrdinarySafFixtureDriver.recoverFreshViaSettings(context,
                        "target".equals(args.getString("p7FreshRestoreDirection")),phase==KanataDurableTxControl.FreshRestorePhase.FINALIZE,master);
            }else result=KanataDurableTxControl.advanceFreshRestoreRehearsal(context,assets,master,se,we,()->true,expectedHead,stage,phase,reader);
            assertEquals(reader!=null,invoked.get());
            assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true));
        }finally{java.util.Arrays.fill(master,'\0');java.util.Arrays.fill(wrong,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(result.recordDigest,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(dbFile));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        switch(phase){
            case PREPARE -> {
                assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_PREPARED,result.state);
                assertEquals(genesisId,result.activeGenerationId);
                assertEquals(KanataDurableTxControl.DIR_NONE,result.decisionDirection);
            }
            case DECIDE_TARGET, DECIDE_PREVIOUS, VERIFY -> {
                assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_DECISION,result.state);
                assertNotEquals(genesisId,result.activeGenerationId);
                assertEquals(args.getString("p7FreshRestoreDirection"),result.decisionDirection);
            }
            case FINALIZE, READ_FINALIZED -> {
                assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_FINALIZED,result.state);
                assertNotEquals(genesisId,result.activeGenerationId);
                assertEquals(args.getString("p7FreshRestoreDirection"),result.decisionDirection);
            }
        }
        if(phase==KanataDurableTxControl.FreshRestorePhase.VERIFY || phase==KanataDurableTxControl.FreshRestorePhase.READ_FINALIZED)
            assertEquals(expectedHead,result.recordDigest);
        Bundle marker=new Bundle();
        marker.putString("ordinaryFreshRestoreDecisionPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoreDecisionHead",result.recordDigest);
        marker.putString("ordinaryFreshRestoreDecisionActive",result.activeGenerationId);
        marker.putString("ordinaryFreshRestoreDecisionPhase",phase.name());
        if("true".equals(args.getString("p7FreshRestoreActualRecoveryUi"))
                &&(phase==KanataDurableTxControl.FreshRestorePhase.DECIDE_TARGET||phase==KanataDurableTxControl.FreshRestorePhase.DECIDE_PREVIOUS
                   ||phase==KanataDurableTxControl.FreshRestorePhase.FINALIZE))
            marker.putString("ordinaryFreshRestoreActualUiRecovery","true");
        instr.sendStatus(0,marker);
    }
    @SuppressWarnings("unchecked")
    private static java.util.Map<String,Object> data(Object result){
        assertTrue(result instanceof java.util.Map);
        var wire=(java.util.Map<String,Object>)result;
        assertEquals("OK",wire.get("state"));
        return (java.util.Map<String,Object>)wire.get("data");
    }

    @Test public void freshRestoreWriteAndIndependentReadback() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRestoreCold"));
        String expectedHead=args.getString("p7FreshRestoreExpectedHead"),stage=args.getString("p7FreshRestoreStageDigest");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(expectedHead,before.headRecord.recordDigest);
        assertEquals(args.getString("p7FreshRestoreSelected"),before.headRecord.activeGenerationId);
        String direction=args.getString("p7FreshRestoreDirection");
        assertTrue(java.util.List.of("target","previous").contains(direction));
        assertEquals(direction,before.headRecord.decisionDirection);
        boolean target="target".equals(direction);
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRestoreOriginalGen"));
        String sourceHash=KanataDurableTxControl.sha256FileHex(source);
        assertEquals(args.getString("p7FreshRestoreOriginalHash"),sourceHash);
        var other=KanataDurableTxControl.generationDbFile(root,
                KanataDurableTxControl.DIR_TARGET.equals(before.headRecord.decisionDirection)?
                        before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String otherHash=KanataDurableTxControl.sha256FileHex(other);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String message="Fresh restored selected native write";
        var read=KanataP7NativeChatCommand.parse(java.util.Map.of("type","readConversation","worldId",world,"conversationId",conversation));
        var send=KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,"text",message));
        var foreign=KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId","different-world","conversationId",conversation,"text",message));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        String id;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.executeFreshRestoredRehearsal(context,assets,wrong,se,we,()->true,expectedHead,stage,send));
            assertThrows(Exception.class,()->KanataDurableTxControl.executeFreshRestoredRehearsal(context,assets,master,se,we,()->true,"0".repeat(64),stage,send));
            assertThrows(Exception.class,()->KanataDurableTxControl.executeFreshRestoredRehearsal(context,assets,master,se,we,()->false,expectedHead,stage,send));
            if(cold)id=args.getString("p7FreshRestoreMessageId");
            else{
                assertThrows(Exception.class,()->KanataDurableTxControl.executeFreshRestoredRehearsal(context,assets,master,se,we,()->true,expectedHead,stage,foreign));
                id=(String)data(KanataDurableTxControl.executeFreshRestoredRehearsal(context,assets,master,se,we,()->true,expectedHead,stage,send)).get("messageId");
            }
            assertNotNull(id);assertTrue(id.matches("[0-9a-f-]{36}"));
            var rows=(java.util.List<java.util.Map<String,Object>>)data(KanataDurableTxControl.executeFreshRestoredRehearsal(
                    context,assets,master,se,we,()->true,expectedHead,stage,read)).get("messages");
            assertEquals(1L,rows.stream().filter(r->id.equals(r.get("id"))&&message.equals(r.get("text"))).count());
            assertTrue(rows.stream().anyMatch(r->args.getString("p7FreshSyntheticUiSourceId").equals(r.get("id"))));
            assertTrue(rows.stream().anyMatch(r->args.getString("p7FreshSyntheticUiReplyId").equals(r.get("id"))));
            assertEquals(!target, rows.stream().anyMatch(r->args.getString("p7FreshFullSourceId").equals(r.get("id"))));
            assertEquals(!target, rows.stream().anyMatch(r->args.getString("p7FreshFullReplyId").equals(r.get("id"))));
            assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,master,se,we,()->true));
            try(var session=KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,master,se,we,()->true)){
                assertNotNull(session);JSONObject catalog;
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
                assertEquals(args.getString("p7DeferredBackupDigest"),session.backup((db,guard)->{
                    guard.check();String digest=KanataP7OrdinaryDeferredBackupTest.verify(db,target);
                    if(target)KanataP7OrdinaryDeferredBackupTest.verifyNativeTargetCannotClaim(db,catalog,guard);
                    return digest;
                }));
            }
        }finally{java.util.Arrays.fill(master,'\0');java.util.Arrays.fill(wrong,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",after.reasonCode);
        assertEquals(expectedHead,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));
        assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();
        marker.putString("ordinaryFreshRestoreResumePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoreResumeMessage",id);
        marker.putString("ordinaryFreshRestoreResumeCold",String.valueOf(cold));
        marker.putString("ordinaryFreshRestoreResumeDirection",direction);
        instr.sendStatus(0,marker);
    }

    private static byte[] nativeVaultFixture(){
        return ("{\"records\":[{\"id\":\"p7-vault-test-1\",\"appName\":\"合成密码条目\","
                +"\"account\":\"synthetic-ordinary-only\",\"password\":\"fixture-not-a-real-password\","
                +"\"category\":\"合成分类\",\"favorite\":false,\"extraFields\":[{\"fieldName\":\"初始备注\",\"fieldValue\":\"原始合成值\"}]}],"
                +"\"categories\":[\"合成分类\",\"未分类\"]}").getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] nativeVaultEditedFixture(){
        return ("{\"records\":[{\"id\":\"p7-vault-test-1\",\"appName\":\"改名后的合成条目\","
                +"\"account\":\"synthetic-edited-account\",\"password\":\"fixture-edited-not-a-real-password\","
                +"\"category\":\"合成新分类\",\"favorite\":true,\"extraFields\":[{\"fieldName\":\"新备注\",\"fieldValue\":\"带换行\\n的合成值\"},{\"fieldName\":\"PIN\",\"fieldValue\":\"synthetic-only\"}]}],"
                +"\"categories\":[\"合成新分类\",\"未分类\"]}").getBytes(StandardCharsets.UTF_8);
    }

    private static org.json.JSONObject vaultRecord(byte[] document)throws Exception{
        return new org.json.JSONObject(new String(document,StandardCharsets.UTF_8)).getJSONArray("records").getJSONObject(0);
    }

    private static KanataP7NativeVaultSnapshot.Edit vaultEdit(KanataP7NativeVaultSnapshot.EditKind kind,String subject,org.json.JSONObject record){
        return new KanataP7NativeVaultSnapshot.Edit(kind,subject,record);
    }

    @Test public void freshNativeVaultSeedAndColdVerification()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7NativeVaultCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String dbHash=KanataDurableTxControl.sha256FileHex(db),head=before.headRecord.recordDigest;
        var file=new File(root,"ordinary-native-vault-source.v1");
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        byte[] data=nativeVaultFixture(),edited=nativeVaultEditedFixture();
        String digest,originalDigest;
        try{
            if(!cold){
                assertFalse(file.exists());
                assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,wrong,data,se,we,()->true,head));
                assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,data,se,we,()->true,"0".repeat(64)));
                assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,data,se,we,()->false,head));
                assertFalse(file.exists());
                var duplicateDoc=new org.json.JSONObject(new String(data,StandardCharsets.UTF_8));
                duplicateDoc.getJSONArray("records").put(vaultRecord(data));
                var duplicateBytes=duplicateDoc.toString().getBytes(StandardCharsets.UTF_8);
                var invalidCategoryDoc=new org.json.JSONObject(new String(data,StandardCharsets.UTF_8));
                invalidCategoryDoc.getJSONArray("categories").put("未分类");
                var invalidCategoryBytes=invalidCategoryDoc.toString().getBytes(StandardCharsets.UTF_8);
                try{
                    assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,duplicateBytes,se,we,()->true,head));
                    assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,invalidCategoryBytes,se,we,()->true,head));
                }finally{java.util.Arrays.fill(duplicateBytes,(byte)0);java.util.Arrays.fill(invalidCategoryBytes,(byte)0);}
                assertFalse(file.exists());
                KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,data,se,we,()->true,head);
                assertThrows(Exception.class,()->KanataDurableTxControl.seedFreshNativeVaultRehearsal(context,assets,master,data,se,we,()->true,head));
            }
            assertTrue(file.isFile());
            originalDigest=KanataDurableTxControl.sha256FileHex(file);
            var revHead=new File(root,"ordinary-native-vault-revision-head.v1");
            if(!cold){
                assertThrows(Exception.class,()->KanataDurableTxControl.replaceFreshNativeVaultRehearsal(context,assets,wrong,edited,se,we,()->true,head,originalDigest));
                assertThrows(Exception.class,()->KanataDurableTxControl.replaceFreshNativeVaultRehearsal(context,assets,master,edited,se,we,()->false,head,originalDigest));
                assertThrows(Exception.class,()->KanataDurableTxControl.replaceFreshNativeVaultRehearsal(context,assets,master,edited,se,we,()->true,head,"0".repeat(64)));
                assertFalse(revHead.exists());
                var addCategory=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.ADD_CATEGORY,"合成新分类",null);
                var temporary=vaultRecord(data).put("id","p7-vault-temp").put("category","合成新分类");
                var addTemporary=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.ADD_RECORD,"p7-vault-temp",temporary);
                var invalidDefault=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.DELETE_CATEGORY,"未分类",null);
                var invalidInUse=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.DELETE_CATEGORY,"合成分类",null);
                var duplicate=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.ADD_RECORD,"p7-vault-test-1",vaultRecord(data));
                var badRecord=vaultRecord(data);badRecord.remove("favorite");
                var invalidRecord=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD,"p7-vault-test-1",badRecord);
                for(var invalid:java.util.List.of(invalidDefault,invalidInUse,duplicate,invalidRecord)){
                    assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,
                            java.util.List.of(addCategory,invalid),se,we,()->true,head,originalDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                }
                assertFalse(revHead.exists());assertFalse(new File(root,"ordinary-native-vault-append-intent.v1").exists());
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->assertArrayEquals(data,v)));
                String first=KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,
                        java.util.List.of(addCategory,addTemporary),se,we,()->true,head,originalDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE).frameDigest();
                assertNotEquals(originalDigest,first);
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->{
                    var doc=new org.json.JSONObject(new String(v,StandardCharsets.UTF_8));
                    assertEquals(2,doc.getJSONArray("records").length());
                    assertEquals("p7-vault-temp",doc.getJSONArray("records").getJSONObject(1).getString("id"));
                    assertEquals("合成新分类",doc.getJSONArray("categories").getString(1));
                }));
                byte[] firstHead=java.nio.file.Files.readAllBytes(revHead.toPath());
                var update=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD,"p7-vault-test-1",vaultRecord(edited).put("favorite",false));
                var favorite=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.TOGGLE_FAVORITE,"p7-vault-test-1",null);
                var remove=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.DELETE_RECORD,"p7-vault-temp",null);
                var removeOldCategory=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.DELETE_CATEGORY,"合成分类",null);
                digest=KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,
                        java.util.List.of(update,favorite,remove,removeOldCategory),se,we,()->true,head,first,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE).frameDigest();
                assertNotEquals(first,digest);
                assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,
                        java.util.List.of(favorite),se,we,()->true,head,first,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertThrows(Exception.class,()->KanataDurableTxControl.replaceFreshNativeVaultRehearsal(context,assets,master,data,se,we,()->true,head,first));
                // A stale authenticated append head with a newer immutable frame
                // must not expose the old revision. Restore exact current bytes.
                byte[] currentHead=java.nio.file.Files.readAllBytes(revHead.toPath());
                try{
                    java.nio.file.Files.write(revHead.toPath(),firstHead);
                    assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,value->fail("stale revision exposed")));
                }finally{java.nio.file.Files.write(revHead.toPath(),currentHead);}
                // Simulate an interrupted publication (durable new frame but no
                // append head). The old head must not silently expose old data.
                var orphan=new File(root,"ordinary-native-vault-revision-"+"0".repeat(64)+".v1");
                try{
                    java.nio.file.Files.write(orphan.toPath(),new byte[]{1},java.nio.file.StandardOpenOption.CREATE_NEW);
                    assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,value->fail("orphan revision exposed")));
                }finally{java.nio.file.Files.deleteIfExists(orphan.toPath());}
                assertTrue(new File(root,"ordinary-native-vault-revision-"+first+".v1").isFile());
                assertEquals(first,KanataDurableTxControl.sha256FileHex(new File(root,"ordinary-native-vault-revision-"+first+".v1")));
            }else digest=args.getString("p7NativeVaultDigest");
            assertTrue(revHead.isFile());
            var selected=new File(root,"ordinary-native-vault-revision-"+digest+".v1");
            assertEquals(digest,KanataDurableTxControl.sha256FileHex(selected));
            byte[] cipher=java.nio.file.Files.readAllBytes(selected.toPath());
            assertFalse(new String(cipher,StandardCharsets.ISO_8859_1).contains("fixture-edited-not-a-real-password"));
            var scope=new KanataP7NativeVaultSnapshot.Scope(before.headRecord.installationId,before.headRecord.inputDigest,before.headRecord.activeGenerationId);
            assertThrows(javax.crypto.AEADBadTagException.class,()->KanataP7NativeVaultSnapshot.open(scope,wrong,cipher));
            var foreign=new KanataP7NativeVaultSnapshot.Scope(before.headRecord.installationId,before.headRecord.inputDigest,"gen-00000000-0000-4000-8000-000000000000");
            assertThrows(javax.crypto.AEADBadTagException.class,()->KanataP7NativeVaultSnapshot.open(foreign,master,cipher));
            byte[] tampered=cipher.clone();tampered[tampered.length-1]^=1;
            assertThrows(javax.crypto.AEADBadTagException.class,()->KanataP7NativeVaultSnapshot.open(scope,master,tampered));
            var invoked=new AtomicBoolean(false);
            assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,wrong,se,we,()->true,head,value->invoked.set(true)));
            assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->false,head,value->invoked.set(true)));
            assertFalse(invoked.get());
            assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,value->{
                assertTrue(invoked.compareAndSet(false,true));assertArrayEquals(edited,value);
            }));
            assertTrue(invoked.get());
        }finally{java.util.Arrays.fill(master,'\0');java.util.Arrays.fill(wrong,'\0');java.util.Arrays.fill(data,(byte)0);java.util.Arrays.fill(edited,(byte)0);}
        assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(db));
        assertEquals(originalDigest,KanataDurableTxControl.sha256FileHex(file));
        var status=new Bundle();status.putString("ordinaryFreshNativeVaultPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryFreshNativeVaultCold",String.valueOf(cold));status.putString("ordinaryFreshNativeVaultDigest",digest);
        instr.sendStatus(0,status);
    }

    private static byte[] nativeVaultRecoveredFixture(){
        return ("{\"records\":[{\"id\":\"p7-vault-test-1\",\"appName\":\"中断后恢复的合成条目\","
                +"\"account\":\"synthetic-recovered-account\",\"password\":\"fixture-recovered-not-a-real-password\","
                +"\"category\":\"恢复后分类\",\"favorite\":true,\"extraFields\":[{\"fieldName\":\"恢复备注\",\"fieldValue\":\"保留合成中文\"},{\"fieldName\":\"PIN\",\"fieldValue\":\"synthetic-only\"}]}],"
                +"\"categories\":[\"恢复后分类\",\"未分类\"]}").getBytes(StandardCharsets.UTF_8);
    }

    @Test public void freshNativeVaultAppendInterruptedCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String mode=args.getString("p7NativeVaultAppendPhase"),prior=args.getString("p7NativeVaultPriorRevision");
        String expectedIntent=args.getString("p7NativeVaultAppendIntent"),expectedTarget=args.getString("p7NativeVaultAppendTarget");
        assertTrue(prior.matches("[0-9a-f]{64}"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",state.reasonCode);
        String head=state.headRecord.recordDigest;
        var db=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        String dbHash=KanataDurableTxControl.sha256FileHex(db);
        var base=new File(root,"ordinary-native-vault-source.v1");
        String baseHash=KanataDurableTxControl.sha256FileHex(base);
        var priorFile=new File(root,"ordinary-native-vault-revision-"+prior+".v1");
        assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        var intent=new File(root,"ordinary-native-vault-append-intent.v1");
        var revisionHead=new File(root,"ordinary-native-vault-revision-head.v1");
        String oldHead=KanataDurableTxControl.sha256FileHex(revisionHead);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] master="Synthetic-P7-ordinary-stage-4681".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        byte[] edited=nativeVaultEditedFixture(),recovered=nativeVaultRecoveredFixture();
        String resultIntent,resultTarget;
        try{
            if("intent".equals(mode)){
                assertFalse(intent.exists());
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->assertArrayEquals(edited,v)));
                var progress=KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,java.util.List.of(
                        vaultEdit(KanataP7NativeVaultSnapshot.EditKind.ADD_CATEGORY,"恢复后分类",null),
                        vaultEdit(KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD,"p7-vault-test-1",vaultRecord(recovered)),
                        vaultEdit(KanataP7NativeVaultSnapshot.EditKind.DELETE_CATEGORY,"合成新分类",null)),
                        se,we,()->true,head,prior,KanataDurableTxControl.FreshVaultAppendCut.AFTER_INTENT);
                assertFalse(progress.completed());
                resultIntent=progress.intentDigest();resultTarget=progress.frameDigest();
                assertNotEquals(prior,resultTarget);
            }else{
                assertTrue(expectedIntent.matches("[0-9a-f]{64}"));assertTrue(expectedTarget.matches("[0-9a-f]{64}"));
                resultIntent=expectedIntent;resultTarget=expectedTarget;
                if(!"cold".equals(mode)){
                    assertEquals(expectedIntent,KanataDurableTxControl.sha256FileHex(intent));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,wrong,se,we,()->true,head,expectedIntent,expectedTarget,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->false,head,expectedIntent,expectedTarget,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->true,head,"0".repeat(64),expectedTarget,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->true,head,expectedIntent,"0".repeat(64),KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertEquals(expectedIntent,KanataDurableTxControl.sha256FileHex(intent));
                    assertEquals(oldHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                    var cut=switch(mode){
                        case "frame" -> KanataDurableTxControl.FreshVaultAppendCut.AFTER_FRAME;
                        case "head" -> KanataDurableTxControl.FreshVaultAppendCut.AFTER_HEAD;
                        case "complete" -> KanataDurableTxControl.FreshVaultAppendCut.COMPLETE;
                        default -> throw new AssertionError("unexpected vault append phase");
                    };
                    var progress=KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->true,head,expectedIntent,expectedTarget,cut);
                    assertEquals("complete".equals(mode),progress.completed());
                    assertEquals(expectedIntent,progress.intentDigest());assertEquals(expectedTarget,progress.frameDigest());
                }
            }
            var targetFile=new File(root,"ordinary-native-vault-revision-"+resultTarget+".v1");
            if("intent".equals(mode)||"frame".equals(mode)||"head".equals(mode)){
                assertEquals(resultIntent,KanataDurableTxControl.sha256FileHex(intent));
                if("intent".equals(mode))assertFalse(targetFile.exists());
                else assertEquals(resultTarget,KanataDurableTxControl.sha256FileHex(targetFile));
                if("head".equals(mode))assertNotEquals(oldHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                else assertEquals(oldHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->fail("pending vault revision exposed")));
                assertThrows(Exception.class,()->KanataDurableTxControl.replaceFreshNativeVaultRehearsal(context,assets,master,edited,se,we,()->true,head,prior));
            }else{
                assertFalse(intent.exists());assertEquals(resultTarget,KanataDurableTxControl.sha256FileHex(targetFile));
                assertEquals(oldHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->true,head,expectedIntent,expectedTarget,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,wrong,se,we,()->true,head,v->fail("wrong credential")));
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->assertArrayEquals(recovered,v)));
            }
        }finally{java.util.Arrays.fill(master,'\0');java.util.Arrays.fill(wrong,'\0');java.util.Arrays.fill(edited,(byte)0);java.util.Arrays.fill(recovered,(byte)0);}
        assertEquals(baseHash,KanataDurableTxControl.sha256FileHex(base));assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(db));assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new Bundle();marker.putString("ordinaryFreshVaultAppendPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshVaultAppendPhase",mode);marker.putString("ordinaryFreshVaultAppendIntent",resultIntent);
        marker.putString("ordinaryFreshVaultAppendTarget",resultTarget);
        instr.sendStatus(0,marker);
    }

    @Test public void freshRestoredRotationStageAndColdVerification() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRotationCold"));
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(cold?"P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO":
                initial?"P7_ORDINARY_ACTIVE_REHEARSAL_VETO":"P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertRotationOrigin(root,initial);
        if(initial)assertEquals(0L,before.headRecord.sequence);
        var source=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String sourceHash=KanataDurableTxControl.sha256FileHex(source);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        var world=fixture.getString("worldId");var conversation=fixture.getString("conversationId");
        var sourceId=args.getString("p7FreshRestoredFullSource");var replyId=args.getString("p7FreshRestoredFullReply");
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        String digest;
        try{
            if(!cold){
                assertThrows(Exception.class,()->stageRotation(!initial,context,assets,old,next,se,we,()->true));
                if(initial){
                    // An orphaned restore receipt is not a valid initial source,
                    // even if the genesis HEAD and the native credential match.
                    File orphan=new File(root,"ordinary-firstgen-restore-verified.v1");
                    byte[] fixtureOrphan={1,2,3};
                    java.nio.file.Files.write(orphan.toPath(),fixtureOrphan,java.nio.file.StandardOpenOption.CREATE_NEW);
                    try{
                        assertThrows(Exception.class,()->stageRotation(true,context,assets,old,next,se,we,()->true));
                        assertArrayEquals(fixtureOrphan,java.nio.file.Files.readAllBytes(orphan.toPath()));
                    }finally{assertTrue(orphan.delete());}
                    assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
                }
                assertThrows(Exception.class,()->stageRotation(initial,context,assets,wrong,next,se,we,()->true));
                assertThrows(Exception.class,()->stageRotation(initial,context,assets,old,old,se,we,()->true));
                assertThrows(Exception.class,()->stageRotation(initial,context,assets,old,next,se,we,()->false));
                assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
                digest=stageRotation(initial,context,assets,old,next,se,we,()->true);
                assertThrows(Exception.class,()->stageRotation(initial,context,assets,old,next,se,we,()->true));
            }else digest=args.getString("p7FreshRotationDigest");
            assertTrue(digest.matches("[0-9a-f]{64}"));
            var invoked=new AtomicBoolean(false);
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyFreshRestoredRotationStageRehearsal(context,assets,wrong,next,se,we,()->true,digest,(t,db)->invoked.set(true)));
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyFreshRestoredRotationStageRehearsal(context,assets,old,wrong,se,we,()->true,digest,(t,db)->invoked.set(true)));
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyFreshRestoredRotationStageRehearsal(context,assets,old,next,se,we,()->true,"0".repeat(64),(t,db)->invoked.set(true)));
            assertFalse(invoked.get());
            var observed=new java.util.HashSet<Boolean>();
            assertEquals(digest,KanataDurableTxControl.verifyFreshRestoredRotationStageRehearsal(context,assets,old,next,se,we,()->true,digest,(target,db)->{
                assertTrue(db.isReadOnly());assertTrue(observed.add(target));
                assertFullReplyUsage(db,world,conversation,sourceId,replyId);
            }));
            assertEquals(java.util.Set.of(false,true),observed);
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,old,se,we,()->true));
            if(initial)assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,old,se,we,()->true));
        }finally{for(char[] p:new char[][]{old,next,wrong})java.util.Arrays.fill(p,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();marker.putString("ordinaryFreshRotationPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRotationCold",String.valueOf(cold));
        assertRotationOrigin(root,initial);marker.putString("ordinaryFreshRotationInitial",String.valueOf(initial));
        marker.putString("ordinaryFreshRotationDigest",digest);marker.putString("ordinaryFreshRotationHead",after.headRecord.recordDigest);marker.putString("ordinaryFreshRotationOriginal",after.headRecord.activeGenerationId);
        instr.sendStatus(0,marker);
    }

    @Test public void freshRestoredRotationDecisionAndColdReadback() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var phase=KanataDurableTxControl.FreshRotationPhase.valueOf(args.getString("p7FreshRotationPhase"));
        String expectedHead=args.getString("p7FreshRotationExpectedHead"), digest=args.getString("p7FreshRotationDigest");
        boolean target="target".equals(args.getString("p7FreshRotationDirection"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        assertRotationOrigin(root,initial);
        assertEquals(expectedHead,before.headRecord.recordDigest);
        String original=args.getString("p7FreshRotationOriginal");
        var source=KanataDurableTxControl.generationDbFile(root,original);
        String sourceHash=KanataDurableTxControl.sha256FileHex(source);
        if(phase==KanataDurableTxControl.FreshRotationPhase.PREPARE)assertEquals(original,before.headRecord.activeGenerationId);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        var world=fixture.getString("worldId");var conversation=fixture.getString("conversationId");
        var sourceId=args.getString("p7FreshRestoredFullSource");var replyId=args.getString("p7FreshRestoredFullReply");
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        boolean pre=phase==KanataDurableTxControl.FreshRotationPhase.PREPARE||phase==KanataDurableTxControl.FreshRotationPhase.DECIDE_TARGET
                ||phase==KanataDurableTxControl.FreshRotationPhase.DECIDE_PREVIOUS;
        char[] selected=pre||!target?old:next;
        var invoked=new AtomicBoolean(false);
        KanataDurableTxControl.FreshRestoreRead reader=phase==KanataDurableTxControl.FreshRotationPhase.READ_FINALIZED?
                (chosen,db)->{assertEquals(target,chosen);assertTrue(db.isReadOnly());assertTrue(invoked.compareAndSet(false,true));
                    assertFullReplyUsage(db,world,conversation,sourceId,replyId);}:null;
        KanataDurableTxControl.ControlRecord after;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,wrong,next,se,we,()->true,expectedHead,digest,phase,reader));
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,selected,next,se,we,()->false,expectedHead,digest,phase,reader));
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,selected,next,se,we,()->true,"0".repeat(64),digest,phase,reader));
            if(phase==KanataDurableTxControl.FreshRotationPhase.PREPARE||phase==KanataDurableTxControl.FreshRotationPhase.DECIDE_TARGET)
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,old,wrong,se,we,()->true,expectedHead,digest,phase,reader));
            if(!pre)assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,target?old:next,null,se,we,()->true,expectedHead,digest,phase,reader));
            if(phase==KanataDurableTxControl.FreshRotationPhase.VERIFY){
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,selected,null,se,we,()->true,
                        expectedHead,digest,KanataDurableTxControl.FreshRotationPhase.FINALIZE,null));
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,old,next,se,we,()->true,
                        expectedHead,digest,target?KanataDurableTxControl.FreshRotationPhase.DECIDE_PREVIOUS:KanataDurableTxControl.FreshRotationPhase.DECIDE_TARGET,null));
            }
            assertFalse(invoked.get());
            assertEquals(expectedHead,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
            after=KanataDurableTxControl.advanceFreshRestoredRotationRehearsal(context,assets,selected,pre?next:null,se,we,()->true,expectedHead,digest,phase,reader);
            assertEquals(reader!=null,invoked.get());
        }finally{for(char[] p:new char[][]{old,next,wrong})java.util.Arrays.fill(p,'\0');}
        assertEquals(after.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        if(phase==KanataDurableTxControl.FreshRotationPhase.PREPARE){assertEquals("PREPARED",after.state);assertEquals(original,after.activeGenerationId);}
        else if(phase==KanataDurableTxControl.FreshRotationPhase.DECIDE_TARGET||phase==KanataDurableTxControl.FreshRotationPhase.DECIDE_PREVIOUS
                ||phase==KanataDurableTxControl.FreshRotationPhase.VERIFY)assertEquals("DECISION",after.state);
        else assertEquals("FINALIZED",after.state);
        if(phase!=KanataDurableTxControl.FreshRotationPhase.PREPARE)assertEquals(target?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,after.decisionDirection);
        Bundle marker=new Bundle();marker.putString("ordinaryFreshRotationPhasePid",String.valueOf(Process.myPid()));
        assertRotationOrigin(root,initial);marker.putString("ordinaryFreshRotationInitial",String.valueOf(initial));
        marker.putString("ordinaryFreshRotationPhase",phase.name());marker.putString("ordinaryFreshRotationPhaseHead",after.recordDigest);
        marker.putString("ordinaryFreshRotationPhaseActive",after.activeGenerationId);instr.sendStatus(0,marker);
    }

    @Test public void freshRotatedNativeSessionAndIndependentReadback() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRotationResumeCold"));
        boolean target="target".equals(args.getString("p7FreshRotationDirection"));
        String head=args.getString("p7FreshRotationExpectedHead"),digest=args.getString("p7FreshRotationDigest");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        assertRotationOrigin(root,initial);
        assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",before.reasonCode);
        assertEquals(head,before.headRecord.recordDigest);
        assertEquals(args.getString("p7FreshRotationSelected"),before.headRecord.activeGenerationId);
        assertEquals(target?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,before.headRecord.decisionDirection);
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRotationOriginal"));
        String sourceHash=KanataDurableTxControl.sha256FileHex(source);
        var other=KanataDurableTxControl.generationDbFile(root,target?before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String otherHash=KanataDurableTxControl.sha256FileHex(other);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String text="Fresh rotated native write";
        var send=KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,"text",text));
        var read=KanataP7NativeChatCommand.parse(java.util.Map.of("type","readConversation","worldId",world,"conversationId",conversation));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray(),wrong="wrong-fixture-password".toCharArray();
        char[] selected=target?next:old;
        String id,reply;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,wrong,se,we,()->true,head,digest));
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,target?old:next,se,we,()->true,head,digest));
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,selected,se,we,()->false,head,digest));
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,selected,se,we,()->true,"0".repeat(64),digest));
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,selected,se,we,()->true,head,"0".repeat(64)));
            try(var session=KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,selected,se,we,()->true,head,digest)){
                if(cold){id=args.getString("p7FreshRotationResumeMessage");reply=args.getString("p7FreshRotationResumeReply");}
                else{
                    id=(String)data(session.execute(send)).get("messageId");
                    var plan=session.preparePrivateReply(world,conversation,id);
                    var receipt=session.commitPrivateReply(plan);assertEquals(id,receipt.sourceId());reply=receipt.messageId();
                    assertThrows(Exception.class,()->session.commitPrivateReply(plan));
                }
                assertTrue(id.matches("[0-9a-f-]{36}"));assertTrue(reply.matches("[0-9a-f-]{36}"));
                var rows=(java.util.List<java.util.Map<String,Object>>)data(session.execute(read)).get("messages");
                assertEquals(1L,rows.stream().filter(r->id.equals(r.get("id"))&&text.equals(r.get("text"))).count());
                assertEquals(1L,rows.stream().filter(r->reply.equals(r.get("id"))).count());
                assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                    assertTrue(db.isReadOnly());guard.check();
                    assertRow(db,world,conversation,id,null,1);assertRow(db,world,conversation,reply,id,1);
                    assertFullReplyUsage(db,world,conversation,args.getString("p7FreshRestoredFullSource"),args.getString("p7FreshRestoredFullReply"));
                    guard.check();return Boolean.TRUE;
                }));
            }
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,old,se,we,()->true));
            var vaultSource=new File(root,"ordinary-native-vault-source.v1");
            assertTrue(vaultSource.isFile());
            assertEquals(args.getString("p7NativeVaultDigest"),KanataDurableTxControl.sha256FileHex(new File(root,"ordinary-native-vault-revision-"+args.getString("p7NativeVaultDigest")+".v1")));
            byte[] exact=nativeVaultRecoveredFixture();
            var invoked=new AtomicBoolean(false);
            try{
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,target?old:next,se,we,()->true,head,value->invoked.set(true)));
                assertFalse(invoked.get());
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,selected,se,we,()->true,head,value->{
                    assertTrue(invoked.compareAndSet(false,true));
                    var expectedDoc=new org.json.JSONObject(new String(exact,StandardCharsets.UTF_8));
                    var actualDoc=new org.json.JSONObject(new String(value,StandardCharsets.UTF_8));
                    var records=actualDoc.getJSONArray("records");assertEquals(2,records.length());
                    assertEquals(expectedDoc.getJSONArray("records").getJSONObject(0).toString(),records.getJSONObject(0).toString());
                    assertEquals(expectedDoc.getJSONArray("categories").toString(),actualDoc.getJSONArray("categories").toString());
                    var added=records.getJSONObject(1);
                    assertTrue(added.getString("id").matches("[a-f0-9-]{36}"));
                    assertEquals("原生界面新增条目",added.getString("appName"));assertEquals("ui-fixture-account",added.getString("account"));
                    assertEquals("ui-fixture-secret-not-real",added.getString("password"));assertEquals("未分类",added.getString("category"));
                    assertTrue(added.getBoolean("favorite"));assertEquals(1,added.getJSONArray("extraFields").length());
                    assertEquals("原生备注",added.getJSONArray("extraFields").getJSONObject(0).getString("fieldName"));
                    assertEquals("ui-fixture-extra",added.getJSONArray("extraFields").getJSONObject(0).getString("fieldValue"));
                }));
                assertTrue(invoked.get());
            }finally{java.util.Arrays.fill(exact,(byte)0);}
            assertEquals(args.getString("p7NativeVaultDigest"),KanataDurableTxControl.sha256FileHex(new File(root,"ordinary-native-vault-revision-"+args.getString("p7NativeVaultDigest")+".v1")));
        }finally{for(char[] p:new char[][]{old,next,wrong})java.util.Arrays.fill(p,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",after.reasonCode);assertEquals(head,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        Bundle marker=new Bundle();marker.putString("ordinaryFreshRotationResumePid",String.valueOf(Process.myPid()));
        assertRotationOrigin(root,initial);marker.putString("ordinaryFreshRotationInitial",String.valueOf(initial));
        marker.putString("ordinaryFreshRotationResumeCold",String.valueOf(cold));marker.putString("ordinaryFreshRotationResumeMessage",id);
        marker.putString("ordinaryFreshRotationResumeReply",reply);
        marker.putString("ordinaryFreshRotationVaultVerified","true");instr.sendStatus(0,marker);
    }

    // After the committed rotation, the selected credential owns a new
    // revision lane. Neither the immutable candidate nor prior initial vault
    // may be overwritten. Pending edit blocks vault and chat admission.
    @Test public void freshRotatedSelectedVaultEditAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7SelectedVaultPhase"),head=args.getString("p7FreshRotationExpectedHead"),
                stage=args.getString("p7FreshRotationDigest"),oldInitial=args.getString("p7NativeVaultDigest");
        boolean target="target".equals(args.getString("p7FreshRotationDirection"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",state.reasonCode);
        assertEquals(head,state.headRecord.recordDigest);
        assertEquals(target?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,state.headRecord.decisionDirection);
        var activeDb=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        var otherDb=KanataDurableTxControl.generationDbFile(root,target?state.headRecord.previousGeneration.generationId:state.headRecord.targetGeneration.generationId);
        var baseFile=new File(activeDb.getParentFile(),"ordinary-native-vault.v1");
        var otherFile=new File(otherDb.getParentFile(),"ordinary-native-vault.v1");
        String dbHash=KanataDurableTxControl.sha256FileHex(activeDb),baseDigest=KanataDurableTxControl.sha256FileHex(baseFile),
                otherHash=KanataDurableTxControl.sha256FileHex(otherFile),otherDbHash=KanataDurableTxControl.sha256FileHex(otherDb);
        var original=new File(root,"ordinary-native-vault-revision-"+oldInitial+".v1");
        assertEquals(oldInitial,KanataDurableTxControl.sha256FileHex(original));
        var journal=new File(root,"ordinary-native-vault-selected-"+head);
        var intent=new File(journal,"ordinary-native-vault-append-intent.v1");
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray();
        char[] chosen=target?next:old,unchosen=target?old:next;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        String targetDigest,intentDigest;
        try{
            if("intent".equals(phase)){
                assertFalse(journal.exists());
                var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
                assertEquals(head,binding.head());assertEquals(baseDigest,binding.revision());assertTrue(binding.canEdit());
                byte[] source=nativeVaultRecoveredFixture();
                org.json.JSONObject modified;
                try{modified=vaultRecord(source).put("password","selected-epoch-fixture-password").put("favorite",false);}
                finally{java.util.Arrays.fill(source,(byte)0);}
                var edit=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD,"p7-vault-test-1",modified);
                assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,unchosen,java.util.List.of(edit),se,we,()->true,head,baseDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,chosen,java.util.List.of(edit),se,we,()->true,head,oldInitial,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertFalse(journal.exists());
                var progress=KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,chosen,java.util.List.of(edit),se,we,()->true,head,baseDigest,
                        KanataDurableTxControl.FreshVaultAppendCut.AFTER_INTENT);
                assertFalse(progress.completed());intentDigest=progress.intentDigest();targetDigest=progress.frameDigest();
                assertNotEquals(baseDigest,targetDigest);
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,chosen,se,we,()->true,head,v->fail("pending selected revision exposed")));
                assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,chosen,se,we,()->true,head,stage));
            }else{
                intentDigest=args.getString("p7SelectedVaultIntent");targetDigest=args.getString("p7SelectedVaultTarget");
                if("complete".equals(phase)){
                    assertEquals(intentDigest,KanataDurableTxControl.sha256FileHex(intent));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,unchosen,se,we,()->true,head,intentDigest,targetDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertEquals(intentDigest,KanataDurableTxControl.sha256FileHex(intent));
                    var progress=KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,chosen,se,we,()->true,head,intentDigest,targetDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE);
                    assertTrue(progress.completed());assertEquals(targetDigest,progress.frameDigest());
                }else assertEquals("cold",phase);
                assertFalse(intent.exists());
                var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
                assertEquals(targetDigest,binding.revision());assertTrue(binding.canEdit());
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,unchosen,se,we,()->true,head,v->fail("unchosen credential exposed record")));
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,chosen,se,we,()->true,head,v->{
                    var records=new org.json.JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
                    assertEquals(2,records.length());var updated=records.getJSONObject(0);
                    assertEquals("p7-vault-test-1",updated.getString("id"));assertEquals("selected-epoch-fixture-password",updated.getString("password"));
                    assertFalse(updated.getBoolean("favorite"));assertEquals("synthetic-recovered-account",updated.getString("account"));
                    assertEquals("保留合成中文",updated.getJSONArray("extraFields").getJSONObject(0).getString("fieldValue"));
                    assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                }));
                // No rewrite of the chosen SQLite generation is needed for the
                // independent Vault edit. Read-only worker opens under new scope.
                try(var session=KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,chosen,se,we,()->true,head,stage)){
                    assertNotNull(session);
                }
            }
        }finally{java.util.Arrays.fill(old,'\0');java.util.Arrays.fill(next,'\0');}
        assertEquals(baseDigest,KanataDurableTxControl.sha256FileHex(baseFile));assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(otherFile));
        assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(activeDb));assertEquals(otherDbHash,KanataDurableTxControl.sha256FileHex(otherDb));
        assertEquals(oldInitial,KanataDurableTxControl.sha256FileHex(original));assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new Bundle();marker.putString("ordinaryFreshSelectedVaultPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshSelectedVaultPhase",phase);marker.putString("ordinaryFreshSelectedVaultIntent",intentDigest);
        marker.putString("ordinaryFreshSelectedVaultTarget",targetDigest);instr.sendStatus(0,marker);
    }

    // Re-use a real backup made after rotation, then add an active-only
    // message to distinguish restoring the backup from retaining the live DB.
    // Both encrypted candidates and the latest selected Vault are verified
    // in distinct processes, without changing authoritative HEAD or opening writes.
    @Test public void repeatRestoreAfterRotationStageAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7RepeatRestoreCold"));
        boolean target="target".equals(args.getString("p7FreshRotationDirection"));
        String head=args.getString("p7FreshRotationExpectedHead"),rotationStage=args.getString("p7FreshRotationDigest"),
                selectedVault=args.getString("p7RepeatRestoreVaultDigest"),backupHash=args.getString("p7ExportedSha");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(cold?"P7_ORDINARY_REPEAT_RESTORE_STAGED_VETO":"P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",before.reasonCode);
        assertEquals(head,before.headRecord.recordDigest);
        var currentDb=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        var backup=new File(context.getCacheDir(),"p7-fresh-rotated-export.kpb1");
        assertEquals(backupHash,KanataDurableTxControl.sha256FileHex(backup));
        var selectedFile=new File(new File(root,"ordinary-native-vault-selected-"+head),"ordinary-native-vault-revision-"+selectedVault+".v1");
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(selectedFile));
        var immutableVault=new File(currentDb.getParentFile(),"ordinary-native-vault.v1");
        String immutableHash=KanataDurableTxControl.sha256FileHex(immutableVault);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String backedUp=args.getString("p7FreshRotatedUiMessageId"),resumeMessage=args.getString("p7FreshRotationResumeMessage"),
                resumeReply=args.getString("p7FreshRotationResumeReply");
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray(),
                backupPassword="界面备份🙂-fixture-only".toCharArray();
        char[] master=target?next:old,wrong=target?old:next;
        String stage,sourceOnly,sourceHash;
        try{
            if(!cold){
                var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
                assertEquals(head,binding.head());assertEquals(selectedVault,binding.revision());
                try(var session=KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,head,rotationStage)){
                    var send=KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,"text","再次恢复前仅活动库有的合成记录"));
                    sourceOnly=(String)data(session.execute(send)).get("messageId");
                }
                assertTrue(sourceOnly.matches("[0-9a-f-]{36}"));
                sourceHash=KanataDurableTxControl.sha256FileHex(currentDb);
                var invoked=new AtomicBoolean(false);
                assertThrows(Exception.class,()->KanataDurableTxControl.stageRepeatRestoreAfterRotation(context,assets,wrong,se,we,()->true,
                        new FileInputStream(backup),backup.length(),backupHash,(in,dest,raw)->{invoked.set(true);return null;},head,selectedVault));
                assertThrows(Exception.class,()->KanataDurableTxControl.stageRepeatRestoreAfterRotation(context,assets,master,se,we,()->true,
                        new FileInputStream(backup),backup.length(),backupHash,(in,dest,raw)->{invoked.set(true);return null;},head,"0".repeat(64)));
                assertFalse(invoked.get());
                assertFalse(new File(root,"ordinary-after-rotation-restore-stage.v1").exists());
                var work=new File(context.getNoBackupFilesDir(),"p7-repeat-restore-stage-work");
                assertTrue(work.mkdir());
                var catalog=KanataM6PortableCatalog.load(assets);
                stage=KanataDurableTxControl.stageRepeatRestoreAfterRotation(context,assets,master,se,we,()->true,
                        new FileInputStream(backup),backup.length(),backupHash,(in,dest,raw)->{
                            var decoded=KanataM6SchemeCImporter.importBorrowedCredentialToIsolatedTarget(in,backupPassword,
                                    catalog,work,dest,raw,new AtomicBoolean(false));
                            assertEquals(50,decoded.footerVerifiers.size());assertTrue(decoded.totalBusinessRows>0);
                            return decoded.transcriptHex;
                        },head,selectedVault);
                assertThrows(Exception.class,()->KanataDurableTxControl.stageRepeatRestoreAfterRotation(context,assets,master,se,we,()->true,
                        new FileInputStream(backup),backup.length(),backupHash,(in,dest,raw)->{invoked.set(true);return null;},head,selectedVault));
                assertFalse(invoked.get());
            }else{
                stage=args.getString("p7RepeatRestoreStage");sourceOnly=args.getString("p7RepeatRestoreSourceOnly");
                sourceHash=args.getString("p7RepeatRestoreSourceHash");
            }
            assertTrue(stage.matches("[0-9a-f]{64}"));assertTrue(sourceOnly.matches("[0-9a-f-]{36}"));
            var invoked=new AtomicBoolean(false);
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyRepeatRestoreStageAfterRotation(context,assets,wrong,se,we,()->true,head,stage,
                    (dest,db)->invoked.set(true),v->invoked.set(true)));
            assertThrows(Exception.class,()->KanataDurableTxControl.verifyRepeatRestoreStageAfterRotation(context,assets,master,se,we,()->true,head,"0".repeat(64),
                    (dest,db)->invoked.set(true),v->invoked.set(true)));
            assertFalse(invoked.get());
            var verified=new java.util.HashSet<Boolean>();
            assertEquals(stage,KanataDurableTxControl.verifyRepeatRestoreStageAfterRotation(context,assets,master,se,we,()->true,head,stage,
                    (dest,db)->{
                        assertTrue(db.isReadOnly());assertTrue(verified.add(dest));
                        assertRow(db,world,conversation,backedUp,null,1);
                        assertRow(db,world,conversation,resumeMessage,null,1);
                        assertRow(db,world,conversation,resumeReply,resumeMessage,1);
                        assertRow(db,world,conversation,sourceOnly,null,dest?0:1);
                    },v->{
                        var records=new JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
                        assertEquals(3,records.length());
                        assertEquals("selected-epoch-fixture-password",records.getJSONObject(0).getString("password"));
                        assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                        assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
                    }));
            assertEquals(java.util.Set.of(false,true),verified);
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,head,rotationStage));
            assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->fail("staged restore allowed normal vault access")));
        }finally{for(char[] secret:new char[][]{old,next,backupPassword})java.util.Arrays.fill(secret,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_STAGED_VETO",after.reasonCode);assertEquals(head,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(currentDb));
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(selectedFile));
        assertEquals(immutableHash,KanataDurableTxControl.sha256FileHex(immutableVault));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new Bundle();marker.putString("ordinaryRepeatRestorePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRepeatRestoreCold",String.valueOf(cold));marker.putString("ordinaryRepeatRestoreStage",stage);
        marker.putString("ordinaryRepeatRestoreSourceOnly",sourceOnly);marker.putString("ordinaryRepeatRestoreSourceHash",sourceHash);
        instr.sendStatus(0,marker);
    }

    @Test public void repeatRestoreDecisionAndIndependentColdReadback()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var phase=KanataDurableTxControl.FreshRestorePhase.valueOf(args.getString("p7RepeatRestorePhase"));
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        boolean restoreTarget="target".equals(args.getString("p7RepeatRestoreDirection"));
        String head=args.getString("p7RepeatRestoreHead"),stage=args.getString("p7RepeatRestoreStage"),
                selectedVault=args.getString("p7RepeatRestoreVaultDigest"),rotationHead=args.getString("p7FreshRotationExpectedHead"),
                source=args.getString("p7FreshRotationSelected"),sourceHash=args.getString("p7RepeatRestoreSourceHash"),
                sourceOnly=args.getString("p7RepeatRestoreSourceOnly");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(head,before.headRecord.recordDigest);
        var currentDb=KanataDurableTxControl.generationDbFile(root,source);
        var selectedFile=new File(new File(root,"ordinary-native-vault-selected-"+rotationHead),"ordinary-native-vault-revision-"+selectedVault+".v1");
        var immutableVault=new File(currentDb.getParentFile(),"ordinary-native-vault.v1");
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(currentDb));
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(selectedFile));
        String immutableHash=KanataDurableTxControl.sha256FileHex(immutableVault);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String backedUp=args.getString("p7FreshRotatedUiMessageId"),resumeMessage=args.getString("p7FreshRotationResumeMessage"),
                resumeReply=args.getString("p7FreshRotationResumeReply");
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray();
        char[] master=rotatedTarget?next:old,wrong=rotatedTarget?old:next;
        var invoked=new AtomicBoolean(false);var vaultInvoked=new AtomicBoolean(false);
        boolean read=phase==KanataDurableTxControl.FreshRestorePhase.READ_FINALIZED;
        KanataDurableTxControl.FreshRestoreRead reader=read?(target,db)->{
            assertTrue(invoked.compareAndSet(false,true));assertTrue(db.isReadOnly());assertEquals(restoreTarget,target);
            assertRow(db,world,conversation,backedUp,null,1);assertRow(db,world,conversation,resumeMessage,null,1);
            assertRow(db,world,conversation,resumeReply,resumeMessage,1);assertRow(db,world,conversation,sourceOnly,null,target?0:1);
        }:null;
        KanataDurableTxControl.FreshVaultRead vaultReader=read?v->{
            assertTrue(vaultInvoked.compareAndSet(false,true));
            var records=new JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
            assertEquals(3,records.length());
            assertEquals("selected-epoch-fixture-password",records.getJSONObject(0).getString("password"));
            assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
            assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
        }:null;
        KanataDurableTxControl.ControlRecord result;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,wrong,se,we,()->true,head,stage,phase,reader,vaultReader));
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,master,se,we,()->true,"0".repeat(64),stage,phase,reader,vaultReader));
            assertThrows(Exception.class,()->KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,master,se,we,()->true,head,"0".repeat(64),phase,reader,vaultReader));
            assertFalse(invoked.get());assertFalse(vaultInvoked.get());
            if(phase==KanataDurableTxControl.FreshRestorePhase.VERIFY){
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,master,se,we,()->true,head,stage,
                        KanataDurableTxControl.FreshRestorePhase.FINALIZE,null,null));
                assertThrows(Exception.class,()->KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,master,se,we,()->true,head,stage,
                        restoreTarget?KanataDurableTxControl.FreshRestorePhase.DECIDE_PREVIOUS:KanataDurableTxControl.FreshRestorePhase.DECIDE_TARGET,null,null));
            }
            assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
            result=KanataDurableTxControl.advanceRepeatRestoreRehearsal(context,assets,master,se,we,()->true,head,stage,phase,reader,vaultReader);
            assertEquals(read,invoked.get());assertEquals(read,vaultInvoked.get());
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,rotationHead,args.getString("p7FreshRotationDigest")));
            assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,result.recordDigest,v->fail("ordinary vault access before resumed")));
        }finally{java.util.Arrays.fill(old,'\0');java.util.Arrays.fill(next,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(result.recordDigest,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(currentDb));
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(selectedFile));
        assertEquals(immutableHash,KanataDurableTxControl.sha256FileHex(immutableVault));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        switch(phase){
            case PREPARE -> {
                assertEquals("P7_ORDINARY_REPEAT_RESTORE_PREPARED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_PREPARED,result.state);
                assertEquals(source,result.activeGenerationId);
                assertEquals(KanataDurableTxControl.DIR_NONE,result.decisionDirection);
            }
            case DECIDE_TARGET, DECIDE_PREVIOUS, VERIFY -> {
                assertEquals("P7_ORDINARY_REPEAT_RESTORE_DECIDED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_DECISION,result.state);
                assertNotEquals(source,result.activeGenerationId);
                assertEquals(args.getString("p7RepeatRestoreDirection"),result.decisionDirection);
            }
            case FINALIZE, READ_FINALIZED -> {
                assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",after.reasonCode);
                assertEquals(KanataDurableTxControl.STATE_FINALIZED,result.state);
                assertNotEquals(source,result.activeGenerationId);
                assertEquals(args.getString("p7RepeatRestoreDirection"),result.decisionDirection);
            }
        }
        if(phase==KanataDurableTxControl.FreshRestorePhase.VERIFY||read)assertEquals(head,result.recordDigest);
        Bundle marker=new Bundle();
        marker.putString("ordinaryRepeatDecisionPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRepeatDecisionHead",result.recordDigest);
        marker.putString("ordinaryRepeatDecisionActive",result.activeGenerationId);
        marker.putString("ordinaryRepeatDecisionPhase",phase.name());
        if(read)marker.putString("ordinaryRepeatDecisionVaultAndDbVerified","true");
        instr.sendStatus(0,marker);
    }

    @Test public void repeatRestoredNativeSessionAndIndependentReadback()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7RepeatResumeCold"));
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        boolean restoreTarget="target".equals(args.getString("p7RepeatRestoreDirection"));
        String head=args.getString("p7RepeatRestoreHead"),stage=args.getString("p7RepeatRestoreStage"),
                rotationHead=args.getString("p7FreshRotationExpectedHead"),source=args.getString("p7FreshRotationSelected"),
                sourceHash=args.getString("p7RepeatRestoreSourceHash"),sourceOnly=args.getString("p7RepeatRestoreSourceOnly"),
                selectedVault=args.getString("p7RepeatRestoreVaultDigest");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(head,before.headRecord.recordDigest);
        assertEquals(args.getString("p7RepeatRestoreSelected"),before.headRecord.activeGenerationId);
        assertEquals(restoreTarget?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,before.headRecord.decisionDirection);
        var sourceDb=KanataDurableTxControl.generationDbFile(root,source);
        var selectedDb=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        var otherDb=KanataDurableTxControl.generationDbFile(root,restoreTarget?before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String otherHash=KanataDurableTxControl.sha256FileHex(otherDb),beforeHash=KanataDurableTxControl.sha256FileHex(selectedDb);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(sourceDb));
        var vaultFile=new File(new File(root,"ordinary-native-vault-selected-"+rotationHead),"ordinary-native-vault-revision-"+selectedVault+".v1");
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(vaultFile));
        var marker=new File(root,"ordinary-after-rotation-restore-resumed.v1");
        assertEquals(cold,marker.exists());
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String backedUp=args.getString("p7FreshRotatedUiMessageId"),resumeMessage=args.getString("p7FreshRotationResumeMessage"),
                resumeReply=args.getString("p7FreshRotationResumeReply");
        String text="再次恢复选中库后原生写入";
        var send=KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,"text",text));
        var read=KanataP7NativeChatCommand.parse(java.util.Map.of("type","readConversation","worldId",world,"conversationId",conversation));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray();
        char[] master=rotatedTarget?next:old,wrong=rotatedTarget?old:next;
        String id,reply;
        try{
            assertThrows(Exception.class,()->KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,wrong,se,we,()->true,head,stage));
            assertThrows(Exception.class,()->KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,rotationHead,stage));
            assertThrows(Exception.class,()->KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->false,head,stage));
            assertThrows(Exception.class,()->KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,head,"0".repeat(64)));
            assertEquals(cold,marker.exists());
            try(var session=KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,head,stage)){
                assertTrue(marker.isFile());
                if(cold){id=args.getString("p7RepeatResumeMessage");reply=args.getString("p7RepeatResumeReply");}
                else{
                    id=(String)data(session.execute(send)).get("messageId");
                    var plan=session.preparePrivateReply(world,conversation,id);
                    var receipt=session.commitPrivateReply(plan);assertEquals(id,receipt.sourceId());reply=receipt.messageId();
                    assertThrows(Exception.class,()->session.commitPrivateReply(plan));
                }
                assertTrue(id.matches("[0-9a-f-]{36}"));assertTrue(reply.matches("[0-9a-f-]{36}"));
                var rows=(java.util.List<java.util.Map<String,Object>>)data(session.execute(read)).get("messages");
                assertEquals(1L,rows.stream().filter(r->id.equals(r.get("id"))&&text.equals(r.get("text"))).count());
                assertEquals(1L,rows.stream().filter(r->reply.equals(r.get("id"))).count());
                assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                    assertTrue(db.isReadOnly());guard.check();
                    assertRow(db,world,conversation,backedUp,null,1);assertRow(db,world,conversation,resumeMessage,null,1);
                    assertRow(db,world,conversation,resumeReply,resumeMessage,1);assertRow(db,world,conversation,sourceOnly,null,restoreTarget?0:1);
                    assertRow(db,world,conversation,id,null,1);assertRow(db,world,conversation,reply,id,1);
                    guard.check();return Boolean.TRUE;
                }));
            }
            assertThrows(Exception.class,()->KanataDurableTxControl.openFreshRotatedConversationSession(context,assets,master,se,we,()->true,rotationHead,args.getString("p7FreshRotationDigest")));
            var invoked=new AtomicBoolean(false);
            assertThrows(Exception.class,()->KanataDurableTxControl.readRepeatRestoredVaultRehearsal(context,assets,wrong,se,we,()->true,head,stage,v->invoked.set(true)));
            assertFalse(invoked.get());
            KanataDurableTxControl.readRepeatRestoredVaultRehearsal(context,assets,master,se,we,()->true,head,stage,v->{
                assertTrue(invoked.compareAndSet(false,true));
                var records=new JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
                assertEquals(3,records.length());
                assertEquals("selected-epoch-fixture-password",records.getJSONObject(0).getString("password"));
                assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
            });
            assertTrue(invoked.get());
        }finally{java.util.Arrays.fill(old,'\0');java.util.Arrays.fill(next,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",after.reasonCode);
        assertEquals(head,after.headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(sourceDb));
        assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(otherDb));
        assertEquals(selectedVault,KanataDurableTxControl.sha256FileHex(vaultFile));
        String afterHash=KanataDurableTxControl.sha256FileHex(selectedDb);
        if(cold){assertEquals(beforeHash,afterHash);assertEquals(args.getString("p7RepeatResumeHash"),afterHash);}
        else assertNotEquals(beforeHash,afterHash);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var result=new Bundle();result.putString("ordinaryRepeatResumePid",String.valueOf(Process.myPid()));
        result.putString("ordinaryRepeatResumeCold",String.valueOf(cold));
        result.putString("ordinaryRepeatResumeMessage",id);result.putString("ordinaryRepeatResumeReply",reply);
        result.putString("ordinaryRepeatResumeHash",afterHash);
        result.putString("ordinaryRepeatResumeVaultVerified","true");instr.sendStatus(0,result);
    }

    @Test public void repeatRestoredVaultEditAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7RepeatVaultPhase"),head=args.getString("p7RepeatRestoreHead"),stage=args.getString("p7RepeatRestoreStage"),
                rotationHead=args.getString("p7FreshRotationExpectedHead"),baseDigest=args.getString("p7RepeatRestoreVaultDigest");
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",state.reasonCode);assertEquals(head,state.headRecord.recordDigest);
        var selectedDb=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        var sourceDb=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRotationSelected"));
        String selectedHash=KanataDurableTxControl.sha256FileHex(selectedDb),sourceHash=args.getString("p7RepeatRestoreSourceHash");
        assertEquals(args.getString("p7RepeatResumeHash"),selectedHash);assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(sourceDb));
        var historical=new File(root,"ordinary-native-vault-selected-"+rotationHead);
        var oldRevision=new File(historical,"ordinary-native-vault-revision-"+baseDigest+".v1");
        var oldHead=new File(historical,"ordinary-native-vault-revision-head.v1");
        String oldJournalHash=KanataDurableTxControl.sha256FileHex(oldHead);
        assertEquals(baseDigest,KanataDurableTxControl.sha256FileHex(oldRevision));
        var journal=new File(root,"ordinary-native-vault-repeat-"+head);var intent=new File(journal,"ordinary-native-vault-append-intent.v1");
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        var read=KanataP7NativeChatCommand.parse(java.util.Map.of("type","readConversation","worldId",world,"conversationId",conversation));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] old="Synthetic-P7-ordinary-stage-4681".toCharArray(),next="原生改密🙂-fixture-only".toCharArray();
        char[] master=rotatedTarget?next:old,wrong=rotatedTarget?old:next;
        String revision,intentDigest;
        try{
            if("intent".equals(phase)){
                assertFalse(journal.exists());
                var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
                assertEquals(head,binding.head());assertEquals(baseDigest,binding.revision());assertTrue(binding.canEdit());
                var modified=new java.util.concurrent.atomic.AtomicReference<JSONObject>();
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->{
                    var records=new JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
                    assertEquals(3,records.length());assertEquals("selected-epoch-fixture-password",records.getJSONObject(0).getString("password"));
                    modified.set(records.getJSONObject(0).put("password","repeat-epoch-fixture-password").put("favorite",true));
                }));
                var edit=vaultEdit(KanataP7NativeVaultSnapshot.EditKind.UPDATE_RECORD,"p7-vault-test-1",modified.get());
                assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,wrong,java.util.List.of(edit),se,we,()->true,head,baseDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertThrows(Exception.class,()->KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,java.util.List.of(edit),se,we,()->true,rotationHead,baseDigest,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                assertFalse(journal.exists());
                try(var session=KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,head,stage)){
                    var progress=KanataDurableTxControl.editFreshNativeVaultRehearsal(context,assets,master,java.util.List.of(edit),se,we,()->true,head,baseDigest,
                            KanataDurableTxControl.FreshVaultAppendCut.AFTER_INTENT);
                    assertFalse(progress.completed());revision=progress.frameDigest();intentDigest=progress.intentDigest();
                    assertNotEquals(revision,baseDigest);
                    assertThrows(Exception.class,()->session.execute(read));
                }
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->fail("pending repeat Vault exposed")));
                assertThrows(Exception.class,()->KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,head,stage));
            }else{
                revision=args.getString("p7RepeatVaultRevision");intentDigest=args.getString("p7RepeatVaultIntent");
                if("complete".equals(phase)){
                    assertEquals(intentDigest,KanataDurableTxControl.sha256FileHex(intent));
                    assertThrows(Exception.class,()->KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,wrong,se,we,()->true,head,intentDigest,revision,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE));
                    assertEquals(intentDigest,KanataDurableTxControl.sha256FileHex(intent));
                    var progress=KanataDurableTxControl.resumeFreshNativeVaultAppend(context,assets,master,se,we,()->true,head,intentDigest,revision,KanataDurableTxControl.FreshVaultAppendCut.COMPLETE);
                    assertTrue(progress.completed());assertEquals(revision,progress.frameDigest());
                }else assertEquals("cold",phase);
                assertFalse(intent.exists());
                var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
                assertEquals(head,binding.head());assertEquals(revision,binding.revision());assertTrue(binding.canEdit());
                assertThrows(Exception.class,()->KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,wrong,se,we,()->true,head,v->fail("unchosen credential exposed record")));
                assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,master,se,we,()->true,head,v->{
                    var records=new JSONObject(new String(v,StandardCharsets.UTF_8)).getJSONArray("records");
                    assertEquals(3,records.length());var updated=records.getJSONObject(0);
                    assertEquals("p7-vault-test-1",updated.getString("id"));assertEquals("repeat-epoch-fixture-password",updated.getString("password"));
                    assertTrue(updated.getBoolean("favorite"));assertEquals("synthetic-recovered-account",updated.getString("account"));
                    assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                    assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
                }));
                try(var session=KanataDurableTxControl.openRepeatRestoredConversationSession(context,assets,master,se,we,()->true,head,stage)){
                    assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                        guard.check();assertRow(db,world,conversation,args.getString("p7RepeatResumeMessage"),null,1);
                        assertRow(db,world,conversation,args.getString("p7RepeatResumeReply"),args.getString("p7RepeatResumeMessage"),1);
                        guard.check();return Boolean.TRUE;
                    }));
                }
            }
        }finally{java.util.Arrays.fill(old,'\0');java.util.Arrays.fill(next,'\0');}
        assertEquals(baseDigest,KanataDurableTxControl.sha256FileHex(oldRevision));
        assertEquals(oldJournalHash,KanataDurableTxControl.sha256FileHex(oldHead));
        assertEquals(selectedHash,KanataDurableTxControl.sha256FileHex(selectedDb));assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(sourceDb));
        assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var out=new Bundle();out.putString("ordinaryRepeatVaultPid",String.valueOf(Process.myPid()));
        out.putString("ordinaryRepeatVaultPhase",phase);out.putString("ordinaryRepeatVaultRevision",revision);
        out.putString("ordinaryRepeatVaultIntent",intentDigest);out.putString("ordinaryRepeatVaultHistoricalHead",oldJournalHash);
        instr.sendStatus(0,out);
    }

    private static String stageRotation(boolean initial,android.content.Context context,android.content.Context assets,
            char[] old,char[] next,long se,long we,java.util.function.BooleanSupplier current)throws Exception{
        return initial?KanataDurableTxControl.stageFreshInitialRotationRehearsal(context,assets,old,next,se,we,current):
                KanataDurableTxControl.stageFreshRestoredRotationRehearsal(context,assets,old,next,se,we,current);
    }

    private static void assertRotationOrigin(File root,boolean initial){
        for(String name:new String[]{"ordinary-firstgen-restore-stage.v1","ordinary-firstgen-restore-verified.v1",
                "ordinary-firstgen-restore-resumed.v1"})assertEquals(!initial,new File(root,name).isFile());
    }

    private static void assertFullReplyUsage(net.zetetic.database.sqlcipher.SQLiteDatabase db,String world,String conversation,
            String source,String reply){
        assertRow(db,world,conversation,source,null,1);assertRow(db,world,conversation,reply,source,1);
        String turn;
        try(var row=db.rawQuery("SELECT turn_id FROM messages WHERE world_id=? AND conversation_id=? AND id=?",
                new Object[]{world,conversation,source})){
            assertTrue(row.moveToFirst());turn=row.getString(0);assertNotNull(turn);assertFalse(row.moveToNext());
        }
        try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                new Object[]{world,conversation,turn})){
            assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals("p7-offline-rehearsal",row.getString(1));
            assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));assertFalse(row.moveToNext());
        }
    }

    private static void assertRow(net.zetetic.database.sqlcipher.SQLiteDatabase db,String world,String conversation,
                                  String id,String replyTo,int count) {
        String sql="SELECT reply_to_message_id FROM messages WHERE world_id=? AND conversation_id=? AND id=?";
        try(var row=db.rawQuery(sql,new Object[]{world,conversation,id})){
            if(count==0)assertFalse(row.moveToFirst());
            else{
                assertTrue(row.moveToFirst());
                if(replyTo!=null)assertEquals(replyTo,row.getString(0));
                assertFalse(row.moveToNext());
            }
        }
    }
}
