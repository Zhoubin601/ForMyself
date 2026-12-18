package com.yubin.formyself;

import android.os.Build;
import android.os.Bundle;
import android.widget.FrameLayout;
import androidx.activity.ComponentActivity;

/** Window for the real native enrollment dialog, deliberately without a Capacitor/WebView host. */
public final class KanataP7NativeEnrollmentHost extends ComponentActivity {
    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (!BuildConfig.DEBUG || !BuildConfig.KANATA_P7_SYNTHETIC
                || BuildConfig.KANATA_M2_SYNTHETIC || Build.VERSION.SDK_INT != 34
                || !"com.yubin.formyself.p7qa".equals(getPackageName()) || savedState != null) {
            finish();
            return;
        }
        setContentView(new FrameLayout(this));
    }
}
