package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.RawTlsClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerFriendTest extends ServerFeatureTestSupport {
    @Test void loginReceivesOwnProfileAndFriendListEnd() throws Exception {
        RawTlsClient an = connect();
        login(an, "an");
        // Order matters: own profile, then friend lines, then the end marker, before the roster.
        ChatMessage profile = an.read(WAIT);
        assertEquals("profile", profile.getType());
        assertEquals("an", profile.getUsername());
        assertEquals("an", profile.getDisplayName());
        assertEquals("friend_list_end", an.read(WAIT).getType());
        assertEquals("user_list", an.read(WAIT).getType());
    }

    @Test void loginSendsOneFriendLinePerRelationshipBeforeEnd() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        server.profiles().update("binh", "Bình Nguyễn", null);
        befriend(an, "an", binh, "binh");
        chi.send(ChatMessage.friendRequest("an"));
        await(an, m -> "friend".equals(m.getType()) && "chi".equals(m.getUsername()));
        an.close();
        // The name is only free once the server has processed the disconnect.
        await(binh, m -> "presence".equals(m.getType()) && "an".equals(m.getFrom()) && Boolean.FALSE.equals(m.getOnline()));

        RawTlsClient again = connect();
        login(again, "an");
        List<ChatMessage> friends = new ArrayList<>();
        ChatMessage next;
        do {
            next = again.read(WAIT);
            if ("friend".equals(next.getType())) friends.add(next);
        } while (!"friend_list_end".equals(next.getType()));
        assertEquals(2, friends.size());
        ChatMessage friend = friends.stream().filter(f -> "binh".equals(f.getUsername())).findFirst().orElseThrow();
        assertEquals("friends", friend.getRelation());
        assertEquals("Bình Nguyễn", friend.getDisplayName());
        ChatMessage incoming = friends.stream().filter(f -> "chi".equals(f.getUsername())).findFirst().orElseThrow();
        assertEquals("incoming", incoming.getRelation());
    }

    @Test void seedFriendsMakesDefaultAccountsFriends() throws Exception {
        List<String> seed = List.of("an", "binh", "chi", "ghost");
        server.seedFriends(seed);
        server.seedFriends(seed);
        assertFalse(server.friends().areFriends("an", "ghost"));
        assertTrue(server.friends().relationsOf("ghost").isEmpty());

        RawTlsClient an = connect();
        login(an, "an");
        List<ChatMessage> friends = new ArrayList<>();
        ChatMessage next;
        do {
            next = an.read(WAIT);
            if ("friend".equals(next.getType())) friends.add(next);
        } while (!"friend_list_end".equals(next.getType()));
        assertEquals(2, friends.size());
        assertEquals(List.of("binh", "chi"), friends.stream().map(ChatMessage::getUsername).sorted().toList());
        assertTrue(friends.stream().allMatch(f -> "friends".equals(f.getRelation())));
    }

    @Test void searchByExactIdAndByAccentlessName() throws Exception {
        server.profiles().update("binh", "Nguyễn Bình", null);
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.userSearch("BINH"));
        ChatMessage hit = await(an, m -> "search_result".equals(m.getType()));
        assertEquals("binh", hit.getUsername());
        assertEquals("Nguyễn Bình", hit.getDisplayName());
        assertEquals("none", hit.getRelation());
        assertEquals("BINH", await(an, m -> "search_end".equals(m.getType())).getQuery());

        an.send(ChatMessage.userSearch("nguyen binh"));
        assertEquals("binh", await(an, m -> "search_result".equals(m.getType())).getUsername());
        await(an, m -> "search_end".equals(m.getType()));

        an.send(ChatMessage.userSearch("@binh"));
        assertEquals("binh", await(an, m -> "search_result".equals(m.getType())).getUsername());
        await(an, m -> "search_end".equals(m.getType()));

        an.send(ChatMessage.userSearch("nobody"));
        await(an, m -> "search_end".equals(m.getType()));
    }

    @Test void searchRanksFriendsFirstAndExcludesSelf() throws Exception {
        server.profiles().update("binh", "Nguyễn Bình", null);
        server.profiles().update("chi", "Chi Bình", null);
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.userSearch("binh"));
        assertEquals(List.of("chi", "binh"), searchUsernames(an));

        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.userSearch("binh"));
        assertEquals(List.of("binh", "chi"), searchUsernames(an));

        // The searcher is never in their own results, even for an exact match on their own ID.
        an.send(ChatMessage.userSearch("an"));
        assertEquals(List.of(), searchUsernames(an));
    }

    @Test void searchRejectsEmptyAndTooLongQuery() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.userSearch("   "));
        error(an, "INVALID_QUERY");
        an.send(ChatMessage.userSearch("a".repeat(31)));
        error(an, "INVALID_QUERY");
        an.send(ChatMessage.userSearch(null));
        error(an, "INVALID_QUERY");
        an.send(ChatMessage.userSearch("a".repeat(30)));
        await(an, m -> "search_end".equals(m.getType()));
    }

    @Test void requestDeliveredLiveAndOnNextLogin() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.friendRequest("binh"));
        ChatMessage sent = await(an, m -> "friend".equals(m.getType()));
        assertEquals("binh", sent.getUsername());
        assertEquals("outgoing", sent.getRelation());
        ChatMessage received = await(binh, m -> "friend".equals(m.getType()));
        assertEquals("an", received.getUsername());
        assertEquals("incoming", received.getRelation());

        // Requests to an offline user are stored and shown at their next login.
        an.send(ChatMessage.friendRequest("chi"));
        assertEquals("outgoing", await(an, m -> "friend".equals(m.getType()) && "chi".equals(m.getUsername())).getRelation());
        RawTlsClient chi = connect();
        login(chi, "chi");
        ChatMessage pending = await(chi, m -> "friend".equals(m.getType()));
        assertEquals("an", pending.getUsername());
        assertEquals("incoming", pending.getRelation());
        assertEquals("friend_list_end", chi.read(WAIT).getType());
    }

    @Test void requestRejectsUnknownUserAndSelf() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.friendRequest("ghost"));
        error(an, "USER_NOT_FOUND");
        an.send(ChatMessage.friendRequest(null));
        error(an, "USER_NOT_FOUND");
        an.send(ChatMessage.friendRequest("an"));
        error(an, "INVALID_QUERY");
        an.send(ChatMessage.friendResponse("ghost", true));
        error(an, "USER_NOT_FOUND");
        an.send(ChatMessage.message("vẫn dùng được"));
        message(an, "vẫn dùng được");
    }

    @Test void requestAcceptsMixedCaseUsername() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.friendRequest(" BINH "));
        assertEquals("an", await(binh, m -> "friend".equals(m.getType())).getUsername());
        assertEquals(FriendStore.Relation.INCOMING, server.friends().relation("binh", "an"));
    }

    @Test void acceptNotifiesBothSides() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.friendRequest("binh"));
        await(binh, m -> "friend".equals(m.getType()) && "incoming".equals(m.getRelation()));
        binh.send(ChatMessage.friendResponse("an", true));
        ChatMessage toRequester = await(an, m -> "friend".equals(m.getType()) && "friends".equals(m.getRelation()));
        assertEquals("binh", toRequester.getUsername());
        ChatMessage toResponder = await(binh, m -> "friend".equals(m.getType()) && "friends".equals(m.getRelation()));
        assertEquals("an", toResponder.getUsername());
        assertTrue(server.friends().areFriends("an", "binh"));
    }

    @Test void declineTellsBothSidesAndLeavesNoRelation() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.friendRequest("binh"));
        await(binh, m -> "friend".equals(m.getType()) && "incoming".equals(m.getRelation()));
        binh.send(ChatMessage.friendResponse("an", false));
        ChatMessage declined = await(an, m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));
        assertEquals("binh", declined.getUsername());
        ChatMessage toDecliner = await(binh, m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));
        assertEquals("an", toDecliner.getUsername());
        assertEquals(FriendStore.Relation.NONE, server.friends().relation("an", "binh"));
    }

    @Test void responseWithoutPendingRequestChangesNothing() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        binh.send(ChatMessage.friendResponse("an", true));
        // The responder gets the real relation back so a stale UI can correct itself.
        ChatMessage current = await(binh, m -> "friend".equals(m.getType()));
        assertEquals("an", current.getUsername());
        assertEquals("none", current.getRelation());
        assertFalse(server.friends().areFriends("an", "binh"));
        assertNoMessage(an, m -> "friend".equals(m.getType()));
    }

    @Test void requestToExistingFriendReportsFriendsWithoutChange() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.friendRequest("binh"));
        assertEquals("friends", await(an, m -> "friend".equals(m.getType())).getRelation());
        assertTrue(server.friends().areFriends("an", "binh"));
    }

    @Test void crossRequestsBecomeFriendsOnce() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        // Three distinct pairs so each round starts from "no relation" on the same server.
        crossRequest(an, "an", binh, "binh");
        crossRequest(an, "an", chi, "chi");
        crossRequest(binh, "binh", chi, "chi");
        assertEquals(2, server.friends().relationsOf("an").size());
    }

    private void crossRequest(RawTlsClient a, String userA, RawTlsClient b, String userB) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        Thread first = new Thread(() -> sendTogether(barrier, a, userB));
        Thread second = new Thread(() -> sendTogether(barrier, b, userA));
        first.start();
        second.start();
        first.join();
        second.join();
        // Each side ends on a single "friends" line, and nothing stale (outgoing/incoming) follows it.
        assertLastFriendLineIsFriendsOnce(a, userB);
        assertLastFriendLineIsFriendsOnce(b, userA);
        assertTrue(server.friends().areFriends(userA, userB));
    }

    @Test void removeFriendNotifiesBoth() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        // The username is normalised the same way as in friend_request.
        an.send(ChatMessage.friendRemove(" BINH "));
        ChatMessage toRemover = await(an, m -> "friend".equals(m.getType()));
        assertEquals("binh", toRemover.getUsername());
        assertEquals("none", toRemover.getRelation());
        ChatMessage toRemoved = await(binh, m -> "friend".equals(m.getType()));
        assertEquals("an", toRemoved.getUsername());
        assertEquals("none", toRemoved.getRelation());
        assertFalse(server.friends().areFriends("an", "binh"));
    }

    @Test void dmAfterUnfriendRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.messageTo("dm:an:binh", "trước khi hủy"));
        message(binh, "trước khi hủy");
        an.send(ChatMessage.friendRemove("binh"));
        await(binh, m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));

        // The removed side may still have the conversation open and send into it.
        binh.send(ChatMessage.messageTo("dm:an:binh", "sau khi hủy"));
        assertEquals("dm:an:binh", error(binh, "NOT_FRIENDS").getTo());
        assertNoMessage(an, m -> "message".equals(m.getType()) && "sau khi hủy".equals(m.getContent()));
        // Nothing was stored either: the history replay holds only the earlier message.
        an.send(ChatMessage.historyRequest("dm:an:binh"));
        List<String> history = new ArrayList<>();
        ChatMessage next;
        do {
            next = await(an, m -> "message".equals(m.getType()) || "history_end".equals(m.getType()));
            if ("message".equals(next.getType()) && Boolean.TRUE.equals(next.getHistory())) history.add(next.getContent());
        } while (!"history_end".equals(next.getType()));
        assertEquals(List.of("trước khi hủy"), history);
    }

    @Test void removeNonFriendRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.friendRemove("binh"));
        error(an, "NOT_FRIENDS");
        // A pending request is left alone.
        an.send(ChatMessage.friendRequest("binh"));
        await(binh, m -> "friend".equals(m.getType()));
        an.send(ChatMessage.friendRemove("binh"));
        error(an, "NOT_FRIENDS");
        assertEquals(FriendStore.Relation.OUTGOING, server.friends().relation("an", "binh"));
        assertNoMessage(binh, m -> "friend".equals(m.getType()));
    }

    @Test void removeUnknownUserRejected() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.friendRemove("ghost"));
        error(an, "USER_NOT_FOUND");
        an.send(ChatMessage.friendRemove(null));
        error(an, "USER_NOT_FOUND");
    }

    @Test void removeSelfRejected() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.friendRemove("an"));
        error(an, "INVALID_QUERY");
    }

    @Test void canRequestAgainAfterUnfriend() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.friendRemove("binh"));
        await(an, m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));
        await(binh, m -> "friend".equals(m.getType()) && "none".equals(m.getRelation()));
        // The removed side asks this time.
        befriend(binh, "binh", an, "an");
        an.send(ChatMessage.messageTo("dm:an:binh", "bạn lại rồi"));
        message(binh, "bạn lại rồi");
    }

    @Test void dmToNonFriendRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        an.send(ChatMessage.messageTo("dm:an:binh", "xin chào"));
        assertEquals("dm:an:binh", error(an, "NOT_FRIENDS").getTo());
        assertNoMessage(binh, m -> "message".equals(m.getType()));
        // A pending request is not friendship yet.
        an.send(ChatMessage.friendRequest("binh"));
        await(binh, m -> "friend".equals(m.getType()));
        an.send(ChatMessage.messageTo("dm:an:binh", "vẫn chưa"));
        error(an, "NOT_FRIENDS");
        an.send(ChatMessage.message("vẫn dùng được"));
        message(an, "vẫn dùng được");
    }

    @Test void dmUploadToNonFriendRejected() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "dm:an:binh", "a.bin", "application/octet-stream", 10, "file"));
        ChatMessage error = error(an, "NOT_FRIENDS");
        assertEquals(id, error.getFileId());
        assertEquals("dm:an:binh", error.getTo());
    }

    @Test void dmHistoryStaysReadableWithoutFriendship() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.historyRequest("dm:an:binh"));
        assertEquals("dm:an:binh", await(an, m -> "history_end".equals(m.getType())).getTo());
    }

    @Test void dmToFriendDelivered() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.messageTo("dm:an:binh", "xin chào bạn"));
        assertEquals("dm:an:binh", message(an, "xin chào bạn").getTo());
        assertEquals("an", message(binh, "xin chào bạn").getFrom());
        assertNoMessage(chi, m -> "message".equals(m.getType()));
        // Friendship is symmetric: the accepting side can send too.
        binh.send(ChatMessage.messageTo("dm:an:binh", "chào lại"));
        message(an, "chào lại");
    }

    @Test void groupWithNonFriendRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", chi, "chi");
        an.send(ChatMessage.groupCreate("Nhóm lẫn", List.of("chi", "binh")));
        error(an, "NOT_FRIENDS");
        assertEquals(List.of(), server.groups().groupsOf("an"));
        assertNoMessage(chi, m -> "group_info".equals(m.getType()));
        an.send(ChatMessage.groupCreate("Nhóm bạn", List.of("chi")));
        assertEquals(List.of("an", "chi"), await(an, m -> "group_info".equals(m.getType())).getMembers());
    }

    @Test void lobbyStillOpenToEveryone() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        an.send(ChatMessage.message("chào phòng chung"));
        for (RawTlsClient client : List.of(an, binh, chi))
            assertEquals("lobby", message(client, "chào phòng chung").getTo());
    }

    private List<String> searchUsernames(RawTlsClient client) throws IOException {
        List<String> result = new ArrayList<>();
        while (true) {
            ChatMessage next = await(client, m -> "search_result".equals(m.getType()) || "search_end".equals(m.getType()));
            if ("search_end".equals(next.getType())) return result;
            result.add(next.getUsername());
        }
    }

    private void sendTogether(CyclicBarrier barrier, RawTlsClient client, String to) {
        try {
            barrier.await(WAIT.toSeconds(), TimeUnit.SECONDS);
            client.send(ChatMessage.friendRequest(to));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** Reads friend lines for {@code other} until quiet; the last one must be "friends" and it must be unique. */
    private void assertLastFriendLineIsFriendsOnce(RawTlsClient client, String other) throws IOException {
        List<String> relations = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofMillis(700).toNanos();
        relations.add(await(client, m -> "friend".equals(m.getType()) && other.equals(m.getUsername())
                && "friends".equals(m.getRelation())).getRelation());
        while (System.nanoTime() < deadline) {
            try {
                ChatMessage next = client.read(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
                assertNotNull(next, "Connection closed unexpectedly");
                if ("friend".equals(next.getType()) && other.equals(next.getUsername())) relations.add(next.getRelation());
            } catch (java.net.SocketTimeoutException expected) {
                break;
            }
        }
        assertEquals(List.of("friends"), relations);
    }
}
