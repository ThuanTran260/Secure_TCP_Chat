package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Append-only conversation history, persisted through {@link HistoryData} (by default one {@code .jsonl} file per
 * conversation). Nothing is cached.
 */
public final class HistoryStore {
    private final HistoryData data;

    public HistoryStore(Path dir) throws IOException {
        this(new JsonHistoryData(dir));
    }

    HistoryStore(HistoryData data) {
        this.data = data;
    }

    public synchronized void append(String conversationId, ChatMessage message) throws IOException {
        requireConversationId(conversationId);
        if (message.getTo() != null && !conversationId.equals(message.getTo())) {
            throw new IllegalArgumentException("Message belongs to another conversation");
        }
        ChatMessage stored = message.copy();
        stored.setTo(conversationId);
        data.append(conversationId, stored);
    }

    public synchronized List<ChatMessage> recent(String conversationId, int limit) throws IOException {
        requireConversationId(conversationId);
        if (limit <= 0) return List.of();
        return data.recent(conversationId, limit);
    }

    /** Whether {@code id} names a conversation that can have history. */
    static boolean isConversationId(String id) {
        return ConversationIds.isLobby(id) || ConversationIds.isDm(id) || ConversationIds.isGroup(id);
    }

    private static void requireConversationId(String id) {
        if (!isConversationId(id)) throw new IllegalArgumentException("Invalid conversation id");
    }
}
