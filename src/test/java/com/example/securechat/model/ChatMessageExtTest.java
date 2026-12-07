package com.example.securechat.model;

import com.example.securechat.common.Protocol;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ChatMessageExtTest {
    @Test void fullFileChunkFitsOneLine() {
        String b64 = Base64.getEncoder().encodeToString(new byte[Protocol.FILE_CHUNK_BYTES]);
        String line = JsonCodec.encode(ChatMessage.fileChunk(UUID.randomUUID().toString(), Integer.MAX_VALUE, b64));
        assertTrue(Protocol.fitsLine(line));
    }

    @Test void newFieldsRoundTripAndNullsOmitted() throws Exception {
        ChatMessage m = ChatMessage.chatIn("dm:an:binh", 3, "an", "hi", 1700000000000L);
        ChatMessage back = JsonCodec.decode(JsonCodec.encode(m));
        assertEquals("dm:an:binh", back.getTo());
        assertEquals(1700000000000L, back.getTimestamp());
        assertFalse(JsonCodec.encode(ChatMessage.message("x")).contains("timestamp"));
        assertEquals(MessageType.FILE_GET, MessageType.fromValue("file_get").orElseThrow());
    }

    @Test void factoriesCarryTheirProtocolFields() throws Exception {
        assertEquals("lobby", ChatMessage.messageTo("lobby", "hello").getTo());
        assertTrue(ChatMessage.presence("an", true).getOnline());
        assertEquals(List.of("an"), ChatMessage.userList(List.of("an"), List.of("an")).getOnlineUsers());
        assertEquals("Nhóm A", ChatMessage.groupCreate("Nhóm A", List.of("an")).getGroupName());
        assertEquals("group:id", ChatMessage.groupInfo("group:id", "Nhóm A", List.of("an"), "an").getTo());
        assertEquals("lobby", ChatMessage.historyRequest("lobby").getTo());
        assertEquals("history_end", ChatMessage.historyEnd("lobby").getType());
        ChatMessage file = ChatMessage.fileStart("id", "lobby", "ảnh.png", "image/png", 12, "image");
        ChatMessage back = JsonCodec.decode(JsonCodec.encode(file));
        assertEquals("id", back.getFileId()); assertEquals("ảnh.png", back.getFileName());
        assertEquals("image/png", back.getMime()); assertEquals(12, back.getSize()); assertEquals("image", back.getKind());
        assertEquals("file_end", ChatMessage.fileEnd("id").getType());
        assertEquals("file_get", ChatMessage.fileGet("id").getType());
        assertEquals("id", ChatMessage.error("FILE_INVALID", "id", "lobby").getFileId());
    }

    @Test void copyPreservesEveryFieldWithoutSharingTheMessageObject() {
        ChatMessage m = ChatMessage.login("an", "hidden".toCharArray());
        m.setType("message"); m.setContent("hello"); m.setFrom("an"); m.setClientId(3); m.setSuccess(true);
        m.setTo("lobby"); m.setTimestamp(10L); m.setKind("file"); m.setFileId("id");
        m.setFileName("a.txt"); m.setMime("text/plain"); m.setSize(12L); m.setIndex(2); m.setData("secret-data");
        m.setOnline(true); m.setMembers(List.of("an")); m.setOnlineUsers(List.of("an")); m.setGroupName("group"); m.setHistory(true);
        ChatMessage copy = m.copy();
        assertNotSame(m, copy); assertEquals(JsonCodec.encode(m), JsonCodec.encode(copy));
        copy.setContent("changed"); assertEquals("hello", m.getContent());
        assertFalse(m.toString().contains("hidden")); assertFalse(m.toString().contains("secret-data"));
        assertTrue(m.toString().contains("data=<11 chars>"));
    }

    @Test void searchMessagesRoundTrip() throws Exception {
        ChatMessage q = JsonCodec.decode(JsonCodec.encode(ChatMessage.userSearch("an")));
        assertEquals("user_search", q.getType());
        assertEquals("an", q.getQuery());

        ChatMessage hit = JsonCodec.decode(JsonCodec.encode(
                ChatMessage.searchResult("binh", "Bình", "file-1", "outgoing")));
        assertEquals(MessageType.SEARCH_RESULT, hit.messageType().orElseThrow());
        assertEquals("binh", hit.getUsername());
        assertEquals("Bình", hit.getDisplayName());
        assertEquals("file-1", hit.getAvatarFileId());
        assertEquals("outgoing", hit.getRelation());

        ChatMessage end = JsonCodec.decode(JsonCodec.encode(ChatMessage.searchEnd("an")));
        assertEquals("search_end", end.getType());
        assertEquals("an", end.getQuery());
    }

    @Test void friendMessagesRoundTrip() throws Exception {
        ChatMessage req = JsonCodec.decode(JsonCodec.encode(ChatMessage.friendRequest("binh")));
        assertEquals("friend_request", req.getType());
        assertEquals("binh", req.getTo());

        ChatMessage yes = JsonCodec.decode(JsonCodec.encode(ChatMessage.friendResponse("an", true)));
        assertEquals("friend_response", yes.getType());
        assertEquals("an", yes.getTo());
        assertEquals(Boolean.TRUE, yes.getAccept());
        ChatMessage no = JsonCodec.decode(JsonCodec.encode(ChatMessage.friendResponse("an", false)));
        assertEquals(Boolean.FALSE, no.getAccept());

        ChatMessage f = JsonCodec.decode(JsonCodec.encode(ChatMessage.friend("chi", "Chi", null, "incoming")));
        assertEquals("friend", f.getType());
        assertEquals("chi", f.getUsername());
        assertEquals("Chi", f.getDisplayName());
        assertNull(f.getAvatarFileId());
        assertEquals("incoming", f.getRelation());
        assertFalse(JsonCodec.encode(ChatMessage.friend("chi", "Chi", null, "friends")).contains("avatarFileId"));

        assertEquals("friend_list_end", JsonCodec.decode(JsonCodec.encode(ChatMessage.friendListEnd())).getType());
    }

    @Test void friendRemoveRoundTrip() throws Exception {
        ChatMessage remove = JsonCodec.decode(JsonCodec.encode(ChatMessage.friendRemove("binh")));
        assertEquals("friend_remove", remove.getType());
        assertEquals(MessageType.FRIEND_REMOVE, remove.messageType().orElseThrow());
        assertEquals("binh", remove.getTo());
    }

    @Test void profileMessagesRoundTrip() throws Exception {
        ChatMessage upd = JsonCodec.decode(JsonCodec.encode(ChatMessage.profileUpdate("Bình", "file-2")));
        assertEquals("profile_update", upd.getType());
        assertEquals("Bình", upd.getDisplayName());
        assertEquals("file-2", upd.getAvatarFileId());

        ChatMessage p = JsonCodec.decode(JsonCodec.encode(ChatMessage.profile("binh", "Bình", "file-2")));
        assertEquals("profile", p.getType());
        assertEquals("binh", p.getUsername());
        assertEquals("Bình", p.getDisplayName());
        assertEquals("file-2", p.getAvatarFileId());
        assertEquals(MessageType.PROFILE, MessageType.fromValue("profile").orElseThrow());
        assertEquals(MessageType.PROFILE_UPDATE, MessageType.fromValue("profile_update").orElseThrow());
    }

    @Test void profileInfoRoundTrip() throws Exception {
        ChatMessage request = JsonCodec.decode(JsonCodec.encode(ChatMessage.profileRequest("binh")));
        assertEquals("profile_request", request.getType());
        assertEquals(MessageType.PROFILE_REQUEST, request.messageType().orElseThrow());
        assertEquals("binh", request.getTo());

        ChatMessage info = JsonCodec.decode(JsonCodec.encode(ChatMessage.profileInfo(
                "binh", "Bình", "file-2", "cover-1", "friends", "2004-05-17", "male", "Xin chào"))).copy();
        assertEquals("profile_info", info.getType());
        assertEquals(MessageType.PROFILE_INFO, info.messageType().orElseThrow());
        assertEquals("binh", info.getUsername());
        assertEquals("Bình", info.getDisplayName());
        assertEquals("file-2", info.getAvatarFileId());
        assertEquals("cover-1", info.getCoverFileId());
        assertEquals("friends", info.getRelation());
        assertEquals("2004-05-17", info.getBirthDate());
        assertEquals("male", info.getGender());
        assertEquals("Xin chào", info.getBio());

        String update = JsonCodec.encode(ChatMessage.profileUpdate(null, null, "", "female", "hi", "cover-1"));
        ChatMessage upd = JsonCodec.decode(update);
        assertEquals("profile_update", upd.getType());
        assertEquals("", upd.getBirthDate());
        assertEquals("female", upd.getGender());
        assertEquals("hi", upd.getBio());
        assertEquals("cover-1", upd.getCoverFileId());
        assertFalse(update.contains("displayName"));

        assertEquals("cover-1", ChatMessage.profile("binh", "Bình", "file-2", "cover-1").getCoverFileId());
        String bare = JsonCodec.encode(ChatMessage.profileInfo("binh", "Bình", null, null, "none", null, null, null));
        for (String absent : new String[] {"birthDate", "gender", "bio", "coverFileId"}) {
            assertFalse(bare.contains(absent), absent);
        }
    }

    @Test void friendLineWithMaxDisplayNameAndFileIdFitsOneLine() {
        String line = JsonCodec.encode(ChatMessage.friend("a".repeat(32), "Ư".repeat(30), "f".repeat(64), "incoming"));
        assertTrue(Protocol.fitsLine(line));
    }

    @Test void copyPreservesNewSocialFields() {
        ChatMessage m = ChatMessage.searchResult("binh", "Bình", "file-1", "friends");
        m.setQuery("bi"); m.setAccept(true);
        ChatMessage copy = m.copy();
        assertEquals(JsonCodec.encode(m), JsonCodec.encode(copy));
        assertEquals("Bình", copy.getDisplayName());
        assertEquals("file-1", copy.getAvatarFileId());
        assertEquals("friends", copy.getRelation());
        assertEquals("bi", copy.getQuery());
        assertEquals(Boolean.TRUE, copy.getAccept());
    }

    @Test void groupManagementMessagesRoundTrip() throws Exception {
        ChatMessage add = JsonCodec.decode(JsonCodec.encode(ChatMessage.groupAdd("group:g1", List.of("binh", "chi"))));
        assertEquals("group_add", add.getType());
        assertEquals(MessageType.GROUP_ADD, add.messageType().orElseThrow());
        assertEquals("group:g1", add.getTo());
        assertEquals(List.of("binh", "chi"), add.getMembers());

        ChatMessage remove = JsonCodec.decode(JsonCodec.encode(ChatMessage.groupRemove("group:g1", "binh")));
        assertEquals("group_remove", remove.getType());
        assertEquals("group:g1", remove.getTo());
        assertEquals(List.of("binh"), remove.getMembers());

        ChatMessage leave = JsonCodec.decode(JsonCodec.encode(ChatMessage.groupLeave("group:g1")));
        assertEquals("group_leave", leave.getType());
        assertEquals("group:g1", leave.getTo());

        ChatMessage rename = JsonCodec.decode(JsonCodec.encode(ChatMessage.groupRename("group:g1", "Nhóm B")));
        assertEquals("group_rename", rename.getType());
        assertEquals("group:g1", rename.getTo());
        assertEquals("Nhóm B", rename.getGroupName());

        ChatMessage notice = JsonCodec.decode(JsonCodec.encode(ChatMessage.groupNotice("group:g1", "an đã rời nhóm")));
        assertEquals("group_notice", notice.getType());
        assertEquals("group:g1", notice.getTo());
        assertEquals("an đã rời nhóm", notice.getContent());
        assertNull(notice.getTimestamp());
    }

    @Test void fileListMessagesRoundTrip() throws Exception {
        ChatMessage req = JsonCodec.decode(JsonCodec.encode(ChatMessage.fileListRequest("group:g1")));
        assertEquals("file_list_request", req.getType());
        assertEquals(MessageType.FILE_LIST_REQUEST, req.messageType().orElseThrow());
        assertEquals("group:g1", req.getTo());

        ChatMessage info = JsonCodec.decode(JsonCodec.encode(
                ChatMessage.fileInfo("group:g1", "file-1", "ảnh.png", "image/png", 12L, "image", "an", 1700000000000L)));
        assertEquals("file_info", info.getType());
        assertEquals(MessageType.FILE_INFO, info.messageType().orElseThrow());
        assertEquals("group:g1", info.getTo());
        assertEquals("file-1", info.getFileId());
        assertEquals("ảnh.png", info.getFileName());
        assertEquals("image/png", info.getMime());
        assertEquals(12L, info.getSize());
        assertEquals("image", info.getKind());
        assertEquals("an", info.getFrom());
        assertEquals(1700000000000L, info.getTimestamp());

        ChatMessage end = JsonCodec.decode(JsonCodec.encode(ChatMessage.fileListEnd("group:g1")));
        assertEquals("file_list_end", end.getType());
        assertEquals(MessageType.FILE_LIST_END, end.messageType().orElseThrow());
        assertEquals("group:g1", end.getTo());
    }

    @Test void captionAndDeleteRoundTrip() throws Exception {
        ChatMessage start = ChatMessage.fileStart("file-1", "album:an", "a.png", "image/png", 12L, "image", "Đà Lạt");
        ChatMessage info = ChatMessage.fileInfo("album:an", "file-1", "a.png", "image/png", 12L, "image", "an", 1L,
                "Đà Lạt");
        for (ChatMessage sent : List.of(start, info)) {
            ChatMessage back = JsonCodec.decode(JsonCodec.encode(sent));
            assertEquals(sent.getType(), back.getType());
            assertEquals("file-1", back.getFileId());
            assertEquals("Đà Lạt", back.getCaption());
            assertEquals("Đà Lạt", back.copy().getCaption());
        }
        assertEquals("file_start", start.getType());
        assertEquals("file_info", info.getType());

        ChatMessage delete = JsonCodec.decode(JsonCodec.encode(ChatMessage.fileDelete("file-1")));
        assertEquals("file_delete", delete.getType());
        assertEquals(MessageType.FILE_DELETE, delete.messageType().orElseThrow());
        assertEquals("file-1", delete.getFileId());
        assertNull(delete.getCaption());

        ChatMessage deleted = JsonCodec.decode(JsonCodec.encode(ChatMessage.fileDeleted("file-1")));
        assertEquals("file_deleted", deleted.getType());
        assertEquals(MessageType.FILE_DELETED, deleted.messageType().orElseThrow());
        assertEquals("file-1", deleted.getFileId());
        assertFalse(JsonCodec.encode(ChatMessage.message("x")).contains("caption"));
    }

    @Test void groupInfoCarriesOwnerAndFitsLineLimit() throws Exception {
        List<String> members = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            members.add(String.format("u%019d", i)); // 20-character usernames
        }
        ChatMessage info = ChatMessage.groupInfo("group:g1", "N".repeat(50), members, members.get(0));
        String line = JsonCodec.encode(info);
        assertTrue(Protocol.fitsLine(line));

        ChatMessage back = JsonCodec.decode(line);
        assertEquals(members.get(0), back.getOwner());
        assertEquals(members, back.getMembers());
        assertEquals(members.get(0), info.copy().getOwner());
    }
}
