package com.yubin.formyself;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.util.SizeF;

import java.io.File;

/** Bounded spacing relative to each launcher's initial widget size, protected by Native writer barrier. */
public final class TodoWidgetSpacing {
    private static final String DISPLAY_PREFS = "TodoWidgetDisplay";
    public final float scale;
    public final int rowPaddingDp, iconDp;
    public final float titleSp;

    private TodoWidgetSpacing(float scale) {
        this.scale = scale;
        rowPaddingDp = Math.max(0, Math.round((36 + 16 * (scale - 1) - 32) / 2));
        iconDp = Math.max(18, Math.min(24, Math.round(20 * scale)));
        titleSp = Math.max(12, Math.min(14, 13 * scale));
    }

    public int rowHeightDp() { return 32 + 2 * rowPaddingDp; }
    public int outerPaddingDp(boolean compact) { return Math.round((compact ? 8 : 12) * scale); }
    public int headerGapDp() { return Math.round(2 * scale); }

    public static TodoWidgetSpacing at(SizeF size, SizeF baseline) {
        double width = size.getWidth() / Math.max(1, baseline.getWidth());
        double height = size.getHeight() / Math.max(1, baseline.getHeight());
        float scale = (float) Math.max(.8, Math.min(1.25, Math.pow(width, .35) * Math.pow(height, .65)));
        return new TodoWidgetSpacing(scale);
    }

    public static TodoWidgetSpacing forWidget(Context c, int id, Bundle options) {
        return forWidgetInternal(c, KanataDurableTxControl.effectiveControlRoot(c), id, options, null, false);
    }

    public static TodoWidgetSpacing forWidget(Context c, File controlRoot, int id, Bundle options) {
        return forWidgetInternal(c, controlRoot, id, options, null, false);
    }

    static TodoWidgetSpacing forWidgetWithHeldLease(
            Context c,
            File controlRoot,
            int id,
            Bundle options,
            KanataDurableWriterCoordinator.WriterLease lease) {
        return forWidgetInternal(c, controlRoot, id, options, lease, false);
    }

    /** Strict variant for tests that assert explicit fence rejection or commit failure propagation. */
    public static TodoWidgetSpacing forWidgetChecked(Context c, File controlRoot, int id, Bundle options) throws Exception {
        boolean landscape = c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        SizeF size = TodoWidgetProvider.availableSize(options, landscape);
        SharedPreferences saved = c.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE);
        String widthKey = "spacing-width-" + id, heightKey = "spacing-height-" + id,
                orientationKey = "spacing-landscape-" + id, versionKey = "spacing-reference-" + id;
        float width = saved.getFloat(widthKey, 0), height = saved.getFloat(heightKey, 0);
        if (width <= 0 || height <= 0 || saved.getInt(versionKey, 0) != 2) {
            width = size.getWidth();
            height = size.getHeight();
            if (Math.min(width, height) < 180) {
                width = (width + 16) * 1.5f - 16;
                height = (height + 16) * 1.5f - 16;
            }
            boolean valid = hasValidDimensions(options);
            if (valid) {
                final float persistW = width;
                final float persistH = height;
                KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                        c, controlRoot, "todo_widget_spacing:forWidget", DISPLAY_PREFS, true,
                        editor -> editor.putFloat(widthKey, persistW)
                                .putFloat(heightKey, persistH)
                                .putBoolean(orientationKey, landscape)
                                .putInt(versionKey, 2));
            }
        } else if (saved.getBoolean(orientationKey, false) != landscape) {
            float swap = width;
            width = height;
            height = swap;
        }
        return at(size, new SizeF(width, height));
    }

    private static boolean hasValidDimensions(Bundle options) {
        if (options == null) return false;
        boolean valid = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) > 0
                && options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) > 0;
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            java.util.ArrayList<SizeF> sizes = options.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES);
            valid = valid || (sizes != null && !sizes.isEmpty());
        }
        return valid;
    }

    private static TodoWidgetSpacing forWidgetInternal(
            Context c,
            File controlRoot,
            int id,
            Bundle options,
            KanataDurableWriterCoordinator.WriterLease heldLease,
            boolean throwOnFence) {
        boolean landscape = c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        SizeF size = TodoWidgetProvider.availableSize(options, landscape);
        SharedPreferences saved = c.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE);
        String widthKey = "spacing-width-" + id, heightKey = "spacing-height-" + id,
                orientationKey = "spacing-landscape-" + id, versionKey = "spacing-reference-" + id;
        float width = saved.getFloat(widthKey, 0), height = saved.getFloat(heightKey, 0);
        if (width <= 0 || height <= 0 || saved.getInt(versionKey, 0) != 2) {
            width = size.getWidth();
            height = size.getHeight();
            // Legacy pin flows can start at the 2-cell resize minimum, below the
            // declared 180dp default. Anchor that size to an estimated 3-cell
            // reference, rather than treating a small initial widget as normal.
            if (Math.min(width, height) < 180) {
                width = (width + 16) * 1.5f - 16;
                height = (height + 16) * 1.5f - 16;
            }
            // Some launchers first deliver an empty options bundle; wait for real dimensions.
            if (hasValidDimensions(options)) {
                final float persistW = width;
                final float persistH = height;
                try {
                    KanataDurableWriterCoordinator.SharedPrefsEdit edit = editor -> editor
                            .putFloat(widthKey, persistW)
                            .putFloat(heightKey, persistH)
                            .putBoolean(orientationKey, landscape)
                            .putInt(versionKey, 2);
                    if (heldLease != null) {
                        KanataDurableWriterCoordinator.commitSharedPreferencesWithExistingLease(
                                heldLease, c, controlRoot, "todo_widget_spacing:forWidget", DISPLAY_PREFS, true, edit);
                    } else {
                        KanataDurableWriterCoordinator.commitSharedPreferencesUnderFence(
                                c, controlRoot, "todo_widget_spacing:forWidget", DISPLAY_PREFS, true, edit);
                    }
                } catch (Exception e) {
                    if (throwOnFence) throw new RuntimeException(e);
                    // Fenced or commit failed: never fall back to lockless write; return read-only in-memory spacing.
                }
            }
        } else if (saved.getBoolean(orientationKey, false) != landscape) {
            float swap = width;
            width = height;
            height = swap;
        }
        return at(size, new SizeF(width, height));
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
                c, controlRoot, "todo_widget_spacing:forget", DISPLAY_PREFS, true,
                editor -> editor.remove("spacing-width-" + id)
                        .remove("spacing-height-" + id)
                        .remove("spacing-landscape-" + id)
                        .remove("spacing-reference-" + id));
    }

    static void forgetWithHeldLease(
            Context c,
            File controlRoot,
            int id,
            KanataDurableWriterCoordinator.WriterLease lease) throws Exception {
        KanataDurableWriterCoordinator.commitSharedPreferencesWithExistingLease(
                lease, c, controlRoot, "todo_widget_spacing:forget", DISPLAY_PREFS, true,
                editor -> editor.remove("spacing-width-" + id)
                        .remove("spacing-height-" + id)
                        .remove("spacing-landscape-" + id)
                        .remove("spacing-reference-" + id));
    }
}
