package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.RawTlsClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerFileTest extends ServerFeatureTestSupport {
    @Test void uploadThenDownloadRoundTrip() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        byte[] original = bytes(100_000);
        String fileId = upload(an, "dm:an:binh", original);
        ChatMessage sender = fileMessage(an, fileId), receiver = fileMessage(binh, fileId);
        assertEquals("file", sender.getKind());
        assertEquals("an", receiver.getFrom());
        assertEquals("dm:an:binh", receiver.getTo());
        assertEquals(clock.millis(), receiver.getTimestamp());
        assertEquals((long) original.length, receiver.getSize());
        binh.send(ChatMessage.fileGet(fileId));
        assertArrayEquals(original, download(binh, fileId));
        chi.send(ChatMessage.fileGet(fileId));
        assertEquals(fileId, error(chi, "NOT_MEMBER").getFileId());
        assertNoMessage(chi, m -> "file_chunk".equals(m.getType()) || "message".equals(m.getType()));
    }

    @Test void fileListForGroupMember() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.groupCreate("Nhóm file", List.of("binh")));
        String groupId = await(an, m -> "group_info".equals(m.getType())).getTo();
        String first = upload(an, groupId, bytes(10));
        fileMessage(an, first);
        String second = upload(an, groupId, bytes(20));
        fileMessage(an, second);
        String dmFile = upload(an, "dm:an:binh", bytes(30));
        fileMessage(an, dmFile);
        binh.send(ChatMessage.fileListRequest(groupId));
        Set<String> listed = new HashSet<>();
        ChatMessage info;
        while ("file_info".equals((info = await(binh, m -> "file_info".equals(m.getType())
                || "file_list_end".equals(m.getType()))).getType())) {
            assertEquals(groupId, info.getTo());
            assertEquals("an", info.getFrom());
            assertEquals("data.bin", info.getFileName());
            assertEquals("file", info.getKind());
            assertNotNull(info.getTimestamp());
            listed.add(info.getFileId());
        }
        assertEquals(groupId, info.getTo());
        assertEquals(Set.of(first, second), listed);
        binh.send(ChatMessage.fileListRequest("dm:an:binh"));
        assertEquals(dmFile, await(binh, m -> "file_info".equals(m.getType())).getFileId());
        assertEquals("dm:an:binh", await(binh, m -> "file_list_end".equals(m.getType())).getTo());
    }

    @Test void fileListDeniedForNonMember() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.groupCreate("Nhóm kín", List.of("binh")));
        String groupId = await(an, m -> "group_info".equals(m.getType())).getTo();
        fileMessage(an, upload(an, groupId, bytes(10)));
        chi.send(ChatMessage.fileListRequest(groupId));
        error(chi, "NOT_MEMBER");
        chi.send(ChatMessage.fileListRequest("dm:an:binh"));
        error(chi, "NOT_MEMBER");
        assertNoMessage(chi, m -> "file_info".equals(m.getType()) || "file_list_end".equals(m.getType()));
    }

    @Test void uploadFinishedAfterRemovalIsRejectedAndNotPublished() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh"), chi = loginReady("chi");
        befriend(an, "an", binh, "binh");
        befriend(an, "an", chi, "chi");
        an.send(ChatMessage.groupCreate("Nhóm", List.of("binh", "chi")));
        String groupId = await(an, m -> "group_info".equals(m.getType())).getTo();
        await(binh, m -> "group_info".equals(m.getType()));
        await(chi, m -> "group_info".equals(m.getType()));
        // The upload starts while binh is still a member...
        byte[] data = bytes(10);
        String fileId = UUID.randomUUID().toString();
        binh.send(ChatMessage.fileStart(fileId, groupId, "data.bin", "application/octet-stream", data.length, "file"));
        // A reply on binh's own connection proves the server has handled file_start (and let binh in).
        binh.send(ChatMessage.historyRequest(groupId));
        await(binh, m -> "history_end".equals(m.getType()));
        // ...the owner removes binh before it finishes...
        an.send(ChatMessage.groupRemove(groupId, "binh"));
        await(binh, m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo()) && m.getMembers() != null
                && !m.getMembers().contains("binh"));
        await(chi, m -> "group_notice".equals(m.getType()) && m.getContent().contains("đã xóa binh khỏi nhóm"));
        // ...and the remaining chunks and file_end must not publish anything.
        sendChunk(binh, fileId, 0, data);
        binh.send(ChatMessage.fileEnd(fileId));
        assertNoMessage(chi, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        assertNoMessage(an, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));
        assertEquals(fileId, error(binh, "NOT_MEMBER").getFileId());
        assertNoParts();
        an.send(ChatMessage.fileListRequest(groupId));
        ChatMessage listed;
        while (!"file_list_end".equals((listed = await(an, m -> "file_info".equals(m.getType())
                || "file_list_end".equals(m.getType()))).getType())) {
            fail("The rejected upload must not be listed: " + listed.getFileId());
        }
    }

    @Test void fileListRejectsLobbyAndAvatar() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.fileListRequest("lobby"));
        error(an, "UNKNOWN_CONVERSATION");
        an.send(ChatMessage.fileListRequest("avatar:an"));
        error(an, "UNKNOWN_CONVERSATION");
        an.send(ChatMessage.fileListRequest("group:" + UUID.randomUUID()));
        error(an, "UNKNOWN_CONVERSATION");
        an.send(ChatMessage.fileListRequest(null));
        error(an, "UNKNOWN_CONVERSATION");
        assertNoMessage(an, m -> "file_info".equals(m.getType()) || "file_list_end".equals(m.getType()));
    }

    @Test void oversizeDeclaredRejectedAndConnectionRemainsUsable() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "large.bin", "application/octet-stream",
                Protocol.MAX_FILE_BYTES + 1L, "file"));
        assertEquals(id, error(an, "FILE_TOO_LARGE").getFileId());
        an.send(ChatMessage.message("sau lỗi quá lớn"));
        message(an, "sau lỗi quá lớn");
    }

    @Test void wrongTotalRejectedAndCleaned() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "wrong.bin", "application/octet-stream", 5000, "file"));
        sendChunk(an, id, 0, bytes(2048));
        sendChunk(an, id, 1, bytes(952));
        an.send(ChatMessage.fileEnd(id));
        error(an, "FILE_INVALID");
        assertNoParts();
        an.send(ChatMessage.message("sau lỗi thiếu byte"));
        message(an, "sau lỗi thiếu byte");
    }

    @Test void disconnectMidUploadCleansUp() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "partial.bin", "application/octet-stream", 5000, "file"));
        sendChunk(an, id, 0, bytes(2048));
        // An echo proves the preceding upload messages were processed before disconnecting.
        an.send(ChatMessage.message("upload đang dở"));
        message(an, "upload đang dở");
        an.close();
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (hasParts() && System.nanoTime() < deadline) Thread.sleep(10);
        assertNoParts();
    }

    @Test void malformedAndOutOfOrderChunksAbortAndAllowRetry() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "bad.bin", "application/octet-stream", 10, "file"));
        an.send(ChatMessage.fileChunk(id, 0, "%%%"));
        error(an, "FILE_INVALID"); assertNoParts();
        String second = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(second, "lobby", "order.bin", "application/octet-stream", 10, "file"));
        sendChunk(an, second, 1, bytes(10));
        error(an, "FILE_INVALID"); assertNoParts();
        String third = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(third, "lobby", "over.bin", "application/octet-stream", 5, "file"));
        sendChunk(an, third, 0, bytes(6));
        error(an, "FILE_INVALID"); assertNoParts();
        String valid = upload(an, "lobby", bytes(10));
        assertEquals(valid, fileMessage(an, valid).getFileId());
    }

    @Test void unauthorizedUploadAndInvalidFileIdsAreRejected() throws Exception {
        RawTlsClient chi = loginReady("chi");
        chi.send(ChatMessage.fileStart(UUID.randomUUID().toString(), "dm:an:binh", "secret.bin",
                "application/octet-stream", 10, "file"));
        error(chi, "NOT_MEMBER");
        chi.send(ChatMessage.fileStart("../../outside", "lobby", "bad.bin", "application/octet-stream", 10, "file"));
        error(chi, "FILE_INVALID");
        chi.send(ChatMessage.fileGet(UUID.randomUUID().toString()));
        error(chi, "FILE_NOT_FOUND");
        assertNoParts();
    }

    @Test void rejectedUploadGetsOneError() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        // an and binh are not friends, so the start is refused while the client is already streaming.
        an.send(ChatMessage.fileStart(id, "dm:an:binh", "data.bin", "application/octet-stream",
                50L * Protocol.FILE_CHUNK_BYTES, "file"));
        for (int i = 0; i < 50; i++) sendChunk(an, id, i, bytes(Protocol.FILE_CHUNK_BYTES));
        an.send(ChatMessage.fileEnd(id));
        assertEquals(id, error(an, "NOT_FRIENDS").getFileId());
        assertNoErrorBeforeHistoryReply(an);
        // file_end closed the rejected stream, so the id is unknown again.
        an.send(ChatMessage.fileEnd(id));
        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        assertNoParts();
    }

    @Test void abortedUploadGetsOneError() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "order.bin", "application/octet-stream",
                21L * Protocol.FILE_CHUNK_BYTES, "file"));
        sendChunk(an, id, 1, bytes(Protocol.FILE_CHUNK_BYTES));
        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        for (int i = 0; i < 20; i++) sendChunk(an, id, i, bytes(Protocol.FILE_CHUNK_BYTES));
        an.send(ChatMessage.fileEnd(id));
        assertNoErrorBeforeHistoryReply(an);
        assertNoParts();
        String valid = upload(an, "lobby", bytes(10));
        assertEquals(valid, fileMessage(an, valid).getFileId());
    }

    @Test void downloadDoesNotStarveChat() throws Exception {
        restartServer(16);
        RawTlsClient an = loginReady("an"), binh = connectSlow();
        login(binh, "binh"); ready(binh, "binh");
        byte[] original = bytes(2 * 1024 * 1024);
        String id = upload(an, "lobby", original);
        fileMessage(an, id); fileMessage(binh, id);
        binh.send(ChatMessage.fileGet(id));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch downloadStarted = new CountDownLatch(1);
        try {
            Future<DownloadWithChat> receiving = executor.submit(() -> {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Set<String> chats = new HashSet<>();
                int index = 0;
                boolean ended = false;
                boolean chatBeforeEnd = false;
                while (!ended || chats.size() < 20) {
                    ChatMessage next = binh.read(Duration.ofSeconds(20));
                    assertNotNull(next, "Download disconnected a slow chat client");
                    if ("file_chunk".equals(next.getType()) && id.equals(next.getFileId())) {
                        assertEquals(index++, next.getIndex());
                        out.writeBytes(Base64.getDecoder().decode(next.getData()));
                        downloadStarted.countDown();
                        Thread.sleep(1);
                    } else if ("file_end".equals(next.getType()) && id.equals(next.getFileId())) {
                        ended = true;
                    } else if ("message".equals(next.getType()) && next.getContent().startsWith("during-")) {
                        chats.add(next.getContent());
                        if (!ended) chatBeforeEnd = true;
                    }
                }
                return new DownloadWithChat(out.toByteArray(), chats.size(), chatBeforeEnd);
            });
            assertTrue(downloadStarted.await(8, TimeUnit.SECONDS), "Download must start before concurrent chat is sent");
            for (int i = 0; i < 20; i++) {
                an.send(ChatMessage.message("during-" + i));
                message(an, "during-" + i);
                Thread.sleep(15);
            }
            DownloadWithChat result = receiving.get(40, TimeUnit.SECONDS);
            assertArrayEquals(original, result.bytes());
            assertEquals(20, result.chatCount());
            assertTrue(result.chatBeforeEnd(), "Chat must arrive while the file download is in progress");
            binh.send(ChatMessage.message("vẫn online"));
            message(binh, "vẫn online");
        } finally {
            executor.shutdownNow();
        }
    }

    private record DownloadWithChat(byte[] bytes, int chatCount, boolean chatBeforeEnd) { }

    /** Replies keep request order, so any error for the earlier lines would arrive before the history reply. */
    private void assertNoErrorBeforeHistoryReply(RawTlsClient client) throws Exception {
        client.send(ChatMessage.historyRequest("lobby"));
        ChatMessage next = await(client, m -> "error".equals(m.getType()) || "history_end".equals(m.getType()));
        assertEquals("history_end", next.getType(), "Unexpected extra error: " + next.getContent());
    }

    private String upload(RawTlsClient client, String conversation, byte[] data) throws Exception {
        String id = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(id, conversation, "data.bin", "application/octet-stream", data.length, "file"));
        for (int offset = 0, index = 0; offset < data.length; offset += Protocol.FILE_CHUNK_BYTES, index++)
            sendChunk(client, id, index, Arrays.copyOfRange(data, offset, Math.min(data.length, offset + Protocol.FILE_CHUNK_BYTES)));
        client.send(ChatMessage.fileEnd(id));
        return id;
    }

    private void sendChunk(RawTlsClient client, String id, int index, byte[] data) throws Exception {
        client.send(ChatMessage.fileChunk(id, index, Base64.getEncoder().encodeToString(data)));
    }

    private ChatMessage fileMessage(RawTlsClient client, String id) throws Exception {
        return await(client, m -> "message".equals(m.getType()) && id.equals(m.getFileId()));
    }

    private byte[] download(RawTlsClient client, String id) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int index = 0;
        while (true) {
            ChatMessage m = await(client, next -> id.equals(next.getFileId()));
            if ("file_end".equals(m.getType())) return out.toByteArray();
            assertEquals("file_chunk", m.getType());
            assertEquals(index++, m.getIndex());
            byte[] chunk = Base64.getDecoder().decode(m.getData());
            assertTrue(chunk.length <= Protocol.FILE_CHUNK_BYTES);
            out.writeBytes(chunk);
        }
    }

    private byte[] bytes(int length) {
        byte[] data = new byte[length];
        new Random(84).nextBytes(data);
        return data;
    }

    private boolean hasParts() throws Exception {
        if (!Files.exists(dataDir.resolve("files"))) return false;
        try (var paths = Files.list(dataDir.resolve("files"))) {
            return paths.anyMatch(p -> p.getFileName().toString().endsWith(".part"));
        }
    }

    private void assertNoParts() throws Exception {
        assertFalse(hasParts(), "Partial uploads must be removed");
    }
}
