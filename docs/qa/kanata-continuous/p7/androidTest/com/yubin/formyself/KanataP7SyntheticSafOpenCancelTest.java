package com.yubin.formyself;

import android.app.Activity;
import android.app.UiAutomation;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.view.KeyEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Checks only the real stock OPEN cancellation callback; never chooses a document. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7SyntheticSafOpenCancelTest {
    @Test public void stockOpenBackReturnsCancellationWithoutSelection() throws Exception {
        assertEquals(34, Build.VERSION.SDK_INT);
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var target = instrumentation.getTargetContext();
        assertEquals("com.yubin.formyself.p7qa", target.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", instrumentation.getContext().getPackageName());
        assertEquals(target.getApplicationInfo().uid, Process.myUid());

        var hostRef = new AtomicReference<KanataP7SafDocumentsUiHost>();
        var pickerPackage = new AtomicReference<String>();
        try (ActivityScenario<KanataP7SafDocumentsUiHost> scenario =
                ActivityScenario.launch(new Intent(target, KanataP7SafDocumentsUiHost.class))) {
            scenario.onActivity(host -> {
                var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                var resolved = host.getPackageManager().resolveActivity(picker, PackageManager.MATCH_DEFAULT_ONLY);
                assertNotNull("System OPEN picker must resolve", resolved);
                assertNotNull(resolved.activityInfo);
                String pkg = resolved.activityInfo.packageName;
                assertTrue("Refusing unknown OPEN picker", KanataP7SafDocumentsUiHost.isDocumentsUiPackage(pkg));
                assertTrue("Refusing non-system OPEN picker", (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);
                pickerPackage.set(pkg);
                hostRef.set(host);
                host.launchPicker(picker.setPackage(pkg));
            });

            var host = hostRef.get();
            var ui = instrumentation.getUiAutomation();
            assertTrue("System OPEN picker never became active", awaitActivePackage(ui, pickerPackage.get()));
            assertEquals("Unexpected callback before Back", 0, host.pickerCallbackCount());
            assertTrue("Original test Activity is no longer alive", host.ownerCurrent());
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            var result = host.waitForResult(15_000);
            assertNotNull("No matching OPEN callback after one Back", result);
            assertEquals(Activity.RESULT_CANCELED, result.resultCode);
            if (result.selection != null) {
                assertNull("Cancelled picker returned a URI", result.selection.getData());
                assertNull("Cancelled picker returned clip data", result.selection.getClipData());
                assertEquals("Cancelled picker returned grant flags", 0, result.selection.getFlags()
                    & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION));
            }
            assertTrue("Original test Activity did not foreground after cancellation",
                awaitActivePackage(ui, target.getPackageName()));
            assertTrue("Original Activity was destroyed instead of receiving a result", host.ownerCurrent());
            assertEquals("Expected one matching activity result", 1, host.pickerCallbackCount());
        }
    }

    private static boolean awaitActivePackage(UiAutomation ui, String expected) {
        long deadline = SystemClock.elapsedRealtime() + 12_000L;
        do {
            var root = ui.getRootInActiveWindow();
            if (root != null && expected.contentEquals(String.valueOf(root.getPackageName()))) return true;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        return false;
    }
}
