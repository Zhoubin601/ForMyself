package com.yubin.formyself;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Actual product platform adapter through Capacitor's native notification
 *  bridge. The JS input is compiled into this signed disposable TEST APK only;
 *  no app renderer hook, actual provider, or production notification authority. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryNotificationPlatformTest {
    private static final int KANATA_ID=910999997,OTHER_ID=820999997;
    private static final String OTHER_CHANNEL="p7-synthetic-other-module",CHANNEL="formyself-kanata-v1";
    private static final String SLOT="window.__p7NotificationFixtureResult";
    @Test public void actualNotificationPermissionAndDelivery()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        Context context=instr.getTargetContext(),assets=instr.getContext();
        assertEquals("true",args.getString("p7DisposableOrdinaryEmulator"));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertEquals(34,android.os.Build.VERSION.SDK_INT);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean granted="true".equals(args.getString("p7NotificationGranted"));
        assertEquals(granted,context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED);
        var manager=context.getSystemService(NotificationManager.class);
        assertNotNull(manager);assertEquals(granted,manager.areNotificationsEnabled());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);
        assertEquals(args.getString("p7NotificationBeforeDb"),hash);
        String script;
        try(var input=assets.getAssets().open("kanata-p7-notification-platform-test.js")){
            script=new String(input.readAllBytes(),StandardCharsets.UTF_8);
        }
        assertTrue(script.length()>100&&script.length()<262144);
        assertNull(active(manager,KANATA_ID));assertNull(active(manager,OTHER_ID));
        if(granted){
            assertTrue(context.getSystemService(AlarmManager.class).canScheduleExactAlarms());
            manager.createNotificationChannel(new NotificationChannel(OTHER_CHANNEL,"Synthetic other module",NotificationManager.IMPORTANCE_DEFAULT));
            manager.notify(OTHER_ID,new Notification.Builder(context,OTHER_CHANNEL)
                .setContentTitle("Synthetic unrelated reminder").setContentText("Other module sentinel")
                .setSmallIcon(android.R.drawable.ic_dialog_info).build());
            awaitActive(manager,OTHER_ID,15000);
        }
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            long until=SystemClock.elapsedRealtime()+45000;
            boolean ready=false;
            while(SystemClock.elapsedRealtime()<until){
                if("true".equals(eval(ui,"Boolean(window.Capacitor&&window.Capacitor.isPluginAvailable&&window.Capacitor.isPluginAvailable('LocalNotifications'))"))){ready=true;break;}
                Thread.sleep(150);
            }
            assertTrue("Actual Capacitor LocalNotifications plugin absent",ready);
            JSONObject result=run(ui,script,granted?"granted":"denied");
            assertEquals(1,result.getInt("checks"));assertEquals(0,result.getInt("prompts"));
            assertEquals(granted?1:0,result.getInt("channels"));
            assertEquals(granted?1:0,result.getInt("schedules"));
            if(!granted){
                assertEquals("denied",result.getString("status"));assertFalse(result.getBoolean("pending"));
                assertNull(active(manager,KANATA_ID));
            }else{
                try{
                    assertEquals("scheduled",result.getString("status"));
                    StatusBarNotification posted=awaitActive(manager,KANATA_ID,45000);
                    Notification notification=posted.getNotification();
                    assertEquals(CHANNEL,notification.getChannelId());
                    assertEquals(Notification.VISIBILITY_PRIVATE,notification.visibility);
                    assertEquals("彼方 · Kanata",notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
                    assertEquals("有一条新的角色消息，解锁后查看。",notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
                    assertNotNull("Other module notification was removed",active(manager,OTHER_ID));
                }finally{
                    // Cancel only our synthetic fixture ID through the same
                    // real plugin, never all notifications or other modules.
                    JSONObject cleaned=run(ui,script,"cleanup");
                    assertEquals("cleanup",cleaned.getString("status"));
                    assertFalse(cleaned.getBoolean("pending"));
                    long cancelDeadline=SystemClock.elapsedRealtime()+15000;
                    while(active(manager,KANATA_ID)!=null&&SystemClock.elapsedRealtime()<cancelDeadline)Thread.sleep(150);
                    assertNull(active(manager,KANATA_ID));
                    assertNotNull(active(manager,OTHER_ID));
                }
            }
        }finally{
            if(granted){manager.cancel(OTHER_ID);manager.deleteNotificationChannel(OTHER_CHANNEL);}
        }
        assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var proof=new android.os.Bundle();
        proof.putString("ordinaryNotificationPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryNotificationDb",hash);
        proof.putString("ordinaryNotificationGranted",String.valueOf(granted));
        proof.putString("ordinaryNotificationActualPlatform","true");
        proof.putString("ordinaryNotificationActualPosted",String.valueOf(granted));
        proof.putString("ordinaryNotificationOtherPreserved",String.valueOf(granted));
        instr.sendStatus(0,proof);
    }
    static StatusBarNotification active(NotificationManager manager,int id){
        for(StatusBarNotification n:manager.getActiveNotifications())if(n.getId()==id)return n;
        return null;
    }
    static StatusBarNotification awaitActive(NotificationManager manager,int id,long timeout)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+timeout;
        while(SystemClock.elapsedRealtime()<deadline){
            StatusBarNotification result=active(manager,id);if(result!=null)return result;
            Thread.sleep(150);
        }
        throw new AssertionError("P7_NOTIFICATION_OS_DELIVERY_TIMEOUT");
    }
    static String eval(ActivityScenario<MainActivity> ui,String js)throws Exception{
        var answer=new CompletableFuture<String>();
        ui.onActivity(activity->activity.getBridge().getWebView().evaluateJavascript(js,answer::complete));
        return answer.get(30,TimeUnit.SECONDS);
    }
    static JSONObject run(ActivityScenario<MainActivity> ui,String script,String mode)throws Exception{
        return run(ui,script,mode,null);
    }
    static JSONObject run(ActivityScenario<MainActivity> ui,String script,String mode,JSONObject target)throws Exception{
        eval(ui,"window.__p7NotificationFixtureMode="+JSONObject.quote(mode)
            +";window.__p7NotificationFixtureTarget="+(target==null?"null":target.toString())+";"+script);
        long deadline=SystemClock.elapsedRealtime()+30000;
        while(SystemClock.elapsedRealtime()<deadline){
            String raw=eval(ui,SLOT+"==null?null:JSON.stringify("+SLOT+")");
            if(!"null".equals(raw)){
                Object value=new JSONTokener(raw).nextValue();
                if(value instanceof String json)return new JSONObject(json);
            }
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NOTIFICATION_BRIDGE_TIMEOUT");
    }
}
