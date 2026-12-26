package com.yubin.formyself;

import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebSettings;

import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private boolean nativeChatRehearsalPaused;
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(ForMyselfWidgetPlugin.class);
        registerPlugin(TodoPlugin.class);
        registerPlugin(ArchiveFileBatchPlugin.class);
        registerPlugin(KanataSqlitePlugin.class);
        registerPlugin(KanataDurableWriterPlugin.class);
        registerPlugin(KanataRuntimeCapabilityPlugin.class);
        if (KanataP7NativeChatPlugin.rehearsalBuild(this)||KanataP7NativeChatPlugin.productBuild(this))
            registerPlugin(KanataP7NativeChatPlugin.class);
        if (KanataP7NativeChatPlugin.rehearsalBuild(this)||KanataP7NativeChatPlugin.productBuild(this)) {
            try {
                registerPlugin(Class.forName("com.yubin.formyself.KanataP7NativePortableSettingsPlugin")
                        .asSubclass(com.getcapacitor.Plugin.class));
            } catch (ReflectiveOperationException refused) {
                // Missing disposable codec/Settings entry never enables a fallback.
            }
        }
        if (BuildConfig.KANATA_M2_SYNTHETIC && "com.yubin.formyself.m2qa".equals(getPackageName())) {
            try {
                Class.forName("com.yubin.formyself.KanataM6SyntheticPluginRegistrar")
                    .getMethod("register", BridgeActivity.class)
                    .invoke(null, this);
            } catch (Throwable ignored) {}
        }
        if (KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(
                BuildConfig.DEBUG, BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, getPackageName())) {
            try {
                registerPlugin(Class.forName("com.yubin.formyself.KanataP7FirstInstallPlugin")
                        .asSubclass(com.getcapacitor.Plugin.class));
            } catch (ReflectiveOperationException ignored) {
                // Missing isolated debug entry remains unavailable, never falls back.
            }
            try {
                registerPlugin(Class.forName("com.yubin.formyself.KanataP7RestorePreviewPlugin")
                        .asSubclass(com.getcapacitor.Plugin.class));
            } catch (ReflectiveOperationException ignored) {
                // No restore preview capability in non-isolated builds.
            }
            try {
                registerPlugin(Class.forName("com.yubin.formyself.KanataP7SettingsCredentialRehearsalPlugin")
                        .asSubclass(com.getcapacitor.Plugin.class));
            } catch (ReflectiveOperationException ignored) {
                // The isolated credential rehearsal never registers in an ordinary APK.
            }
        }
        super.onCreate(savedInstanceState);
        WebSettings webSettings = getBridge().getWebView().getSettings();
        webSettings.setSupportZoom(false);
        webSettings.setBuiltInZoomControls(false);
        handleWidgetPinRequest(getIntent());
    }

    // The WebView App state callback alone can be coalesced on a rapid
    // pause/resume. Native worker admission is already revoked; explicitly
    // invalidate the renderer on both real Activity boundaries as well.
    private void notifyNativeChatBoundary(boolean active) {
        if ((!KanataP7NativeChatPlugin.rehearsalBuild(this)&&!KanataP7NativeChatPlugin.productBuild(this))
                || getBridge() == null || getBridge().getWebView() == null) return;
        getBridge().getWebView().evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('kanata-p7-native-chat-lifecycle',{detail:"
                        + (active ? "true" : "false") + "}))", null);
    }

    @Override
    public void onPause() {
        if (KanataP7NativeChatPlugin.rehearsalBuild(this)||KanataP7NativeChatPlugin.productBuild(this)) {
            nativeChatRehearsalPaused = true;
            notifyNativeChatBoundary(false);
        }
        super.onPause();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (nativeChatRehearsalPaused) {
            nativeChatRehearsalPaused = false;
            getWindow().getDecorView().post(() -> {
                if (!nativeChatRehearsalPaused && !isFinishing() && !isDestroyed())
                    notifyNativeChatBoundary(true);
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleWidgetPinRequest(intent);
    }

    private void handleWidgetPinRequest(Intent intent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || intent == null) return;

        Uri uri = intent.getData();
        boolean isPinRequest = Intent.ACTION_VIEW.equals(intent.getAction())
            && uri != null
            && "formyself".equals(uri.getScheme())
            && "widget".equals(uri.getHost())
            && "/add".equals(uri.getPath());
        if (!isPinRequest) return;

        getWindow().getDecorView().post(() -> {
            AppWidgetManager manager = AppWidgetManager.getInstance(this);
            if (!manager.isRequestPinAppWidgetSupported()) return;

            boolean scheduleWidget = "schedule".equals(uri.getQueryParameter("type"));
            ComponentName provider = new ComponentName(
                this,
                "todo".equals(uri.getQueryParameter("type")) ? TodoWidgetProvider.class : scheduleWidget ? ScheduleWidgetProvider.class : ForMyselfWidgetProvider.class
            );
            manager.requestPinAppWidget(provider, null, null);
        });
    }
}
