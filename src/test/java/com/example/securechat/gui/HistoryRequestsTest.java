package com.example.securechat.gui;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HistoryRequestsTest {
    private static final String GROUP = "group:11111111-1111-1111-1111-111111111111";
    private static final String DM = "dm:an:binh";

    private static ChatState.Conversation group() {
        return new ChatState.Conversation(GROUP, "Nhóm", true, List.of("an", "binh"));
    }

    private static ChatState.Conversation dm() {
        return new ChatState.Conversation(DM, "Bình", false, List.of("an", "binh"));
    }

    @Test void droppedConversationCanBeRequestedAgain() {
        Set<String> requested = new HashSet<>();
        assertTrue(requested.add(GROUP));
        HistoryRequests.prune(requested, List.of(dm()));
        assertTrue(requested.add(GROUP), "a re-added group must ask for its history again");
    }

    @Test void availableConversationsKeepTheirRequest() {
        Set<String> requested = new HashSet<>(Set.of(GROUP, DM));
        HistoryRequests.prune(requested, List.of(group(), dm()));
        assertFalse(requested.add(GROUP), "a group that still exists must not be requested twice");
        assertFalse(requested.add(DM));
    }

    @Test void pruningWithNoConversationsClearsEverything() {
        Set<String> requested = new HashSet<>(Set.of(GROUP, DM));
        HistoryRequests.prune(requested, List.of());
        assertTrue(requested.isEmpty());
    }
}
