package com.yubin.formyself;

import android.Manifest;
import android.app.AlarmManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Schedule one next reminder per task; receivers recheck canonical completion state under Native writer barrier. */
public class TodoReminderReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "formyself-todo-v1";
    private static final String REMINDER_PREFS = "TodoReminders";
    private static final Object LOCK = new Object();

    private static final class ScheduledAlarm {
        final String id;
        final String date;
        final String title;
        final long triggerAtMs;

        ScheduledAlarm(String id, String date, String title, long triggerAtMs) {
            this.id = id;
            this.date = date;
            this.title = title;
            this.triggerAtMs = triggerAtMs;
        }
    }

    private static final class ReschedulePlan {
        final Set<String> oldIds;
        final List<ScheduledAlarm> alarmsToSchedule;
        final List<String> notificationKeysToCancel;
        final long midnightRolloverMs;

        ReschedulePlan(
                Set<String> oldIds,
                List<ScheduledAlarm> alarmsToSchedule,
                List<String> notificationKeysToCancel,
                long midnightRolloverMs) {
            this.oldIds = oldIds;
            this.alarmsToSchedule = alarmsToSchedule;
            this.notificationKeysToCancel = notificationKeysToCancel;
            this.midnightRolloverMs = midnightRolloverMs;
        }
    }

    private static PendingIntent alarmIntent(Context c, String id, String date, String title) {
        Intent intent = new Intent(c, TodoReminderReceiver.class)
                .setAction("com.yubin.formyself.TODO_REMINDER")
                .setData(Uri.parse("formyself://todo-reminder/" + Uri.encode(id)));
        intent.putExtra("taskId", id);
        intent.putExtra("date", date);
        intent.putExtra("title", title);
        return PendingIntent.getBroadcast(c, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void reschedule(Context c) throws Exception {
        reschedule(c, KanataDurableTxControl.effectiveControlRoot(c));
    }

    /**
     * Public reschedule entry point: acquires a Native WriterLease covering the entire
     * persistence + derived AlarmManager/NotificationManager batch, commits TodoReminders/ids
     * atomically inside control.lock with commit() verification, and only applies derived OS
     * scheduling after persistent commit succeeds (never holds control.lock across OS calls,
     * never falls back to lockless writes).
     */
    public static void reschedule(Context c, File controlRoot) throws Exception {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(c);
        KanataDurableWriterCoordinator.WriterLease lease =
                KanataDurableWriterCoordinator.tryAcquireLease(c, root, "todo_reminder:reschedule");
        if (lease == null) {
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "RESTORE_RECOVERY_REQUIRED",
                    "Native writer admission blocked for TodoReminderReceiver.reschedule ("
                            + KanataDurableWriterCoordinator.getAdmissionState() + ")");
        }
        try {
            rescheduleWithHeldLease(c, root, lease);
        } finally {
            lease.release();
        }
    }

    /**
     * Internal reschedule executed by a caller that ALREADY holds an active WriterLease.
     * Lock ordering: LOCK (L2b) -> TodoRepository.read (L2a, released immediately) ->
     * control.lock (L3, released before derived OS calls). Strictly acyclic, zero nested control.lock.
     */
    static void rescheduleWithHeldLease(
            Context c,
            File controlRoot,
            KanataDurableWriterCoordinator.WriterLease lease) throws Exception {
        synchronized (LOCK) {
            // Read canonical todo data BEFORE acquiring control.lock to preserve strict L2 -> L3 order.
            final JSONObject data = TodoRepository.read(c);
            final long now = System.currentTimeMillis();
            final SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);

            final Set<String> nextIds = new HashSet<>();
            final List<ScheduledAlarm> alarmsToSchedule = new ArrayList<>();
            final List<String> cancelNotificationKeys = new ArrayList<>();

            // Tasks with a future start may be years away; begin from their own start date.
            JSONArray tasks = data.getJSONArray("tasks");
            JSONArray overrides = data.getJSONArray("overrides");
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject task = tasks.getJSONObject(i);
                String id = task.getString("id");
                if (task.optBoolean("archived")) continue;
                boolean canRemind = task.optBoolean("reminder");
                for (int o = 0; o < overrides.length(); o++) {
                    JSONObject state = overrides.getJSONObject(o);
                    if (id.equals(state.optString("taskId"))
                            && !state.optBoolean("cancelled")
                            && state.optJSONObject("changes") != null
                            && state.getJSONObject("changes").optBoolean("reminder")) {
                        canRemind = true;
                    }
                }
                if (!canRemind) continue;
                nextIds.add(id);
                String first = task.getString("startDate").compareTo(TodoRepository.today()) > 0
                        ? task.getString("startDate")
                        : TodoRepository.today();
                boolean relevant = false;
                for (int d = 0; d <= 365; d++) {
                    if (d > 0 && "none".equals(task.getJSONObject("recurrence").optString("type"))) break;
                    String date = TodoRepository.addDays(first, d);
                    if (!task.optString("endsOn").isEmpty() && date.compareTo(task.getString("endsOn")) > 0) break;
                    for (JSONObject item : TodoRepository.day(data, date)) {
                        if (!id.equals(item.getString("id"))) continue;
                        if (item.optBoolean("completed")) {
                            cancelNotificationKeys.add(item.getString("key"));
                            continue;
                        }
                        if (!item.optBoolean("reminder") || item.optString("time").isEmpty()) continue;
                        long at = format.parse(date + " " + item.getString("time")).getTime();
                        if (at <= now) continue;
                        if (Build.VERSION.SDK_INT >= 33
                                && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                            continue;
                        }
                        alarmsToSchedule.add(new ScheduledAlarm(id, date, item.getString("title"), at));
                        relevant = true;
                        break;
                    }
                    if (relevant) break;
                    if (!task.optBoolean("reminder") && overrides.length() == 0) break;
                }
            }
            JSONArray completions = data.getJSONArray("completions");
            for (int i = 0; i < completions.length(); i++) {
                cancelNotificationKeys.add(completions.getJSONObject(i).getString("key"));
            }
            long midnight = format.parse(TodoRepository.addDays(TodoRepository.today(), 1) + " 00:00").getTime();

            // Atomic step under control.lock: verify authoritative fence AND commit TodoReminders/ids.
            // If fence rejects or commit() returns false, throw immediately — derived OS effects NEVER run!
            ReschedulePlan plan = KanataDurableWriterCoordinator.executeWithExistingLeaseUnderFence(
                    lease, c, controlRoot, "todo_reminder:reschedule_commit", true, () -> {
                        SharedPreferences prefs = c.getSharedPreferences(REMINDER_PREFS, Context.MODE_PRIVATE);
                        Set<String> oldCopy = new HashSet<>(prefs.getStringSet("ids", Collections.emptySet()));
                        SharedPreferences.Editor editor = prefs.edit().putStringSet("ids", nextIds);
                        KanataDurableWriterCoordinator.commitEditorChecked(editor, REMINDER_PREFS, "todo_reminder:reschedule");
                        return new ReschedulePlan(oldCopy, alarmsToSchedule, cancelNotificationKeys, midnight);
                    });

            // Derived AlarmManager / NotificationManager sync runs strictly AFTER durable commit succeeds
            // and OUTSIDE control.lock.
            applyDerivedReminderSync(c, plan);
        }
    }

    private static void applyDerivedReminderSync(Context c, ReschedulePlan plan) {
        AlarmManager alarms = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        NotificationManager notifications = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && notifications != null) {
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL, "每日待办", NotificationManager.IMPORTANCE_DEFAULT));
        }
        if (alarms != null) {
            for (String oldId : plan.oldIds) {
                alarms.cancel(alarmIntent(c, oldId, "", ""));
            }
            for (ScheduledAlarm item : plan.alarmsToSchedule) {
                PendingIntent intent = alarmIntent(c, item.id, item.date, item.title);
                if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMs, intent);
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.triggerAtMs, intent);
                }
            }
            Intent rollover = new Intent(c, TodoReminderReceiver.class)
                    .setAction("com.yubin.formyself.TODO_DAY_CHANGED")
                    .setData(Uri.parse("formyself://todo-day-change"));
            PendingIntent dayIntent = PendingIntent.getBroadcast(
                    c, 1, rollover, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.midnightRolloverMs, dayIntent);
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, plan.midnightRolloverMs, dayIntent);
            }
        }
        if (notifications != null) {
            for (String key : plan.notificationKeysToCancel) {
                notifications.cancel(key, 0);
            }
        }
    }

    /**
     * Reusable receiver work entry point for both broadcast onReceive() and deterministic instrumentation tests.
     * Protected across its ENTIRE lifecycle by a single Native WriterLease (released in finally).
     */
    static boolean handleReceiveSync(Context c, Intent intent, File controlRoot) {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(c);
        KanataDurableWriterCoordinator.WriterLease lease =
                KanataDurableWriterCoordinator.tryAcquireLease(c, root, "todo_reminder:onReceive");
        if (lease == null) {
            return false;
        }
        try {
            // Re-verify authoritative fence before issuing derived notification or rescheduling.
            String id = intent != null ? intent.getStringExtra("taskId") : null;
            String date = intent != null ? intent.getStringExtra("date") : null;
            JSONObject matchedItem = null;
            if (id != null && date != null) {
                JSONObject data = TodoRepository.read(c);
                // Confirm under fence that ordinary work is still permitted before posting notification.
                KanataDurableWriterCoordinator.executeWithExistingLeaseUnderFence(
                        lease, c, root, "todo_reminder:notify_check", true, () -> null);
                for (JSONObject item : TodoRepository.day(data, date)) {
                    if (!date.equals(TodoRepository.today())
                            || !id.equals(item.getString("id"))
                            || item.optBoolean("completed")
                            || !item.optBoolean("reminder")
                            || item.optString("time").isEmpty()) {
                        continue;
                    }
                    if (new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                            .parse(date + " " + item.getString("time")).getTime() > System.currentTimeMillis()) {
                        continue;
                    }
                    matchedItem = item;
                    break;
                }
            }
            if (matchedItem != null) {
                Intent open = new Intent(c, MainActivity.class)
                        .setAction(Intent.ACTION_VIEW)
                        .setData(Uri.parse("formyself://open/todo?item=" + Uri.encode(id) + "&date=" + date))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                PendingIntent click = PendingIntent.getActivity(
                        c, matchedItem.getString("key").hashCode(), open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                NotificationManager manager = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
                if (manager != null
                        && (Build.VERSION.SDK_INT < 33
                                || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
                    manager.notify(
                            matchedItem.getString("key"), 0,
                            new NotificationCompat.Builder(c, CHANNEL)
                                    .setSmallIcon(R.drawable.ic_todo_notification)
                                    .setContentTitle("待办 · " + matchedItem.getString("title"))
                                    .setContentText(matchedItem.optString("note", "今天的小计划，到时间了"))
                                    .setAutoCancel(true)
                                    .setContentIntent(click)
                                    .build());
                }
            }
            rescheduleWithHeldLease(c, root, lease);
            TodoWidgetProvider.updateAll(c, false);
            return true;
        } catch (Exception ignored) {
            // Keep data intact if fenced or the system denies scheduling; never fall back to lockless write.
            return false;
        } finally {
            lease.release();
        }
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        PendingResult result = goAsync();
        final Context app = c.getApplicationContext();
        final File root = KanataDurableTxControl.effectiveControlRoot(app);
        new Thread(() -> {
            try {
                handleReceiveSync(app, intent, root);
            } finally {
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(result::finish, TodoWidgetAnimation.allowed(app) ? 450 : 0);
            }
        }, "todo-reminders").start();
    }
}
