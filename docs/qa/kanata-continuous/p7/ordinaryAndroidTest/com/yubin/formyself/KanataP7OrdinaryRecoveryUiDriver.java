package com.yubin.formyself;

import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.action.ViewActions.*;
import static org.junit.Assert.*;

/** Actual disposable ordinary Settings recovery entry -> native confirm dialog
 * -> native password. Only explicit synthetic credentials are typed by Espresso. */
final class KanataP7OrdinaryRecoveryUiDriver {
    private static final String BUTTON = "document.querySelector('[data-test=p7-native-restore-recover]')";
    private static String eval(ActivityScenario<MainActivity> ui, String js) throws Exception {
        var answer = new CompletableFuture<String>();
        ui.onActivity(a -> a.getBridge().getWebView().evaluateJavascript(js, answer::complete));
        return answer.get(30, TimeUnit.SECONDS);
    }
    private static void open(ActivityScenario<MainActivity> ui) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(eval(ui, "Boolean(" + BUTTON + "&&!" + BUTTON + ".disabled)"))) {
                assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
                eval(ui, BUTTON + ".click()");
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NATIVE_RESTORE_UI_ENTRY_TIMEOUT");
    }
    private static void chooseTargetAndPassword(ActivityScenario<MainActivity> ui, char[] password) throws Exception {
        open(ui);
        onView(withText("恢复备份")).inRoot(isDialog()).perform(click());
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        for (;;) {
            try {
                onView(isAssignableFrom(android.widget.EditText.class)).inRoot(isDialog()).perform(replaceText(new String(password)));
                break;
            } catch (RuntimeException | AssertionError notYet) {
                if (SystemClock.elapsedRealtime() >= deadline) throw notYet;
                Thread.sleep(150);
            }
        }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }
    static KanataDurableTxControl.ControlRecord selectTarget(android.content.Context context,
            KanataDurableTxControl.ControlRecord prepared, char[] wrong, char[] correct) throws Exception {
        var root = KanataDurableTxControl.defaultControlRoot(context);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            KanataP7OrdinarySafFixtureDriver.openSharedSettings(ui);
            chooseTargetAndPassword(ui, wrong);
            // Wait for the view's native request to resolve and permit another explicit attempt.
            long deadline = SystemClock.elapsedRealtime() + 60_000;
            while (SystemClock.elapsedRealtime() < deadline) {
                if ("true".equals(eval(ui, "Boolean(" + BUTTON + "&&!" + BUTTON + ".disabled)"))) break;
                Thread.sleep(100);
            }
            assertEquals(prepared.recordDigest,
                    KanataDurableTxControl.probe(context, root, null, null).headRecord.recordDigest);
            chooseTargetAndPassword(ui, correct);
            deadline = SystemClock.elapsedRealtime() + 60_000;
            while (SystemClock.elapsedRealtime() < deadline) {
                var state = KanataDurableTxControl.probe(context, root, null, null);
                if (state.headRecord != null && KanataDurableTxControl.STATE_DECISION.equals(state.headRecord.state)) {
                    assertEquals(KanataDurableTxControl.DIR_TARGET, state.headRecord.decisionDirection);
                    return state.headRecord;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("P7_NATIVE_RESTORE_UI_DECISION_TIMEOUT");
        }
    }
}
