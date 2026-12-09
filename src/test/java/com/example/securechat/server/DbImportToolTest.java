package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.JsonCodec;
import com.example.securechat.testsupport.MySqlTestDb;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class DbImportToolTest {
    private static final String DB_NOT_EMPTY = "Cơ sở dữ liệu đã có dữ liệu, chỉ nhập vào cơ sở dữ liệu trống";
    private static final String TARGET_NOT_EMPTY = "Thư mục đích không trống: ";
    private static final String UNKNOWN_RESULT =
            "Không rõ việc nhập đã hoàn tất hay chưa; kiểm tra cơ sở dữ liệu trước khi xóa ";
    private static final String DM = ConversationIds.dm("an", "binh");
    private static final long UPLOADED_AT = 1_700_000_000_000L;
    private static final byte[] PHOTO = {1, 2, 3, 4, 5};
    private static final byte[] DOCUMENT = {9, 8, 7};

    @TempDir Path root;
    private Database db;
    private Path usersFile;
    private Path source;
    private Path target;
    private String groupId;
    private final String handGroupId = ConversationIds.newGroupId();
    private final String photoId = UUID.randomUUID().toString();
    private final String documentId = UUID.randomUUID().toString();

    @BeforeEach
    void openEmptyDatabase() throws IOException {
        db = MySqlTestDb.open();
        MySqlTestDb.reset(db);
        usersFile = root.resolve("users.properties");
        source = root.resolve("data");
        target = root.resolve("data-mysql");
    }

    @AfterEach
    void leaveTheDatabaseEmpty() throws IOException {
        if (db == null) return;
        try {
            MySqlTestDb.reset(db);
        } finally {
            db.close();
        }
    }

    @Test
    void importsEverythingAndServerSeesIt() throws IOException {
        buildSource();

        DbImportTool.Report report = DbImportTool.run(usersFile, source, target, db);

        assertEquals(new DbImportTool.Report(3, 1, 1, 1, 2, 4, 2), report);
        Storage json = Storage.json(UserStore.load(usersFile), source);
        try (Storage mysql = Storage.mysql(db, target)) {
            assertEquals(json.users().encodedHashes(), mysql.users().encodedHashes());
            for (String user : List.of("an", "binh", "chi")) {
                assertEquals(List.copyOf(json.friends().relationsOf(user).entrySet()),
                        List.copyOf(mysql.friends().relationsOf(user).entrySet()), user);
                // Record equality covers the owner and the member order.
                assertEquals(json.groups().groupsOf(user), mysql.groups().groupsOf(user), user);
                assertEquals(json.profiles().get(user), mysql.profiles().get(user), user);
            }
            assertEquals(FriendStore.Relation.OUTGOING, mysql.friends().relation("chi", "an"));
            assertEquals("chi", mysql.groups().find(handGroupId).orElseThrow().owner());
            assertEquals(List.of("binh", "chi", "an"),
                    mysql.groups().find(handGroupId).orElseThrow().members());
            assertEquals("Nguyễn Văn Ân 🎉", mysql.profiles().get("an").displayName());
            assertEquals(json.profiles().customProfiles(), mysql.profiles().customProfiles());
            for (String conversation : List.of(DM, groupId)) {
                assertEquals(encoded(json.history().recent(conversation, 50)),
                        encoded(mysql.history().recent(conversation, 50)), conversation);
            }
            assertEquals(2, mysql.history().recent(DM, 50).size());
            assertEquals(2, mysql.history().recent(groupId, 50).size());
            // Both uploads share one timestamp, so this also compares the order of ties.
            assertEquals(json.files().list(DM, 50), mysql.files().list(DM, 50));
            assertEquals(UPLOADED_AT, mysql.files().list(DM, 50).get(0).uploadedAt());
            assertEquals(json.files().meta(photoId), mysql.files().meta(photoId));
            assertTrue(mysql.seeded("friends-seeded"));
        }
        assertArrayEquals(PHOTO, Files.readAllBytes(target.resolve("files").resolve(photoId + ".bin")));
        assertArrayEquals(DOCUMENT, Files.readAllBytes(target.resolve("files").resolve(documentId + ".bin")));
        assertEquals(meta("files_store_id"), Files.readString(target.resolve("files").resolve(".store-id")));
    }

    @Test
    void friendsSeededMarkerIsNotInventedForASourceWithoutIt() throws IOException {
        writeUsers("an");
        Files.createDirectories(source);

        DbImportTool.Report report = DbImportTool.run(usersFile, source, target, db);

        assertEquals(new DbImportTool.Report(1, 0, 0, 0, 0, 0, 0), report);
        try (Storage mysql = Storage.mysql(db, target)) {
            assertFalse(mysql.seeded("friends-seeded"));
        }
    }

    @Test
    void refusesNonEmptyDatabase() throws IOException {
        buildSource();
        MySqlTestDb.insertUsers(db, "someone");

        assertEquals(DB_NOT_EMPTY, importFailure());

        assertFalse(Files.exists(target));
        assertEquals(1, count("users"));
        assertEquals(0, count("friendships"));
    }

    @Test
    void refusesDatabaseAServerHasStartedOn() throws IOException {
        buildSource();
        Storage.mysql(db, root.resolve("other")).close();

        assertEquals(DB_NOT_EMPTY, importFailure());

        assertFalse(Files.exists(target));
        assertEquals(0, count("users"));
    }

    @Test
    void refusesNonEmptyTargetDir() throws IOException {
        buildSource();
        Files.createDirectories(target);
        Path kept = Files.writeString(target.resolve("keep.txt"), "keep");

        assertEquals(TARGET_NOT_EMPTY + target, importFailure());

        assertEquals("keep", Files.readString(kept));
        assertDatabaseEmpty();
    }

    /**
     * After an import that finished, perhaps unseen, a second run must not call the directory the problem:
     * deleting it would lose the content the database refers to.
     */
    @Test
    void secondRunBlamesTheDatabaseNotTheTarget() throws IOException {
        buildSource();
        DbImportTool.run(usersFile, source, target, db);

        assertEquals(DB_NOT_EMPTY, importFailure());

        assertTrue(Files.exists(target.resolve("files").resolve(photoId + ".bin")));
    }

    @Test
    void refusesTargetInsideSource() throws IOException {
        buildSource();
        target = source.resolve("mysql");

        assertTrue(importFailure().contains(target.toString()));

        assertFalse(Files.exists(target));
        assertDatabaseEmpty();
    }

    @Test
    void refusesMissingUsersFile() throws IOException {
        Files.createDirectories(source);

        assertTrue(importFailure().contains(usersFile.toString()));

        assertFalse(Files.exists(target));
        assertDatabaseEmpty();
    }

    @Test
    void refusesMissingSourceDirectory() throws IOException {
        writeUsers("an");

        assertTrue(importFailure().contains(source.toString()));

        assertFalse(Files.exists(source));
        assertFalse(Files.exists(target));
    }

    @Test
    void refusesADirectoryAlreadyUsedByMySql() throws IOException {
        buildSource();
        Files.writeString(source.resolve("files").resolve(".store-id"), UUID.randomUUID().toString());

        assertEquals("Thư mục dữ liệu đang được dùng cho MySQL, hãy chọn thư mục khác cho chế độ JSON: " + source,
                importFailure());

        assertFalse(Files.exists(target));
        assertDatabaseEmpty();
    }

    @Test
    void orphanReferenceAbortsEverything() throws IOException {
        buildSource();
        new FriendStore(source.resolve("friends.json")).makeFriends("an", "dung");

        assertTrue(importFailure().contains("dung"));

        assertDatabaseEmpty();
        assertFalse(Files.exists(target));
    }

    @Test
    void everyKindOfUnknownUserIsListed() throws IOException {
        writeUsers("an");
        Files.createDirectories(source);
        new FriendStore(source.resolve("friends.json")).request("an", "reqto");
        new GroupStore(source.resolve("groups.json")).create("Nhóm", "gowner", List.of("gmember"));
        new ProfileStore(source.resolve("profiles.json")).update("profiled", "Tên", null);
        upload(new FileStore(source.resolve("files")), photoId, "uploader", "a.png", PHOTO);

        String failure = importFailure();

        for (String name : List.of("reqto", "gowner", "gmember", "profiled", "uploader")) {
            assertTrue(failure.contains(name), name + " missing from: " + failure);
        }
        assertDatabaseEmpty();
        assertFalse(Files.exists(target));
    }

    @Test
    void unreadableDocumentNamesTheFileWithoutItsContent() throws IOException {
        writeUsers("an");
        Files.createDirectories(source);
        Files.writeString(source.resolve("profiles.json"), "[{\"bio\": secretbio}]");

        String failure = importFailure();

        assertTrue(failure.contains("profiles.json"), failure);
        assertFalse(failure.contains("secretbio"), failure);
        assertFalse(Files.exists(target));
        assertDatabaseEmpty();
    }

    @Test
    void historyLineInWrongFileSkipped() throws IOException {
        buildSource();
        JsonHistoryData files = new JsonHistoryData(source.resolve("history"));
        ChatMessage stray = message("an", "lạc file", 5);
        stray.setTo(ConversationIds.LOBBY);
        ChatMessage system = ChatMessage.system("không phải lịch sử");
        system.setTo(DM);
        Files.writeString(files.fileFor(DM),
                JsonCodec.encode(stray) + "\n" + JsonCodec.encode(system) + "\n{hỏng\n",
                StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        DbImportTool.Result result = DbImportTool.importData(usersFile, source, target, db);

        assertEquals(4, result.report().messages());
        assertEquals(4, count("messages"));
        assertEquals(List.of(
                "Cảnh báo: bỏ qua 1 dòng lịch sử bị hỏng",
                "Cảnh báo: bỏ qua 1 dòng lịch sử không phải tin nhắn hoặc thông báo nhóm",
                "Cảnh báo: bỏ qua 1 dòng lịch sử không thuộc cuộc trò chuyện của file chứa nó"), result.warnings());
    }

    @Test
    void skipsDanglingFileMetadataAndOrphanContent() throws IOException {
        buildSource();
        Path files = source.resolve("files");
        String dangling = UUID.randomUUID().toString();
        String orphan = UUID.randomUUID().toString();
        String damaged = UUID.randomUUID().toString();
        new JsonFileIndex(files).insert(new FileStore.FileMeta(dangling, DM, "an", "mat.png", "image/png", 3,
                "image", null), 0);
        Files.write(files.resolve(orphan + ".bin"), DOCUMENT);
        Files.writeString(files.resolve(damaged + ".json"), "{");
        Files.write(files.resolve(damaged + ".bin"), DOCUMENT);

        DbImportTool.Result result = DbImportTool.importData(usersFile, source, target, db);

        assertEquals(2, result.report().files());
        assertEquals(2, count("files"));
        assertEquals(List.of(
                "Cảnh báo: bỏ qua 1 file có thông tin nhưng mất nội dung",
                "Cảnh báo: bỏ qua 1 file có thông tin bị hỏng",
                "Cảnh báo: bỏ qua 1 file có nội dung nhưng không có thông tin"), result.warnings());
        for (String id : List.of(dangling, orphan, damaged)) {
            assertFalse(Files.exists(target.resolve("files").resolve(id + ".bin")), id);
        }
        assertTrue(Files.exists(files.resolve(orphan + ".bin")));
    }

    @Test
    void metadataThatIsADirectoryAbortsTheImport() throws IOException {
        buildSource();
        String id = UUID.randomUUID().toString();
        Files.createDirectory(source.resolve("files").resolve(id + ".json"));

        assertAbortsNaming(id + ".json");
    }

    /** A lock on Windows makes reads fail, which is an I/O error and not a damaged document. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void metadataThatCannotBeReadAbortsTheImport() throws IOException {
        buildSource();
        Path sidecar = source.resolve("files").resolve(photoId + ".json");

        try (FileChannel channel = FileChannel.open(sidecar, StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            assertAbortsNaming(photoId + ".json");
        }
    }

    @Test
    void contentThatIsNotAFileAbortsTheImport() throws IOException {
        buildSource();
        Path content = source.resolve("files").resolve(photoId + ".bin");
        Files.delete(content);
        Files.createDirectory(content);

        assertAbortsNaming(photoId + ".bin");
    }

    private void assertAbortsNaming(String fileName) throws IOException {
        String failure = importFailure();

        assertTrue(failure.startsWith("Không đọc được ") && failure.contains(fileName), failure);
        assertDatabaseEmpty();
        assertFalse(Files.exists(target));
    }

    @Test
    void sourceDirectoryUnchanged() throws IOException {
        buildSource();
        Path files = source.resolve("files");
        // What a file store opened on the source would move or delete.
        Files.write(files.resolve(UUID.randomUUID() + ".bin"), DOCUMENT);
        Files.write(files.resolve(UUID.randomUUID() + ".part"), DOCUMENT);
        Map<String, String> before = snapshot();

        assertThrows(IOException.class, () -> DbImportTool.importData(usersFile, source, target, db,
                (database, work) -> {
                    throw new IOException("injected");
                }));
        assertEquals(before, snapshot());

        DbImportTool.run(usersFile, source, target, db);
        assertEquals(before, snapshot());
    }

    @Test
    void sourceWithoutOptionalFoldersGetsNone() throws IOException {
        writeUsers("an");
        Files.createDirectories(source);

        DbImportTool.run(usersFile, source, target, db);

        try (Stream<Path> found = Files.list(source)) {
            assertEquals(List.of(), found.toList());
        }
    }

    @Test
    void failedTransactionRemovesWhatItCreated() throws IOException {
        buildSource();
        // Too long for the column, so the database refuses it inside the transaction.
        Files.writeString(usersFile, "dung=" + "x".repeat(300) + "\n", StandardOpenOption.APPEND);
        target = root.resolve("new").resolve("data-mysql");

        importFailure();

        assertDatabaseEmpty();
        assertFalse(Files.exists(root.resolve("new")));
    }

    /** A locked file passes reading, which only looks at its attributes, and then cannot be copied. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void failedCopyRemovesTheTargetAndWritesNothing() throws IOException {
        buildSource();
        // Both uploads share a time, so they are copied by descending id: locking the smaller one fails the
        // second copy, after the first has been written.
        String second = photoId.compareTo(documentId) < 0 ? photoId : documentId;
        Path content = source.resolve("files").resolve(second + ".bin");

        try (FileChannel channel = FileChannel.open(content, StandardOpenOption.WRITE);
                FileLock lock = channel.lock()) {
            String failure = importFailure();

            assertTrue(failure.startsWith("Không thể ghi vào " + target), failure);
        }

        assertDatabaseEmpty();
        assertFalse(Files.exists(target));
    }

    @Test
    void friendshipAndRequestOrderSurviveTheImport() throws IOException {
        writeUsers("an", "binh", "chi", "dung", "em");
        Files.createDirectories(source);
        FriendStore friends = new FriendStore(source.resolve("friends.json"));
        // Neither sorted by name nor by the primary key of the tables.
        friends.makeFriends("an", "dung");
        friends.makeFriends("an", "binh");
        friends.request("em", "an");
        friends.request("chi", "an");

        DbImportTool.run(usersFile, source, target, db);

        Storage json = Storage.json(UserStore.load(usersFile), source);
        try (Storage mysql = Storage.mysql(db, target)) {
            for (String user : List.of("an", "binh", "chi", "dung", "em")) {
                assertEquals(List.copyOf(json.friends().relationsOf(user).entrySet()),
                        List.copyOf(mysql.friends().relationsOf(user).entrySet()), user);
            }
            assertEquals(List.of("dung", "binh", "em", "chi"),
                    List.copyOf(mysql.friends().relationsOf("an").keySet()));
        }
    }

    @Test
    void failureKeepsAnEmptyTargetThatAlreadyExisted() throws IOException {
        buildSource();
        Files.createDirectories(target);

        assertThrows(IOException.class, () -> DbImportTool.importData(usersFile, source, target, db,
                (database, work) -> database.inTransaction(c -> {
                    work.run(c);
                    throw new IllegalStateException("injected");
                })));

        try (Stream<Path> found = Files.list(target)) {
            assertEquals(List.of(), found.toList());
        }
        assertDatabaseEmpty();
    }

    @Test
    void failureReportedAfterTheCommitIsASuccess() throws IOException {
        buildSource();

        DbImportTool.Result result = DbImportTool.importData(usersFile, source, target, db, (database, work) -> {
            database.inTransaction(work);
            throw new IOException("connection lost after commit");
        });

        assertEquals(new DbImportTool.Report(3, 1, 1, 1, 2, 4, 2), result.report());
        assertEquals(meta("files_store_id"), Files.readString(target.resolve("files").resolve(".store-id")));
        assertTrue(Files.exists(target.resolve("files").resolve(photoId + ".bin")));
    }

    @Test
    void unknownCommitResultKeepsTheTarget() throws IOException {
        buildSource();

        IOException failure = assertThrows(IOException.class,
                () -> DbImportTool.importData(usersFile, source, target, db, (database, work) -> {
                    database.close();
                    throw new IOException("connection lost");
                }));

        db = MySqlTestDb.open();
        List<String> lines = failure.getMessage().lines().toList();
        assertEquals(2, lines.size(), failure.getMessage());
        assertEquals(UNKNOWN_RESULT + target, lines.get(0));
        // Both why the import failed and why its result could not be checked.
        assertTrue(lines.get(1).startsWith("Nguyên nhân: IOException: connection lost; "), lines.get(1));
        assertTrue(lines.get(1).contains("SQLException"), lines.get(1));
        assertTrue(Files.exists(target.resolve("files").resolve(".store-id")));
        assertTrue(Files.exists(target.resolve("files").resolve(photoId + ".bin")));
    }

    @Test
    void commandLinePrintsOneLinePerTable() throws IOException {
        buildSource();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        db.close();

        int status = DbImportTool.execute(commandLine(), Map.of("CHAT_DB_PASSWORD",
                new String(MySqlTestDb.password())), print(out), print(err));

        db = MySqlTestDb.open();
        assertEquals("", err.toString(StandardCharsets.UTF_8));
        assertEquals(0, status);
        assertEquals(List.of(
                "Đã nhập dữ liệu vào cơ sở dữ liệu. Thư mục dữ liệu MySQL: " + target,
                "Tài khoản: 3", "Hồ sơ: 1", "Cặp bạn bè: 1", "Lời mời kết bạn: 1", "Nhóm: 2", "Tin nhắn: 4",
                "File: 2"), out.toString(StandardCharsets.UTF_8).lines().toList());
    }

    @Test
    void commandLineReportsErrorsWithoutThePassword() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        assertEquals(1, DbImportTool.execute(new String[0], Map.of(), print(out), print(err)));
        assertEquals(1, DbImportTool.execute(new String[] {"--bogus", "1"}, Map.of(), print(out), print(err)));
        assertEquals(1, DbImportTool.execute(new String[] {"--from"}, Map.of(), print(out), print(err)));
        db.close();
        assertEquals(1, DbImportTool.execute(commandLine(), Map.of("CHAT_DB_PASSWORD",
                new String(MySqlTestDb.password())), print(out), print(err)));
        db = MySqlTestDb.open();

        assertEquals("", out.toString(StandardCharsets.UTF_8));
        assertEquals(List.of("Thiếu CHAT_DB_PASSWORD", "Tham số không hợp lệ: --bogus", "Thiếu giá trị cho --from",
                "Không tìm thấy " + usersFile), err.toString(StandardCharsets.UTF_8).lines().toList());
    }

    private String[] commandLine() {
        return new String[] {"--users", usersFile.toString(), "--from", source.toString(), "--to", target.toString(),
                "--db-url", MySqlTestDb.url(), "--db-user", MySqlTestDb.user()};
    }

    private static PrintStream print(ByteArrayOutputStream bytes) {
        return new PrintStream(bytes, true, StandardCharsets.UTF_8);
    }

    private void writeUsers(String... names) throws IOException {
        StringBuilder lines = new StringBuilder();
        for (String name : names) {
            lines.append(name).append('=')
                    .append(PasswordHasher.hash((name + "@12345").toCharArray(), 1000)).append('\n');
        }
        Files.writeString(usersFile, lines);
    }

    /** A JSON data directory made by the JSON stores themselves. */
    private void buildSource() throws IOException {
        writeUsers("an", "binh", "chi");
        Files.createDirectories(source);

        FriendStore friends = new FriendStore(source.resolve("friends.json"));
        friends.request("an", "binh");
        friends.respond("binh", "an", true);
        friends.request("chi", "an");

        GroupStore groups = new GroupStore(source.resolve("groups.json"));
        groupId = groups.create("Nhóm học", "binh", List.of("chi", "an")).id();
        // The stores always list the owner first; a second group written by hand does not.
        Path groupsFile = source.resolve("groups.json");
        String json = Files.readString(groupsFile).strip();
        Files.writeString(groupsFile, json.substring(0, json.length() - 1)
                + ",{\"id\":\"" + handGroupId + "\",\"name\":\"Nhóm 2\",\"members\":[\"binh\",\"chi\",\"an\"],"
                + "\"owner\":\"chi\"}]");

        new ProfileStore(source.resolve("profiles.json")).update("an", new ProfileStore.Change(
                "Nguyễn Văn Ân 🎉", photoId, "2004-02-29", "male", "Xin chào 👋", null));

        HistoryStore history = new HistoryStore(source.resolve("history"));
        history.append(DM, message("an", "chào bạn", 1));
        history.append(DM, message("binh", "chào 😀", 2));
        history.append(groupId, ChatMessage.groupNotice(groupId, "binh đã tạo nhóm"));
        history.append(groupId, message("chi", "có mặt", 3));

        FileStore files = new FileStore(source.resolve("files"));
        upload(files, photoId, "an", "ảnh.png", PHOTO);
        upload(files, documentId, "binh", "tài liệu.pdf", DOCUMENT);

        Files.createFile(source.resolve("friends-seeded"));
    }

    private void upload(FileStore files, String id, String uploader, String name, byte[] content)
            throws IOException {
        FileStore.Upload upload = files.begin(new FileStore.FileMeta(id, DM, uploader, name,
                "application/octet-stream", content.length, "file", "chú thích"));
        upload.write(0, content);
        upload.complete();
        Files.setLastModifiedTime(source.resolve("files").resolve(id + ".bin"), FileTime.fromMillis(UPLOADED_AT));
    }

    private static ChatMessage message(String from, String content, long timestamp) {
        ChatMessage message = ChatMessage.chat(1, from, content);
        message.setTimestamp(timestamp);
        return message;
    }

    private static List<String> encoded(List<ChatMessage> messages) {
        return messages.stream().map(JsonCodec::encode).toList();
    }

    private String importFailure() {
        return assertThrows(IOException.class, () -> DbImportTool.run(usersFile, source, target, db)).getMessage();
    }

    /** Every path under the source, with the bytes and the time of every file, and the users file. */
    private Map<String, String> snapshot() throws IOException {
        List<Path> paths = new ArrayList<>(List.of(usersFile));
        try (Stream<Path> found = Files.walk(source)) {
            paths.addAll(found.toList());
        }
        Map<String, String> snapshot = new TreeMap<>();
        for (Path path : paths) {
            snapshot.put(root.relativize(path).toString(), Files.isDirectory(path) ? "directory"
                    : HexFormat.of().formatHex(Files.readAllBytes(path)) + "@" + Files.getLastModifiedTime(path));
        }
        return snapshot;
    }

    private void assertDatabaseEmpty() throws IOException {
        for (String table : Schema.TABLES) {
            // Opening the database records the schema version.
            assertEquals("server_meta".equals(table) ? 1 : 0, count(table), table);
        }
    }

    private int count(String table) throws IOException {
        return db.query(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT COUNT(*) FROM " + table);
                    ResultSet row = select.executeQuery()) {
                row.next();
                return row.getInt(1);
            }
        });
    }

    private String meta(String name) throws IOException {
        return db.query(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT value FROM server_meta WHERE name = ?")) {
                select.setString(1, name);
                try (ResultSet row = select.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        });
    }
}
