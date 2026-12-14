package com.yubin.formyself;

import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.app.UiAutomation;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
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
        var ui = instrumentation.getUiAutomation();
        var plugin = new AtomicReference<KanataSqlitePlugin>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            await(ui, n -> label(n, "第一次见面，请配置安全主密码"), "initial auth label");
            await(ui, n -> label(n, "初始化并进入"), "initial auth action");
            var password = await(ui, n -> n.isEditable() && n.isPassword() && n.isEnabled(), "password field");
            assertTrue("Password focus was not accepted", password.performAction(AccessibilityNodeInfo.ACTION_FOCUS));
            var args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "Synthetic-P7-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16));
            try {
                assertTrue("Synthetic input not accepted", password.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
            } finally {
                args.clear();
            }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
            click(await(ui, n -> label(n, "打开导航菜单"), "home navigation"));
            click(await(ui, n -> label(n, "彼方"), "Kanata navigation"));
            await(ui, n -> label(n, "新库中暂无世界。"), "ready empty SQLite view");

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

    private static void click(AccessibilityNodeInfo node) {
        for (int i = 0; i < 5 && node != null && known(node); i++, node = node.getParent()) {
            if (node.isClickable() && node.isEnabled()) {
                assertTrue("Known P7 action was not accepted", node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                return;
            }
        }
        fail("No clickable P7 owner for action");
    }

    private static boolean known(AccessibilityNodeInfo node) {
        return node.isVisibleToUser() && PACKAGE.equals(String.valueOf(node.getPackageName()));
    }

    private static boolean label(AccessibilityNodeInfo node, String exact) {
        return exact.equals(String.valueOf(node.getText())) || exact.equals(String.valueOf(node.getContentDescription()));
    }

    private static AccessibilityNodeInfo await(UiAutomation ui, Predicate<AccessibilityNodeInfo> predicate,
                                               String stage) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 25000L;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && PACKAGE.equals(String.valueOf(root.getPackageName()))) {
                var queue = new ArrayDeque<AccessibilityNodeInfo>();
                queue.add(root);
                for (int seen = 0; !queue.isEmpty() && seen < 256; seen++) {
                    var node = queue.removeFirst();
                    if (known(node) && predicate.test(node)) return node;
                    for (int j = 0; j < node.getChildCount() && queue.size() < 256; j++) {
                        var child = node.getChild(j);
                        if (child != null) queue.addLast(child);
                    }
                }
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Expected P7 UI state not observed: " + stage);
    }
}
