package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConversationPreviewTest {
    private static final String GROUP = "group:11111111-1111-1111-1111-111111111111";

    private static ChatState stateWithGroup() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.apply(ChatMessage.groupInfo(GROUP, "Nhóm", List.of("an", "binh"), "an"));
        return state;
    }

    private static ChatState.Conversation conversation(ChatState state, String id) {
        return state.conversations().stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    @Test void groupNoticeHasNoSenderPrefix() {
        ChatState state = stateWithGroup();
        ChatState.Entry entry = new ChatState.Entry(ChatMessage.groupNotice(GROUP, "an đã rời nhóm"), false);
        assertEquals("an đã rời nhóm", ConversationPreview.text(state, conversation(state, GROUP), entry));
    }

    @Test void myGroupMessageIsPrefixedWithBan() {
        ChatState state = stateWithGroup();
        ChatState.Entry entry = new ChatState.Entry(ChatMessage.chatIn(GROUP, 1, "an", "xin chào", 1L), true);
        assertEquals("Bạn: xin chào", ConversationPreview.text(state, conversation(state, GROUP), entry));
    }

    @Test void otherMemberGroupMessageIsPrefixedWithDisplayName() {
        ChatState state = stateWithGroup();
        ChatState.Entry entry = new ChatState.Entry(ChatMessage.chatIn(GROUP, 2, "binh", "chào cả nhóm", 1L), false);
        assertEquals("Bình: chào cả nhóm", ConversationPreview.text(state, conversation(state, GROUP), entry));
    }

    @Test void directMessageHasNoPrefixAndFlattensNewlines() {
        ChatState state = stateWithGroup();
        ChatState.Conversation dm = conversation(state, "dm:an:binh");
        ChatState.Entry entry = new ChatState.Entry(ChatMessage.chatIn("dm:an:binh", 2, "binh", "một\nhai", 1L), false);
        assertEquals("một hai", ConversationPreview.text(state, dm, entry));
    }

    @Test void missingContentShowsAttachmentLabel() {
        ChatState state = stateWithGroup();
        ChatState.Entry entry = new ChatState.Entry(ChatMessage.chatIn(GROUP, 2, "binh", null, 1L), false);
        assertEquals("Bình: Tệp đính kèm", ConversationPreview.text(state, conversation(state, GROUP), entry));
    }
}
