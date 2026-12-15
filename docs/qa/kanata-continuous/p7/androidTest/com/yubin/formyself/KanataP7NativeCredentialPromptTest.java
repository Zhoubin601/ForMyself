package com.yubin.formyself;

import android.app.AlertDialog;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class KanataP7NativeCredentialPromptTest {
    private static final String FIXTURE = "synthetic-only-credential";

    private ActivityScenario<KanataP7SafDocumentsUiHost> launch() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", context.getPackageName());
        return ActivityScenario.launch(new Intent(context, KanataP7SafDocumentsUiHost.class));
    }

    private static EditText inputAt(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var input = inputAt(group.getChildAt(i));
                if (input != null) return input;
            }
        }
        return null;
    }

    private static EditText inputOf(AlertDialog dialog) {
        var input = inputAt(dialog.getWindow().getDecorView());
        assertNotNull(input);
        assertFalse(input.isSaveEnabled());
        assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, input.getImportantForAutofill());
        assertTrue((dialog.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
        return input;
    }

    @Test public void submitsOnlyOneBorrowAndClearsFieldAndArray() {
        try (var scenario = launch()) {
            scenario.onActivity(host -> {
                var handed = new AtomicReference<char[]>();
                var dialog = KanataP7NativeCredentialPrompt.show(host, value -> {
                    assertTrue(java.util.Arrays.equals(FIXTURE.toCharArray(), value));
                    assertTrue(handed.compareAndSet(null, value));
                });
                var input = inputOf(dialog);
                input.setText(FIXTURE);
                var button = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                button.performClick();
                assertNotNull(handed.get());
                for (char c : handed.get()) assertTrue(c == '\0');
                assertEquals(0, input.length());
                assertFalse(dialog.isShowing());
                button.performClick();
            });
        }
    }

    @Test public void cancelsWithoutBorrowingCredential() {
        try (var scenario = launch()) {
            scenario.onActivity(host -> {
                var calls = new AtomicInteger();
                var dialog = KanataP7NativeCredentialPrompt.show(host, value -> calls.incrementAndGet());
                var input = inputOf(dialog);
                input.setText(FIXTURE);
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
                assertEquals(0, calls.get());
                assertEquals(0, input.length());
                assertFalse(dialog.isShowing());
            });
        }
    }

    @Test public void pauseDismissesWithoutBorrowingCredential() {
        try (var scenario = launch()) {
            var calls = new AtomicInteger();
            var holder = new AtomicReference<EditText>();
            var dialogs = new AtomicReference<AlertDialog>();
            scenario.onActivity(host -> {
                var dialog = KanataP7NativeCredentialPrompt.show(host, value -> calls.incrementAndGet());
                var input = inputOf(dialog);
                input.setText(FIXTURE);
                holder.set(input);
                dialogs.set(dialog);
            });
            scenario.moveToState(Lifecycle.State.CREATED);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                assertEquals(0, calls.get());
                assertEquals(0, holder.get().length());
                assertFalse(dialogs.get().isShowing());
            });
        }
    }
}
