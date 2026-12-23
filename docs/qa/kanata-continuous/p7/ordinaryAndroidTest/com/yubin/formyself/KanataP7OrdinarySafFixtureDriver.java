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
