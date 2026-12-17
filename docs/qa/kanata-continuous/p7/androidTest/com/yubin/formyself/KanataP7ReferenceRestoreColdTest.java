package com.yubin.formyself;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Test APK only: force-stop the isolated app between durable decision and authenticated replay. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7ReferenceRestoreColdTest {
    @Test public void publishPendingRestoreCheckpoints() throws Exception {
        var app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var owned = new KanataP7AuthenticatedReferenceStagingTest();
        owned.preparePrivateFixture();
        try {
            owned.prepareAcrossProcessRestart(app);
        } finally {
            owned.settleFixture();
        }
    }

    @Test public void separateProcessReplaysTarget() throws Exception {
        KanataP7AuthenticatedReferenceStagingTest.resumeAcrossProcessRestart(
                InstrumentationRegistry.getInstrumentation().getTargetContext(), true, false);
    }

    @Test public void separateProcessReplaysPrevious() throws Exception {
        KanataP7AuthenticatedReferenceStagingTest.resumeAcrossProcessRestart(
                InstrumentationRegistry.getInstrumentation().getTargetContext(), false, false);
    }

    @Test public void separateProcessPreparedKeepsPreviousUntilExplicitAbort() throws Exception {
        KanataP7AuthenticatedReferenceStagingTest.resumeAcrossProcessRestart(
                InstrumentationRegistry.getInstrumentation().getTargetContext(), false, true);
    }
}
