package com.yubin.formyself;

import org.junit.Test;
import java.io.IOException;
import static org.junit.Assert.*;

public class KanataP7PickerReadSessionTest {
    @Test public void pickerRoundTripClaimsOnceOnlyAfterSameHostResumes() throws IOException {
        var session = new KanataP7PickerReadSession();
        assertThrows(IOException.class, session::begin);
        session.onForeground();
        var ticket = session.begin();
        assertThrows(IOException.class, () -> session.claim(ticket));
        session.onBackground();
        session.acceptMatchingResult(ticket, true);
        assertThrows(IOException.class, () -> session.claim(ticket));
        session.onForeground();
        var guard = session.claim(ticket);
        guard.assertCurrent();
        assertThrows(IOException.class, () -> session.claim(ticket));
        session.onBackground();
        assertThrows(IOException.class, guard::assertCurrent);
        session.onForeground();
        assertThrows(IOException.class, guard::assertCurrent);
        assertThrows(IOException.class, session::begin);
    }

    @Test public void destroyedCancelledAndReplacementSessionsRejectLateSelections() throws IOException {
        var oldSession = new KanataP7PickerReadSession();
        oldSession.onForeground();
        var oldTicket = oldSession.begin();
        oldSession.close();
        oldSession.acceptMatchingResult(oldTicket, true);
        oldSession.onForeground();
        assertThrows(IOException.class, () -> oldSession.claim(oldTicket));

        var replacement = new KanataP7PickerReadSession();
        replacement.onForeground();
        var newTicket = replacement.begin();
        replacement.acceptMatchingResult(oldTicket, true);
        assertThrows(IOException.class, () -> replacement.claim(newTicket));
        replacement.acceptMatchingResult(newTicket, false);
        replacement.acceptMatchingResult(newTicket, true);
        assertThrows(IOException.class, () -> replacement.claim(newTicket));
    }

    @Test public void duplicateAfterClaimRevokesOriginalGuard() throws IOException {
        var session = new KanataP7PickerReadSession();
        session.onForeground();
        var ticket = session.begin();
        session.acceptMatchingResult(ticket, true);
        var guard = session.claim(ticket);
        session.acceptMatchingResult(ticket, true);
        assertThrows(IOException.class, guard::assertCurrent);
    }

    @Test public void backgroundAfterResultButBeforeClaimAlsoRevokes() throws IOException {
        var session = new KanataP7PickerReadSession();
        session.onForeground();
        var ticket = session.begin();
        session.acceptMatchingResult(ticket, true);
        session.onBackground();
        session.onForeground();
        assertThrows(IOException.class, () -> session.claim(ticket));
    }
}
