package com.yubin.formyself;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class KanataP7NativeChatReadReplyTest {
    private static final KanataP7NativeChatCommand.Request READ = KanataP7NativeChatCommand.parse(Map.of(
            "type", "readConversation", "worldId", "alpha", "conversationId", "shared"));

    private static KanataP7NativeChatReadReply.VisibleRow row(String id, String text, boolean clipped) {
        return new KanataP7NativeChatReadReply.VisibleRow("alpha", "shared", id, "user", text, clipped);
    }

    private static Map<?, ?> data(List<KanataP7NativeChatReadReply.VisibleRow> rows) {
        var result = KanataP7NativeChatReadReply.project(READ, rows);
        assertEquals("OK", result.get("state"));
        return (Map<?, ?>) result.get("data");
    }

    private static List<?> messages(Map<?, ?> data) {
        return (List<?>) data.get("messages");
    }

    @Test public void unicodePreviewBoundaryPreservesWholeCharactersAndReportsTruncation() {
        var data = data(List.of(row("one", "a" + "😀".repeat(3000), false), row("two", "kept", true)));
        var first = (Map<?, ?>) messages(data).get(0);
        assertEquals("a" + "😀".repeat(2047), first.get("text"));
        assertEquals(true, first.get("truncated"));
        assertEquals(true, ((Map<?, ?>) messages(data).get(1)).get("truncated"));
        assertEquals("alpha", data.get("worldId"));
        assertEquals("shared", data.get("conversationId"));
        assertFalse(data.containsKey("hasMore"));
    }

    @Test public void aggregateAndRowLimitsReportOmittedRowsWithoutReordering() {
        var longRows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        var shortRows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        for (int i = 0; i < 51; i++) {
            longRows.add(row("m" + i, "x".repeat(4096), false));
            shortRows.add(row("m" + i, "one", false));
        }
        var byBudget = data(longRows);
        assertEquals(true, byBudget.get("hasMore"));
        assertEquals(16, messages(byBudget).size());
        assertEquals("m15", ((Map<?, ?>) messages(byBudget).get(15)).get("id"));
        var byCount = data(shortRows);
        assertEquals(true, byCount.get("hasMore"));
        assertEquals(50, messages(byCount).size());
        assertThrows(IllegalArgumentException.class, () -> data(List.of(row("one", "x".repeat(8193), false))));
    }

    @Test public void rejectsWrongScopeEvenIfRowWouldOtherwiseBeOmitted() {
        var rows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        for (int i = 0; i < 50; i++) rows.add(row("m" + i, "ok", false));
        rows.add(new KanataP7NativeChatReadReply.VisibleRow("beta", "shared", "m50", "user", "other", false));
        assertThrows(IllegalArgumentException.class, () -> data(rows));
    }

    @Test public void rejectsDuplicateMessageIdBeforeProjectionOrOmission() {
        assertThrows(IllegalArgumentException.class, () -> data(List.of(
                row("same", "one", false), row("same", "different", false))));
        var rows = new ArrayList<KanataP7NativeChatReadReply.VisibleRow>();
        for (int i = 0; i < 50; i++) rows.add(row("m" + i, "ok", false));
        rows.add(row("m0", "duplicate beyond page", false));
        assertThrows(IllegalArgumentException.class, () -> data(rows));
    }
}
