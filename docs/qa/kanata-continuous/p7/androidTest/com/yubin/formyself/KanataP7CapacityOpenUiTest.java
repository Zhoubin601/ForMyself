package com.yubin.formyself;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.AtomicFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import net.zetetic.database.sqlcipher.KanataP7ReadOnlySnapshotProbe;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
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

/** Capacity and independent WAL-reader evidence with the actual foreground synthetic app. */
@RunWith(AndroidJUnit4.class)
public class KanataP7CapacityOpenUiTest {
    private static final String PACKAGE = "com.yubin.formyself.p7qa";

    @Test public void observesLiveCapacityAndVerifiesSnapshotDuringSend() throws Exception {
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

            assertEquals("independent reader using the current native session key sees empty source",
                Integer.valueOf(0), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
            verifySnapshotDuringOrdinarySend(scenario, context, password);
            assertEquals("independent reader using the current native session key sees committed message",
                Integer.valueOf(1), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));

            scenario.moveToState(Lifecycle.State.CREATED);
            var paused = plugin.get().observeP7Capacity().get(5, TimeUnit.SECONDS);
            assertEquals(KanataP7CapacitySnapshot.State.UNAVAILABLE, paused.state());
            assertNull(paused.observedSourceBytes());
            assertNull(paused.observedAvailableBytes());
            assertEquals("original native session must refuse another open after backgrounding",
                Integer.valueOf(-1), plugin.get().observeP7SyntheticMessageCount().get(5, TimeUnit.SECONDS));
        }
    }

    // Independently open only the disposable fixture through its known QA credential.
    // This verifies snapshot behavior against the real writer, not production key handoff
    // or acquisition/cancellation through the live owner's future exporter.
    private static void verifySnapshotDuringOrdinarySend(ActivityScenario<MainActivity> scenario,
                                                         Context context, String password) throws Exception {
        var file = KanataP7SendFixtureSeedTest.seedPreviouslyOpenedEmptyAppDatabase(context, password, null);
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var envelope = new AtomicFile(KanataDurableTxControl.generationEnvelopeFile(root, file.getParentFile().getName()));
        var header = KanataKeyEnvelope.readHeader(envelope);

        // Re-enter the already selected view so the read observes the new fixture.
        awaitAction(scenario, "navigate away from empty fixture view", """
            const button = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!button || !visible(button)) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "select home before reloading fixture", """
            const entry = [...document.querySelectorAll('.drawer [role=button]')]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '首页总览');
            if (!entry) return false;
            entry.click();
            return true;
            """);
        awaitAction(scenario, "open navigation for seeded fixture", """
            const button = document.querySelector('button[aria-label="打开导航菜单"]');
            if (!button || !visible(button)) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "re-enter Kanata with seeded fixture", """
            const entry = [...document.querySelectorAll('.drawer [role=button]')]
                .find(n => visible(n) && n.querySelector('.drawer-item-label')?.textContent.trim() === '彼方 · Kanata');
            if (!entry) return false;
            entry.click();
            return true;
            """);
        awaitAction(scenario, "select synthetic snapshot world", """
            const button = [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .find(n => visible(n) && n.textContent.trim() === 'P7 Send QA World');
            if (!button) return false;
            button.click();
            return true;
            """);
        awaitAction(scenario, "select synthetic snapshot conversation", """
            const button = [...document.querySelectorAll('[data-test=kanata-p7-sqlite-view] button')]
                .find(n => visible(n) && n.textContent.trim() === 'P7 Send QA Conversation');
            if (!button) return false;
            button.click();
            return true;
            """);

        byte[] input = password.getBytes(StandardCharsets.UTF_8);
        byte[] kek = null, dek = null, raw = null;
        try {
            kek = KanataP7IsolatedBootstrap.deriveLocalKek(input, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            final int flags = SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS;
            try (var pinned = SQLiteDatabase.openDatabase(file.getPath(), raw, null, flags, (unused, failure) -> {}, null)) {
                KanataP7ReadOnlySnapshotProbe.beginDeferred(pinned);
                try {
                    assertEquals("initial pinned message count", 0, countMessages(pinned));
                    awaitAction(scenario, "enter one synthetic snapshot message", """
                        const input = document.querySelector('[data-test=kanata-p7-send-textarea]');
                        if (!input || !visible(input) || input.disabled) return false;
                        input.value = 'P7 synthetic WAL snapshot proof';
                        input.dispatchEvent(new Event('input', {bubbles: true}));
                        return true;
                        """);
                    awaitAction(scenario, "send one synthetic snapshot message", """
                        const button = document.querySelector('[data-test=kanata-p7-send-submit]');
                        if (!button || !visible(button) || button.disabled) return false;
                        button.click();
                        return true;
                        """);
                    awaitAction(scenario, "ordinary writer committed while snapshot pinned", """
                        const rows = document.querySelectorAll('[aria-label="最近消息"] li p');
                        const form = document.querySelector('[data-test=kanata-p7-send-form]');
                        return form?.getAttribute('aria-busy') === 'false' && rows.length === 1
                            && rows[0].textContent === 'P7 synthetic WAL snapshot proof';
                        """);
                    assertEquals("old snapshot must not see committed message", 0, countMessages(pinned));
                    try (var fresh = SQLiteDatabase.openDatabase(file.getPath(), raw, null, flags, (unused, failure) -> {}, null)) {
                        assertEquals("fresh reader must see committed message", 1, countMessages(fresh));
                    }
                } finally {
                    pinned.endTransaction();
                }
            }
        } finally {
            Arrays.fill(input, (byte) 0);
            if (kek != null) Arrays.fill(kek, (byte) 0);
            if (dek != null) Arrays.fill(dek, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    private static long countMessages(SQLiteDatabase db) {
        try (var row = db.rawQuery("SELECT count(*) FROM messages", new Object[0])) {
            assertTrue("message count row", row.moveToFirst());
            long count = row.getLong(0);
            assertFalse("only one count row", row.moveToNext());
            return count;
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
