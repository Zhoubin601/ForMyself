package com.yubin.formyself;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.SystemClock;
import java.util.function.BooleanSupplier;

/** Actual OS delivery for an already committed, one-use contact admission.
 * No prompt for permissions, no alarm, private generic text, no existing
 * notification replaced. A failed observation is never auto-retried. */
final class KanataP7NativeActualContactNotification {
    private static final String CHANNEL="formyself-kanata-v1";
    private KanataP7NativeActualContactNotification(){}
    private static android.service.notification.StatusBarNotification active(NotificationManager manager,int id){
        for(var notice:manager.getActiveNotifications())if(notice.getId()==id&&notice.getTag()==null)return notice;
        return null;
    }
    static String deliver(Context context,int id,BooleanSupplier live)throws Exception{
        if((!BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL&&!KanataP7NativeChatPlugin.productBuild(context))||context==null||!"com.yubin.formyself".equals(context.getPackageName())
                ||id<910000000||id>=911000000||!live.getAsBoolean())throw new IllegalStateException("P7_CONTACT_NOTIFICATION_REFUSED");
        var manager=context.getSystemService(NotificationManager.class);
        if(manager==null)return "failed";
        if(Build.VERSION.SDK_INT>=33&&context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
                ||!manager.areNotificationsEnabled())return "denied";
        if(active(manager,id)!=null)return "failed";
        if(Build.VERSION.SDK_INT>=26){
            var channel=manager.getNotificationChannel(CHANNEL);
            if(channel==null){manager.createNotificationChannel(new NotificationChannel(CHANNEL,"彼方消息",NotificationManager.IMPORTANCE_DEFAULT));channel=manager.getNotificationChannel(CHANNEL);}
            if(channel==null)return "failed";
            if(channel.getImportance()==NotificationManager.IMPORTANCE_NONE)return "denied";
        }
        if(!live.getAsBoolean())throw new IllegalStateException("P7_CONTACT_NOTIFICATION_REFUSED");
        Notification.Builder builder=Build.VERSION.SDK_INT>=26?new Notification.Builder(context,CHANNEL):new Notification.Builder(context);
        var notification=builder.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("彼方 · Kanata")
            .setContentText("有一条新的角色消息，解锁后查看。").setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true).build();
        try{manager.notify(id,notification);}catch(SecurityException denied){return "denied";}catch(RuntimeException failed){return "failed";}
        long until=SystemClock.elapsedRealtime()+2000;
        do{
            if(!live.getAsBoolean())throw new IllegalStateException("P7_CONTACT_NOTIFICATION_REFUSED");
            var posted=active(manager,id);
            if(posted!=null){
                var n=posted.getNotification();
                if(n.visibility!=Notification.VISIBILITY_PRIVATE||!"彼方 · Kanata".contentEquals(n.extras.getCharSequence(Notification.EXTRA_TITLE,""))
                    ||!"有一条新的角色消息，解锁后查看。".contentEquals(n.extras.getCharSequence(Notification.EXTRA_TEXT,""))
                    ||Build.VERSION.SDK_INT>=26&&!CHANNEL.equals(n.getChannelId()))return "failed";
                return "sent";
            }
            Thread.sleep(50);
        }while(SystemClock.elapsedRealtime()<until);
        return "failed";
    }
}
