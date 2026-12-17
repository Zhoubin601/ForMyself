package com.yubin.formyself;

import android.app.Activity;
import android.app.AlertDialog;

/** Exact isolated test entry. The shared widget cannot authorize or verify credentials. */
final class KanataP7NativeCredentialPrompt {
    interface BorrowedCredential { void submit(char[] value); }
    private KanataP7NativeCredentialPrompt() {}

    static AlertDialog show(Activity activity, BorrowedCredential submit) {
        return show(activity, submit, () -> {});
    }

    static AlertDialog show(Activity activity, BorrowedCredential submit, Runnable onAbandoned) {
        if (activity == null || !BuildConfig.DEBUG || !BuildConfig.KANATA_P7_SYNTHETIC
                || BuildConfig.KANATA_M2_SYNTHETIC || !"com.yubin.formyself.p7qa".equals(activity.getPackageName())) {
            throw new IllegalStateException("P7_NATIVE_PROMPT_UNAVAILABLE");
        }
        java.util.Objects.requireNonNull(submit);
        return KanataNativePasswordDialog.show(activity, "输入主密码（测试）", submit::submit, onAbandoned);
    }
}
