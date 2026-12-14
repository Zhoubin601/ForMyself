package com.yubin.formyself;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;

import static org.junit.Assert.*;
import static com.yubin.formyself.KanataP7SyntheticSafHandoff.Outcome.*;

public class KanataP7SyntheticSafOutputTest {
    @Test public void nativePickerUsesOneShotSyntheticOutputAndRejectsForeignDocument() {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var output = new KanataP7SyntheticSafOutput(instrument.getTargetContext(), instrument.getContext(), () -> true);
        assertEquals(REJECTED_SELECTION, output.completeOnWorker(Activity.RESULT_OK, new Intent()));
        Intent picker = output.createPickerIntent();
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.getAction());
        assertTrue(picker.hasCategory(Intent.CATEGORY_OPENABLE));
        assertTrue(picker.getStringExtra(Intent.EXTRA_TITLE).startsWith("p7-saf-"));
        Intent foreign = new Intent().setData(Uri.parse("content://com.android.externalstorage.documents/document/bogus"))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        assertEquals(REJECTED_SELECTION, output.completeOnWorker(Activity.RESULT_OK, foreign));
        assertThrows(IllegalStateException.class, output::createPickerIntent);
        assertEquals(REJECTED_SELECTION, output.completeOnWorker(Activity.RESULT_CANCELED, null));
    }

    @Test public void cancellationDoesNotTouchAnyProvider() {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var output = new KanataP7SyntheticSafOutput(instrument.getTargetContext(), instrument.getContext(), () -> true);
        output.createPickerIntent();
        assertEquals(CANCELLED, output.completeOnWorker(Activity.RESULT_CANCELED, null));
    }
}
