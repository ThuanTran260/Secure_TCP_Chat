package com.example.securechat.gui;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/** Bookkeeping for which conversations already asked the server for history; free of JavaFX. */
final class HistoryRequests {
    private HistoryRequests() { }

    /**
     * Forgets requests for conversations that are no longer available. {@code ChatState} discards a dropped
     * group's messages, so a member who is added back must ask for the history again. Conversations that
     * still exist keep their entry, so they are never requested twice.
     */
    static void prune(Set<String> requested, Collection<ChatState.Conversation> available) {
        requested.retainAll(available.stream().map(ChatState.Conversation::id).collect(Collectors.toSet()));
    }
}
