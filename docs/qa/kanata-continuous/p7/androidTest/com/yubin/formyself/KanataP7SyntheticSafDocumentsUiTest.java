package com.yubin.formyself;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;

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

/** Explicit API 34 diagnostic; never run against a normal package or select a fallback provider. */
@RunWith(AndroidJUnit4.class)
public class KanataP7SyntheticSafDocumentsUiTest {
    private static final String ROOT_TITLE = "Kanata P7 QA Output";
    private static final int GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    @Test public void writesOnceThroughRealDocumentsUiAndVerifiesSameUri() throws Exception {
        assertEquals(34, Build.VERSION.SDK_INT);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        Context test = instrumentation.getContext();
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", target.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", test.getPackageName());
        assertEquals(target.getApplicationInfo().uid, Process.myUid());
        assertNotEquals("Provider must use a different Linux UID", Process.myUid(), test.getApplicationInfo().uid);

        AtomicReference<KanataP7SafDocumentsUiHost> hostRef = new AtomicReference<>();
        AtomicReference<KanataP7SyntheticSafOutput> outputRef = new AtomicReference<>();
        AtomicReference<String> titleRef = new AtomicReference<>();
        AtomicReference<String> pickerRef = new AtomicReference<>();
        Intent launch = new Intent(target, KanataP7SafDocumentsUiHost.class);
        try (ActivityScenario<KanataP7SafDocumentsUiHost> scenario = ActivityScenario.launch(launch)) {
            scenario.onActivity(host -> {
                hostRef.set(host);
                var output = new KanataP7SyntheticSafOutput(host, test, host::ownerCurrent);
                var picker = output.createPickerIntent();
                ResolveInfo resolved = host.getPackageManager().resolveActivity(picker, PackageManager.MATCH_DEFAULT_ONLY);
                assertNotNull("System DocumentsUI must resolve", resolved);
                assertNotNull("System DocumentsUI activity missing", resolved.activityInfo);
                String pkg = resolved.activityInfo.packageName;
                assertTrue("Refusing unknown picker", KanataP7SafDocumentsUiHost.isDocumentsUiPackage(pkg));
                assertTrue("Refusing non-system picker", (resolved.activityInfo.applicationInfo.flags
                    & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);
                var title = picker.getStringExtra(Intent.EXTRA_TITLE);
                assertNotNull("Missing owned synthetic filename", title);
                assertTrue(title.matches("p7-saf-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.bin"));
                outputRef.set(output);
                titleRef.set(title);
                pickerRef.set(pkg);
                picker.setPackage(pkg);
                host.launchPicker(picker);
            });

            UiAutomation ui = instrumentation.getUiAutomation();
            var accessibility = ui.getServiceInfo();
            int accessibilityFlags = accessibility.flags;
            accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(accessibility);
            try {
                saveExactOnce(ui, pickerRef.get(), titleRef.get());
                var result = hostRef.get().waitForResult(15_000);
                assertNotNull("No owned DocumentsUI callback", result);
                assertEquals(Activity.RESULT_OK, result.resultCode);
                assertNotNull("No returned DocumentsUI document", result.selection);
                Uri expected = DocumentsContract.buildDocumentUri(KanataP7SyntheticSafProvider.AUTHORITY, titleRef.get());
                Uri selected = result.selection.getData();
                assertTrue("Returned URI is not the exact owned document", expected.equals(selected));
                assertEquals(GRANTS, result.selection.getFlags() & GRANTS);
                assertTrue("URI is not a native document", DocumentsContract.isDocumentUri(target, selected));
                assertEquals(PackageManager.PERMISSION_GRANTED,
                    target.checkUriPermission(selected, Process.myPid(), Process.myUid(), GRANTS));
                assertEquals(KanataP7SyntheticSafHandoff.Outcome.VERIFIED,
                    outputRef.get().completeOnWorker(result.resultCode, result.selection));
                verifyRestoreInputWithOwnedCreateGrant(target, hostRef.get(), result);
                assertEquals(KanataP7SyntheticSafHandoff.Outcome.REJECTED_SELECTION,
                    outputRef.get().completeOnWorker(result.resultCode, result.selection));
            } finally {
                // Only dismiss the exact known picker. Do not interact with chooser/fallback apps.
                AccessibilityNodeInfo active = ui.getRootInActiveWindow();
                try {
                    if (active != null && pickerRef.get().equals(String.valueOf(active.getPackageName()))) {
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    }
                } finally {
                    accessibility.flags = accessibilityFlags;
                    ui.setServiceInfo(accessibility);
                }
            }
        }
    }

