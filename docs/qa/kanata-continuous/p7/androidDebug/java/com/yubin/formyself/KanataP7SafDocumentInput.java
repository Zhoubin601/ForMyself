package com.yubin.formyself;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Process;
import android.provider.DocumentsContract;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

/**
 * Native-only one-shot SAF input for a future P7 restore reader. The owner launches
 * this intent through its own activity-result dispatcher; call inspectKpb1HeaderResult only for
 * that outstanding picker and never for intents supplied through a Capacitor method.
 * No URI is returned to JS or persisted. This selection is for a 64-byte probe, not restore.
 */
final class KanataP7SafDocumentInput {
    private static final String PACKAGE = "com.yubin.formyself.p7qa";
    private final Context context;
    private final KanataP7BoundedDocumentInput.OwnerGuard guard;
    private boolean launched;
    private boolean finished;

    KanataP7SafDocumentInput(Context context,
                             KanataP7BoundedDocumentInput.OwnerGuard guard) {
        this.context = Objects.requireNonNull(context);
        this.guard = Objects.requireNonNull(guard);
        if (!PACKAGE.equals(context.getPackageName())) throw new IllegalArgumentException("P7_SAF_WRONG_PACKAGE");
    }

    synchronized Intent createPickerIntent() throws IOException {
        if (launched || finished) throw new IOException("P7_SAF_NO_NEW_SELECTION");
        guard.assertCurrent();
        launched = true;
        return new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            // Real providers may label any .kpb1 as application/octet-stream or an unknown MIME.
            // MIME and extension are not proof; the downstream header/codec must validate bytes.
            .setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    /** The owned callback runs this on a worker; no provider URI or stream survives it. */
    KanataKpb1PublicHeaderAdmission.Rejection inspectKpb1HeaderResult(int resultCode, Intent result)
            throws IOException {
        InputStream selected = openResult(resultCode, result);
        return selected == null ? KanataKpb1PublicHeaderAdmission.Rejection.CANCELLED
            : KanataKpb1PublicHeaderAdmission.inspectAndClose(selected);
    }

    /** Return null for cancellation, or transfer ownership exclusively to the header probe. */
    private synchronized InputStream openResult(int resultCode, Intent result) throws IOException {
        if (!launched || finished) throw new IOException("P7_SAF_NO_PENDING_SELECTION");
        finished = true;
        if (resultCode == Activity.RESULT_CANCELED) return null;
        guard.assertCurrent();
        if (resultCode != Activity.RESULT_OK || result == null) throw new IOException("P7_SAF_RESULT_INVALID");
        Uri uri = result.getData();
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
            || uri.getAuthority() == null || uri.getAuthority().isEmpty() || uri.getUserInfo() != null
            || (result.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
            || (result.getClipData() != null && (result.getClipData().getItemCount() != 1
                || !uri.equals(result.getClipData().getItemAt(0).getUri())))) {
            throw new IOException("P7_SAF_RESULT_INVALID");
        }

        InputStream opened = null;
        try {
            if (!DocumentsContract.isDocumentUri(context, uri) || DocumentsContract.isTreeUri(uri)
                || context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    != PackageManager.PERMISSION_GRANTED) {
                throw new IOException("P7_SAF_DOCUMENT_PERMISSION_REQUIRED");
            }
            opened = context.getContentResolver().openInputStream(uri);
            if (opened == null) throw new IOException("P7_SAF_DOCUMENT_UNAVAILABLE");
            guard.assertCurrent();
            return new KanataP7BoundedDocumentInput(opened, KanataKpb1PublicHeaderAdmission.HEADER_BYTES, guard);
        } catch (IOException | RuntimeException ignored) {
            if (opened != null) {
                try { opened.close(); } catch (IOException | RuntimeException closeIgnored) { /* Not returned. */ }
            }
            // Provider exceptions may include the selected document URI or private paths.
            throw new IOException("P7_SAF_DOCUMENT_UNAVAILABLE");
        }
    }
}
