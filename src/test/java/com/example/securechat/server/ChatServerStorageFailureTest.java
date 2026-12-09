package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.RawTlsClient;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** What clients and the operator see when the server cannot store or read something. */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ChatServerStorageFailureTest extends ServerFeatureTestSupport {
    private static final String DM = "dm:an:binh";
    private static final byte[] BYTES = {7, 8, 9};

    private LogCapture log;

    @BeforeEach void captureLog() {
        log = LogCapture.attach(ChatServer.LOG);
    }

    @AfterEach void releaseLog() {
        log.detach();
    }

    @Test void unstoredMessageIsReportedAndTheSenderStaysConnected() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        Path history = blockHistory(DM);

        an.send(ChatMessage.messageTo(DM, "không lưu được"));

        assertEquals(DM, error(an, "MESSAGE_NOT_SAVED").getTo());
        assertNoMessage(binh, m -> "message".equals(m.getType()));
        an.send(ChatMessage.message("vẫn online"));
        message(an, "vẫn online");
        assertWarned("Message not stored", history.getFileName().toString());
        assertFalse(log.contains("không lưu được"), log.messages().toString());
    }

    @Test void uploadWhoseMessageCannotBeStoredIsNotKept() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        Path history = blockHistory(DM);
        String id = startUpload(an, DM);

        an.send(ChatMessage.fileEnd(id));

        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        an.send(ChatMessage.fileListRequest(DM));
        assertEquals("file_list_end",
                await(an, m -> m.getType().startsWith("file_info") || "file_list_end".equals(m.getType())).getType());
        assertFalse(Files.exists(stored(id, ".bin")));
        assertFalse(Files.exists(stored(id, ".json")));
        assertNoMessage(binh, m -> "message".equals(m.getType()));
        assertWarned("File upload failed", history.getFileName().toString());
    }

    @Test void failureToRemoveAnUnpublishedUploadIsLogged() throws Exception {
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        blockHistory(DM);
        String id = startUpload(an, DM);

        // Holding the history stops the server between storing the file and publishing its message.
        synchronized (server.history()) {
            an.send(ChatMessage.fileEnd(id));
            awaitFile(stored(id, ".json"));
            // A damaged entry cannot be read back, so it cannot be removed either.
            Files.writeString(stored(id, ".json"), "{");
        }

        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        assertWarned("Unpublished file " + id + " not removed", "Exception");
    }

    @Test void unreadableFileEntryIsLogged() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = startUpload(an, "lobby");
        an.send(ChatMessage.fileEnd(id));
        await(an, m -> id.equals(m.getFileId()));
        Files.writeString(stored(id, ".json"), "{");

        an.send(ChatMessage.fileGet(id));

        assertEquals(id, error(an, "FILE_NOT_FOUND").getFileId());
        assertWarned("File lookup failed", "Exception: ");
    }

    @Test void refusedUploadIsNotLoggedAsAStorageFailure() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "short.bin", "application/octet-stream", BYTES.length + 1, "file"));
        an.send(ChatMessage.fileChunk(id, 0, Base64.getEncoder().encodeToString(BYTES)));

        an.send(ChatMessage.fileEnd(id));

        // The server logs before it replies, so a warning would be here by now.
        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        assertFalse(log.contains("File upload failed"), log.messages().toString());
    }

    @Test void unreadableEntryAtUploadStartIsLogged() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        Files.writeString(stored(id, ".json"), "{");

        an.send(ChatMessage.fileStart(id, "lobby", "data.bin", "application/octet-stream", BYTES.length, "file"));

        assertEquals(id, error(an, "FILE_INVALID").getFileId());
        assertWarned("File upload start failed", "Exception: ");
    }

    /** A Windows lock makes writes and reads through every other handle fail. */
    @Test @EnabledOnOs(OS.WINDOWS) void failedChunkWriteIsLogged() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "data.bin", "application/octet-stream", BYTES.length, "file"));
        awaitExists(stored(id, ".part"));

        try (FileChannel channel = FileChannel.open(stored(id, ".part"), StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            an.send(ChatMessage.fileChunk(id, 0, Base64.getEncoder().encodeToString(BYTES)));

            assertEquals(id, error(an, "FILE_INVALID").getFileId());
        }
        assertWarned("File chunk failed", "IOException: ");
    }

    @Test @EnabledOnOs(OS.WINDOWS) void failedDownloadReadIsLogged() throws Exception {
        RawTlsClient an = loginReady("an");
        String id = startUpload(an, "lobby");
        an.send(ChatMessage.fileEnd(id));
        await(an, m -> id.equals(m.getFileId()));

        try (FileChannel channel = FileChannel.open(stored(id, ".bin"), StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            an.send(ChatMessage.fileGet(id));

            assertEquals(id, error(an, "FILE_INVALID").getFileId());
        }
        assertWarned("File download failed", "IOException: ");
    }

    @Test void refusedStartAndChunkAreNotLoggedAsStorageFailures() throws Exception {
        RawTlsClient an = loginReady("an");
        String stored = startUpload(an, "lobby");
        an.send(ChatMessage.fileEnd(stored));
        await(an, m -> stored.equals(m.getFileId()));

        // An id that is already taken.
        an.send(ChatMessage.fileStart(stored, "lobby", "data.bin", "application/octet-stream", 3, "file"));
        error(an, "FILE_INVALID");
        // A chunk out of order.
        String id = UUID.randomUUID().toString();
        an.send(ChatMessage.fileStart(id, "lobby", "data.bin", "application/octet-stream", 3, "file"));
        an.send(ChatMessage.fileChunk(id, 1, Base64.getEncoder().encodeToString(BYTES)));
        error(an, "FILE_INVALID");

        assertFalse(log.contains("failed"), log.messages().toString());
    }

    private static void awaitExists(Path file) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!Files.exists(file)) {
            assertTrue(System.nanoTime() < deadline, "Not created: " + file);
            Thread.sleep(10);
        }
    }

    /** A directory where the history file belongs makes every append to the conversation fail. */
    private Path blockHistory(String conversationId) throws IOException {
        return Files.createDirectory(new JsonHistoryData(dataDir.resolve("history")).fileFor(conversationId));
    }

    /** Sends the start and the content of a small file; the caller sends the end. */
    private String startUpload(RawTlsClient client, String conversation) throws Exception {
        String id = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(id, conversation, "data.bin", "application/octet-stream", BYTES.length,
                "file"));
        client.send(ChatMessage.fileChunk(id, 0, Base64.getEncoder().encodeToString(BYTES)));
        return id;
    }

    private Path stored(String id, String suffix) {
        return dataDir.resolve("files").resolve(id + suffix);
    }

    private static void awaitFile(Path file) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        // Not just present: the entry is complete once it ends the object.
        while (!Files.isRegularFile(file) || !Files.readString(file).endsWith("}")) {
            assertTrue(System.nanoTime() < deadline, "Not written: " + file);
            Thread.sleep(10);
        }
    }

    /** Waits for one warning holding both fragments, because the server logs on its own thread. */
    private void assertWarned(String first, String second) throws InterruptedException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (log.messages().stream().noneMatch(line -> line.contains(first) && line.contains(second))) {
            assertTrue(System.nanoTime() < deadline, "No warning '" + first + "' in " + log.messages());
            Thread.sleep(10);
        }
    }
}
