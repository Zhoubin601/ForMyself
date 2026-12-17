package com.yubin.formyself;

import android.app.AlertDialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Native-only Settings prompt for future authorized Android rotation. Not a bridge registration,
 * storage admission, writer authorization or evidence that a transaction completed.
 */
final class KanataP7SettingsRotationDialog implements DefaultLifecycleObserver {
    enum Disposition { CANCELLED_BEFORE_HANDOFF, HANDOFF_RETURNED, HANDOFF_UNCONFIRMED, UNAVAILABLE }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static KanataP7SettingsRotationDialog active; // Main thread only, including in-flight handoff.
    private final MainActivity host;
    private final Executor worker;
    private final KanataP7BoundedDocumentInput.OwnerGuard nativeOwner;
    private final KanataP7RotationCredentialBorrow.Handler action;
    private final Consumer<Disposition> reply;
    private final AtomicBoolean foreground = new AtomicBoolean(true);
    // Main thread only:
    private boolean finished;
    private boolean submitted;
    private boolean workerEnded;
    private AlertDialog dialog;
    private EditText current;
    private EditText replacement;
    private EditText confirmation;
    private KanataP7RotationCredentialBorrow pending;

    private KanataP7SettingsRotationDialog(MainActivity host, Executor worker,
            KanataP7BoundedDocumentInput.OwnerGuard nativeOwner,
            KanataP7RotationCredentialBorrow.Handler action, Consumer<Disposition> reply) {
        this.host = host;
        this.worker = worker;
        this.nativeOwner = nativeOwner;
        this.action = action;
        this.reply = reply;
    }

    /**
     * Caller must establish exact native Settings eligibility and an independent current owner.
     * The listener receives local prompt/borrow dispositions, never a password or transaction result.
     * The worker action must check the supplied guard again under its actual publication lock.
     */
    static void show(MainActivity host, Executor worker, KanataP7BoundedDocumentInput.OwnerGuard nativeOwner,
            KanataP7RotationCredentialBorrow.Handler action, Consumer<Disposition> reply) {
        Objects.requireNonNull(reply);
        MAIN.post(() -> {
            if (active != null || host == null || worker == null || nativeOwner == null || action == null
                    || host.isFinishing() || host.isDestroyed()
                    || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
                reply.accept(Disposition.UNAVAILABLE);
                return;
            }
            active = new KanataP7SettingsRotationDialog(host, worker, nativeOwner, action, reply);
            active.start();
        });
    }

    private void start() {
        try {
            host.getLifecycle().addObserver(this);
            if (finished || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
                finish(Disposition.UNAVAILABLE);
                return;
            }
            var fields = new LinearLayout(host);
            fields.setOrientation(LinearLayout.VERTICAL);
            int pad = Math.round(24 * host.getResources().getDisplayMetrics().density);
            fields.setPadding(pad, 0, pad, 0);
            current = addField(fields, "当前主密码");
            replacement = addField(fields, "新主密码");
            confirmation = addField(fields, "确认新主密码");
            dialog = new AlertDialog.Builder(host).setTitle("修改主密码")
                    .setView(fields)
                    .setPositiveButton("继续", null)
                    .setNegativeButton("取消", (window, which) -> finish(Disposition.CANCELLED_BEFORE_HANDOFF))
                    .create();
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnDismissListener(ignored -> {
                if (!submitted) finish(Disposition.CANCELLED_BEFORE_HANDOFF);
            });
            var window = dialog.getWindow();
            if (window == null) { finish(Disposition.UNAVAILABLE); return; }
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> submit());
        } catch (RuntimeException refused) {
            finish(Disposition.UNAVAILABLE);
        }
    }

    private EditText addField(LinearLayout fields, String label) {
        var field = new EditText(host);
        field.setHint(label);
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setSaveEnabled(false);
        field.setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) {
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
            field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            field.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        }
        fields.addView(field);
        return field;
    }

    private void submit() {
        if (finished || submitted) return;
        if (!foreground.get() || host.isFinishing() || host.isDestroyed()
                || host.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED) {
            finish(Disposition.CANCELLED_BEFORE_HANDOFF);
            return;
        }
        int maxChars = KanataP7RotationCredentialBorrow.MAX_PASSWORD_CHARS;
        if (current.length() > maxChars || replacement.length() > maxChars || confirmation.length() > maxChars) {
            scrubFields();
            confirmation.setError("密码长度超出本次原生操作的范围");
            return;
        }
        var borrow = KanataP7RotationCredentialBorrow.capture(
                copy(current.getText()), copy(replacement.getText()), copy(confirmation.getText()));
        scrubFields();
        if (borrow == null) {
            confirmation.setError("请填写密码并确认两次新密码一致");
            return;
        }
        submitted = true;
        pending = borrow;
        dialog.dismiss();
        try {
            worker.execute(() -> {
                Disposition result;
                try (borrow) {
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        throw new IllegalStateException("P7_ROTATION_WORKER_REQUIRED");
                    }
                    borrow.run(() -> {
                        if (!foreground.get()) throw new java.io.IOException("P7_ROTATION_OWNER_EXPIRED");
                        nativeOwner.assertCurrent();
                    }, action);
                    result = Disposition.HANDOFF_RETURNED;
                } catch (Exception | LinkageError refused) {
                    // An exception may be after a durable decision. Do not label it cancelled/successful.
                    result = Disposition.HANDOFF_UNCONFIRMED;
                }
                var local = result;
                MAIN.post(() -> {
                    workerEnded = true;
                    if (finished && active == this) active = null;
                    else finish(local);
                });
            });
        } catch (RuntimeException dispatchFailure) {
            workerEnded = true;
            finish(Disposition.HANDOFF_UNCONFIRMED);
        }
    }

    @Override public void onPause(LifecycleOwner owner) { revoke(); }
    @Override public void onDestroy(LifecycleOwner owner) { revoke(); }

    private void revoke() {
        finish(submitted ? Disposition.HANDOFF_UNCONFIRMED : Disposition.CANCELLED_BEFORE_HANDOFF);
    }

    private void finish(Disposition disposition) {
        if (finished) return;
        finished = true;
        if (active == this && (!submitted || workerEnded)) active = null;
        foreground.set(false);
        if (pending != null) pending.close();
        host.getLifecycle().removeObserver(this);
        scrubFields();
        if (dialog != null && dialog.isShowing()) dialog.dismiss();
        reply.accept(disposition);
    }

    private void scrubFields() {
        scrub(current);
        scrub(replacement);
        scrub(confirmation);
    }

    private static void scrub(EditText field) {
        if (field == null) return;
        Editable editable = field.getText();
        if (editable != null) editable.clear();
    }

    private static char[] copy(Editable text) {
        var buffer = new char[text.length()];
        text.getChars(0, text.length(), buffer, 0);
        return buffer;
    }
}
