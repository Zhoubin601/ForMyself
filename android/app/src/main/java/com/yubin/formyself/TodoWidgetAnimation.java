package com.yubin.formyself;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.RemoteViews;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One scheduler; frames never submit collection adapters or read task data, and obey Native writer barrier. */
public final class TodoWidgetAnimation {
    private static final String DISPLAY_PREFS = "TodoWidgetDisplay";
    public static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Integer, Double> displayed = new HashMap<>();
    private static final Map<Integer, Transition> active = new HashMap<>();
    private static boolean scheduled;
    private static Context context;
    private static final int DURATION = 400, FRAME_COUNT = 25;

    static {
        // Cancel any pending animation tick callbacks immediately when Native writer admission closes.
        KanataDurableWriterCoordinator.registerOnClosingListener(TodoWidgetAnimation::cancelAnimationsForBarrier);
    }

    private TodoWidgetAnimation() {}

    private static class Transition {
        final double from, to;
        long start;
        final Bitmap[] frames;
        Transition(double from, double to, long start, Bitmap[] frames) {
            this.from = from; this.to = to; this.start = start; this.frames = frames;
        }
        double at(long now) { return interpolate(from, to, Math.min(1, Math.max(0, (now - start) / (double) DURATION))); }
    }

    public static void cancelAnimationsForBarrier() {
        MAIN.post(() -> {
            MAIN.removeCallbacks(tick);
            active.clear();
            scheduled = false;
        });
    }

    public static double interpolate(double from, double to, double t) { return from + (to - from) * t; }

