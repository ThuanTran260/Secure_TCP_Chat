package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatStateTest {
    @Test void userListOnlyRefreshesOnlineSet() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.userList(List.of("an", "binh", "chi"), List.of("an", "binh")));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.isOnline("binh"));
        assertFalse(state.isOnline("chi"));
        state.apply(ChatMessage.userList(List.of("an", "binh", "chi"), List.of("chi")));
        assertFalse(state.isOnline("binh"));
        assertTrue(state.isOnline("chi"));
    }
    @Test void noLobbyConversation() {
        ChatState state = new ChatState("an");
        assertTrue(state.conversations().isEmpty());
        assertNull(state.opened());
        state.apply(ChatMessage.userList(List.of("an", "binh"), List.of("an")));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.conversations().stream().noneMatch(c -> ConversationIds.LOBBY.equals(c.id())));
    }
    @Test void lobbyMessagesIgnored() {
        ChatState state = new ChatState("an");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.chatIn("lobby", 2, "binh", "hello", 1));
        ChatMessage broadcast = ChatMessage.chat(2, "binh", "to everyone");
        assertNull(broadcast.getTo());
        state.apply(broadcast);
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.messages("lobby").isEmpty());
        assertEquals(0, state.unread("lobby"));
        assertEquals(0, notified[0]);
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
        assertEquals(List.of("dm:an:binh"),
                state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertEquals("Bình", state.conversations().get(0).title());
        assertEquals(List.of("binh"), state.friends().stream().map(ChatState.Person::username).toList());
    }
    @Test void nonFriendRelationsDoNotCreateDms() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "incoming"));
        state.apply(ChatMessage.friend("chi", "Chi", null, "outgoing"));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.friends().isEmpty());
    }
    @Test void unfriendRemovesDm() {
        ChatState state = new ChatState("an");
        String id = "dm:an:binh";
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.apply(ChatMessage.friend("chi", "Chi", null, "friends"));
        state.apply(ChatMessage.chatIn(id, 2, "binh", "hello", 5));
        state.apply(ChatMessage.fileInfo(id, "f1", "a.pdf", "application/pdf", 10, "file", "an", 1));
        state.apply(ChatMessage.fileListEnd(id));
        state.apply(ChatMessage.fileInfo(id, "f2", "b.pdf", "application/pdf", 10, "file", "an", 2));
        assertEquals(1, state.unread(id));
        state.open("dm:an:chi");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        assertEquals(List.of("dm:an:chi"), state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertTrue(state.messages(id).isEmpty());
        assertEquals(0, state.unread(id));
        assertTrue(state.sharedFiles(id).isEmpty());
        assertEquals("dm:an:chi", state.opened(), "another open conversation stays open");
        assertEquals(1, notified[0]);
        // The half-received file list was dropped as well.
        state.apply(ChatMessage.fileListEnd(id));
        assertTrue(state.sharedFiles(id).isEmpty());
    }
    @Test void unfriendWhileOpenClosesDm() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.open("dm:an:binh");
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        assertNull(state.opened());
        assertTrue(state.conversations().isEmpty());
    }
    @Test void refriendRestoresDm() {
        ChatState state = new ChatState("an");
        String id = "dm:an:binh";
        ChatMessage line = ChatMessage.chatIn(id, 2, "binh", "hello", 5);
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.apply(line);
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "outgoing"));
        assertTrue(state.conversations().isEmpty());
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        assertEquals(List.of(id), state.conversations().stream().map(ChatState.Conversation::id).toList());
        // Replayed history for the dropped DM must not count as already seen.
        ChatMessage replay = line.copy();
        replay.setHistory(true);
        state.apply(replay);
        assertEquals(1, state.messages(id).size());
    }
    @Test void lateDmLineAfterUnfriendIgnored() {
        ChatState state = new ChatState("an");
        String id = "dm:an:binh";
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.chatIn(id, 2, "binh", "too late", 5));
        state.apply(ChatMessage.chatIn(id, 1, "an", "mine too late", 6));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.messages(id).isEmpty());
        assertEquals(0, state.unread(id));
        assertEquals(0, notified[0]);
    }
    @Test void dmLineFromUnknownPeerStillAddsDm() {
        ChatState state = new ChatState("an");
        // Only my own profile is known, as at login before the friend list arrives.
        state.apply(ChatMessage.profile("an", "An", null));
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "early", 5));
        assertEquals(List.of("dm:an:binh"), state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertEquals(1, state.messages("dm:an:binh").size());
    }
    @Test void incomingRequestListedThenRemovedOnAccept() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", "f1", "incoming"));
        assertEquals(List.of("binh"), state.incomingRequests().stream().map(ChatState.Person::username).toList());
        assertTrue(state.friends().isEmpty());
        state.apply(ChatMessage.friend("binh", "Bình", "f1", "friends"));
        assertTrue(state.incomingRequests().isEmpty());
        assertEquals(List.of("binh"), state.friends().stream().map(ChatState.Person::username).toList());
        assertEquals("dm:an:binh", state.conversations().get(0).id());
    }
    @Test void declineAnswerDropsIncomingRequest() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "incoming"));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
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
        // A stranger's profile must not open a DM or show up as a friend or request.
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.friends().isEmpty());
        assertEquals(1, notified[0]);
        // A later update from the same stranger keeps replacing the stored profile.
        state.apply(ChatMessage.profile("chi", "Chi Mới", null));
        assertEquals("Chi Mới", state.displayName("chi"));
        assertNull(state.person("chi").orElseThrow().avatarFileId());
        assertTrue(state.conversations().isEmpty());
    }
    @Test void ownProfileIsStoredAndNotAFriend() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.profile("an", "An Nguyễn", "me1"));
        assertEquals("An Nguyễn", state.displayName("an"));
        assertEquals("me1", state.person("an").orElseThrow().avatarFileId());
        assertTrue(state.friends().isEmpty());
        assertTrue(state.conversations().isEmpty());
    }
    @Test void displayNameFallsBackToUsername() {
        ChatState state = new ChatState("an");
        assertEquals("binh", state.displayName("binh"));
        assertTrue(state.person("binh").isEmpty());
        state.apply(ChatMessage.friend("binh", null, null, "friends"));
        assertEquals("binh", state.displayName("binh"));
        assertEquals("binh", state.conversations().get(0).title());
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
    @Test void profileBeforeFriendDoesNotDropLiveDm() {
        ChatState state = new ChatState("an");
        // At login a profile broadcast can overtake the friend list, with a live DM line in between.
        state.apply(ChatMessage.profile("binh", "Bình", null));
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "hello", 1));
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        assertEquals(List.of("dm:an:binh"), state.conversations().stream().map(ChatState.Conversation::id).toList());
        assertEquals(1, state.messages("dm:an:binh").size());
        assertEquals(1, state.unread("dm:an:binh"));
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
        assertTrue(state.conversations().isEmpty());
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
        ChatMessage live = ChatMessage.chatIn("dm:an:binh", 2, "binh", "hello", 1);
        state.apply(live);
        ChatMessage history = live.copy();
        history.setHistory(true);
        state.apply(history);
        assertEquals(1, state.messages("dm:an:binh").size());
        assertEquals(1, state.unread("dm:an:binh"), "only the live copy counts as unread");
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
        state.apply(ChatMessage.chatIn("dm:an:binh", 1, "an", "hi", 1));
        assertTrue(state.messages("dm:an:binh").get(0).mine());
    }
    @Test void messagesSortedByTimestamp() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.chatIn("dm:an:binh", 1, "an", "later", 20));
        state.apply(ChatMessage.chatIn("dm:an:binh", 2, "binh", "earlier", 10));
        assertEquals(List.of("earlier", "later"), state.messages("dm:an:binh").stream()
                .map(e -> e.message().getContent()).toList());
    }
    @Test void groupInfoAddsGroup() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000001", "Nhóm A", List.of("an", "binh"), "an"));
        assertEquals("Nhóm A", state.conversations().get(0).title());
        assertTrue(state.conversations().get(0).group());
        assertEquals(Optional.of("an"), state.groupOwner("group:00000000-0000-0000-0000-000000000001"));
    }
    @Test void ownerChangeUpdatesState() {
        ChatState state = new ChatState("binh");
        String id = "group:00000000-0000-0000-0000-000000000001";
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), "an"));
        assertEquals(Optional.of("an"), state.groupOwner(id));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("binh", "chi"), "binh"));
        assertEquals(Optional.of("binh"), state.groupOwner(id));
        assertEquals(List.of("binh", "chi"), state.conversations().get(0).members());
        assertEquals(1, notified[0]);
        assertTrue(state.groupOwner("group:unknown").isEmpty());
    }
    @Test void groupInfoWithoutOwnerFallsBackToFirstMember() {
        ChatState state = new ChatState("binh");
        String id = "group:00000000-0000-0000-0000-000000000001";
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), null));
        assertEquals(Optional.of("an"), state.groupOwner(id));
    }
    @Test void groupInfoWithoutMeRemovesGroup() {
        ChatState state = new ChatState("binh");
        String id = "group:00000000-0000-0000-0000-000000000001";
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), "an"));
        state.apply(ChatMessage.chatIn(id, 1, "an", "hello", 5));
        state.apply(ChatMessage.groupNotice(id, "an đã thêm chi vào nhóm"));
        assertEquals(2, state.unread(id));
        state.open(id);
        assertEquals(id, state.opened());
        state.apply(ChatMessage.chatIn(id, 1, "an", "again", 6));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "chi"), "an"));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.messages(id).isEmpty());
        assertEquals(0, state.unread(id));
        assertTrue(state.groupOwner(id).isEmpty());
        assertNull(state.opened());
        assertEquals(1, notified[0]);
        // Replayed history for the dropped group must not count as already seen.
        ChatMessage replay = ChatMessage.chatIn(id, 1, "an", "hello", 5);
        replay.setHistory(true);
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), "an"));
        state.apply(replay);
        assertEquals(1, state.messages(id).size());
    }
    @Test void groupInfoWithEmptyMembersRemovesGroup() {
        ChatState state = new ChatState("binh");
        String id = "group:00000000-0000-0000-0000-000000000001";
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), "an"));
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of(), null));
        assertTrue(state.conversations().isEmpty());
    }
    @Test void removingAnotherGroupKeepsOpenedConversation() {
        ChatState state = new ChatState("binh");
        String a = "group:00000000-0000-0000-0000-000000000001";
        String b = "group:00000000-0000-0000-0000-000000000002";
        state.apply(ChatMessage.groupInfo(a, "A", List.of("an", "binh"), "an"));
        state.apply(ChatMessage.groupInfo(b, "B", List.of("an", "binh"), "an"));
        state.open(a);
        state.apply(ChatMessage.groupInfo(b, "B", List.of("an"), "an"));
        assertEquals(a, state.opened());
        assertEquals(1, state.conversations().size());
    }
    @Test void groupNoticeStoredAsEntry() {
        ChatState state = new ChatState("binh");
        String id = "group:00000000-0000-0000-0000-000000000001";
        state.apply(ChatMessage.groupInfo(id, "Nhóm A", List.of("an", "binh"), "an"));
        ChatMessage live = ChatMessage.groupNotice(id, "an đã thêm chi vào nhóm");
        live.setTimestamp(10L);
        state.apply(live);
        List<ChatState.Entry> entries = state.messages(id);
        assertEquals(1, entries.size());
        assertFalse(entries.get(0).mine());
        assertEquals("an đã thêm chi vào nhóm", entries.get(0).message().getContent());
        assertEquals(1, state.unread(id));
        // The same notice replayed as history is a duplicate.
        ChatMessage replay = live.copy();
        replay.setHistory(true);
        state.apply(replay);
        assertEquals(1, state.messages(id).size());
        assertEquals(1, state.unread(id));
        // A history-only notice adds no unread, and notices sort among messages by timestamp.
        ChatMessage old = ChatMessage.groupNotice(id, "an trở thành trưởng nhóm");
        old.setTimestamp(5L);
        old.setHistory(true);
        state.apply(old);
        assertEquals(List.of("an trở thành trưởng nhóm", "an đã thêm chi vào nhóm"),
                state.messages(id).stream().map(e -> e.message().getContent()).toList());
        assertEquals(1, state.unread(id));
        // No unread while the group is open.
        state.open(id);
        ChatMessage next = ChatMessage.groupNotice(id, "chi đã rời nhóm");
        next.setTimestamp(20L);
        state.apply(next);
        assertEquals(0, state.unread(id));
        assertEquals(3, state.messages(id).size());
    }
    @Test void groupNoticeForUnknownGroupIgnored() {
        ChatState state = new ChatState("binh");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        ChatMessage notice = ChatMessage.groupNotice("group:00000000-0000-0000-0000-000000000009", "x");
        notice.setTimestamp(1L);
        state.apply(notice);
        assertTrue(state.messages("group:00000000-0000-0000-0000-000000000009").isEmpty());
        assertEquals(0, notified[0]);
    }
    @Test void sharedFilesReplacedPerRequest() {
        ChatState state = new ChatState("an");
        String id = "group:00000000-0000-0000-0000-000000000001";
        assertTrue(state.sharedFiles(id).isEmpty());
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.fileInfo(id, "f2", "b.png", "image/png", 20, "image", "binh", 200));
        state.apply(ChatMessage.fileInfo(id, "f1", "a.pdf", "application/pdf", 10, "file", "an", 100));
        assertTrue(state.sharedFiles(id).isEmpty(), "published only at file_list_end");
        assertEquals(0, notified[0]);
        state.apply(ChatMessage.fileListEnd(id));
        assertEquals(List.of(new ChatState.SharedFile("f2", "b.png", "image/png", 20, "image", "binh", 200, null),
                new ChatState.SharedFile("f1", "a.pdf", "application/pdf", 10, "file", "an", 100, null)),
                state.sharedFiles(id));
        assertEquals(1, notified[0]);
        // The next cycle replaces the previous list instead of appending to it.
        state.apply(ChatMessage.fileInfo(id, "f3", "c.mp4", "video/mp4", 30, "video", "an", 300));
        state.apply(ChatMessage.fileListEnd(id));
        assertEquals(List.of("f3"), state.sharedFiles(id).stream().map(ChatState.SharedFile::fileId).toList());
        // An empty cycle yields an empty list; other conversations are untouched.
        state.apply(ChatMessage.fileInfo("dm:an:binh", "d1", "d.txt", "text/plain", 1, "file", "an", 1));
        state.apply(ChatMessage.fileListEnd(id));
        assertTrue(state.sharedFiles(id).isEmpty());
        assertTrue(state.sharedFiles("dm:an:binh").isEmpty());
        state.apply(ChatMessage.fileListEnd("dm:an:binh"));
        assertEquals(List.of("d1"), state.sharedFiles("dm:an:binh").stream().map(ChatState.SharedFile::fileId).toList());
    }
    @Test void profileInfoStored() {
        ChatState state = new ChatState("an");
        assertTrue(state.profileInfo("binh").isEmpty());
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.profileInfo("binh", "Bình", "av1", "cv1", "friends", "2004-05-17", "male", "Chào"));
        assertEquals(Optional.of(new ChatState.ProfileInfo("binh", "Bình", "av1", "cv1", "friends",
                "2004-05-17", "male", "Chào")), state.profileInfo("binh"));
        assertEquals(1, notified[0]);
        // A profile page lookup must not create a DM, a friend or a request.
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.person("binh").isEmpty());
    }
    @Test void profileLineRefreshesCachedProfile() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.profileInfo("binh", "Bình", "av1", "cv1", "friends", "2004-05-17", "male", "Chào"));
        state.apply(ChatMessage.profile("binh", "Bình Mới", "av2", "cv2"));
        assertEquals(Optional.of(new ChatState.ProfileInfo("binh", "Bình Mới", "av2", "cv2", "friends",
                "2004-05-17", "male", "Chào")), state.profileInfo("binh"));
        // A profile line alone is not a profile page answer.
        state.apply(ChatMessage.profile("chi", "Chi", null, null));
        assertTrue(state.profileInfo("chi").isEmpty());
    }
    @Test void fileDeletedRemovesSharedFile() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.fileInfo("album:an", "p1", "a.png", "image/png", 1, "image", "an", 2));
        state.apply(ChatMessage.fileInfo("album:an", "p2", "b.png", "image/png", 1, "image", "an", 1));
        state.apply(ChatMessage.fileListEnd("album:an"));
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.fileDeleted("p1"));
        assertEquals(List.of("p2"), state.sharedFiles("album:an").stream().map(ChatState.SharedFile::fileId).toList());
        assertEquals(1, notified[0]);
    }
    @Test void fileDeletedDuringAListCycleDoesNotComeBack() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.fileInfo("album:an", "p1", "a.png", "image/png", 1, "image", "an", 1));
        state.apply(ChatMessage.fileDeleted("p1"));
        state.apply(ChatMessage.fileListEnd("album:an"));
        assertTrue(state.sharedFiles("album:an").isEmpty());
    }
    @Test void albumMessageIgnored() {
        ChatState state = new ChatState("an");
        int[] notified = {0};
        state.addListener(() -> notified[0]++);
        state.apply(ChatMessage.chatIn(ConversationIds.album("an"), 1, "an", "photo.png", 1));
        assertTrue(state.conversations().isEmpty());
        assertTrue(state.messages("album:an").isEmpty());
        assertEquals(0, state.unread("album:an"));
        assertEquals(0, notified[0]);
    }
    @Test void captionKeptInSharedFile() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.fileInfo("album:binh", "p1", "a.png", "image/png", 1, "image", "binh", 1, "Biển"));
        state.apply(ChatMessage.fileListEnd("album:binh"));
        assertEquals("Biển", state.sharedFiles("album:binh").get(0).caption());
    }
    @Test void sharedGroupCountCountsMyGroupsWithThatMember() {
        ChatState state = new ChatState("an");
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        assertEquals(0, state.sharedGroupCount("binh"), "a DM is not a shared group");
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000001", "A", List.of("an", "binh"), "an"));
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000002", "B", List.of("an", "binh", "chi"), "an"));
        state.apply(ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000003", "C", List.of("an", "chi"), "an"));
        assertEquals(2, state.sharedGroupCount("binh"));
        assertEquals(2, state.sharedGroupCount("chi"));
        assertEquals(0, state.sharedGroupCount("dung"));
    }
    @Test void relationChangeMarksProfileStale() {
        ChatState state = new ChatState("an");
        assertFalse(state.profileStale("binh"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "friends"));
        assertFalse(state.profileStale("binh"), "nothing cached yet");
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "friends", null, null, null));
        assertFalse(state.profileStale("binh"));
        state.apply(ChatMessage.friend("binh", "Bình", null, "none"));
        assertTrue(state.profileStale("binh"));
        state.apply(ChatMessage.profileInfo("binh", "Bình", null, null, "none", null, null, null));
        assertFalse(state.profileStale("binh"));
    }
    @Test void ownProfileInfoIsNeverStale() {
        ChatState state = new ChatState("an");
        // My own profile line puts me in the people list with relation none, while profile_info says self.
        state.apply(ChatMessage.profile("an", "An", null));
        state.apply(ChatMessage.profileInfo("an", "An", null, null, "self", null, null, null));
        assertFalse(state.profileStale("an"));
    }
    @Test void removedListenerNotCalled() {
        ChatState state = new ChatState("an");
        int[] removed = {0};
        int[] kept = {0};
        Runnable first = () -> removed[0]++;
        state.addListener(first);
        state.addListener(() -> kept[0]++);
        state.removeListener(first);
        state.apply(ChatMessage.presence("binh", true));
        assertEquals(0, removed[0]);
        assertEquals(1, kept[0]);
    }
}
