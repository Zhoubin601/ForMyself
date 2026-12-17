package com.yubin.formyself;

import android.app.Instrumentation;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/** Drives only owned synthetic native dialog widgets; never uses real credentials, clipboard or logging. */
final class KanataP7SettingsCredentialDialogActions {
    private static final String PACKAGE = "com.yubin.formyself.p7qa";

    private KanataP7SettingsCredentialDialogActions() {}

    static boolean awaitVisible(Instrumentation instrument) {
        return perform(instrument, null, null, null);
    }

    static boolean cancel(Instrumentation instrument) {
        return perform(instrument, "取消", null, null);
    }

    static boolean submit(Instrumentation instrument, String current, String replacement) {
        return perform(instrument, "继续", current, replacement);
    }

    private static boolean perform(Instrumentation instrument, String button, String current, String replacement) {
        long deadline = SystemClock.elapsedRealtime() + 10_000L;
        var ui = instrument.getUiAutomation();
        do {
            var root = ui.getRootInActiveWindow();
            if (root == null) {
                SystemClock.sleep(100);
                continue;
            }
            var nodes = new ArrayList<AccessibilityNodeInfo>();
            nodes.add(root);
            try {
                int window = root.getWindowId();
                List<AccessibilityNodeInfo> fields = new ArrayList<>();
                AccessibilityNodeInfo action = null;
                for (int i = 0; i < nodes.size() && nodes.size() <= 500; i++) {
                    var node = nodes.get(i);
                    for (int c = 0; c < node.getChildCount() && nodes.size() <= 500; c++) {
                        var child = node.getChild(c);
                        if (child != null) nodes.add(child);
                    }
                    if (node.getWindowId() != window || !node.isVisibleToUser()
                            || !PACKAGE.equals(String.valueOf(node.getPackageName()))) continue;
                    if (node.isPassword() && node.isEditable()
                            && "android.widget.EditText".contentEquals(String.valueOf(node.getClassName()))) fields.add(node);
                    if (button != null && button.contentEquals(String.valueOf(node.getText()))
                            && node.isClickable() && node.isEnabled()) action = node;
                }
                if (fields.size() == 3 && nodes.size() <= 500) {
                    if (button == null) return true;
                    if (action != null && (current == null || set(fields.get(0), current)
                            && set(fields.get(1), replacement) && set(fields.get(2), replacement))) {
                        return action.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    }
                }
            } finally {
                for (var node : nodes) node.recycle();
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }

    private static boolean set(AccessibilityNodeInfo node, String synthetic) {
        var args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, synthetic);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }
}
