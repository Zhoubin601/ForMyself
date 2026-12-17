package com.yubin.formyself;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import java.util.Arrays;
import java.util.Objects;

/** Native-only input. Owns the widget and borrowed characters, never opens storage or grants a session. */
final class KanataNativePasswordDialog {
    interface BorrowedCredential { void submit(char[] value); }
    private KanataNativePasswordDialog() {}

    // Called by the native host on the main thread only after its own session admission checks.
    static AlertDialog show(Activity activity, String title, BorrowedCredential submit, Runnable onAbandoned) {
        Objects.requireNonNull(title);
        Objects.requireNonNull(submit);
        Objects.requireNonNull(onAbandoned);
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null
                || activity.isFinishing() || activity.isDestroyed()) {
            throw new IllegalStateException("KANATA_NATIVE_INPUT_UNAVAILABLE");
        }
        EditText input = new EditText(activity) {
            @Override public boolean onTextContextMenuItem(int id) { return false; }
        };
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setLongClickable(false);
        input.setSaveEnabled(false);
        input.setSaveFromParentEnabled(false);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        if (Build.VERSION.SDK_INT >= 26) {
            input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title)
                .setView(input).setPositiveButton("确认", null).setNegativeButton("取消", null).create();
        var window = Objects.requireNonNull(dialog.getWindow());
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var app = activity.getApplication();
        class Owner implements Application.ActivityLifecycleCallbacks {
            boolean live = true;
            boolean submitted;
            void close() {
                if (!live) return;
                live = false;
                input.getText().clear();
                app.unregisterActivityLifecycleCallbacks(this);
                dialog.dismiss();
                if (!submitted) onAbandoned.run();
            }
            @Override public void onActivityPaused(Activity a) { if (a == activity) close(); }
            @Override public void onActivityStopped(Activity a) { if (a == activity) close(); }
            @Override public void onActivityDestroyed(Activity a) { if (a == activity) close(); }
            @Override public void onActivityCreated(Activity a, Bundle state) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityResumed(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle state) {}
        }
        var owner = new Owner();
        dialog.setOnCancelListener(d -> owner.close());
        dialog.setOnDismissListener(d -> owner.close());
        app.registerActivityLifecycleCallbacks(owner);
        try {
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> owner.close());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (!owner.live) return;
                Editable editable = input.getText();
                if (editable.length() == 0) return;
                char[] borrowed = new char[editable.length()];
                try {
                    TextUtils.getChars(editable, 0, editable.length(), borrowed, 0);
                    owner.submitted = true;
                    owner.close();
                    // Callback borrows this array synchronously. No logging, IPC or saved state.
                    submit.submit(borrowed);
                } finally {
                    Arrays.fill(borrowed, '\0');
                    owner.close();
                }
            });
            return dialog;
        } catch (RuntimeException e) {
            owner.close();
            throw e;
        }
    }
}