    /**
     * Exercise the native restore reader against an actual cross-UID read grant
     * from CREATE. This does not launch OPEN or claim that picker evidence.
     */
    private static void verifyRestoreInputWithOwnedCreateGrant(Context target,
            KanataP7SafDocumentsUiHost host, KanataP7SafDocumentsUiHost.Result result) throws IOException {
        var alive = new java.util.concurrent.atomic.AtomicBoolean(true);
        KanataP7BoundedDocumentInput.OwnerGuard guard = () -> {
            if (!alive.get() || !host.ownerCurrent()) throw new IOException("P7_QA_OWNER_NOT_CURRENT");
        };
        var input = new KanataP7SafDocumentInput(target, guard);
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, input.createPickerIntent().getAction());
        Intent readOnlyResult = new Intent(result.selection).setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        // The app already holds the OS-issued grant. Declaring the read bit alone,
        // without an actual permission, won't satisfy openResult.
        assertEquals(KanataKpb1PublicHeaderAdmission.Rejection.SYNTHETIC_PROFILE,
            input.inspectKpb1HeaderResult(result.resultCode, readOnlyResult));
        assertThrows(IOException.class, () -> input.inspectKpb1HeaderResult(result.resultCode, readOnlyResult));

        var noDeclaredRead = new KanataP7SafDocumentInput(target, guard);
        noDeclaredRead.createPickerIntent();
        var selectionWithoutFlag = new Intent(readOnlyResult).setFlags(0);
        assertThrows(IOException.class, () -> noDeclaredRead.inspectKpb1HeaderResult(result.resultCode, selectionWithoutFlag));

