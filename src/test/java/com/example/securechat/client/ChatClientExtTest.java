package com.example.securechat.client;

import static org.junit.jupiter.api.Assertions.*;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.server.FriendStore;
import com.example.securechat.testsupport.ChatPeers;
import com.example.securechat.testsupport.ControlledTlsServer;
import com.example.securechat.testsupport.TestPng;
import com.example.securechat.testsupport.TestTls;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class ChatClientExtTest {
    @TempDir Path dir;

    @Test void sendToDmDelivered() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.sendTo("dm:an:binh", "Riêng tư");
            var message = binh.awaitType("message");
            assertEquals("Riêng tư", message.getContent());
            assertEquals("dm:an:binh", message.getTo());
        }
    }

    @Test void uploadAndDownloadMatchesBytes() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            byte[] bytes = new byte[300_000];
            new Random(42).nextBytes(bytes);
            Path input = Files.write(dir.resolve("input.bin"), bytes);
            String id = an.client.uploadFile("dm:an:binh", input, "file");
            assertEquals(id, binh.awaitType("message").getFileId());
            Path output = dir.resolve("nested/output.bin");
            assertEquals(output, binh.client.download(id, output).get(10, TimeUnit.SECONDS));
            assertArrayEquals(bytes, Files.readAllBytes(output));
            binh.assertNoMessage(m -> "file_chunk".equals(m.getType()) || "file_end".equals(m.getType()));
        }
    }

    @Test void downloadUnknownFileFails() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var peer = env.login("an");
            Path target = dir.resolve("missing.bin");
            var download = peer.client.download(UUID.randomUUID().toString(), target);
            var error = assertThrows(ExecutionException.class, () -> download.get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause().getMessage().contains("FILE_NOT_FOUND"));
            assertFalse(Files.exists(target));
        }
    }

    @Test void uploadTooLargeRejectedLocally() throws Exception {
        Path large = dir.resolve("large.bin");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(Protocol.MAX_FILE_BYTES + 1L);
        }
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var peer = env.login("an");
            var error = assertThrows(IllegalArgumentException.class,
                    () -> peer.client.uploadFile("lobby", large, "file"));
            assertEquals("File vượt quá 25 MB", error.getMessage());
            peer.client.send("Vẫn chat được");
            assertEquals("Vẫn chat được", peer.awaitType("message").getContent());
        }
    }

    @Test void uploadWithoutConversationRejectedLocally() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            var chi = env.login("chi");
            Path source = Files.write(dir.resolve("private.txt"), new byte[] {1, 2, 3});
            var error = assertThrows(NullPointerException.class, () -> an.client.uploadFile(null, source, "file"));
            assertEquals("conversationId is required; pass \"lobby\" to upload there", error.getMessage());
            chi.assertNoMessage(m -> "message".equals(m.getType()));
        }
    }

    @Test void pendingDownloadFailsOnClose() throws Exception {
        try (ControlledTlsServer server = new ControlledTlsServer(); ChatClient client = new ChatClient(TestTls.client())) {
            client.connect("localhost", server.port(), Protocol.CONNECT_TIMEOUT_MS);
            assertTrue(client.login("an", "unused".toCharArray()).getSuccess());
            var closed = new CountDownLatch(1);
            client.startReceiving(m -> fail("Unexpected download frame delivered to application: " + m), e -> closed.countDown());
            String firstId = UUID.randomUUID().toString(), secondId = UUID.randomUUID().toString();
            Path firstTarget = dir.resolve("pending-first.bin"), secondTarget = dir.resolve("pending-second.bin");
            var first = client.download(firstId, firstTarget);
            var second = client.download(secondId, secondTarget);
            assertEquals(firstId, server.awaitRequest("file_get").getFileId());
            assertEquals(secondId, server.awaitRequest("file_get").getFileId());
            assertFalse(first.isDone(), "Server holds the first response, so its future must still be pending");
            assertFalse(second.isDone(), "Server holds the second response, so its future must still be pending");
            assertTrue(Files.exists(firstTarget)); assertTrue(Files.exists(secondTarget));
            client.close();
            for (var future : java.util.List.of(first, second)) {
                var failure = assertThrows(ExecutionException.class, () -> future.get(3, TimeUnit.SECONDS));
                assertTrue(failure.getCause() instanceof java.io.IOException);
                assertTrue(failure.getCause().getMessage().contains("closed"));
            }
            assertFalse(Files.exists(firstTarget)); assertFalse(Files.exists(secondTarget));
            assertTrue(closed.await(3, TimeUnit.SECONDS), "Receive thread must observe the close");
        }
    }

    @Test void downloadNeverOverwritesAnExistingTarget() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var peer = env.login("an");
            byte[] original = "existing document".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Path target = Files.write(dir.resolve("existing.txt"), original);
            var download = peer.client.download(UUID.randomUUID().toString(), target);
            assertThrows(ExecutionException.class, () -> download.get(5, TimeUnit.SECONDS));
            assertArrayEquals(original, Files.readAllBytes(target));
            peer.client.sendTo("lobby", "sau khi từ chối ghi đè");
            assertEquals("sau khi từ chối ghi đè", peer.awaitType("message").getContent());
        }
    }

    @Test void unauthorizedDownloadFailsAndDeletesPartialTarget() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var chi = env.login("chi");
            Path source = Files.write(dir.resolve("private.txt"), new byte[] {1, 2, 3});
            String id = an.client.uploadFile("dm:an:binh", source, "file");
            an.await(m -> id.equals(m.getFileId()) && "message".equals(m.getType()));
            Path target = dir.resolve("denied.bin");
            var error = assertThrows(ExecutionException.class,
                    () -> chi.client.download(id, target).get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause().getMessage().contains("NOT_MEMBER"));
            assertFalse(Files.exists(target));
            chi.assertNoMessage(m -> "file_chunk".equals(m.getType()) || "file_end".equals(m.getType()));
        }
    }

    @Test void simultaneousUploadsFromOneClientRemainSeparate() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            byte[] bytes = new byte[100_000];
            new Random(41).nextBytes(bytes);
            Path first = Files.write(dir.resolve("first.bin"), bytes);
            Path second = Files.write(dir.resolve("second.bin"), bytes);
            var executor = Executors.newFixedThreadPool(2);
            var go = new CountDownLatch(1);
            try {
                var upload1 = executor.submit(() -> { go.await(); return an.client.uploadFile("dm:an:binh", first, "file"); });
                var upload2 = executor.submit(() -> { go.await(); return an.client.uploadFile("dm:an:binh", second, "file"); });
                go.countDown();
                String id1 = upload1.get(10, TimeUnit.SECONDS), id2 = upload2.get(10, TimeUnit.SECONDS);
                assertNotEquals(id1, id2);
                var seen = new java.util.HashSet<String>();
                seen.add(binh.awaitType("message").getFileId());
                seen.add(binh.awaitType("message").getFileId());
                assertEquals(java.util.Set.of(id1, id2), seen);
                Path output1 = dir.resolve("first-copy.bin"), output2 = dir.resolve("second-copy.bin");
                var download1 = binh.client.download(id1, output1);
                var download2 = binh.client.download(id2, output2);
                download1.get(10, TimeUnit.SECONDS); download2.get(10, TimeUnit.SECONDS);
                assertArrayEquals(bytes, Files.readAllBytes(output1));
                assertArrayEquals(bytes, Files.readAllBytes(output2));
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test void sendToRejectsAnOversizedLineLocally() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            var error = assertThrows(IllegalArgumentException.class,
                    () -> an.client.sendTo("dm:an:binh", "x".repeat(Protocol.MAX_LINE_BYTES)));
            assertEquals("Tin nhắn quá dài", error.getMessage());
            an.client.sendTo("lobby", "sau tin quá dài");
            assertEquals("sau tin quá dài", an.awaitType("message").getContent());
        }
    }

    @Test void searchUsersDeliversResultsThenEnd() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            an.client.searchUsers("binh");
            var hit = an.awaitType("search_result");
            assertEquals("binh", hit.getUsername());
            assertEquals("none", hit.getRelation());
            assertEquals("binh", an.awaitType("search_end").getQuery());
        }
    }

    @Test void friendRequestAndAcceptRoundTrip() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.sendFriendRequest("binh");
            var incoming = binh.await(m -> "friend".equals(m.getType()) && "an".equals(m.getUsername()));
            assertEquals("incoming", incoming.getRelation());
            var outgoing = an.await(m -> "friend".equals(m.getType()) && "binh".equals(m.getUsername()));
            assertEquals("outgoing", outgoing.getRelation());

            binh.client.respondFriendRequest("an", true);
            assertEquals("friends", an.await(m -> "friend".equals(m.getType())
                    && "binh".equals(m.getUsername()) && "friends".equals(m.getRelation())).getRelation());
            assertEquals("friends", binh.await(m -> "friend".equals(m.getType())
                    && "an".equals(m.getUsername()) && "friends".equals(m.getRelation())).getRelation());
            // Friendship now lets a direct message through.
            an.client.sendTo("dm:an:binh", "Xin chào");
            assertEquals("Xin chào", binh.awaitType("message").getContent());
        }
    }

    @Test void uploadAvatarAndUpdateProfileReachFriendWhoCanDownload() throws Exception {
        try (ChatPeers env = ChatPeers.withFriends(dir.resolve("data"), "an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            byte[] png = TestPng.bytes(4_000);
            Path source = Files.write(dir.resolve("avatar.png"), png);
            String fileId = an.client.uploadAvatar(source);
            assertTrue(com.example.securechat.model.ConversationIds.isValidFileId(fileId));
            an.client.updateProfile("An Nguyễn", fileId);
            var profile = binh.await(m -> "profile".equals(m.getType()) && "an".equals(m.getUsername()));
            assertEquals("An Nguyễn", profile.getDisplayName());
            assertEquals(fileId, profile.getAvatarFileId());
            Path output = dir.resolve("friend-avatar.png");
            assertEquals(output, binh.client.download(fileId, output).get(10, TimeUnit.SECONDS));
            assertArrayEquals(png, Files.readAllBytes(output));
        }
    }

    @Test void registeredUserCanUploadAvatarAndUpdateProfileInTheSameSession() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var dung = env.register("dung", "Dung@123");
            Path source = Files.write(dir.resolve("dung.png"), TestPng.bytes(4_000));
            String fileId = dung.client.uploadAvatar(source);
            dung.client.updateProfile("Dũng", fileId);
            var own = dung.await(m -> "profile".equals(m.getType()) && "dung".equals(m.getUsername())
                    && "Dũng".equals(m.getDisplayName()));
            assertEquals(fileId, own.getAvatarFileId());
        }
    }

    @Test void uploadAvatarRejectsOversizedFileLocally() throws Exception {
        Path large = Files.write(dir.resolve("big.png"), new byte[262_144 + 1]);
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            assertThrows(IllegalArgumentException.class, () -> an.client.uploadAvatar(large));
            // Nothing was sent, so the connection still works and no avatar_too_large came back.
            an.client.sendTo("lobby", "vẫn kết nối");
            assertEquals("vẫn kết nối", an.awaitType("message").getContent());
        }
    }

    @Test void avatarKindIsRejectedOutsideAnAvatarConversation() throws Exception {
        Path file = Files.write(dir.resolve("a.png"), new byte[] {1, 2, 3});
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            assertThrows(IllegalArgumentException.class, () -> an.client.uploadFile("lobby", file, "avatar"));
        }
    }

    @Test void registerWaitsForRegisterResult() throws Exception {
        try (ControlledTlsServer server = new ControlledTlsServer(); ChatClient client = new ChatClient(TestTls.client())) {
            client.connect("localhost", server.port(), Protocol.CONNECT_TIMEOUT_MS);
            assertTrue(client.register("dung", "Dung@123".toCharArray()).getSuccess());
        }
    }

    /** Starts a server whose friends.json makes each consecutive pair of names friends. */
    private ChatPeers peersWithFriendPairs(String... pairs) throws Exception {
        Path data = dir.resolve("data");
        FriendStore store = new FriendStore(data.resolve("friends.json"));
        for (int i = 0; i < pairs.length; i += 2) store.makeFriends(pairs[i], pairs[i + 1]);
        return new ChatPeers(data);
    }

    @Test void removeFriendEndsDm() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.removeFriend("binh");
            an.await(m -> "friend".equals(m.getType()) && "binh".equals(m.getUsername())
                    && "none".equals(m.getRelation()));
            binh.await(m -> "friend".equals(m.getType()) && "an".equals(m.getUsername())
                    && "none".equals(m.getRelation()));
            an.client.sendTo("dm:an:binh", "Còn đó không?");
            assertEquals("NOT_FRIENDS", an.awaitType("error").getContent());
        }
    }

    @Test void addGroupMembersReachesEveryMember() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh", "an", "chi")) {
            var an = env.login("an");
            var binh = env.login("binh");
            var chi = env.login("chi");
            an.client.createGroup("Nhóm ba người", List.of("binh"));
            String groupId = an.awaitType("group_info").getTo();
            binh.await(m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo()));
            an.client.addGroupMembers(groupId, List.of("chi"));
            for (var peer : List.of(an, binh, chi)) {
                var info = peer.await(m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo())
                        && m.getMembers().contains("chi"));
                assertEquals(List.of("an", "binh", "chi"), info.getMembers());
                assertEquals("an", info.getOwner());
            }
        }
    }

    @Test void requestFileListReturnsSharedImageThenEnd() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.createGroup("Nhóm ảnh", List.of("binh"));
            String groupId = an.awaitType("group_info").getTo();
            Path image = Files.write(dir.resolve("photo.png"), TestPng.bytes(4_000));
            String fileId = an.client.uploadFile(groupId, image, "image");
            binh.await(m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
            binh.client.requestFileList(groupId);
            // Collect every line up to file_list_end so a stray extra file_info cannot be skipped silently.
            List<ChatMessage> listed = new ArrayList<>();
            ChatMessage line;
            while (!"file_list_end".equals((line = binh.await(m -> "file_info".equals(m.getType())
                    || "file_list_end".equals(m.getType()))).getType())) {
                listed.add(line);
            }
            assertEquals(1, listed.size());
            assertEquals(fileId, listed.get(0).getFileId());
            assertEquals("image", listed.get(0).getKind());
            assertEquals(groupId, listed.get(0).getTo());
            assertEquals(groupId, line.getTo());
        }
    }

    @Test void leaveGroupSendsLeaverGroupInfoWithoutSelf() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.createGroup("Nhóm rời", List.of("binh"));
            String groupId = binh.await(m -> "group_info".equals(m.getType())).getTo();
            binh.client.leaveGroup(groupId);
            var info = binh.await(m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo())
                    && !m.getMembers().contains("binh"));
            assertEquals(List.of("an"), info.getMembers());
            assertEquals("an", info.getOwner());
        }
    }

    @Test void removeAndRenameGroupReachServer() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.createGroup("Nhóm cũ", List.of("binh"));
            String groupId = binh.await(m -> "group_info".equals(m.getType())).getTo();
            an.client.renameGroup(groupId, "Nhóm mới");
            assertEquals("Nhóm mới", binh.await(m -> "group_info".equals(m.getType())
                    && "Nhóm mới".equals(m.getGroupName())).getGroupName());
            an.client.removeGroupMember(groupId, "binh");
            // The removed member gets one last group_info that no longer lists them.
            var info = binh.await(m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo())
                    && !m.getMembers().contains("binh"));
            assertEquals(List.of("an"), info.getMembers());
        }
    }

    @Test void profileRequestRoundTrip() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            an.client.updateProfile("An Nguyễn", null, "2004-05-17", "female", "Xin chào", null);
            an.await(m -> "profile".equals(m.getType()) && "An Nguyễn".equals(m.getDisplayName()));
            binh.client.requestProfile("an");
            var info = binh.awaitType("profile_info");
            assertEquals("an", info.getUsername());
            assertEquals("An Nguyễn", info.getDisplayName());
            assertEquals("friends", info.getRelation());
            assertEquals("2004-05-17", info.getBirthDate());
            assertEquals("female", info.getGender());
            assertEquals("Xin chào", info.getBio());
        }
    }

    @Test void albumPhotoUploadListAndDelete() throws Exception {
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            Path photo = Files.write(dir.resolve("photo.png"), TestPng.bytes(4_000));
            String fileId = an.client.uploadAlbumPhoto(photo, "Đà Lạt");
            an.await(m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
            an.client.requestFileList("album:an");
            var entry = an.awaitType("file_info");
            assertEquals(fileId, entry.getFileId());
            assertEquals("album:an", entry.getTo());
            assertEquals("image", entry.getKind());
            assertEquals("Đà Lạt", entry.getCaption());
            an.awaitType("file_list_end");
            an.client.deletePhoto(fileId);
            assertEquals(fileId, an.awaitType("file_deleted").getFileId());
        }
    }

    @Test void coverUploadAndProfileUpdate() throws Exception {
        try (ChatPeers env = peersWithFriendPairs("an", "binh")) {
            var an = env.login("an");
            var binh = env.login("binh");
            Path cover = Files.write(dir.resolve("cover.png"), TestPng.bytes(960, 320, 4_000));
            String coverId = an.client.uploadCover(cover);
            an.client.updateProfile(null, null, null, null, null, coverId);
            var profile = binh.await(m -> "profile".equals(m.getType()) && "an".equals(m.getUsername())
                    && coverId.equals(m.getCoverFileId()));
            assertEquals(coverId, profile.getCoverFileId());
        }
    }

    @Test void albumPhotoOverTenMegabytesRejectedLocally() throws Exception {
        Path large = dir.resolve("large.jpg");
        try (RandomAccessFile file = new RandomAccessFile(large.toFile(), "rw")) {
            file.setLength(ChatClient.MAX_ALBUM_BYTES + 1L);
        }
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            var error = assertThrows(IllegalArgumentException.class, () -> an.client.uploadAlbumPhoto(large, null));
            assertEquals("Ảnh vượt quá 10 MB", error.getMessage());
            // A sent file_start would be answered with an error before this later line is echoed.
            an.client.sendTo("lobby", "vẫn kết nối");
            var next = an.await(m -> "error".equals(m.getType()) || "message".equals(m.getType()));
            assertEquals("vẫn kết nối", next.getContent());
        }
    }

    @Test void coverKindIsRejectedOutsideAnAvatarConversationAndWhenTooLarge() throws Exception {
        Path small = Files.write(dir.resolve("c.png"), new byte[] {1, 2, 3});
        Path large = Files.write(dir.resolve("big-cover.png"), new byte[512 * 1024 + 1]);
        try (ChatPeers env = new ChatPeers(dir.resolve("data"))) {
            var an = env.login("an");
            assertThrows(IllegalArgumentException.class, () -> an.client.uploadFile("lobby", small, "cover"));
            assertThrows(IllegalArgumentException.class, () -> an.client.uploadCover(large));
            an.client.sendTo("lobby", "vẫn kết nối");
            var next = an.await(m -> "error".equals(m.getType()) || "message".equals(m.getType()));
            assertEquals("vẫn kết nối", next.getContent());
        }
    }
}