    public static boolean allowed(Context c) {
        return TodoWidgetProvider.ANIMATED
                && Settings.Global.getFloat(c.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0;
    }

    public static double previous(Context c, int id, double fallback) {
        // Provider refreshes, deletion and frames are serialized on MAIN.
        Double value = displayed.get(id);
        if (value != null) return value;
        try {
            String saved = c.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE).getString("ratio-" + id, null);
            return saved == null ? fallback : Math.max(0, Math.min(1, Double.parseDouble(saved)));
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public static void forget(Context c, int id) {
        try {
            forgetChecked(c, KanataDurableTxControl.effectiveControlRoot(c), id);
        } catch (Exception ignored) {
            // Fenced or commit failed: never fall back to lockless write.
        }
    }

    public static void forgetChecked(Context c, File controlRoot, int id) throws Exception {
        KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                c, controlRoot, "todo_widget_animation:forget", DISPLAY_PREFS, true,
                editor -> editor.remove("initialized-" + id)
                        .remove("layout-version-" + id)
                        .remove("ratio-" + id));
        active.remove(id);
        displayed.remove(id);
    }

    static void forgetWithHeldLease(
            Context c,
            File controlRoot,
            int id,
            KanataDurableWriterCoordinator.WriterLease lease) throws Exception {
        KanataDurableWriterCoordinator.commitSharedPreferencesWithExistingLease(
                lease, c, controlRoot, "todo_widget_animation:forget", DISPLAY_PREFS, true,
                editor -> editor.remove("initialized-" + id)
                        .remove("layout-version-" + id)
                        .remove("ratio-" + id));
        active.remove(id);
        displayed.remove(id);
    }

    public static void setFill(RemoteViews views, double ratio, Bitmap frame) {
        double clamped = Math.max(0, Math.min(1, ratio));
        views.setImageViewBitmap(R.id.todo_widget_fill, frame == null ? TodoWidgetRing.render(clamped) : frame);
    }

    public static void startBatch(Context c, Map<Integer, Double> starts, double target, boolean animate) {
        try {
            startBatchChecked(c, KanataDurableTxControl.effectiveControlRoot(c), starts, target, animate);
        } catch (Exception ignored) {
            // Fenced or commit failed: stop animation safely without lockless fallback.
        }
    }

    public static void startBatchChecked(
            Context c,
            File controlRoot,
            Map<Integer, Double> starts,
            double target,
            boolean animate) throws Exception {
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(c);
        KanataDurableWriterCoordinator.WriterLease lease =
                KanataDurableWriterCoordinator.tryAcquireLease(c, root, "todo_widget_animation:startBatch");
        if (lease == null) {
            active.clear();
            scheduled = false;
            throw KanataDurableTxControl.TxControlException.withExactCodeMessage(
                    "RESTORE_RECOVERY_REQUIRED",
                    "Native writer admission blocked for TodoWidgetAnimation.startBatch");
        }
        try {
            startBatchWithHeldLease(c, root, starts, target, animate, lease);
        } finally {
            lease.release();
        }
    }

    static void startBatchWithHeldLease(
            Context c,
            File controlRoot,
            Map<Integer, Double> starts,
            double target,
            boolean animate,
            KanataDurableWriterCoordinator.WriterLease lease) throws Exception {
        context = c.getApplicationContext();
        Map<Double, Bitmap[]> shared = new HashMap<>();
        final Map<Integer, Double> immediatePersist = new LinkedHashMap<>();
        final Map<Integer, Transition> pendingTransitions = new LinkedHashMap<>();
        final Map<Integer, Double> nextDisplayed = new LinkedHashMap<>();
        final List<Integer> removedIds = new ArrayList<>();

        for (Map.Entry<Integer, Double> entry : starts.entrySet()) {
            int id = entry.getKey();
            double from = entry.getValue();
            Transition existing = active.get(id);
            if (animate && allowed(c) && existing != null && existing.to == target) continue;
            removedIds.add(id);
            if (!animate || !allowed(c) || Math.abs(from - target) < .000001) {
                nextDisplayed.put(id, target);
                immediatePersist.put(id, target);
                continue;
            }
            Bitmap[] frames = shared.get(from);
            if (frames == null) {
                frames = new Bitmap[FRAME_COUNT + 1];
                for (int i = 0; i <= FRAME_COUNT; i++) {
                    frames[i] = TodoWidgetRing.render(interpolate(from, target, i / (double) FRAME_COUNT));
                }
                shared.put(from, frames);
            }
            pendingTransitions.put(id, new Transition(from, target, -1, frames));
            nextDisplayed.put(id, from);
        }

        // Always verify Native fence under control.lock and commit any immediate ratio writes before updating active state.
        if (!immediatePersist.isEmpty()) {
            KanataDurableWriterCoordinator.commitSharedPreferencesWithExistingLease(
                    lease, c, controlRoot, "todo_widget_animation:startBatch", DISPLAY_PREFS, true,
                    editor -> {
                        for (Map.Entry<Integer, Double> e : immediatePersist.entrySet()) {
                            editor.putString("ratio-" + e.getKey(), Double.toString(e.getValue()));
                        }
                    });
        } else {
            KanataDurableWriterCoordinator.executeWithExistingLeaseUnderFence(
                    lease, c, controlRoot, "todo_widget_animation:startBatch_check", true, () -> null);
        }

        for (int id : removedIds) active.remove(id);
        displayed.putAll(nextDisplayed);
        active.putAll(pendingTransitions);
        if (!scheduled && !active.isEmpty() && KanataDurableWriterCoordinator.isOpen()) {
            scheduled = true;
            MAIN.postDelayed(tick, 16);
        }
    }

    /** Synthetic-test-only helper to guarantee non-empty active transition even when animator scale is 0. */
    static void seedActiveTransitionForSyntheticTest(int id, double from, double to) {
        if (!BuildConfig.KANATA_M2_SYNTHETIC) return;
        active.put(id, new Transition(from, to, SystemClock.uptimeMillis() - DURATION - 10, null));
    }

    static boolean hasActiveTransitionForSyntheticTest(int id) {
        return BuildConfig.KANATA_M2_SYNTHETIC && active.containsKey(id);
    }

    /** Executes one animation tick under Native writer lease & fence; returns false if fenced/stopped. */
    static boolean executeTickOnce(Context c, File controlRoot) {
        if (c == null || active.isEmpty()) {
            scheduled = false;
            return false;
        }
        File root = controlRoot != null ? controlRoot : KanataDurableTxControl.effectiveControlRoot(c);
        KanataDurableWriterCoordinator.WriterLease lease =
                KanataDurableWriterCoordinator.tryAcquireLease(c, root, "todo_widget_animation:tick");
        if (lease == null) {
            active.clear();
            scheduled = false;
            return false;
        }
        try {
            long now = SystemClock.uptimeMillis();
            Map<Double, ArrayList<Integer>> groups = new LinkedHashMap<>();
            Map<Double, Bitmap> bitmaps = new HashMap<>();
            Map<Integer, Double> nextDisplayed = new LinkedHashMap<>();
            ArrayList<Integer> finished = new ArrayList<>();
            boolean reduced = !allowed(c);
            for (Map.Entry<Integer, Transition> entry : active.entrySet()) {
                Transition transition = entry.getValue();
                long startTime = transition.start < 0 ? now : transition.start;
                double ratio = reduced ? transition.to : interpolate(
                        transition.from, transition.to, Math.min(1, Math.max(0, (now - startTime) / (double) DURATION)));
                if (transition.frames != null) {
                    int index = reduced ? FRAME_COUNT : Math.max(0, Math.min(FRAME_COUNT, (int) ((now - startTime) / 16)));
                    ratio = interpolate(transition.from, transition.to, index / (double) FRAME_COUNT);
                    bitmaps.put(ratio, transition.frames[index]);
                }
                groups.computeIfAbsent(ratio, key -> new ArrayList<>()).add(entry.getKey());
                nextDisplayed.put(entry.getKey(), ratio);
                if (reduced || now - startTime >= DURATION) finished.add(entry.getKey());
            }

            // Always verify authoritative disk fence (and commit final ratios when finished)
            // BEFORE mutating in-memory `displayed` or pushing RemoteViews.
            try {
                if (!finished.isEmpty()) {
                    final Map<Integer, Double> finalRatios = new LinkedHashMap<>();
                    for (int id : finished) {
                        Transition tr = active.get(id);
                        if (tr != null) finalRatios.put(id, tr.to);
                    }
                    KanataDurableWriterCoordinator.commitSharedPreferencesWithExistingLease(
                            lease, c, root, "todo_widget_animation:tick", DISPLAY_PREFS, true,
                            editor -> {
                                for (Map.Entry<Integer, Double> e : finalRatios.entrySet()) {
                                    editor.putString("ratio-" + e.getKey(), Double.toString(e.getValue()));
                                }
                            });
                } else {
                    KanataDurableWriterCoordinator.executeWithExistingLeaseUnderFence(
                            lease, c, root, "todo_widget_animation:tick_check", true, () -> null);
                }
            } catch (Exception fenced) {
                active.clear();
                scheduled = false;
                return false;
            }

            for (Transition transition : active.values()) {
                if (transition.start < 0) transition.start = now;
            }
            displayed.putAll(nextDisplayed);
            for (int id : finished) active.remove(id);

            AppWidgetManager manager = AppWidgetManager.getInstance(c);
            for (Map.Entry<Double, ArrayList<Integer>> group : groups.entrySet()) {
                RemoteViews views = new RemoteViews(c.getPackageName(), R.layout.widget_todo);
                views.setImageViewBitmap(R.id.todo_widget_fill, bitmaps.get(group.getKey()));
                int[] ids = new int[group.getValue().size()];
                for (int i = 0; i < ids.length; i++) ids[i] = group.getValue().get(i);
                manager.partiallyUpdateAppWidget(ids, views);
            }

            scheduled = !active.isEmpty() && KanataDurableWriterCoordinator.isOpen();
            if (scheduled) {
                MAIN.postDelayed(tick, Math.max(0, 16 - (SystemClock.uptimeMillis() - now)));
            }
            return true;
        } finally {
            lease.release();
        }
    }

    private static final Runnable tick = new Runnable() {
        @Override
        public void run() {
            Context c = context;
            if (c == null) {
                scheduled = false;
                return;
            }
            executeTickOnce(c, KanataDurableTxControl.effectiveControlRoot(c));
        }
    };
}
