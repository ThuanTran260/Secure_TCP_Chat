package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.JsonCodec;
import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.RawTlsClient;
import com.sun.nio.file.ExtendedOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class ChatServerGroupTest extends ServerFeatureTestSupport {

    /** The creator makes a group and every receiver has seen its first group_info; returns the group id. */
    private String createGroup(RawTlsClient creator, List<String> invited, List<RawTlsClient> receivers)
            throws IOException {
        creator.send(ChatMessage.groupCreate("Nhóm", invited));
        String id = await(creator, m -> "group_info".equals(m.getType())).getTo();
        for (RawTlsClient receiver : receivers) await(receiver, m -> "group_info".equals(m.getType()));
        return id;
    }

    private ChatMessage groupInfo(RawTlsClient client, String groupId) throws IOException {
        return await(client, m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo()));
    }

    private ChatMessage notice(RawTlsClient client, String content) throws IOException {
        return await(client, m -> "group_notice".equals(m.getType()) && content.equals(m.getContent()));
    }

    @Test void ownerSeenInGroupInfo() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.groupCreate("Nhóm A", List.of("binh")));
        ChatMessage forAn = await(an, m -> "group_info".equals(m.getType()));
        ChatMessage forBinh = await(binh, m -> "group_info".equals(m.getType()));
        assertEquals("an", forAn.getOwner());
        assertEquals("an", forBinh.getOwner());
    }

    @Test void createAcceptsFiftyCharacterNameWithSurroundingSpaces() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String name = "x".repeat(50);
        an.send(ChatMessage.groupCreate("  " + name + "  ", List.of("binh")));
        assertEquals(name, await(an, m -> "group_info".equals(m.getType())).getGroupName());
        an.send(ChatMessage.groupCreate("y".repeat(51), List.of("binh")));
        error(an, "INVALID_GROUP");
    }

    @Test void controlCharactersInNamesRejectedOnCreateAndRename() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        for (String name : new String[] {"a\u0007b", "Tên\n"}) {
            an.send(ChatMessage.groupCreate(name, List.of("binh")));
            error(an, "INVALID_GROUP");
            an.send(ChatMessage.groupRename(id, name));
            error(an, "INVALID_GROUP");
        }

        assertEquals(1, server.groups().groupsOf("an").size());
        assertEquals("Nhóm", server.groups().find(id).orElseThrow().name());
        assertNoMessage(binh, m -> "group_info".equals(m.getType()));
    }

    @Test void memberAddsOwnFriend() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        befriend(binh, "binh", chi, "chi");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        binh.send(ChatMessage.groupAdd(id, List.of("chi")));

        for (RawTlsClient member : List.of(an, binh, chi)) {
            ChatMessage info = groupInfo(member, id);
            assertEquals(List.of("an", "binh", "chi"), info.getMembers());
            assertEquals("an", info.getOwner());
            notice(member, "binh đã thêm chi vào nhóm");
        }
    }

    @Test void multipleAddedNamesAreJoinedInOneNotice() throws Exception {
        server.users().register("dung", PasswordHasher.hash("Dung@12345".toCharArray(), 1000));
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        RawTlsClient dung = loginReady("dung");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", chi, "chi");
        befriend(an, "an", dung, "dung");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        an.send(ChatMessage.groupAdd(id, List.of("chi", "dung")));

        notice(binh, "an đã thêm chi, dung vào nhóm");
        assertEquals(List.of("an", "binh", "chi", "dung"), groupInfo(dung, id).getMembers());
    }

    @Test void addNonFriendRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        an.send(ChatMessage.groupAdd(id, List.of("chi")));
        error(an, "NOT_FRIENDS");
        an.send(ChatMessage.groupAdd(id, List.of("ghost")));
        error(an, "USER_NOT_FOUND");
        an.send(ChatMessage.groupAdd(id, List.of("binh")));
        error(an, "INVALID_GROUP");
        an.send(ChatMessage.groupAdd(id, List.of()));
        error(an, "INVALID_GROUP");

        assertEquals(List.of("an", "binh"), server.groups().find(id).orElseThrow().members());
        assertNoMessage(chi, m -> "group_info".equals(m.getType()));
    }

    @Test void errorChecksFollowTheDocumentedOrder() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        chi.send(ChatMessage.groupAdd("group:missing", List.of("an")));
        error(chi, "UNKNOWN_CONVERSATION");
        chi.send(ChatMessage.groupLeave("dm:an:binh"));
        error(chi, "UNKNOWN_CONVERSATION");
        chi.send(ChatMessage.groupAdd(id, List.of("an")));
        error(chi, "NOT_MEMBER");
        chi.send(ChatMessage.groupRemove(id, "an"));
        error(chi, "NOT_MEMBER");
        chi.send(ChatMessage.groupRename(id, "x"));
        error(chi, "NOT_MEMBER");
        chi.send(ChatMessage.groupLeave(id));
        error(chi, "NOT_MEMBER");
    }

    @Test void nonOwnerCannotRemoveOrRename() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        binh.send(ChatMessage.groupRemove(id, "an"));
        error(binh, "NOT_OWNER");
        binh.send(ChatMessage.groupRename(id, "Tên mới"));
        error(binh, "NOT_OWNER");

        GroupStore.Group group = server.groups().find(id).orElseThrow();
        assertEquals("Nhóm", group.name());
        assertEquals(List.of("an", "binh"), group.members());
    }

    @Test void ownerRemoveAndRenameValidation() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        an.send(ChatMessage.groupRemove(id, "an"));
        error(an, "INVALID_GROUP");
        an.send(ChatMessage.groupRemove(id, "chi"));
        error(an, "INVALID_GROUP");
        an.send(ChatMessage.groupRename(id, "   "));
        error(an, "INVALID_GROUP");
        an.send(ChatMessage.groupRename(id, "x".repeat(51)));
        error(an, "INVALID_GROUP");

        assertEquals(List.of("an", "binh"), server.groups().find(id).orElseThrow().members());
        assertEquals("Nhóm", server.groups().find(id).orElseThrow().name());
    }

    @Test void removedMemberLosesAccess() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", chi, "chi");
        String id = createGroup(an, List.of("binh", "chi"), List.of(binh, chi));

        an.send(ChatMessage.groupRemove(id, "chi"));

        ChatMessage forChi = groupInfo(chi, id);
        assertEquals(List.of("an", "binh"), forChi.getMembers());
        assertEquals(List.of("an", "binh"), groupInfo(binh, id).getMembers());
        notice(an, "an đã xóa chi khỏi nhóm");
        notice(binh, "an đã xóa chi khỏi nhóm");
        chi.send(ChatMessage.historyRequest(id));
        error(chi, "NOT_MEMBER");
        assertNoMessage(chi, m -> "group_notice".equals(m.getType()));
    }

    @Test void ownerLeavesTransfersOwnership() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", chi, "chi");
        String id = createGroup(an, List.of("binh", "chi"), List.of(binh, chi));

        an.send(ChatMessage.groupLeave(id));

        ChatMessage leaverView = groupInfo(an, id);
        assertEquals(List.of("binh", "chi"), leaverView.getMembers());
        for (RawTlsClient member : List.of(binh, chi)) {
            ChatMessage info = groupInfo(member, id);
            assertEquals(List.of("binh", "chi"), info.getMembers());
            assertEquals("binh", info.getOwner());
            notice(member, "an đã rời nhóm");
            notice(member, "binh trở thành trưởng nhóm");
        }
        an.send(ChatMessage.historyRequest(id));
        error(an, "NOT_MEMBER");
    }

    @Test void memberLeavingDoesNotChangeOwner() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", chi, "chi");
        String id = createGroup(an, List.of("binh", "chi"), List.of(binh, chi));

        binh.send(ChatMessage.groupLeave(id));

        assertEquals("an", groupInfo(an, id).getOwner());
        notice(an, "binh đã rời nhóm");
        assertNoMessage(an, m -> "group_notice".equals(m.getType()) && m.getContent().contains("trưởng nhóm"));
    }

    @Test void lastMemberLeavesDeletesGroup() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        binh.send(ChatMessage.groupLeave(id));
        groupInfo(binh, id);
        assertEquals(List.of("an"), groupInfo(an, id).getMembers());
        an.send(ChatMessage.groupLeave(id));

        ChatMessage last = groupInfo(an, id);
        assertEquals(List.of(), last.getMembers());
        assertTrue(server.groups().find(id).isEmpty());
        an.send(ChatMessage.historyRequest(id));
        error(an, "UNKNOWN_CONVERSATION");
    }

    @Test void filesOfADeletedGroupAreRemoved() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));
        String first = upload(an, id);
        String second = upload(an, id);
        String direct = upload(an, "dm:an:binh");

        binh.send(ChatMessage.groupLeave(id));
        groupInfo(binh, id);
        assertEquals(2, server.files().list(id, 10).size(), "A group that still has a member keeps its files");
        an.send(ChatMessage.groupLeave(id));
        await(an, m -> "group_info".equals(m.getType()) && id.equals(m.getTo()) && m.getMembers().isEmpty());

        assertTrue(server.files().list(id, 10).isEmpty());
        for (String gone : List.of(first, second)) {
            assertTrue(server.files().meta(gone).isEmpty());
            assertFalse(Files.exists(dataDir.resolve("files").resolve(gone + ".bin")));
            assertFalse(Files.exists(dataDir.resolve("files").resolve(gone + ".json")));
        }
        assertTrue(server.files().meta(direct).isPresent());
        assertTrue(Files.exists(dataDir.resolve("files").resolve(direct + ".bin")));
    }

    /** Only Windows can be made to refuse a delete this way. */
    @Test @EnabledOnOs(OS.WINDOWS) void leaveSucceedsWhenAFileCannotBeDeleted() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));
        String file = upload(an, id);
        binh.send(ChatMessage.groupLeave(id));
        groupInfo(binh, id);

        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try (var held = Files.newByteChannel(dataDir.resolve("files").resolve(file + ".json"),
                Set.of(StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE))) {
            an.send(ChatMessage.groupLeave(id));
            await(an, m -> "group_info".equals(m.getType()) && id.equals(m.getTo()) && m.getMembers().isEmpty());
        } finally {
            logs.detach();
        }
        assertTrue(logs.contains(id), "The warning must say which group's files stayed: " + logs.messages());

        assertTrue(server.groups().find(id).isEmpty());
        assertTrue(server.files().meta(file).isPresent());
    }

    /** Uploads a one-byte file and waits for its message; returns the file id. */
    private String upload(RawTlsClient client, String conversation) throws IOException {
        String fileId = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(fileId, conversation, "a.bin", "application/octet-stream", 1, "file"));
        client.send(ChatMessage.fileChunk(fileId, 0, "AQ=="));
        client.send(ChatMessage.fileEnd(fileId));
        await(client, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        return fileId;
    }

    @Test void renameNotifiesMembers() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        an.send(ChatMessage.groupRename(id, "  Tên mới  "));

        for (RawTlsClient member : List.of(an, binh)) {
            ChatMessage info = groupInfo(member, id);
            assertEquals("Tên mới", info.getGroupName());
            assertEquals("an", info.getOwner());
            notice(member, "an đã đổi tên nhóm thành \"Tên mới\"");
        }
    }

    @Test void noticesStoredInHistory() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        String id = createGroup(an, List.of("binh"), List.of(binh));
        an.send(ChatMessage.groupRename(id, "Mới"));
        ChatMessage live = notice(binh, "an đã đổi tên nhóm thành \"Mới\"");
        assertEquals(clock.millis(), live.getTimestamp());

        binh.send(ChatMessage.historyRequest(id));
        ChatMessage replayed = await(binh, m -> "group_notice".equals(m.getType()) && Boolean.TRUE.equals(m.getHistory()));
        assertEquals("an đã đổi tên nhóm thành \"Mới\"", replayed.getContent());
        assertEquals(id, replayed.getTo());
        await(binh, m -> "history_end".equals(m.getType()));
    }

    @Test void concurrentAddsConverge() throws Exception {
        server.users().register("dung", PasswordHasher.hash("Dung@12345".toCharArray(), 1000));
        server.users().register("em", PasswordHasher.hash("Em@12345".toCharArray(), 1000));
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), dung = loginReady("dung"), em = loginReady("em");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", dung, "dung");
        befriend(binh, "binh", em, "em");
        String id = createGroup(an, List.of("binh"), List.of(binh));

        CountDownLatch go = new CountDownLatch(1);
        Thread first = new Thread(() -> send(go, an, ChatMessage.groupAdd(id, List.of("dung"))));
        Thread second = new Thread(() -> send(go, binh, ChatMessage.groupAdd(id, List.of("em"))));
        first.start();
        second.start();
        go.countDown();
        first.join();
        second.join();

        // Each change sends group_info and then its notice, so the notice that follows a 4-member group_info
        // belongs to the second change: after it, the last group_info a member holds is the final state.
        List<ChatMessage> finals = new ArrayList<>();
        for (RawTlsClient member : List.of(an, binh, dung, em)) finals.add(lastGroupInfoAfterFinalNotice(member, id));
        assertEquals(4, finals.get(0).getMembers().size());
        for (ChatMessage info : finals) {
            assertEquals(finals.get(0).getMembers(), info.getMembers());
            assertEquals(finals.get(0).getOwner(), info.getOwner());
        }
        assertEquals(finals.get(0).getMembers(), server.groups().find(id).orElseThrow().members());
    }

    /** Reads group lines until a notice follows a 4-member group_info; returns the last group_info seen. */
    private ChatMessage lastGroupInfoAfterFinalNotice(RawTlsClient client, String groupId) throws IOException {
        ChatMessage last = null;
        while (true) {
            ChatMessage m = await(client, x -> groupId.equals(x.getTo())
                    && ("group_info".equals(x.getType()) || "group_notice".equals(x.getType())));
            if ("group_info".equals(m.getType())) last = m;
            else if (last != null && last.getMembers().size() == 4) return last;
        }
    }

    @Test void addBeyondLineLimitRejected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        // Fill a group with made-up members until adding "binh" would push group_info past the line limit.
        List<String> members = new ArrayList<>(List.of("an"));
        while (true) {
            members.add(String.format("filler-member-%04d", members.size()));
            List<String> withBinh = new ArrayList<>(members);
            withBinh.add("binh");
            if (!Protocol.fitsLine(JsonCodec.encode(infoOf(withBinh)))) break;
        }
        GroupStore.Group group = server.groups().create("Đầy", "an", members.subList(1, members.size()));
        assertTrue(Protocol.fitsLine(JsonCodec.encode(infoOf(group.members()))));

        an.send(ChatMessage.groupAdd(group.id(), List.of("binh")));

        error(an, "INVALID_GROUP");
        assertEquals(members, server.groups().find(group.id()).orElseThrow().members());
    }

    private static ChatMessage infoOf(List<String> members) {
        return ChatMessage.groupInfo("group:00000000-0000-0000-0000-000000000000", "Đầy", members, "an");
    }

    private static void send(CountDownLatch go, RawTlsClient client, ChatMessage message) {
        try {
            go.await();
            client.send(message);
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
