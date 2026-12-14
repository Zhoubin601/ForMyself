package com.yubin.formyself;

import android.os.Build;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** One native capacity call after ordinary first auth, on the live product connection. */
@RunWith(AndroidJUnit4.class)
public class KanataP7CapacityOpenUiTest {
    private static final String PACKAGE = "com.yubin.formyself.p7qa";

    @Test public void observesNativeOwnerOnlyWhileForeground() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals(PACKAGE, context.getPackageName());
        assertEquals(PACKAGE, BuildConfig.APPLICATION_ID);
        assertFalse("Requires fresh isolated install, never clear or reuse existing storage",
            KanataDurableTxControl.defaultControlRoot(context).exists());
        var plugin = new AtomicReference<KanataSqlitePlugin>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            // The Android accessibility action + physical Enter did not reach the home UI
            // in CI. Drive the same bundled Vue form and buttons inside this exact WebView
            // instead. No direct API unlock, credentials from disk, DOM dump or test bridge.
            String password = "Synthetic-P7-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            awaitAction(scenario, "initial auth submit", """
                const input = document.querySelector('input[type=password][placeholder="输入主密码"]');
                const submit = [...document.querySelectorAll('button.lock-btn')]
                    .find(b => b.textContent.trim() === '初始化并进入' && visible(b) && !b.disabled);
                if (!input || !visible(input) || input.disabled || !submit) return false;
                input.value = '%s';
                input.dispatchEvent(new Event('input', {bubbles: true}));
                submit.click();
                return true;
                """.formatted(password));
            awaitAction(scenario, "home navigation", """
                const menu = document.querySelector('button[aria-label="打开导航菜单"]');
                if (!menu || !visible(menu) || menu.disabled) return false;
                menu.click();
                return true;
                """);
            awaitAction(scenario, "Kanata navigation", """
                const entry = [...document.querySelectorAll('.drawer [role=button]')]
                    .find(n => visible(n) && n.textContent.trim().includes('彼方'));
                if (!entry) return false;
                entry.click();
                return true;
                """);
            awaitAction(scenario, "ready empty SQLite view", """
                const view = document.querySelector('[data-test="kanata-p7-sqlite-view"][aria-busy=false]');
                const state = view?.querySelector('[role=status]');
                return Boolean(state && visible(state) && state.textContent.trim() === '新库中暂无世界。');
                """);

            scenario.onActivity(activity -> {
                var bridge = activity.getBridge();
                assertNotNull(bridge);
                var handle = bridge.getPlugin("KanataSqlite");
                assertNotNull(handle);
                assertTrue(handle.getInstance() instanceof KanataSqlitePlugin);
                plugin.set((KanataSqlitePlugin) handle.getInstance());
            });
            var observed = plugin.get().observeP7Capacity().get(5, TimeUnit.SECONDS);
            assertEquals(KanataP7CapacitySnapshot.State.ADVISORY_ONLY, observed.state());
            assertNotNull(observed.observedSourceBytes());
            assertTrue(observed.observedSourceBytes() > 0L);
            assertNotNull(observed.observedAvailableBytes());
            assertTrue(observed.observedAvailableBytes() >= 0L);

            scenario.moveToState(Lifecycle.State.CREATED);
            var paused = plugin.get().observeP7Capacity().get(5, TimeUnit.SECONDS);
            assertEquals(KanataP7CapacitySnapshot.State.UNAVAILABLE, paused.state());
            assertNull(paused.observedSourceBytes());
            assertNull(paused.observedAvailableBytes());
        }
    }

    private static void awaitAction(ActivityScenario<MainActivity> scenario, String stage,
                                    String action) throws Exception {
        String script = """
            (() => {
                if (location.origin !== 'https://localhost') return false;
                const visible = n => n.getClientRects().length > 0;
                %s
            })()
            """.formatted(action);
        long deadline = SystemClock.elapsedRealtime() + 25000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            var result = new CompletableFuture<String>();
            scenario.onActivity(activity -> {
                var bridge = activity.getBridge();
                assertNotNull(bridge);
                var view = bridge.getWebView();
                assertNotNull(view);
                String url = view.getUrl();
                if (url == null || !url.startsWith("https://localhost/")) {
                    result.complete("false");
                    return;
                }
                view.evaluateJavascript(script, result::complete);
            });
            if ("true".equals(result.get(5, TimeUnit.SECONDS))) return;
            Thread.sleep(200);
        }
        // Only the fixed test phase is reported, never DOM, URLs, or input values.
        throw new AssertionError("Expected P7 UI state not observed: " + stage);
    }
}