        var closedOwner = new KanataP7SafDocumentInput(target, guard);
        closedOwner.createPickerIntent();
        alive.set(false);
        assertThrows(IOException.class, () -> closedOwner.inspectKpb1HeaderResult(result.resultCode, readOnlyResult));
    }

    @Test public void opensExactReadOnlyPublicHeaderAndRefusesActivation() throws Exception {
        assertEquals(34, Build.VERSION.SDK_INT);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        Context test = instrumentation.getContext();
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", target.getPackageName());
        assertEquals("com.yubin.formyself.p7qa.test", test.getPackageName());
        assertEquals(target.getApplicationInfo().uid, Process.myUid());
        assertNotEquals("Provider must use a different Linux UID", Process.myUid(), test.getApplicationInfo().uid);

        AtomicReference<KanataP7SafDocumentsUiHost> hostRef = new AtomicReference<>();
        AtomicReference<KanataP7SafDocumentInput> inputRef = new AtomicReference<>();
        AtomicReference<String> pickerRef = new AtomicReference<>();
        try (ActivityScenario<KanataP7SafDocumentsUiHost> scenario = ActivityScenario.launch(new Intent(target, KanataP7SafDocumentsUiHost.class))) {
            scenario.onActivity(host -> {
                var input = new KanataP7SafDocumentInput(host, () -> {
                    if (!host.ownerCurrent()) throw new IOException("P7_SAF_TEST_OWNER_CLOSED");
                });
                try {
                    var picker = input.createPickerIntent();
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
                    ResolveInfo resolved = host.getPackageManager().resolveActivity(picker, PackageManager.MATCH_DEFAULT_ONLY);
                    assertNotNull("System open picker must resolve", resolved);
                    assertNotNull("System open picker activity missing", resolved.activityInfo);
                    String pkg = resolved.activityInfo.packageName;
                    assertTrue("Refusing unknown open picker", KanataP7SafDocumentsUiHost.isDocumentsUiPackage(pkg));
                    assertTrue("Refusing non-system open picker", (resolved.activityInfo.applicationInfo.flags
                        & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0);
                    picker.setPackage(pkg);
                    picker.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                        KanataP7SyntheticSafProvider.AUTHORITY, KanataP7SyntheticSafProvider.ROOT));
                    inputRef.set(input);
                    pickerRef.set(pkg);
                    hostRef.set(host);
                    host.launchPicker(picker);
                } catch (IOException ex) {
                    throw new AssertionError("P7 open request unexpectedly refused");
                }
            });
            UiAutomation ui = instrumentation.getUiAutomation();
            var accessibility = ui.getServiceInfo();
            int accessibilityFlags = accessibility.flags;
            accessibility.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(accessibility);
            try {
                selectExactHeaderOnce(ui, pickerRef.get());
                var result = hostRef.get().waitForResult(15_000);
                if (result == null) fail(openTimeoutState(ui, pickerRef.get(), hostRef.get()));
                assertNotNull("No owned open callback", result);
                assertEquals(Activity.RESULT_OK, result.resultCode);
                assertNotNull("No returned read-only document", result.selection);
                var uri = DocumentsContract.buildDocumentUri(KanataP7SyntheticSafProvider.AUTHORITY,
                    KanataP7SyntheticSafProvider.PUBLIC_HEADER_FIXTURE);
                assertTrue("Returned URI is not the exact public fixture", uri.equals(result.selection.getData()));
                int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
                // DocumentsUI may attach additional flags even for a provider's immutable file.
                // The input adapter must only use read access and never persist the returned grant.
                assertEquals(read, result.selection.getFlags() & read);
                assertEquals(PackageManager.PERMISSION_GRANTED, target.checkUriPermission(uri, Process.myPid(), Process.myUid(), read));
                assertEquals(KanataKpb1PublicHeaderAdmission.Rejection.PRODUCTION_PARAMETERS_UNAPPROVED,
                    inputRef.get().inspectKpb1HeaderResult(result.resultCode, result.selection));
                assertThrows(IOException.class,
                    () -> inputRef.get().inspectKpb1HeaderResult(result.resultCode, result.selection));
            } finally {
                try {
                    var active = ui.getRootInActiveWindow();
                    if (active != null && pickerRef.get().equals(String.valueOf(active.getPackageName()))) {
                        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                    }
                } finally {
                    accessibility.flags = accessibilityFlags;
                    ui.setServiceInfo(accessibility);
                }
            }
        }
    }

    @Test public void opensExactBuiltInDownloadsFixtureOnce() throws Exception {
        assertEquals(34, Build.VERSION.SDK_INT);
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var target = instrumentation.getTargetContext();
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
        String filename = "p7-qa-open-" + java.util.UUID.randomUUID() + ".txt";
        String directory = android.os.Environment.DIRECTORY_DOWNLOADS;
        var values = new android.content.ContentValues();
        values.put(android.provider.MediaStore.Downloads.DISPLAY_NAME, filename);
        values.put(android.provider.MediaStore.Downloads.MIME_TYPE, "text/plain");
        values.put(android.provider.MediaStore.Downloads.RELATIVE_PATH, directory + "/");
        values.put(android.provider.MediaStore.Downloads.IS_PENDING, 1);
        Uri seed = resolver.insert(android.provider.MediaStore.Downloads.getContentUri(
            android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        assertNotNull("Could not seed exact synthetic Downloads file", seed);
        try {
            byte[] expected = ("P7QA-OPEN-POSITIVE-CONTROL " + filename)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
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
                        .setType("text/plain").addFlags(read)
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
                    openExactDownloadOnce(ui, pickerRef.get(), filename);
                    android.util.Log.i("P7SafDownloadsControl", "one owned row action accepted");
                    var result = hostRef.get().waitForResult(15_000);
                    assertNotNull("Owned row action accepted, but no DocumentsUI callback", result);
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
                    try (var stream = resolver.openInputStream(selected)) {
                        assertNotNull("OS-granted synthetic file is not readable", stream);
                        byte[] actual = new byte[expected.length];
                        for (int i = 0; i < actual.length; i++) {
                            int next = stream.read();
                            assertTrue("Premature EOF in exact synthetic fixture", next >= 0);
                            actual[i] = (byte) next;
                        }
                        assertArrayEquals(expected, actual);
                        assertEquals("Expected exact EOF", -1, stream.read());
                    }
                    android.util.Log.i("P7SafDownloadsControl", "RESULT_OK, exact URI/read grant and bytes/EOF verified");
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

    private static void openExactDownloadOnce(UiAutomation ui, String pkg, String filename)
            throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        boolean exactRoot = false, exactFile = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && pkg.equals(String.valueOf(root.getPackageName()))) {
                var directory = find(root, n -> ownedNode(n, pkg)
                    && (resource(n, pkg, "breadcrumb_text") || resource(n, pkg, "header_title"))
                    && "Downloads".equals(text(n)));
                var title = find(root, n -> ownedNode(n, pkg)
                    && (resource(n, "android", "title") || resource(n, pkg, "title")) && filename.equals(text(n)));
                var drawer = find(root, n -> ownedNode(n, pkg) && resource(n, pkg, "roots_list"));
                exactRoot |= directory != null;
                exactFile |= title != null;
                if (drawer == null && directory != null && title != null) {
                    var row = title;
                    for (int i = 0; i < 5 && row != null && ownedNode(row, pkg)
                            && row.getWindowId() == root.getWindowId(); i++, row = row.getParent()) {
                        if (resource(row, pkg, "dir_list") || resource(row, pkg, "list")
                                || String.valueOf(row.getClassName()).endsWith("RecyclerView")) break;
                        if (row.isEnabled() && row.isClickable()
                                && row.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)) {
                            assertTrue("Exact Downloads row rejected its one click",
                                row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                            return; // Never click again or switch to another activation strategy.
                        }
                    }
                }
            }
            Thread.sleep(200);
        }
        fail("No Downloads activation issued; exactRoot=" + exactRoot + ", exactFixture=" + exactFile);
    }

    private static String openTimeoutState(UiAutomation ui, String pkg, KanataP7SafDocumentsUiHost host) {
        // Only enumerate bounded facts about the exact fixture before Back cleanup.
        // No text other than constant labels or identifiers leaves instrumentation.
        var root = ui.getRootInActiveWindow();
        boolean pickerActive = root != null && pkg.equals(String.valueOf(root.getPackageName()));
        boolean fixtureVisible = false, selected = false, focused = false, openAction = false;
        if (pickerActive) {
            var fixture = find(root, node -> ownedNode(node, pkg)
                && KanataP7SyntheticSafProvider.PUBLIC_HEADER_FIXTURE.equals(text(node)));
            fixtureVisible = fixture != null;
            for (int i = 0; i < 5 && fixture != null && ownedNode(fixture, pkg); i++, fixture = fixture.getParent()) {
                selected |= fixture.isSelected() || fixture.isChecked();
                focused |= fixture.isFocused();
            }
            openAction = find(root, node -> ownedNode(node, pkg) && node.isEnabled()
                && "open".equalsIgnoreCase(text(node))) != null;
        }
        return "No owned open callback; pickerActive=" + pickerActive + ", fixtureVisible=" + fixtureVisible
            + ", rowSelected=" + selected + ", rowFocused=" + focused + ", openAction=" + openAction
            + ", hostAlive=" + host.ownerCurrent() + ", callbacks=" + host.pickerCallbackCount();
    }

    private static void selectExactHeaderOnce(UiAutomation ui, String pkg) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        boolean exactRoot = false, exactFile = false, focusable = false, requestedFocus = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && pkg.equals(String.valueOf(root.getPackageName()))) {
                var directory = find(root, node -> ownedNode(node, pkg)
                    && (resource(node, pkg, "breadcrumb_text") || resource(node, pkg, "header_title"))
                    && ROOT_TITLE.contentEquals(text(node)));
                var title = find(root, node -> ownedNode(node, pkg)
                    && KanataP7SyntheticSafProvider.PUBLIC_HEADER_FIXTURE.equals(text(node)));
                var drawer = find(root, node -> ownedNode(node, pkg) && resource(node, pkg, "roots_list"));
                exactRoot |= directory != null;
                exactFile |= title != null;
                if (drawer == null && directory != null && title != null && title.isEnabled()) {
                    var row = fixtureFocusTarget(title, pkg, root.getWindowId());
                    focusable |= row != null;
                    if (row != null && row.isFocused()) {
                        // Keyboard activation targets the verified input-focused document row.
                        // Do not activate after merely requesting focus, or repeat after sending Enter.
                        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
                        return;
                    }
                    if (row != null && !requestedFocus) {
                        requestedFocus = true;
                        row.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    }
                }
            }
            Thread.sleep(200);
        }
        fail("P7 SAF no Open issued; exactRoot=" + exactRoot + ", exactFixture=" + exactFile
            + ", focusable=" + focusable + ", requestedFocus=" + requestedFocus);
    }

    private static AccessibilityNodeInfo fixtureFocusTarget(AccessibilityNodeInfo title, String pkg, int windowId) {
        // Only walk the exact row inside the picker list. Never target the list
        // container or toolbar: Enter there could activate a different document.
        var node = title;
        for (int i = 0; i < 5 && node != null && ownedNode(node, pkg) && node.getWindowId() == windowId; i++) {
            if (resource(node, pkg, "dir_list") || resource(node, pkg, "list")
                    || String.valueOf(node.getClassName()).endsWith("RecyclerView")) return null;
            if (node.isEnabled() && node.isFocusable()) return node;
            node = node.getParent();
        }
        return null;
    }

    private static void saveExactOnce(UiAutomation ui, String pkg, String title) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 20_000;
        boolean systemPicker = false, ownedDirectory = false, ownedName = false, saveButton = false, drawerVisible = false;
        while (SystemClock.elapsedRealtime() < deadline) {
            var root = ui.getRootInActiveWindow();
            if (root != null && pkg.equals(String.valueOf(root.getPackageName()))) {
                var directory = find(root, node -> ownedNode(node, pkg)
                    && (resource(node, pkg, "breadcrumb_text") || resource(node, pkg, "header_title"))
                    && ROOT_TITLE.contentEquals(text(node)));
                var fileName = find(root, node -> ownedNode(node, pkg) && node.isEditable() && title.contentEquals(text(node)));
                var save = find(root, node -> ownedNode(node, pkg) && node.isEnabled() && node.isClickable()
                    && (resource(node, pkg, "button1") || resource(node, "android", "button1"))
                    && "save".equalsIgnoreCase(text(node)));
                var drawer = find(root, node -> ownedNode(node, pkg) && resource(node, pkg, "roots_list"));
                systemPicker = true;
                ownedDirectory |= directory != null;
                ownedName |= fileName != null;
                saveButton |= save != null;
                drawerVisible |= drawer != null;
                if (drawer == null && directory != null && fileName != null && save != null) {
                    // One attempt only; an uncertain accessibility result must never reissue create/write.
                    assertTrue("DocumentsUI did not accept the one Save action",
                        save.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                    return;
                }
            }
            Thread.sleep(200);
        }
        fail("P7 SAF no Save issued; observed picker=" + systemPicker + ", exactRoot=" + ownedDirectory
            + ", exactFilename=" + ownedName + ", saveButton=" + saveButton + ", drawer=" + drawerVisible);
    }

    private static boolean ownedNode(AccessibilityNodeInfo node, String pkg) {
        return node.isVisibleToUser() && node.getPackageName() != null && pkg.contentEquals(node.getPackageName());
    }

    private static boolean resource(AccessibilityNodeInfo node, String pkg, String id) {
        return (pkg + ":id/" + id).equals(node.getViewIdResourceName());
    }

    private static String text(AccessibilityNodeInfo node) {
        return node.getText() == null ? "" : node.getText().toString();
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, Predicate<AccessibilityNodeInfo> accepted) {
        var queue = new ArrayDeque<AccessibilityNodeInfo>();
        queue.add(root);
        while (!queue.isEmpty()) {
            var node = queue.removeFirst();
            if (accepted.test(node)) return node;
            for (int i = 0; i < node.getChildCount(); i++) {
                var child = node.getChild(i);
                if (child != null) queue.addLast(child);
            }
        }
        return null;
    }
}
