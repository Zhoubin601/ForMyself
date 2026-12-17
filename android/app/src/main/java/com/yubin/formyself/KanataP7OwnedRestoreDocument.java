package com.yubin.formyself;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Looper;
import android.os.Process;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Native custody of one OS picker result for an already-authorized restore host.
 * Takes no WebView input, never persists a grant, and issues no package or write authority.
 * The host owns Activities/result registration and must supply the separately authenticated,
 * current account/SQLite owner and frozen read budget at claim time.
 */
final class KanataP7OwnedRestoreDocument {
    @FunctionalInterface
    interface Reader {
        boolean read(KanataP7BoundedDocumentInput input, KanataP7BoundedDocumentInput.OwnerGuard owner)
                throws Exception;
    }

    private final Context context;
    private final Predicate<Uri> allowedDocument;
    private final KanataP7PickerReadSession session = new KanataP7PickerReadSession();
    private KanataP7PickerReadSession.Ticket ticket;
    private boolean pickerBackgrounded;
    private boolean resultSeen;
    private Uri selected;

    KanataP7OwnedRestoreDocument(Context context, Predicate<Uri> allowedDocument) {
        this.context = Objects.requireNonNull(context);
        this.allowedDocument = Objects.requireNonNull(allowedDocument);
    }

    synchronized KanataP7PickerReadSession.Ticket begin() throws IOException {
        var issued = session.begin();
        ticket = issued;
        return issued;
    }

    synchronized void onForeground() { session.onForeground(); }

    synchronized void onBackground() {
        if (ticket != null) pickerBackgrounded = true;
        selected = null;
        session.onBackground();
    }

    /** Return status only; the result URI stays private even across fresh native reauthentication. */
    synchronized boolean acceptResult(KanataP7PickerReadSession.Ticket incoming, int resultCode, Intent result) {
        if (incoming == null || incoming != ticket) return false;
        if (resultSeen) {
            close();
            return false;
        }
        resultSeen = true;
        boolean valid = false;
        Uri document = null;
        try {
            document = result == null ? null : result.getData();
            var clips = result == null ? null : result.getClipData();
            valid = pickerBackgrounded && resultCode == Activity.RESULT_OK && canRead(document)
                    && (result.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
                    && (clips == null || (clips.getItemCount() == 1 && document.equals(clips.getItemAt(0).getUri())));
        } catch (RuntimeException refused) {
            // Do not retain unsafe selection or permission details.
        }
        if (!valid) {
            close();
            return false;
        }
        selected = document;
        session.acceptMatchingResult(incoming, true);
        return true;
    }

    /**
     * Single claim after foreground return and native reauthentication. The caller receives only
     * a bounded stream and live owner guard; it cannot reopen the same grant through this object.
     */
    boolean withOwnedRead(Predicate<Uri> sameNativeSelection, long maxBytes,
            KanataP7BoundedDocumentInput.OwnerGuard liveOwner, Reader reader) throws Exception {
        Objects.requireNonNull(sameNativeSelection);
        Objects.requireNonNull(liveOwner);
        Objects.requireNonNull(reader);
        if (Looper.myLooper() == Looper.getMainLooper() || maxBytes <= 0) return false;
        liveOwner.assertCurrent();
        final Uri document;
        final KanataP7BoundedDocumentInput.OwnerGuard lifecycle;
        synchronized (this) {
            document = selected;
            if (document == null) return false;
            if (!sameNativeSelection.test(document)) {
                close();
                return false;
            }
            lifecycle = session.claim(ticket);
            selected = null;
        }
        KanataP7BoundedDocumentInput.OwnerGuard guard = () -> {
            lifecycle.assertCurrent();
            if (!canRead(document)) throw refused();
            liveOwner.assertCurrent();
            lifecycle.assertCurrent();
        };
        try {
            guard.assertCurrent();
            InputStream stream = context.getContentResolver().openInputStream(document);
            if (stream == null) return false;
            boolean accepted;
            try (var bounded = new KanataP7BoundedDocumentInput(stream, maxBytes, guard)) {
                guard.assertCurrent();
                accepted = reader.read(bounded, guard);
            }
            guard.assertCurrent();
            return accepted;
        } finally {
            close();
        }
    }

    synchronized void close() {
        selected = null;
        ticket = null;
        session.close();
    }

    private boolean canRead(Uri document) {
        if (document == null || !"content".equals(document.getScheme()) || document.getAuthority() == null) return false;
        try {
            return allowedDocument.test(document) && DocumentsContract.isDocumentUri(context, document)
                    && context.checkUriPermission(document, Process.myPid(), Process.myUid(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException refused) {
            return false;
        }
    }

    private static IOException refused() { return new IOException("P7_RESTORE_DOCUMENT_UNAVAILABLE"); }
}
