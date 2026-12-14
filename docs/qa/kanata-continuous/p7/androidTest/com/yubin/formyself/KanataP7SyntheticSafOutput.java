package com.yubin.formyself;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.yubin.formyself.KanataP7SyntheticSafHandoff.Outcome;

/** One-shot native callback seam for this exact isolated test APK; never use with IPC intents. */
final class KanataP7SyntheticSafOutput {
    private static final int GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private final Context activityContext;
    private final Context testContext;
    private final BooleanSupplier current;
    private final String name = "p7-saf-" + UUID.randomUUID().toString() + ".bin";
    private final Uri expected = DocumentsContract.buildDocumentUri(KanataP7SyntheticSafProvider.AUTHORITY, name);
    private boolean picked, spent;

    KanataP7SyntheticSafOutput(Context activityContext, Context testContext, BooleanSupplier current) {
        if (!("com.yubin.formyself.p7qa".equals(activityContext.getPackageName())
            && "com.yubin.formyself.p7qa.test".equals(testContext.getPackageName()))) {
            throw new IllegalArgumentException("P7_SAF_QA_IDENTITY_REQUIRED");
        }
        this.activityContext = activityContext;
        this.testContext = testContext;
        this.current = Objects.requireNonNull(current);
    }

    synchronized Intent createPickerIntent() {
        if (picked || spent || !current.getAsBoolean()) throw new IllegalStateException("P7_SAF_OUTPUT_NO_PICKER");
        picked = true;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, name).addFlags(GRANTS);
        if (Build.VERSION.SDK_INT >= 26) {
            intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                KanataP7SyntheticSafProvider.AUTHORITY, KanataP7SyntheticSafProvider.ROOT));
        }
        return intent;
    }

    /** Run off main thread, with the actual callback from the outstanding owned picker. */
    Outcome completeOnWorker(int resultCode, Intent result) {
        synchronized (this) {
            if (!picked || spent) return Outcome.REJECTED_SELECTION;
            spent = true;
        }
        if (resultCode == Activity.RESULT_CANCELED || !current.getAsBoolean()) return Outcome.CANCELLED;
        if (resultCode != Activity.RESULT_OK || result == null) return Outcome.REJECTED_SELECTION;
        Uri uri = result.getData();
        if (!expected.equals(uri) || (result.getFlags() & GRANTS) != GRANTS
            || (result.getClipData() != null && (result.getClipData().getItemCount() != 1
                || !uri.equals(result.getClipData().getItemAt(0).getUri())))) return Outcome.REJECTED_SELECTION;
        try {
            if (!DocumentsContract.isDocumentUri(activityContext, uri)
                || activityContext.checkUriPermission(uri, Process.myPid(), Process.myUid(), GRANTS)
                    != PackageManager.PERMISSION_GRANTED) return Outcome.REJECTED_SELECTION;
        } catch (RuntimeException ignored) {
            return Outcome.REJECTED_SELECTION;
        }
        ContentResolver resolver = activityContext.getContentResolver();
        Path spool = null;
        try {
            if (!current.getAsBoolean()) return Outcome.CANCELLED;
            spool = Files.createTempFile(activityContext.getCacheDir().toPath(), "p7-sealed-", ".bin");
            try (var testAsset = testContext.getAssets().open("kanata-p7-interop-ciphertext.kpb1")) {
                // Copy only the known ciphertext asset with a strict one-extra-byte check.
                byte[] bytes = new byte[4292];
                for (int at = 0; at < bytes.length;) {
                    int count = testAsset.read(bytes, at, bytes.length - at);
                    if (count <= 0 || count > bytes.length - at) return Outcome.SOURCE_UNAVAILABLE;
                    at += count;
                }
                if (testAsset.read() != -1) return Outcome.SOURCE_MISMATCH;
                Files.write(spool, bytes);
            }
            return KanataP7SyntheticSafHandoff.copyInteropCiphertext(Files.newInputStream(spool), new KanataP7SyntheticSafHandoff.Transport() {
                @Override public OutputStream openOutput() throws IOException { return resolver.openOutputStream(uri, "w"); }
                @Override public InputStream openReadback() throws IOException { return resolver.openInputStream(uri); }
            }, current);
        } catch (IOException | RuntimeException ignored) {
            return Outcome.SOURCE_UNAVAILABLE;
        } finally {
            // Delete only our private synthetic spool; SAF ownership isn't delete authority.
            if (spool != null) {
                try { Files.deleteIfExists(spool); } catch (IOException | RuntimeException ignored) { }
            }
        }
    }
}
