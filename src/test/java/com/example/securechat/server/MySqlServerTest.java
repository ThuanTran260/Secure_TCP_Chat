package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.MySqlTestDb;
import com.example.securechat.testsupport.RawTlsClient;
import com.example.securechat.testsupport.TestPng;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** The server on MySQL storage: everything a client did is still there after a restart. */
@Timeout(value = 60, unit = TimeUnit.SECONDS)
@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlServerTest extends ServerFeatureTestSupport {
    /** Stays open across server restarts, as one database connection owner. */
    private static Database db;
    private Storage storage;
    /** How the next server's message inserts run. */
    private MySqlHistoryData.Commit historyCommit = Database::inTransaction;

    @BeforeAll static void openDatabase() throws IOException {
        db = MySqlTestDb.open();
    }

    @AfterAll static void closeDatabase() {
        if (db != null) db.close();
    }

    @Override @BeforeEach void startServer() throws Exception {
        MySqlTestDb.reset(db);
        UserStore accounts = UserStore.open(new MySqlUserData(db));
        for (String[] account : new String[][] {{"an", "An@12345"}, {"binh", "Binh@12345"}, {"chi", "Chi@12345"}}) {
            assertEquals(UserStore.RegisterOutcome.CREATED,
                    accounts.register(account[0], PasswordHasher.hash(account[1].toCharArray(), 1000)));
        }
        restartServer(Protocol.DEFAULT_SEND_QUEUE_CAPACITY);
    }

    @Override void restartServer(int capacity) throws Exception {
        if (server != null) server.stop();
        if (storage != null) storage.close();
        storage = Storage.mysql(db, dataDir, () -> {}, historyCommit);
        server = new ChatServer(serverCtx, storage, 0,
                new ServerOptions(Duration.ofSeconds(5), capacity, LoginThrottle.defaults(), dataDir), clock);
        port = server.start();
    }

    @Override @AfterEach void cleanup() {
        super.cleanup();
        if (storage != null) storage.close();
    }

    @Test void registerFriendDmGroupFileSurviveRestart() throws Exception {
        RawTlsClient dung = connect();
        dung.send(ChatMessage.register("dung", "Dung@123".toCharArray()));
        assertTrue(await(dung, m -> "register_result".equals(m.getType())).getSuccess());
        ready(dung, "dung");

        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        an.send(ChatMessage.messageTo("dm:an:binh", "tin riêng"));
        message(binh, "tin riêng");

        an.send(ChatMessage.groupCreate("Nhóm A", List.of("binh")));
        String groupId = await(an, m -> "group_info".equals(m.getType())).getTo();
        await(binh, m -> "group_info".equals(m.getType()));
        an.send(ChatMessage.messageTo(groupId, "chào nhóm"));
        message(binh, "chào nhóm");

        byte[] picture = TestPng.bytes(100_000);
        String fileId = upload(an, groupId, picture);
        await(binh, m -> "message".equals(m.getType()) && fileId.equals(m.getFileId()));

        for (RawTlsClient client : clients) client.close();
        restartServer(Protocol.DEFAULT_SEND_QUEUE_CAPACITY);

        RawTlsClient binhAgain = connect();
        login(binhAgain, "binh");
        List<ChatMessage> snapshot = until(binhAgain,
                m -> "system".equals(m.getType()) && "binh đã tham gia".equals(m.getContent()));
        assertTrue(snapshot.stream().anyMatch(m -> "friend".equals(m.getType()) && "an".equals(m.getUsername())
                && "friends".equals(m.getRelation())), "friendship with an");
        ChatMessage group = snapshot.stream()
                .filter(m -> "group_info".equals(m.getType()) && groupId.equals(m.getTo()))
                .findFirst().orElseThrow(() -> new AssertionError("group_info missing"));
        assertEquals("Nhóm A", group.getGroupName());
        assertEquals("an", group.getOwner());
        assertEquals(List.of("an", "binh"), group.getMembers().stream().sorted().toList());

        binhAgain.send(ChatMessage.historyRequest("dm:an:binh"));
        ChatMessage direct = message(binhAgain, "tin riêng");
        assertEquals("an", direct.getFrom());
        assertEquals(clock.millis(), direct.getTimestamp());
        assertTrue(direct.getHistory());
        await(binhAgain, m -> "history_end".equals(m.getType()));

        binhAgain.send(ChatMessage.historyRequest(groupId));
        List<ChatMessage> history = until(binhAgain, m -> "history_end".equals(m.getType()));
        assertTrue(history.stream().anyMatch(m -> "chào nhóm".equals(m.getContent()) && "an".equals(m.getFrom())));
        assertTrue(history.stream().anyMatch(m -> fileId.equals(m.getFileId())));

        binhAgain.send(ChatMessage.fileListRequest(groupId));
        List<ChatMessage> listing = until(binhAgain, m -> "file_list_end".equals(m.getType()));
        List<ChatMessage> files = listing.stream().filter(m -> "file_info".equals(m.getType())).toList();
        assertEquals(1, files.size());
        assertEquals(fileId, files.get(0).getFileId());
        assertEquals("anh.png", files.get(0).getFileName());
        assertEquals((long) picture.length, files.get(0).getSize());

        binhAgain.send(ChatMessage.fileGet(fileId));
        assertArrayEquals(picture, download(binhAgain, fileId));

        RawTlsClient dungAgain = connect();
        dungAgain.send(ChatMessage.login("dung", "Dung@123".toCharArray()));
        assertTrue(await(dungAgain, m -> "login_result".equals(m.getType())).getSuccess());
    }

    @Test void seededFriendshipStaysRemovedAfterRestart() throws Exception {
        List<String> sample = List.of("an", "binh", "chi");
        assertTrue(ServerMain.seedFriendsOnce(server, storage, sample));
        assertTrue(server.friends().areFriends("binh", "chi"));
        assertTrue(server.friends().unfriend("an", "binh"));

        restartServer(Protocol.DEFAULT_SEND_QUEUE_CAPACITY);

        assertFalse(ServerMain.seedFriendsOnce(server, storage, sample));
        assertFalse(server.friends().areFriends("an", "binh"));
        assertTrue(server.friends().areFriends("an", "chi"));
    }

    /**
     * The message commits, but neither its acknowledgement nor the check that follows gets through. The file
     * it names must not be removed: the database answers again for that.
     */
    @Test void uploadIsKeptWhenItsMessageMayBeStored() throws Exception {
        AtomicBoolean tableAway = new AtomicBoolean();
        historyCommit = (database, work) -> {
            database.inTransaction(work);
            // Without its table the confirming read fails, while the rest of the database still answers.
            execute("RENAME TABLE messages TO messages_away");
            tableAway.set(true);
            throw new IOException("acknowledgement lost");
        };
        restartServer(Protocol.DEFAULT_SEND_QUEUE_CAPACITY);
        RawTlsClient an = loginReady("an"), binh = loginReady("binh");
        befriend(an, "an", binh, "binh");
        byte[] picture = TestPng.bytes(10_000);
        String fileId;
        try {
            fileId = upload(an, "dm:an:binh", picture);

            assertEquals(fileId, error(an, "FILE_INVALID").getFileId());
        } finally {
            if (tableAway.get()) execute("RENAME TABLE messages_away TO messages");
        }

        binh.send(ChatMessage.historyRequest("dm:an:binh"));
        assertTrue(until(binh, m -> "history_end".equals(m.getType())).stream()
                .anyMatch(m -> fileId.equals(m.getFileId())), "the message is stored");
        binh.send(ChatMessage.fileGet(fileId));
        assertArrayEquals(picture, download(binh, fileId));
    }

    private static void execute(String sql) throws IOException {
        db.query(c -> {
            try (Statement statement = c.createStatement()) {
                return statement.execute(sql);
            }
        });
    }

    private String upload(RawTlsClient client, String conversation, byte[] data) throws IOException {
        String id = UUID.randomUUID().toString();
        client.send(ChatMessage.fileStart(id, conversation, "anh.png", "image/png", data.length, "image"));
        for (int offset = 0, index = 0; offset < data.length; offset += Protocol.FILE_CHUNK_BYTES, index++) {
            client.send(ChatMessage.fileChunk(id, index, Base64.getEncoder().encodeToString(
                    Arrays.copyOfRange(data, offset, Math.min(data.length, offset + Protocol.FILE_CHUNK_BYTES)))));
        }
        client.send(ChatMessage.fileEnd(id));
        return id;
    }

    private byte[] download(RawTlsClient client, String id) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            ChatMessage next = await(client, m -> id.equals(m.getFileId()));
            if ("file_end".equals(next.getType())) return out.toByteArray();
            assertEquals("file_chunk", next.getType());
            out.writeBytes(Base64.getDecoder().decode(next.getData()));
        }
    }

    /** Everything received up to and including the first message that matches {@code last}. */
    private List<ChatMessage> until(RawTlsClient client, Predicate<ChatMessage> last) throws IOException {
        List<ChatMessage> received = new ArrayList<>();
        await(client, m -> {
            received.add(m);
            return last.test(m);
        });
        return received;
    }
}
