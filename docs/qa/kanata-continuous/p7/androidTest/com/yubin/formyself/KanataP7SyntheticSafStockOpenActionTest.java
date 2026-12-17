package com.yubin.formyself;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.UiAutomation;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.Assert.*;

/** Stock DocumentsUI diagnostic, isolated to one accessibility action on a synthetic Downloads row. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7SyntheticSafStockOpenActionTest {
    @Test public void opensStockFixtureWithOneAccessibilityAction() throws Exception {
        openAndVerifyOwnedDownload(false);
    }

    @Test public void restoresReferenceBackupThroughStockOpenAndReopens() throws Exception {
        openAndVerifyOwnedDownload(true);
    }

    private static void openAndVerifyOwnedDownload(boolean referenceRestore) throws Exception {
        assertEquals(34, Build.VERSION.SDK_INT);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var target = instrumentation.getTargetContext();
        var fixture = instrumentation.getContext();
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", target.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", instrumentation.getContext().getPackageName());
        assertEquals(target.getApplicationInfo().uid, Process.myUid());

        String authority = "com.android.providers.downloads.documents";
        var provider = target.getPackageManager().resolveContentProvider(authority, 0);
        assertNotNull("Built-in Downloads provider unavailable", provider);
        assertNotEquals(Process.myUid(), provider.applicationInfo.uid);
        assertTrue("Refusing non-system Downloads provider", (provider.applicationInfo.flags
            & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);

        var resolver = target.getContentResolver();
        String filename = "p7-qa-open-" + java.util.UUID.randomUUID() + (referenceRestore ? ".kpb1" : ".txt");
        String mime = referenceRestore ? "application/octet-stream" : "text/plain";
        String directory = android.os.Environment.DIRECTORY_DOWNLOADS;
        var values = new android.content.ContentValues();
        values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, filename);
        values.put(android.provider.MediaStore.Downloads.MIME_TYPE, mime);
        values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, directory + "/");
        values.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
        Uri seed = resolver.insert(android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        assertNotNull("Could not seed exact synthetic Downloads file", seed);
        try {
            byte[] expected;
            if (referenceRestore) {
                try (var source = fixture.getAssets().open("node_interop_populated.kpb1")) {
                    expected = source.readNBytes(65_537);
                    assertTrue("Unexpected reference fixture length", expected.length > 64 && expected.length <= 65_536);
                    assertEquals("Unexpected trailing fixture bytes", -1, source.read());
                }
            } else {
                expected = ("P7QA-OPEN-POSITIVE-CONTROL " + filename)
                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            }
            try (var output = resolver.openOutputStream(seed, "w")) {
                assertNotNull("Synthetic fixture not writable", output);
                output.write(expected);
            }
            var published = new android.content.ContentValues();
            published.put(android.provider.MediaStore.Downloads.IS_PENDING, 0);
            assertEquals("Publishing the owned synthetic fixture failed", 1, resolver.update(seed, published, null, null));
            String mediaDocumentId = "msf:" + android.content.ContentUris.parseId(seed);
            String rawDocumentId = "raw:" + new java.io.File(
                android.os.Environment.getExternalStoragePublicDirectory(directory), filename).getAbsolutePath();
            int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            for (String id : new String[] { mediaDocumentId, rawDocumentId }) {
                assertEquals("Expected no preexisting explicit document grant", PackageManager.PERMISSION_DENIED,
                    target.checkUriPermission(DocumentsContract.buildDocumentUri(authority, id),
                        Process.myPid(), Process.myUid(), read));
            }

            var hostRef = new AtomicReference<KanataP7SafDocumentsUiHost>();
            var pickerRef = new AtomicReference<String>();
            try (ActivityScenario<KanataP7SafDocumentsUiHost> scenario =
                    ActivityScenario.launch(new Intent(target, KanataP7SafDocumentsUiHost.class))) {
                scenario.onActivity(host -> {
                    var picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(referenceRestore ? "*/*" : mime).addFlags(read)
                        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(authority, "downloads"));
                    var resolved = host.getPackageManager().resolveActivity(picker, PackageManager.MATCH_DEFAULT_ONLY);
                    assertNotNull("System open picker must resolve", resolved);
                    assertNotNull(resolved.activityInfo);
                    String pkg = resolved.activityInfo.packageName;
                    assertTrue("Refusing unknown picker", KanataP7SafDocumentsUiHost.isDocumentsUiPackage(pkg));
                    assertTrue("Refusing non-system picker", (resolved.activityInfo.applicationInfo.flags
                        & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);
                    pickerRef.set(pkg);
                    hostRef.set(host);
                    host.launchPicker(picker.setPackage(pkg));
                });

                var ui = instrumentation.getUiAutomation();
                var accessibility = ui.getServiceInfo();
                int savedFlags = accessibility.flags;
                accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
                ui.setServiceInfo(accessibility);
                try {
                    activateExactDocumentOnce(ui, pickerRef.get(), "Downloads", filename);
                    android.util.Log.i("P7SafDownloadsControl", "one owned accessibility action accepted");
                    var result = hostRef.get().waitForResult(15_000);
                    assertNotNull("Exact accessibility click accepted, but no DocumentsUI callback", result);
                    assertEquals(Activity.RESULT_OK, result.resultCode);
                    assertNotNull(result.selection);
                    Uri selected = result.selection.getData();
                    assertTrue("Callback did not select the exact owned Downloads document",
                        DocumentsContract.buildDocumentUri(authority, mediaDocumentId).equals(selected)
                        || DocumentsContract.buildDocumentUri(authority, rawDocumentId).equals(selected));
                    assertTrue(DocumentsContract.isDocumentUri(target, selected));
                    assertEquals(read, result.selection.getFlags() & read);
                    assertEquals(PackageManager.PERMISSION_GRANTED,
                        target.checkUriPermission(selected, Process.myPid(), Process.myUid(), read));
                    byte[] actual = new byte[expected.length];
                    try (var stream = resolver.openInputStream(selected)) {
                        assertNotNull("OS-granted synthetic file is not readable", stream);
                        for (int i = 0; i < actual.length; i++) {
                            int next = stream.read();
                            assertTrue("Premature EOF in exact synthetic fixture", next >= 0);
                            actual[i] = (byte) next;
                        }
                        assertArrayEquals(expected, actual);
                        assertEquals("Expected exact EOF", -1, stream.read());
                    }
                    android.util.Log.i("P7SafDownloadsControl", "RESULT_OK, exact URI/read grant and bytes/EOF verified");
                    if (referenceRestore) {
                        var host = hostRef.get();
                        assertTrue("Restore callback owner is no longer alive", host.ownerCurrent());
                        assertEquals("Expected one matching OPEN callback", 1, host.pickerCallbackCount());
                        instrumentation.waitForIdleSync();
                        var currentRead = host.claimPickerRead();
                        // This fixture never creates a live installation. Bind review to the
                        // private diagnostic host and its one actual grant, not a product lease.
                        String diagnostic = java.util.UUID.randomUUID().toString();
                        String sourceDigest = KanataDurableTxControl.sha256Hex(expected);
                        var scope = new KanataP7RestoreStageReview.Scope("qa-install-" + diagnostic,
                                "native-qa-" + diagnostic, 0, host.pickerCallbackCount(), 0,
                                "qa-isolated-" + diagnostic, sourceDigest);
                        var review = new KanataP7RestoreStageReview();
                        var source = KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(actual);
                        assertNotNull("Exact granted synthetic source did not qualify for review", source);
                        var ticket = review.begin(scope, source, SystemClock.elapsedRealtime());
                        assertNotNull(ticket);
                        KanataP7BoundedDocumentInput.OwnerGuard grantOwner = () -> {
                            currentRead.assertCurrent();
                            if (!host.ownerCurrent() || host.pickerCallbackCount() != 1
                                    || target.checkUriPermission(selected, Process.myPid(), Process.myUid(), read)
                                        != PackageManager.PERMISSION_GRANTED) {
                                throw new IOException("P7_QA_OPEN_OWNER_OR_GRANT_LOST");
                            }
                        };
                        var evidence = new AtomicReference<KanataP7RestoreStageReview.Review>();
                        KanataP7AuthenticatedReferenceStagingTest.verifyGrantedReferenceRestore(
                                target, fixture, selected, grantOwner, true, artifact -> {
                                    grantOwner.assertCurrent();
                                    KanataP7RestoreStageReview.OwnedSyntheticSource recheckedSource;
                                    try (var stream = resolver.openInputStream(selected)) {
                                        assertNotNull("Exact owned document cannot be reopened", stream);
                                        byte[] rechecked = stream.readNBytes(expected.length + 1);
                                        assertArrayEquals(actual, rechecked);
                                        assertEquals("Expected exact EOF on recheck", -1, stream.read());
                                        recheckedSource = KanataP7RestoreStageReview.fingerprintOwnedSyntheticSource(rechecked);
                                    }
                                    assertNotNull(recheckedSource);
                                    grantOwner.assertCurrent();
                                    var receipt = review.seal(ticket, scope, recheckedSource, artifact,
                                            SystemClock.elapsedRealtime());
                                    assertNotNull("Verified isolated stage did not publish a review receipt", receipt);
                                    grantOwner.assertCurrent();
                                    assertTrue(review.takeForReview(receipt.reviewId(), scope, recheckedSource, artifact,
                                            SystemClock.elapsedRealtime()));
                                    assertFalse(review.takeForReview(receipt.reviewId(), scope, recheckedSource, artifact,
                                            SystemClock.elapsedRealtime()));
                                    evidence.set(receipt);
                                });
                        assertNotNull("No stage review from verified isolated restore", evidence.get());
                        assertTrue("Restore callback owner was lost", host.ownerCurrent());
                        var reviewEvidence = new android.os.Bundle();
                        reviewEvidence.putString("p7_stock_open_restore_stage", "VERIFIED_ISOLATED_STAGE_REVIEW_ONCE");
                        instrumentation.sendStatus(2, reviewEvidence);
                        android.util.Log.i("P7SafDownloadsControl", "OPEN reference: 50 tables validated, installed, and reopened");
                        scenario.moveToState(Lifecycle.State.STARTED);
                        review.revoke();
                        assertThrows(IOException.class, currentRead::assertCurrent);
                        scenario.moveToState(Lifecycle.State.RESUMED);
                        assertThrows(IOException.class, currentRead::assertCurrent);
                        assertThrows(IOException.class, host::claimPickerRead);
                    }
                } finally {
                    try {
                        var active = ui.getRootInActiveWindow();
                        if (active != null && pickerRef.get().equals(String.valueOf(active.getPackageName()))) {
                            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                        }
                    } finally {
                        accessibility.flags = savedFlags;
                        ui.setServiceInfo(accessibility);
                    }
                }
            }
        } finally {
            // Delete only the MediaStore entry created by this test, not the picker result.
            assertEquals("Owned synthetic fixture cleanup failed", 1, resolver.delete(seed, null, null));
        }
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
