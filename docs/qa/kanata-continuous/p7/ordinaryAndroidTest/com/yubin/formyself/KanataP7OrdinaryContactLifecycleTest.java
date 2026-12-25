package com.yubin.formyself;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

/** Separate signed native DB transactions, actual OS dispatch after durable
 * claim, and fresh-process settlement/readback. No real model/provider or
 * release route. All identity, messages and notifications are synthetic. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryContactLifecycleTest {
    @Test public void ordinaryContactLifecycle()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7ContactPhase"),world=args.getString("p7ContactWorld"),conversation=args.getString("p7ContactConversation");
        boolean delivery="deliver".equals(phase);
        var stage=delivery?KanataP7NativeContactRehearsal.Stage.READ:
            KanataP7NativeContactRehearsal.Stage.valueOf(phase.toUpperCase(java.util.Locale.ROOT));
        boolean generate=stage==KanataP7NativeContactRehearsal.Stage.GENERATE;
        boolean notifications="true".equals(args.getString("p7ContactNotifications"));
        String outcome=args.getString("p7ContactOutcome");
        String task=generate?null:args.getString("p7ContactTask"),message=generate?null:args.getString("p7ContactMessage");
        long at=generate?0L:Long.parseLong(args.getString("p7ContactAt"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ContactBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        KanataP7NativeContactRehearsal.Receipt receipt;
        try{
            if(generate){
                try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(session);
                    at=(Long)session.backup((db,guard)->{guard.check();long value=KanataP7NativeContactRehearsal.nextTime(db,world,conversation);guard.check();return value;});
                }
            }
            var request=new KanataP7NativeContactRehearsal.Request(stage,world,conversation,at,notifications,task,message,outcome);
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                if(stage==KanataP7NativeContactRehearsal.Stage.READ)
                    receipt=(KanataP7NativeContactRehearsal.Receipt)session.backup((db,guard)->{
                        guard.check();var proof=KanataP7NativeContactRehearsal.verify(db,request,request.taskId(),request.messageId(),outcome);guard.check();return proof;
                    });
                else receipt=session.contactRehearsal(request);
                var exact=receipt;
                // Independent read-only native connection after the transaction
                // committed. Never treat the renderer's receipt alone as proof.
                session.backup((db,guard)->{
                    guard.check();assertEquals(exact,KanataP7NativeContactRehearsal.verify(db,request,exact.task(),exact.message(),exact.outcome()));
                    guard.check();return true;
                });
            }
            if(!generate){
                assertEquals(task,receipt.task());assertEquals(message,receipt.message());
                assertEquals(Integer.parseInt(args.getString("p7ContactNotificationId")),receipt.notificationId());
                assertEquals(args.getString("p7ContactOtherDigest"),receipt.otherDigest());
            }
            // Cold observation of disabled, already dispatched, settled or
            // ambiguous in-flight tasks must never admit a duplicate claim.
            if(!delivery&&stage==KanataP7NativeContactRehearsal.Stage.READ&&(!notifications||!"none".equals(outcome))){
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);
                    var replay=new KanataP7NativeContactRehearsal.Request(KanataP7NativeContactRehearsal.Stage.CLAIM,
                        world,conversation,receipt.generatedAt(),true,receipt.task(),receipt.message(),"dispatching");
                    assertThrows(IllegalStateException.class,()->denied.contactRehearsal(replay));
                }
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(stage==KanataP7NativeContactRehearsal.Stage.READ)assertEquals(hash,after);else assertNotEquals(hash,after);
        String observed="none";
        if(delivery){
            assertEquals("dispatching",receipt.outcome());
            boolean grant="true".equals(args.getString("p7ContactPermission"));
            observed=deliverActual(context,assets,receipt,grant);
            assertEquals(after,KanataDurableTxControl.sha256FileHex(file));
        }
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var proof=new android.os.Bundle();proof.putString("ordinaryContactPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryContactDb",after);proof.putString("ordinaryContactPhase",phase);proof.putString("ordinaryContactTask",receipt.task());
        proof.putString("ordinaryContactMessage",receipt.message());proof.putString("ordinaryContactNotificationId",String.valueOf(receipt.notificationId()));
        proof.putString("ordinaryContactAt",String.valueOf(receipt.generatedAt()));proof.putString("ordinaryContactOtherDigest",receipt.otherDigest());
        proof.putString("ordinaryContactOutcome",receipt.outcome());proof.putString("ordinaryContactPlatformOutcome",observed);
        proof.putString("ordinaryContactExact","true");instr.sendStatus(0,proof);
    }
    private static String deliverActual(Context context,Context assets,KanataP7NativeContactRehearsal.Receipt receipt,boolean granted)throws Exception{
        assertEquals(granted,context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED);
        var manager=context.getSystemService(NotificationManager.class);
        assertNotNull(manager);assertEquals(granted,manager.areNotificationsEnabled());
        if(granted)assertTrue(context.getSystemService(AlarmManager.class).canScheduleExactAlarms());
        int id=receipt.notificationId();assertNull(KanataP7OrdinaryNotificationPlatformTest.active(manager,id));
        String script;try(var input=assets.getAssets().open("kanata-p7-notification-platform-test.js")){
            script=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        assertTrue(script.length()>100&&script.length()<262144);
        var target=new JSONObject().put("notificationId",id).put("taskId",receipt.task());
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            long deadline=SystemClock.elapsedRealtime()+45000;boolean ready=false;
            while(SystemClock.elapsedRealtime()<deadline){
                if("true".equals(KanataP7OrdinaryNotificationPlatformTest.eval(ui,"Boolean(window.Capacitor&&window.Capacitor.isPluginAvailable&&window.Capacitor.isPluginAvailable('LocalNotifications'))"))){ready=true;break;}
                Thread.sleep(150);
            }
            assertTrue(ready);
            var result=KanataP7OrdinaryNotificationPlatformTest.run(ui,script,granted?"granted":"denied",target);
            assertEquals(1,result.getInt("checks"));assertEquals(0,result.getInt("prompts"));
            assertEquals(granted?1:0,result.getInt("schedules"));
            if(!granted){
                assertEquals("denied",result.getString("status"));assertFalse(result.getBoolean("pending"));
                assertNull(KanataP7OrdinaryNotificationPlatformTest.active(manager,id));return "denied";
            }
            try{
                assertEquals("scheduled",result.getString("status"));
                var posted=KanataP7OrdinaryNotificationPlatformTest.awaitActive(manager,id,45000).getNotification();
                assertEquals("formyself-kanata-v1",posted.getChannelId());assertEquals(Notification.VISIBILITY_PRIVATE,posted.visibility);
                assertEquals("彼方 · Kanata",posted.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
                assertEquals("有一条新的角色消息，解锁后查看。",posted.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
                return "sent";
            }finally{
                var cleaned=KanataP7OrdinaryNotificationPlatformTest.run(ui,script,"cleanup",target);
                assertEquals("cleanup",cleaned.getString("status"));assertFalse(cleaned.getBoolean("pending"));
                long until=SystemClock.elapsedRealtime()+15000;
                while(KanataP7OrdinaryNotificationPlatformTest.active(manager,id)!=null&&SystemClock.elapsedRealtime()<until)Thread.sleep(150);
                assertNull(KanataP7OrdinaryNotificationPlatformTest.active(manager,id));
            }
        }
    }
}
