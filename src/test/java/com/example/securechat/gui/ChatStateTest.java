package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatStateTest {
    @Test void userListBuildsLobbyAndOnlineSet() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.userList(List.of("an", "binh", "chi"), List.of("an", "binh")));
        assertEquals(List.of("lobby"), state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertEquals(List.of("an", "binh", "chi"), state.conversations().get(0).members());
        assertTrue(state.isOnline("binh"));
        assertFalse(state.isOnline("chi"));
    }
    @Test void userListDoesNotCreateDms() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.userList(List.of("an", "binh", "chi"), List.of("an")));
        assertTrue(state.conversations().stream().noneMatch(c -> ConversationIds.isDm(c.id())));
    }
    @Test void presenceDoesNotCreateDms() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.presence("binh", true));
        assertTrue(state.conversations().stream().noneMatch(c -> ConversationIds.isDm(c.id())));
    }
    @Test void friendCreatesDm() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        assertEquals(List.of("lobby", "dm:an:binh"),
                state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertEquals("Bình", state.conversations().get(1).title());
        assertEquals(List.of("binh"), state.friends().stream().map(ChatState.Person::username).toList());
    }
    @Test void nonFriendRelationsDoNotCreateDms() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "incoming"));
        state.apply(ChatMessage.friend("chi", "Chi", null, "outgoing"));
        assertEquals(1, state.conversations().size());
        assertTrue(state.friends().isEmpty());
    }
    @Test void incomingRequestListedThenRemovedOnAccept() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", "f1", "incoming"));
        assertEquals(List.of("binh"), state.incomingRequests().stream().map(ChatState.Person::username).toList());
        assertTrue(state.friends().isEmpty());
        state.apply(ChatMessage.friend("binh", "Bình", "f1", "friends"));
        assertTrue(state.incomingRequests().isEmpty());
        assertEquals(List.of("binh"), state.friends().stream().map(ChatState.Person::username).toList());
        assertEquals("dm:an:binh", state.conversations().get(1).id());
    }
    @Test void declinedDropsIncomingRequestLocally() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "incoming"));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.declined("binh");
        assertTrue(state.incomingRequests().isEmpty());
        assertEquals("none", state.person("binh").orElseThrow().relation());
        assertEquals(1, notified[0]);
    }
    @Test void relationNoneRemovesRequest() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "outgoing"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        assertEquals("none", state.person("binh").orElseThrow().relation());
        assertTrue(state.friends().isEmpty());
    }
    @Test void profileUpdatesDisplayName() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.apply(ChatMessage.profile("binh", "Bình Mới", "av1"));
        assertEquals("Bình Mới", state.displayName("binh"));
        assertEquals("av1", state.person("binh").orElseThrow().avatarFileId());
        assertEquals("friends", state.person("binh").orElseThrow().relation());
        assertEquals("Bình Mới", state.conversations().stream()
                .filter(c -> c.id().equals("dm:an:binh")).findFirst().orElseThrow().title());
    }
    @Test void profileOfNonFriendNamesThemWithoutCreatingADm() {
        ChatState state = new ChatState("an");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.profile("chi", "Chi Lê", "av2"));
        assertEquals("Chi Lê", state.displayName("chi"));
        assertEquals("av2", state.person("chi").orElseThrow().avatarFileId());
        assertEquals("none", state.person("chi").orElseThrow().relation());
        // Only the lobby exists: a stranger's profile must not open a DM or show up as a friend or request.
        assertEquals(1, state.conversations().size());
        assertTrue(state.friends().isEmpty());
        assertEquals(1, notified[0]);
        // A later update from the same stranger keeps replacing the stored profile.
        state.apply(ChatMessage.profile("chi", "Chi Mới", null));
        assertEquals("Chi Mới", state.displayName("chi"));
        assertNull(state.person("chi").orElseThrow().avatarFileId());
        assertEquals(1, state.conversations().size());
    }
    @Test void ownProfileIsStoredAndNotAFriend() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.profile("an", "An Nguyễn", "me1"));
        assertEquals("An Nguyễn", state.displayName("an"));
        assertEquals("me1", state.person("an").orElseThrow().avatarFileId());
        assertTrue(state.friends().isEmpty());
        assertEquals(1, state.conversations().size());
    }
    @Test void displayNameFallsBackToUsername() {
        ChatState state = new ChatState("an");
        assertEquals("binh", state.displayName("binh"));
        assertTrue(state.person("binh").isEmpty());
        state.apply(ChatMessage.friend("binh", null, null, "friends"));
        assertEquals("binh", state.displayName("binh"));
        assertEquals("binh", state.conversations().get(1).title());
    }
    @Test void searchResultsReplacedPerQuery() {
        ChatState state = new ChatState("an");
        assertTrue(state.searchResults().isEmpty());
        state.apply(ChatMessage.searchResult("binh", "Bình", null, "none"));
        assertTrue(state.searchResults().isEmpty(), "results are published only at search_end");
        state.apply(ChatMessage.searchEnd("b"));
        assertEquals(List.of("binh"), state.searchResults().stream().map(ChatState.Person::username).toList());
        state.apply(ChatMessage.searchResult("chi", "Chi", null, "friends"));
        state.apply(ChatMessage.searchResult("dung", "Dũng", null, "none"));
        state.apply(ChatMessage.searchEnd("c"));
        assertEquals(List.of("chi", "dung"), state.searchResults().stream().map(ChatState.Person::username).toList());
        state.apply(ChatMessage.searchEnd("zzz"));
        assertTrue(state.searchResults().isEmpty());
    }
    @Test void clearSearchResultsDropsPublishedAndPendingRows() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.searchResult("binh", "Bình", null, "none"));
        state.apply(ChatMessage.searchEnd("b"));
        state.apply(ChatMessage.searchResult("chi", "Chi", null, "none"));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.clearSearchResults();
        assertTrue(state.searchResults().isEmpty());
        assertEquals(1, notified[0]);
        // The half-received cycle was dropped too: the next result list starts clean.
        state.apply(ChatMessage.searchResult("dung", "Dũng", null, "none"));
        state.apply(ChatMessage.searchEnd("d"));
        assertEquals(List.of("dung"), state.searchResults().stream().map(ChatState.Person::username).toList());
    }
    @Test void invalidQueryErrorClearsSearchResults() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.searchResult("binh", "Bình", null, "none"));
        state.apply(ChatMessage.searchEnd("b"));
        state.apply(ChatMessage.error("NOT_FRIENDS"));
        assertEquals(1, state.searchResults().size(), "other errors leave the results alone");
        state.apply(ChatMessage.error("INVALID_QUERY"));
        assertTrue(state.searchResults().isEmpty());
    }
    @Test void searchResultsDoNotLeakIntoFriendsOrPeople() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.searchResult("binh", "Bình", null, "friends"));
        state.apply(ChatMessage.searchEnd("b"));
        assertTrue(state.friends().isEmpty());
        assertTrue(state.person("binh").isEmpty());
    }
    @Test void dmMessageTitleUsesDisplayName() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.profile("binh", "Bình", null));
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "hello", 1));
        assertEquals("Bình", state.conversations().stream()
                .filter(c -> c.id().equals("dm:an:binh")).findFirst().orElseThrow().title());
    }
    @Test void avatarConversationMessagesAreIgnored() {
        ChatState state = new ChatState("an");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.chatIn(ConversationIds.avatar("an"), 1, "an", "avatar.png", 1));
        assertEquals(1, state.conversations().size());
        assertTrue(state.messages(ConversationIds.avatar("an")).isEmpty());
        assertEquals(0, state.unread(ConversationIds.avatar("an")));
        assertEquals(0, notified[0]);
    }
    @Test void presenceUpdatesOnline() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.presence("binh", true));
        assertTrue(state.isOnline("binh"));
        state.apply(ChatMessage.presence("binh", false));
        assertFalse(state.isOnline("binh"));
    }
    @Test void messageIncrementsUnreadUnlessOpen() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "hello", 1));
        assertEquals(1, state.unread("dm:an:binh"));
        state.open("dm:an:binh");
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "hi again", 2));
        assertEquals(0, state.unread("dm:an:binh"));
    }
    @Test void historyDeduplicated() {
        ChatState state = new ChatState("an");
        ChatMessage live = ChatMessage.chatIn("lobby", 2, "binh", "hello", 1);
        state.apply(live);
        ChatMessage history = live.copy();
        history.setHistory(true);
        state.apply(history);
        assertEquals(1, state.messages("lobby").size());
        assertEquals(0, state.unread("lobby"));
    }
    @Test void historyDoesNotIncreaseUnread() {
        ChatState state = new ChatState("an");
        ChatMessage history = ChatMessage.chatIn("dm:an:binh", 2, "binh", "old", 1);
        history.setHistory(true);
        state.apply(history);
        assertEquals(0, state.unread("dm:an:binh"));
    }
    @Test void mineFlagByFrom() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.chatIn("lobby", 1, "an", "hi", 1));
        assertTrue(state.messages("lobby").get(0).mine());
    }
    @Test void messagesSortedByTimestamp() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.chatIn("lobby", 1, "an", "later", 20));
        state.apply(ChatMessage.chatIn("lobby", 2, "binh", "earlier", 10));
        assertEquals(List.of("earlier", "later"), state.messages("lobby").stream()
                .map(e -> e.message().getContent()).toList());
    }
    @Test void groupInfoAddsGroup() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000001", "Nhóm A", List.of("an", "binh"), "an"));
        assertEquals("Nhóm A", state.conversations().get(1).title());
        assertTrue(state.conversations().get(1).group());
    }
}
