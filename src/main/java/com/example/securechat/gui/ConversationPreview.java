package com.example.securechat.gui;

import com.example.securechat.model.MessageType;

/** Builds the one-line sidebar preview of a conversation's last entry; free of JavaFX so it is unit-testable. */
final class ConversationPreview {
    private ConversationPreview() { }

    /** The entry's content, with a sender prefix where one applies. */
    static String text(ChatState state, ChatState.Conversation conversation, ChatState.Entry entry) {
        String content = entry.message().getContent();
        // A group notice has no sender, so it gets no prefix.
        boolean notice = entry.message().messageType().orElse(null) == MessageType.GROUP_NOTICE;
        String prefix = notice ? "" : entry.mine() ? "Bạn: " : conversation.group() ? state.displayName(entry.message().getFrom()) + ": " : "";
        return prefix + (content == null ? "Tệp đính kèm" : content.replace('\n', ' '));
    }
}
