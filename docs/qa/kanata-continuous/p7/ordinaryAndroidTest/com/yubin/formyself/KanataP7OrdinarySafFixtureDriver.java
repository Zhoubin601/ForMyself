package com.yubin.formyself;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.EditText;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import static org.junit.Assert.*;

/** Real system DocumentsUI selection of the encrypted disposable backup.
 * This driver never acts on another Downloads entry or supplies a URI to the renderer. */
final class KanataP7OrdinarySafFixtureDriver {
    private static final String AUTHORITY = "com.android.providers.downloads.documents";

    /** Actual Settings UI owns OPEN and both native passwords; the renderer
     * has no filename, URI, digest, password or decoder arguments. */
    static void openSharedSettings(ActivityScenario<MainActivity> ui)throws Exception{
        evaluate(ui,"(()=>{const u=new URL(location.href);u.searchParams.set('p7NativeSharedRead','1');u.searchParams.set('p7NativeSharedWrite','1');location.replace(u.href)})()");
        String entry="document.querySelector('[data-test=p7-shared-native-settings]')";
        waitDom(ui,entry+"&&!"+entry+".disabled");
        evaluate(ui,entry+".click()");
        waitDom(ui,"document.querySelector('[data-test=p7-active-native-settings]')");
    }

    static KanataDurableTxControl.ControlRecord importViaSettings(Context context, String filename,
            String backupPassword, char[] masterPassword) throws Exception {
        return importViaSettings(context,filename,backupPassword,masterPassword,"P7_MIGRATED_RESTORE_PREPARED_VETO");
    }

