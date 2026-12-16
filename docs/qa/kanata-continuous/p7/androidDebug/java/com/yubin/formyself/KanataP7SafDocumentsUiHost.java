package com.yubin.formyself;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.FrameLayout;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Non-exported isolated fixture activity. The test must supply every picker request explicitly. */
@SuppressWarnings("deprecation")
public final class KanataP7SafDocumentsUiHost extends Activity {
    private static final int REQUEST = 7391;
    private final CountDownLatch callback = new CountDownLatch(1);
    private final AtomicBoolean live = new AtomicBoolean(true);
    private final AtomicInteger pickerCallbacks = new AtomicInteger();
    private final KanataP7PickerReadSession pickerRead = new KanataP7PickerReadSession();
    private volatile KanataP7PickerReadSession.Ticket readTicket;
    private boolean launched;
    private volatile Result result;

    static final class Result {
        final int resultCode;
        final Intent selection;

        Result(int resultCode, Intent selection) {
            this.resultCode = resultCode;
            this.selection = selection;
        }
    }

    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (!BuildConfig.DEBUG || !BuildConfig.KANATA_P7_SYNTHETIC
            || BuildConfig.KANATA_M2_SYNTHETIC || !"com.yubin.formyself.p7qa".equals(getPackageName())
            || savedState != null) {
            live.set(false);
            finish();
            return;
        }
        setContentView(new FrameLayout(this));
    }

    void launchPicker(Intent picker) {
        if (!live.get() || launched || !(Intent.ACTION_CREATE_DOCUMENT.equals(picker.getAction())
                || Intent.ACTION_OPEN_DOCUMENT.equals(picker.getAction()))
            || !isDocumentsUiPackage(picker.getPackage())) throw new IllegalStateException("P7_SAF_QA_PICKER_REJECTED");
        if (Intent.ACTION_OPEN_DOCUMENT.equals(picker.getAction())) {
            try {
                readTicket = pickerRead.begin();
            } catch (IOException inactive) {
                throw new IllegalStateException("P7_SAF_QA_OWNER_NOT_FOREGROUND", inactive);
            }
        }
        launched = true;
        try {
            startActivityForResult(picker, REQUEST);
        } catch (RuntimeException refused) {
            pickerRead.close();
            throw refused;
        }
    }

    static boolean isDocumentsUiPackage(String pkg) {
        return "com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg);
    }

    boolean ownerCurrent() { return live.get(); }

    KanataP7BoundedDocumentInput.OwnerGuard claimPickerRead() throws IOException {
        return pickerRead.claim(readTicket);
    }

    @Override protected void onResume() {
        super.onResume();
        pickerRead.onForeground();
    }

    @Override protected void onPause() {
        pickerRead.onBackground();
        super.onPause();
    }

    int pickerCallbackCount() { return Math.min(2, pickerCallbacks.get()); }

    Result waitForResult(long timeoutMs) throws InterruptedException {
        return callback.await(timeoutMs, TimeUnit.MILLISECONDS) ? result : null;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST && launched) {
            pickerCallbacks.incrementAndGet();
            pickerRead.acceptMatchingResult(readTicket, resultCode == RESULT_OK && data != null
                    && data.getData() != null && (data.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        }
        if (requestCode == REQUEST && launched && live.get() && result == null) {
            result = new Result(resultCode, data == null ? null : new Intent(data));
            callback.countDown();
        }
    }

    @Override protected void onDestroy() {
        pickerRead.close();
        live.set(false);
        callback.countDown();
        super.onDestroy();
    }
}
