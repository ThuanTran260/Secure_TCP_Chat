package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.model.ChatMessage;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link HistoryStore} backend must share. */
abstract class HistoryStoreContract {
    private static final String DM = "dm:an:binh";
    private static final String GROUP = "group:55555555-5555-5555-5555-555555555555";

    /** A new data object over the current backend. */
    abstract HistoryData data() throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    HistoryStore open() throws IOException {
        return new HistoryStore(data());
    }

    @Test
    void keepsOrderAndLimitAcrossRestart() throws IOException {
        HistoryStore store = open();
        for (int i = 1; i <= 5; i++) {
            store.append(DM, ChatMessage.chatIn(DM, i, i % 2 == 0 ? "binh" : "an", "tin " + i, 1_000L + i));
        }

        List<ChatMessage> recent = open().recent(DM, 3);

        assertEquals(List.of("tin 3", "tin 4", "tin 5"), contents(recent));
        assertEquals(List.of("an", "binh", "an"), recent.stream().map(ChatMessage::getFrom).toList());
        assertEquals(List.of(1_003L, 1_004L, 1_005L), recent.stream().map(ChatMessage::getTimestamp).toList());
        assertEquals(List.of(3, 4, 5), recent.stream().map(ChatMessage::getClientId).toList());
        assertEquals(List.of("tin 1", "tin 2", "tin 3", "tin 4", "tin 5"), contents(open().recent(DM, 50)));
        assertEquals(List.of(), open().recent(DM, 0));
        assertEquals(List.of(), open().recent(DM, -1));
    }

    @Test
    void onlyMessagesAndNoticesReplayed() throws IOException {
        HistoryStore store = open();
        store.append(GROUP, ChatMessage.chatIn(GROUP, 1, "an", "xin chào", 1));
        store.append(GROUP, ChatMessage.groupNotice(GROUP, "binh đã vào nhóm"));
        store.append(GROUP, ChatMessage.system("bảo trì"));

        // The limit counts replayable lines only, so the system line must not use up a place.
        List<ChatMessage> recent = open().recent(GROUP, 2);

        assertEquals(List.of("xin chào", "binh đã vào nhóm"), contents(recent));
        assertEquals(List.of("message", "group_notice"), recent.stream().map(ChatMessage::getType).toList());
    }

    @Test
    void conversationsAreIsolated() throws IOException {
        HistoryStore store = open();
        store.append("dm:a_b:c", ChatMessage.chatIn("dm:a_b:c", 1, "a_b", "private one", 1));
        store.append("dm:a:b_c", ChatMessage.chatIn("dm:a:b_c", 2, "a", "private two", 2));

        assertEquals(List.of("private one"), contents(open().recent("dm:a_b:c", 50)));
        assertEquals(List.of("private two"), contents(open().recent("dm:a:b_c", 50)));
        assertEquals(List.of(), open().recent("lobby", 50));
    }

    @Test
    void emojiMessageRoundTrip() throws IOException {
        open().append(DM, ChatMessage.chatIn(DM, 1, "an", "Chào 😀👍", 7));

        assertEquals(List.of("Chào 😀👍"), contents(open().recent(DM, 50)));
    }

    @Test
    void storesTheDestinationWithoutChangingTheCallersMessage() throws IOException {
        ChatMessage message = ChatMessage.message("hello");

        open().append("lobby", message);

        assertNull(message.getTo());
        assertEquals("lobby", open().recent("lobby", 1).get(0).getTo());
    }

    @Test
    void rejectsInvalidIdsAndForeignRecords() throws IOException {
        HistoryStore store = open();

        assertThrows(IllegalArgumentException.class, () -> store.recent("../../secret", 50));
        assertThrows(IllegalArgumentException.class, () -> store.recent("../../secret", 0));
        assertThrows(IllegalArgumentException.class,
                () -> store.append("avatar:an", ChatMessage.message("wrong")));
        assertThrows(IllegalArgumentException.class,
                () -> store.append(DM, ChatMessage.messageTo("lobby", "wrong")));
        assertEquals(List.of(), store.recent(DM, 50));
        assertEquals(List.of(), store.recent("lobby", 50));
    }

    private static List<String> contents(List<ChatMessage> messages) {
        return messages.stream().map(ChatMessage::getContent).toList();
    }
}