    static KanataDurableTxControl.ControlRecord importViaSettings(Context context,String filename,
            String backupPassword,char[] masterPassword,String expectedReason) throws Exception {
        if (filename == null || !filename.matches("p7-ordinary-backup-[0-9a-f-]{36}\\.kpb1"))
            throw new IOException("P7_SAF_EXPORT_RECEIPT_REQUIRED");
        var instr = InstrumentationRegistry.getInstrumentation();
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            openSharedSettings(ui);
            String button = "document.querySelector('[data-test=p7-native-backup-import]')";
            waitDom(ui, button + "&&!" + button + ".disabled");
            assertEquals("true", evaluate(ui, "document.querySelector('input[type=password]')===null"));
            evaluate(ui, button + ".click()");
            UiAutomation automation = instr.getUiAutomation();
            var accessibility = automation.getServiceInfo();
            int flags = accessibility.flags;
            accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            automation.setServiceInfo(accessibility);
            try {
                String pkg = null;
                long deadline = SystemClock.elapsedRealtime() + 30_000;
                while (SystemClock.elapsedRealtime() < deadline) {
                    var root = automation.getRootInActiveWindow();
                    if (root != null) {
                        String candidate = String.valueOf(root.getPackageName());
                        if ("com.android.documentsui".equals(candidate) || "com.google.android.documentsui".equals(candidate)) {
                            pkg = candidate; break;
                        }
                    }
                    Thread.sleep(100);
                }
                assertNotNull("Actual Settings OPEN picker absent", pkg);
                activateExactDocumentOnce(automation, pkg, "Downloads", filename);
            } finally {
                accessibility.flags = flags;
                automation.setServiceInfo(accessibility);
            }
            enterSettingsDialog(backupPassword);
            enterSettingsDialog(new String(masterPassword));
            String status = "document.querySelector('[data-test=p7-native-backup-status]')";
            waitDom(ui, status + "&&" + status + ".textContent.includes('备份已验证并准备恢复')");
            waitDom(ui, "document.querySelector('[data-test=p7-native-restore-recover]')");
            var prepared = KanataDurableTxControl.probe(context, KanataDurableTxControl.defaultControlRoot(context), null, null);
            assertEquals(expectedReason, prepared.reasonCode);
            assertEquals(KanataDurableTxControl.STATE_PREPARED, prepared.headRecord.state);
            return prepared.headRecord;
        }
    }

    // Actual native restore decision / verification: no renderer direction
    // or credential arguments. The UI button only opens the native ceremony.
    static KanataDurableTxControl.ControlRecord recoverFreshViaSettings(Context context,
            boolean target,boolean finalize,char[] master) throws Exception {
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(finalize?"P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO":
                "P7_ORDINARY_FIRSTGEN_RESTORE_PREPARED_VETO",before.reasonCode);
        String button="document.querySelector('[data-test=p7-native-restore-recover]')";
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            openSharedSettings(ui);
            waitDom(ui,button+"&&!"+button+".disabled");
            assertEquals("true",evaluate(ui,"document.querySelector('input[type=password]')===null"));
            evaluate(ui,button+".click()");
            if(!finalize)clickNativeDirection(target);
            enterSettingsDialog("wrong-fixture-password");
            waitDom(ui,button+"&&!"+button+".disabled");
            var refused=KanataDurableTxControl.probe(context,root,null,null);
            assertEquals(before.headRecord.recordDigest,refused.headRecord.recordDigest);
            assertEquals(before.reasonCode,refused.reasonCode);
            evaluate(ui,button+".click()");
            if(!finalize)clickNativeDirection(target);
            enterSettingsDialog(new String(master));
            if(finalize){
                waitDom(ui,"!"+button+"&&document.body.textContent.includes('恢复后的原生会话')");
                evaluate(ui,"document.querySelector('[data-test=p7-shared-settings-back]').click()");
                waitDom(ui,"document.querySelector('[data-test=p7-shared-native-unlock]')");
            }
            else waitDom(ui,button+"&&!"+button+".disabled&&document.body.textContent.includes('恢复决策已保存')");
            var after=KanataDurableTxControl.probe(context,root,null,null);
            assertEquals(finalize?"P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO":"P7_ORDINARY_FIRSTGEN_RESTORE_DECIDED_VETO",after.reasonCode);
            assertEquals(finalize?KanataDurableTxControl.STATE_FINALIZED:KanataDurableTxControl.STATE_DECISION,after.headRecord.state);
            assertEquals(target?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,after.headRecord.decisionDirection);
            assertNotEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
            return after.headRecord;
        }
    }

    private static void clickNativeDirection(boolean target)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+30_000;
        for(;;){
            try{
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(target?"恢复备份":"保留当前库"))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.click());
                return;
            }catch(RuntimeException|AssertionError notYet){
                if(SystemClock.elapsedRealtime()>=deadline)throw notYet;
                Thread.sleep(150);
            }
        }
    }

    private static String evaluate(ActivityScenario<MainActivity> ui, String js) throws Exception {
        var answer = new CompletableFuture<String>();
        ui.onActivity(a -> a.getBridge().getWebView().evaluateJavascript(js, answer::complete));
        return answer.get(30, TimeUnit.SECONDS);
    }

    private static void waitDom(ActivityScenario<MainActivity> ui, String predicate) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 120_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(evaluate(ui, "Boolean(" + predicate + ")"))) return;
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NATIVE_SETTINGS_RESTORE_UI_TIMEOUT: " + predicate);
    }

    private static void enterSettingsDialog(String password) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 30_000;
        for (;;) {
            try {
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(EditText.class))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.replaceText(password));
                break;
            } catch (RuntimeException | AssertionError notYet) {
                if (SystemClock.elapsedRealtime() >= deadline) throw notYet;
                Thread.sleep(150);
            }
        }
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(android.R.id.button1))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.click());
    }

    static String export(File backup, String hash, String databaseHash, KanataDurableTxControl.ControlRecord predecessor,
            char[] password, char[] wrong, long sqliteEpoch, long writerEpoch) throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var assets = instr.getContext();
        var selection = new AtomicReference<KanataP7OrdinarySafBackupSelection>();
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            ui.onActivity(host -> {
                try { selection.set(KanataP7OrdinarySafBackupSelection.launch(host, assets, backup, backup.length(),
                        predecessor.recordDigest, databaseHash, hash)); }
                catch (Exception refused) { throw new AssertionError(refused); }
            });
            var picker = selection.get();
            var automation = instr.getUiAutomation();
            var accessibility = automation.getServiceInfo();
            int flags = accessibility.flags;
            accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            automation.setServiceInfo(accessibility);
            try {
                saveExactOnce(automation, picker.pickerPackage(), picker.filename());
                assertTrue("No matching native CREATE result", picker.selectedNativeDocument().get(20, TimeUnit.SECONDS));
                long deadline = SystemClock.elapsedRealtime() + 20_000;
                while (ui.getState() != Lifecycle.State.RESUMED && SystemClock.elapsedRealtime() < deadline)
                    Thread.sleep(100);
                assertEquals(Lifecycle.State.RESUMED, ui.getState());
                var denied = assertThrows(ExecutionException.class, () -> nativeExport(ui, picker, wrong, sqliteEpoch, writerEpoch));
                assertTrue(denied.getCause() instanceof IOException);
                assertEquals("P7_BACKUP_AUTH", denied.getCause().getMessage());
                assertEquals(KanataP7SealedDocumentTransfer.Outcome.VERIFIED,
                        nativeExport(ui, picker, password, sqliteEpoch, writerEpoch));
                return picker.filename();
            } finally {
                try {
                    var active = automation.getRootInActiveWindow();
                    if (active != null && picker.pickerPackage().equals(String.valueOf(active.getPackageName())))
                        instr.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                } finally {
                    accessibility.flags = flags;
                    automation.setServiceInfo(accessibility);
                    ui.onActivity(host -> picker.close());
                }
            }
        }
    }

    private static KanataP7SealedDocumentTransfer.Outcome nativeExport(ActivityScenario<MainActivity> ui,
            KanataP7OrdinarySafBackupSelection picker, char[] password, long sqliteEpoch, long writerEpoch) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var result = new CompletableFuture<KanataP7SealedDocumentTransfer.Outcome>();
        try {
            ui.onActivity(host -> {
                var dialog = KanataNativePasswordDialog.show(host, "确认导出本地备份", borrowed -> {
                    char[] owned = borrowed.clone();
                    executor.execute(() -> {
                        try { result.complete(picker.complete(owned, sqliteEpoch, writerEpoch)); }
                        catch (Throwable refusal) { result.completeExceptionally(refusal); }
                        finally { Arrays.fill(owned, '\0'); }
                    });
                }, () -> result.completeExceptionally(new IOException("P7_BACKUP_AUTH_CANCELLED")));
                EditText input = field(dialog.getWindow().getDecorView());
                assertNotNull(input);
                input.setText(new String(password));
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            });
            return result.get(120, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    // The real Settings UI does not expose its generated destination title.
    // This disposable instrumentation inspects only the system filename field
    // and then performs the same exact owned-name single Save action.
    static String saveGeneratedBackup() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        UiAutomation ui = instr.getUiAutomation();
        var accessibility = ui.getServiceInfo();
        int flags = accessibility.flags;
        accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(accessibility);
        try {
            long deadline = SystemClock.elapsedRealtime() + 90_000;
            while (SystemClock.elapsedRealtime() < deadline) {
                var root = ui.getRootInActiveWindow();
                if (root != null) {
                    String pkg = String.valueOf(root.getPackageName());
                    if ("com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg)) {
                        final int win = root.getWindowId();
                        var title = first(root, n -> visible(n, pkg, win) && n.isEditable()
                                && text(n).matches("p7-ordinary-backup-[0-9a-f-]{36}\\.kpb1"));
                        if (title != null) { String name = text(title); saveExactOnce(ui, pkg, name); return name; }
                    }
                }
                Thread.sleep(100);
            }
            throw new AssertionError("No exact generated backup CREATE picker");
        } finally {
            accessibility.flags = flags;
            ui.setServiceInfo(accessibility);
        }
    }

    private static void saveExactOnce(UiAutomation ui, String pkg, String title) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        boolean directory = false, name = false, button = false, drawer = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && pkg.equals(String.valueOf(root.getPackageName()))) {
                int win = root.getWindowId();
                var location = first(root, n -> visible(n, pkg, win)
                        && (resource(n, pkg, "breadcrumb_text") || resource(n, pkg, "header_title"))
                        && "Downloads".equals(text(n)));
                var file = first(root, n -> visible(n, pkg, win) && n.isEditable() && title.equals(text(n)));
                var save = first(root, n -> visible(n, pkg, win) && n.isEnabled() && n.isClickable()
                        && (resource(n, pkg, "button1") || resource(n, "android", "button1"))
                        && "save".equalsIgnoreCase(text(n)));
                var side = first(root, n -> visible(n, pkg, win) && resource(n, pkg, "roots_list"));
                directory |= location != null; name |= file != null; button |= save != null; drawer |= side != null;
                if (side == null && location != null && file != null && save != null) {
                    assertTrue("One exact SAVE action rejected", save.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                    return;
                }
            }
            Thread.sleep(200);
        }
        fail("No SAVE action: Downloads=" + directory + ", name=" + name + ", button=" + button + ", drawer=" + drawer);
    }

    static KanataDurableTxControl.ControlRecord prepare(File backup, String hash,
            KanataDurableTxControl.ControlRecord predecessor, char[] password, char[] wrong,
            long sqliteEpoch, long writerEpoch, KanataDurableTxControl.MigratedRestoreDecoder decoder,
            String exportedFilename) throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        Context target = instr.getTargetContext(), assets = instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(target, assets);
        var provider = target.getPackageManager().resolveContentProvider(AUTHORITY, 0);
        assertNotNull(provider);
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid);
        assertTrue((provider.applicationInfo.flags
                & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);
        var resolver = target.getContentResolver();
        if (exportedFilename == null || !exportedFilename.matches("p7-ordinary-backup-[0-9a-f-]{36}\\.kpb1"))
            throw new IOException("P7_SAF_EXPORT_RECEIPT_REQUIRED");
        final String filename = exportedFilename;
        // CREATE grants are not persisted. OPEN must obtain its own native result;
        // compare exact locally generated filename and byte size, then native stage
        // verifies the sealed SHA-256 and authenticated transcript.
        Predicate<Uri> exact = document -> {
            try (var row = resolver.query(document,
                    new String[]{android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE}, null, null, null)) {
                return row != null && row.moveToFirst()
                        && filename.equals(row.getString(row.getColumnIndexOrThrow(android.provider.OpenableColumns.DISPLAY_NAME)))
                        && row.getLong(row.getColumnIndexOrThrow(android.provider.OpenableColumns.SIZE)) == backup.length()
                        && !row.moveToNext();
            } catch (Exception refused) { return false; }
        };
        {
            var selection = new AtomicReference<KanataP7OrdinarySafRestoreSelection>();
            try (var ui = ActivityScenario.launch(MainActivity.class)) {
                ui.onActivity(host -> {
                    try { selection.set(KanataP7OrdinarySafRestoreSelection.launch(host, assets, predecessor.recordDigest)); }
                    catch (Exception refused) { throw new AssertionError(refused); }
                });
                var picker = selection.get();
                assertNotNull(picker);
                var automation = instr.getUiAutomation();
                var accessibility = automation.getServiceInfo();
                int flags = accessibility.flags;
                accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                automation.setServiceInfo(accessibility);
                try {
                    activateExactDocumentOnce(automation, picker.pickerPackage(), "Downloads", filename);
                    assertTrue("No matching native OPEN result", picker.selectedNativeDocument().get(20, TimeUnit.SECONDS));
                    long deadline = SystemClock.elapsedRealtime() + 20_000;
                    while (ui.getState() != Lifecycle.State.RESUMED && SystemClock.elapsedRealtime() < deadline)
                        Thread.sleep(100);
                    assertEquals(Lifecycle.State.RESUMED, ui.getState());
                    var denied = assertThrows(ExecutionException.class, () -> nativePrepare(ui, picker, wrong,
                            sqliteEpoch, writerEpoch, exact, backup.length(), hash, decoder));
                    assertTrue(denied.getCause() instanceof IOException);
                    assertEquals("P7_RESTORE_AUTH", denied.getCause().getMessage());
                    var result = nativePrepare(ui, picker, password, sqliteEpoch, writerEpoch, exact, backup.length(), hash, decoder);
                    assertNotNull(result);
                    return result;
                } finally {
                    try {
                        var active = automation.getRootInActiveWindow();
                        if (active != null && picker.pickerPackage().equals(String.valueOf(active.getPackageName())))
                            instr.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    } finally {
                        accessibility.flags = flags;
                        automation.setServiceInfo(accessibility);
                        ui.onActivity(host -> picker.close());
                    }
                }
            }
        }
    }

    private static KanataDurableTxControl.ControlRecord nativePrepare(ActivityScenario<MainActivity> ui,
            KanataP7OrdinarySafRestoreSelection picker, char[] password, long sqliteEpoch, long writerEpoch,
            Predicate<Uri> exact, long bytes, String hash, KanataDurableTxControl.MigratedRestoreDecoder decoder) throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        var result = new CompletableFuture<KanataDurableTxControl.ControlRecord>();
        try {
            ui.onActivity(host -> {
                var dialog = KanataNativePasswordDialog.show(host, "确认恢复本地会话", borrowed -> {
                    char[] owned = borrowed.clone();
                    executor.execute(() -> {
                        try {
                            result.complete(picker.prepare(owned, sqliteEpoch, writerEpoch, exact, bytes, hash,
                                    decoder, false));
                        } catch (Throwable refusal) { result.completeExceptionally(refusal); }
                        finally { Arrays.fill(owned, '\0'); }
                    });
                }, () -> result.completeExceptionally(new IOException("P7_RESTORE_AUTH_CANCELLED")));
                EditText input = field(dialog.getWindow().getDecorView());
                assertNotNull(input);
                input.setText(new String(password)); // Only the signed test fixture uses a literal.
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
            });
            return result.get(120, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
    }

    private static EditText field(View root) {
        if (root instanceof EditText input) return input;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            EditText result = field(group.getChildAt(i));
            if (result != null) return result;
        }
        return null;
    }
    static void activateExactDocumentOnce(UiAutomation ui, String pkg, String directoryName,
            String filename) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 20_000L;
        boolean directorySeen = false, titleSeen = false, drawerSeen = false, rowSeen = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && pkg.contentEquals(String.valueOf(root.getPackageName()))) {
                int win = root.getWindowId();
                boolean inDirectory = count(root, n -> visible(n, pkg, win)
                    && (resource(n, pkg, "breadcrumb_text") || resource(n, pkg, "header_title"))
                    && directoryName.equals(text(n))) > 0;
                boolean hasDrawer = count(root, n -> visible(n, pkg, win) && resource(n, pkg, "roots_list")) > 0;
                Predicate<AccessibilityNodeInfo> exactTitle = n -> visible(n, pkg, win)
                    && n.isEnabled() && isTitle(n, pkg) && filename.equals(text(n));
                int matches = count(root, exactTitle);
                directorySeen |= inDirectory;
                drawerSeen |= hasDrawer;
                titleSeen |= matches > 0;
                if (inDirectory && !hasDrawer && matches == 1) {
                    var title = first(root, exactTitle);
                    var row = exactClickableRow(root, title, pkg, win, exactTitle);
                    if (row != null) {
                        rowSeen = true;
                        assertTrue("Exact owned row rejected its advertised accessibility click",
                            row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                        return;
                    }
                }
            }
            Thread.sleep(200);
        }
        fail("No accessibility click issued: Downloads=" + directorySeen + ", exactTitle=" + titleSeen
            + ", drawerVisible=" + drawerSeen + ", eligibleRow=" + rowSeen);
    }

    private static AccessibilityNodeInfo exactClickableRow(AccessibilityNodeInfo root, AccessibilityNodeInfo title,
            String pkg, int win, Predicate<AccessibilityNodeInfo> exactTitle) {
        if (title == null) return null;
        var titleBounds = new Rect();
        var windowBounds = new Rect();
        title.getBoundsInScreen(titleBounds);
        root.getBoundsInScreen(windowBounds);
        if (titleBounds.isEmpty() || !windowBounds.contains(titleBounds)) return null;

        for (var node = title; node != null && visible(node, pkg, win) && !node.equals(root); node = node.getParent()) {
            if (node.isScrollable() || node.getCollectionInfo() != null) break;
            if (node.isEnabled() && node.isClickable()
                    && node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                var bounds = new Rect();
                node.getBoundsInScreen(bounds);
                if (bounds.isEmpty() || !windowBounds.contains(bounds) || !bounds.contains(titleBounds)) return null;
                if (count(node, exactTitle) != 1 || count(node, child -> visible(child, pkg, win)
                        && isTitle(child, pkg) && !text(child).isEmpty()) != 1) return null;
                return node;
            }
        }
        return null;
    }

    private static boolean visible(AccessibilityNodeInfo n, String pkg, int win) {
        return n.isVisibleToUser() && n.getWindowId() == win && pkg.contentEquals(String.valueOf(n.getPackageName()));
    }

    private static boolean isTitle(AccessibilityNodeInfo node, String pkg) {
        return resource(node, pkg, "title") || resource(node, "android", "title");
    }

    private static boolean resource(AccessibilityNodeInfo node, String pkg, String id) {
        return (pkg + ":id/" + id).equals(node.getViewIdResourceName());
    }

    private static String text(AccessibilityNodeInfo node) {
        return node.getText() == null ? "" : node.getText().toString();
    }

    private static AccessibilityNodeInfo first(AccessibilityNodeInfo root, Predicate<AccessibilityNodeInfo> predicate) {
        var queue = new ArrayDeque<AccessibilityNodeInfo>();
        queue.add(root);
        for (int visited = 0; !queue.isEmpty() && visited < 512; visited++) {
            var node = queue.remove();
            if (predicate.test(node)) return node;
            addChildren(queue, node);
        }
        return null;
    }

    private static int count(AccessibilityNodeInfo root, Predicate<AccessibilityNodeInfo> predicate) {
        var queue = new ArrayDeque<AccessibilityNodeInfo>();
        queue.add(root);
        int result = 0;
        for (int visited = 0; !queue.isEmpty() && visited < 512; visited++) {
            var node = queue.remove();
            if (predicate.test(node) && ++result == 2) return 2;
            addChildren(queue, node);
        }
        // Refuse uniqueness if only part of the view could be inspected.
        return queue.isEmpty() ? result : 2;
    }

    private static void addChildren(ArrayDeque<AccessibilityNodeInfo> queue, AccessibilityNodeInfo node) {
        for (int i = 0; i < node.getChildCount(); i++) {
            var child = node.getChild(i);
            if (child != null) queue.add(child);
        }
    }
}
