package com.yubin.formyself;

import android.os.Process;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.action.ViewActions.*;

/** Actual gated Settings button -> native backup credential + master prompt
 * -> real system CREATE -> fresh master prompt -> verified same-document readback. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryPortableSettingsUiTest {
    private static final String BACKUP_PASSWORD = "界面备份🙂-fixture-only";
    private static final String BUTTON = "document.querySelector('[data-test=p7-native-backup-export]')";
    private static final String STATUS = "document.querySelector('[data-test=p7-native-backup-status]')";
    private static String eval(ActivityScenario<MainActivity> ui, String js) throws Exception {
        var answer = new CompletableFuture<String>();
        ui.onActivity(a -> a.getBridge().getWebView().evaluateJavascript(js, answer::complete));
        return answer.get(30, TimeUnit.SECONDS);
    }
    private static void waitDom(ActivityScenario<MainActivity> ui, String predicate) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 90_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(eval(ui, "Boolean(" + predicate + ")"))) return;
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NATIVE_SETTINGS_UI_STATE_TIMEOUT: " + predicate);
    }
    private static void enterDialog(String password) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        for (;;) {
            try {
                onView(isAssignableFrom(android.widget.EditText.class)).inRoot(isDialog()).perform(replaceText(password));
                break;
            } catch (RuntimeException | AssertionError notYet) {
                if (SystemClock.elapsedRealtime() >= deadline) throw notYet;
                Thread.sleep(150);
            }
        }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }

    @Test public void exportsCurrentRestoredDatabaseFromActualSettingsUi() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var context = instr.getTargetContext();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        String master = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var selected = rollback ? before.headRecord.previousGeneration : before.headRecord.targetGeneration;
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var selectedDb = KanataDurableTxControl.generationDbFile(root, selected.generationId);
        var otherDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String selectedHash = KanataDurableTxControl.sha256FileHex(selectedDb);
        String otherHash = KanataDurableTxControl.sha256FileHex(otherDb);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui, BUTTON + "&&!" + BUTTON + ".disabled");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
            eval(ui, BUTTON + ".click()");
            enterDialog(BACKUP_PASSWORD);
            enterDialog(BACKUP_PASSWORD);
            enterDialog(master);
            KanataP7OrdinarySafFixtureDriver.saveGeneratedBackup();
            long deadline = SystemClock.elapsedRealtime() + 60_000;
            while (ui.getState() != Lifecycle.State.RESUMED && SystemClock.elapsedRealtime() < deadline)
                Thread.sleep(100);
            assertEquals(Lifecycle.State.RESUMED, ui.getState());
            enterDialog(master);
            waitDom(ui, STATUS + "&&" + STATUS + ".textContent.includes('备份已导出，读回验证成功。')");
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(selectedHash, KanataDurableTxControl.sha256FileHex(selectedDb));
        assertEquals(otherHash, KanataDurableTxControl.sha256FileHex(otherDb));
        var marker = new android.os.Bundle();
        marker.putString("ordinaryNativeSettingsBackupPid", String.valueOf(Process.myPid()));
        instr.sendStatus(0, marker);
    }
}
