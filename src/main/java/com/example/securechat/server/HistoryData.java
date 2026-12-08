package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import java.io.IOException;
import java.util.List;

/** Where {@link HistoryStore} keeps conversation history. The store validates ids before calling. */
interface HistoryData {
    /** Adds {@code stored}, whose destination is already {@code conversationId}. */
    void append(String conversationId, ChatMessage stored) throws IOException;

    /** The newest {@code limit} (at least 1) chat messages and group notices, oldest first. */
    List<ChatMessage> recent(String conversationId, int limit) throws IOException;
}
