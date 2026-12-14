package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** DocumentsUI oracle in the isolated instrumentation APK. Never opens arbitrary paths. */
public final class KanataP7SyntheticSafProvider extends DocumentsProvider {
    static final String AUTHORITY = "com.yubin.formyself.p7qa.test.p7output";
    static final String ROOT = "p7-synthetic-output";
    static final String PUBLIC_HEADER_FIXTURE = "p7-qa-public-header.kpb1";
    private static final int HEADER_FIXTURE_SIZE = 65;
    private static final String MIME = "application/octet-stream";
    private static final String[] ROOT_COLUMNS = {
        Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES,
    };
    private static final String[] DOC_COLUMNS = {
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS, Document.COLUMN_SIZE,
    };

    // A provider restart invalidates unclaimed creation receipts. Disk contents never recreate them.
    private final Set<String> fresh = new HashSet<>();
    private final Set<String> claimed = new HashSet<>();
    private File directory;

    @Override public boolean onCreate() {
        Context context = getContext();
        if (context == null || !"com.yubin.formyself.p7qa.test".equals(context.getPackageName())) return false;
        File proposed = new File(context.getNoBackupFilesDir(), "p7-saf-output-fixtures");
        try {
            directory = proposed.getCanonicalFile();
            return directory.isDirectory() || directory.mkdirs();
        } catch (IOException ignored) {
            return false;
        }
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor roots = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        if (directory != null) {
            MatrixCursor.RowBuilder row = roots.newRow();
            row.add(Root.COLUMN_ROOT_ID, ROOT);
            row.add(Root.COLUMN_DOCUMENT_ID, ROOT);
            row.add(Root.COLUMN_TITLE, "Kanata P7 QA Output");
            row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY);
            row.add(Root.COLUMN_MIME_TYPES, MIME);
        }
        return roots;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order)
            throws FileNotFoundException {
        if (!ROOT.equals(parent)) throw missing();
        // The single immutable header fixture is visible; prior output files are never listed.
        var result = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        appendReadOnlyHeader(result);
        return result;
    }

    @Override public Cursor queryDocument(String documentId, String[] projection) throws FileNotFoundException {
        if (PUBLIC_HEADER_FIXTURE.equals(documentId)) {
            var result = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
            appendReadOnlyHeader(result);
            return result;
        }
        boolean root = ROOT.equals(documentId);
        File file = root ? null : fixtureFile(documentId);
        if (!root && !file.isFile()) throw missing();
        MatrixCursor result = new MatrixCursor(projection == null ? DOC_COLUMNS : projection);
        MatrixCursor.RowBuilder row = result.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, documentId);
        row.add(Document.COLUMN_DISPLAY_NAME, root ? "Kanata P7 QA Output" : documentId);
        row.add(Document.COLUMN_MIME_TYPE, root ? Document.MIME_TYPE_DIR : MIME);
        row.add(Document.COLUMN_FLAGS, root ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE);
        row.add(Document.COLUMN_SIZE, root ? null : file.length());
        return result;
    }

    @Override public synchronized String createDocument(String parent, String mime, String name)
            throws FileNotFoundException {
        if (!ROOT.equals(parent) || !MIME.equals(mime) || fresh.size() + claimed.size() >= 16) throw missing();
        File fixture = fixtureFile(name);
        try {
            if (!fixture.createNewFile()) throw missing();
            fresh.add(name);
            return name;
        } catch (IOException ignored) {
            throw missing();
        }
    }

    @Override public synchronized ParcelFileDescriptor openDocument(String name, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        if (signal != null) signal.throwIfCanceled();
        if (PUBLIC_HEADER_FIXTURE.equals(name)) {
            if (!"r".equals(mode)) throw missing();
            return openPublicHeader();
        }
        File file = fixtureFile(name);
        if (!file.isFile()) throw missing();
        if ("w".equals(mode)) {
            if (!fresh.remove(name) || file.length() != 0 || !claimed.add(name)) throw missing();
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY);
        }
        if ("r".equals(mode) && claimed.contains(name)) {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        throw missing();
    }

    private static void appendReadOnlyHeader(MatrixCursor result) {
        var row = result.newRow();
        row.add(Document.COLUMN_DOCUMENT_ID, PUBLIC_HEADER_FIXTURE);
        row.add(Document.COLUMN_DISPLAY_NAME, PUBLIC_HEADER_FIXTURE);
        row.add(Document.COLUMN_MIME_TYPE, MIME);
        row.add(Document.COLUMN_FLAGS, 0);
        row.add(Document.COLUMN_SIZE, HEADER_FIXTURE_SIZE);
    }

    private static ParcelFileDescriptor openPublicHeader() throws FileNotFoundException {
        // Public sentinel only: production profile number but NO envelope, keys, or payload.
        // The extra byte beyond the header is deliberately not part of the public probe.
        var bytes = ByteBuffer.allocate(HEADER_FIXTURE_SIZE).order(ByteOrder.BIG_ENDIAN);
        bytes.putLong(0, 0x4b414e4154413100L);
        bytes.putShort(8, (short) 1);
        bytes.putShort(10, (short) 1);
        bytes.putShort(12, (short) 1);
        bytes.put(52, (byte) 1);
        bytes.put(53, (byte) 1);
        bytes.put(64, (byte) 0x5a);
        try {
            var pipe = ParcelFileDescriptor.createPipe();
            try (var out = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                out.write(bytes.array());
            } catch (IOException failure) {
                try { pipe[0].close(); } catch (IOException ignored) { }
                throw failure;
            }
            return pipe[0];
        } catch (IOException ignored) {
            throw missing();
        }
    }

    private File fixtureFile(String name) throws FileNotFoundException {
        if (directory == null || name == null
            || !name.matches("p7-saf-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\.bin")) {
            throw missing();
        }
        File file = new File(directory, name);
        try {
            if (!file.getAbsoluteFile().equals(new File(directory.getCanonicalFile(), name))
                || !file.getCanonicalFile().equals(file.getAbsoluteFile())) throw missing();
        } catch (IOException ignored) {
            throw missing();
        }
        return file;
    }

    private static FileNotFoundException missing() { return new FileNotFoundException("P7_SAF_QA_DOCUMENT_UNAVAILABLE"); }
}
