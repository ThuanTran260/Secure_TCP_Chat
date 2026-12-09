package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class StorageTest {
    private static final String MISMATCH = "Thư mục dữ liệu không khớp với cơ sở dữ liệu: ";
    private static final byte[] CONTENT = {1, 2, 3, 4};

    @TempDir Path root;
    private Database db;

    @BeforeEach
    void openEmptyDatabase() throws IOException {
        db = MySqlTestDb.open();
        MySqlTestDb.reset(db);
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Test
    void freshDirAndDatabaseBind() throws IOException {
        Path dir = root.resolve("a");

        try (Storage storage = Storage.mysql(db, dir)) {
            String written = Files.readString(storeId(dir));
            assertEquals(written, meta("files_store_id"));
            assertEquals(written, UUID.fromString(written).toString());
        }
    }

    @Test
    void reopenSameDirWorks() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        String first = Files.readString(storeId(dir));

        try (Storage storage = Storage.mysql(db, dir)) {
            assertEquals(first, Files.readString(storeId(dir)));
            assertEquals(first, meta("files_store_id"));
        }
    }

    @Test
    void mismatchedDataDirRefused() throws IOException {
        Storage.mysql(db, root.resolve("a")).close();
        Path other = root.resolve("b");
        Path content = storedContent(other);
        String foreignId = UUID.randomUUID().toString();
        Files.writeString(storeId(other), foreignId);

        assertRefused(other);

        assertArrayEquals(CONTENT, Files.readAllBytes(content));
        assertEquals(foreignId, Files.readString(storeId(other)));
    }

    @Test
    void nonEmptyUnboundDirRefused() throws IOException {
        Storage.mysql(db, root.resolve("a")).close();
        Path other = root.resolve("b");
        Path content = storedContent(other);

        assertRefused(other);

        assertArrayEquals(CONTENT, Files.readAllBytes(content));
        assertFalse(Files.exists(storeId(other)));
    }

    @Test
    void nonEmptyDirRefusedByAnUnboundDatabase() throws IOException {
        Path dir = root.resolve("json-data");
        Path content = storedContent(dir);

        assertRefused(dir);

        assertArrayEquals(CONTENT, Files.readAllBytes(content));
        assertFalse(Files.exists(storeId(dir)));
        assertEquals(null, meta("files_store_id"));
    }

    /** Attachments are not the only thing a JSON server leaves; binding would lock JSON mode out. */
    @Test
    void dirWithJsonDataRefusedByAnUnboundDatabase() throws IOException {
        for (String name : List.of("friends.json", "groups.json", "profiles.json", "friends-seeded", "history")) {
            Path dir = Files.createDirectories(root.resolve("json-" + name));
            if (name.equals("history")) Files.createDirectory(dir.resolve(name));
            else Files.createFile(dir.resolve(name));

            assertRefused(dir);

            assertFalse(Files.exists(storeId(dir)), name);
            assertEquals(null, meta("files_store_id"), name);
        }
    }

    /** The branch that writes a lost id again must not stamp a directory a JSON server has used. */
    @Test
    void dirWithJsonDataRefusedByABoundDatabaseWithoutFiles() throws IOException {
        Storage.mysql(db, root.resolve("a")).close();
        for (String name : List.of("friends.json", "groups.json", "profiles.json", "friends-seeded", "history")) {
            Path dir = Files.createDirectories(root.resolve("json-" + name));
            if (name.equals("history")) Files.createDirectory(dir.resolve(name));
            else Files.createFile(dir.resolve(name));

            assertRefused(dir);

            assertFalse(Files.exists(storeId(dir)), name);
        }
    }

    @Test
    void boundDirRefusedByAnEmptiedDatabase() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        Path content = storedContent(dir);
        MySqlTestDb.reset(db);

        assertRefused(dir);

        assertArrayEquals(CONTENT, Files.readAllBytes(content));
        assertEquals(null, meta("files_store_id"));
    }

    @Test
    void missingStoreIdIsWrittenAgainWhenNothingIsStored() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        String id = Files.readString(storeId(dir));
        Files.delete(storeId(dir));

        try (Storage storage = Storage.mysql(db, dir)) {
            assertEquals(id, Files.readString(storeId(dir)));
        }
    }

    @Test
    void missingStoreIdRefusedOnceFilesAreStored() throws IOException {
        MySqlTestDb.insertUsers(db, "an");
        Path dir = root.resolve("a");
        String fileId = storeFile(dir);
        Files.delete(storeId(dir));
        Files.delete(dir.resolve("files").resolve(fileId + ".bin"));

        assertRefused(dir);
        assertRefused(root.resolve("new"));

        assertFalse(Files.exists(storeId(dir)));
        assertFalse(Files.exists(storeId(root.resolve("new"))));
        assertTrue(new MySqlFileIndex(db).ids().contains(fileId));
    }

    @Test
    void damagedStoreIdIsRefusedWithAHint() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        Path content = storedContent(dir);

        // Empty, cut short, zeroed by a power loss, and not text at all.
        for (byte[] damaged : List.of(new byte[0], "1234-abcd".getBytes(StandardCharsets.UTF_8), new byte[36],
                new byte[] {(byte) 0xFF, (byte) 0xFE})) {
            Files.write(storeId(dir), damaged);

            IOException refused = assertThrows(IOException.class, () -> Storage.mysql(db, dir));

            assertEquals(MISMATCH + dir + " (.store-id hỏng)", refused.getMessage());
            assertArrayEquals(damaged, Files.readAllBytes(storeId(dir)));
            assertArrayEquals(CONTENT, Files.readAllBytes(content));
        }
    }

    @Test
    void secondStorageOnSameDatabaseRefused() throws IOException {
        Path dir = root.resolve("a");
        Storage first = Storage.mysql(db, dir);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> Storage.mysql(db, dir));
        assertEquals("Storage already open on this database", refused.getMessage());
        // The refused attempt must not have released the first claim.
        assertThrows(IllegalStateException.class, () -> Storage.mysql(db, dir));

        first.close();
        try (Storage second = Storage.mysql(db, dir)) {
            // Closing the old one again must not release the claim of the new one.
            first.close();
            assertThrows(IllegalStateException.class, () -> Storage.mysql(db, dir));
        }
    }

    @Test
    void refusedDirectoryLeavesTheDatabaseFree() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        Path other = root.resolve("b");
        storedContent(other);
        assertRefused(other);

        Storage.mysql(db, dir).close();
    }

    @Test
    void failureWhileBuildingStoresLeavesTheDatabaseFree() throws IOException {
        Path dir = root.resolve("a");
        Storage.mysql(db, dir).close();
        // A non-empty directory where an abandoned upload would be makes the file store fail to start.
        Path blocked = Files.createDirectory(dir.resolve("files").resolve("stuck.part"));
        Files.createFile(blocked.resolve("blocker"));
        assertThrows(IOException.class, () -> Storage.mysql(db, dir));

        Files.delete(blocked.resolve("blocker"));
        Storage.mysql(db, dir).close();
    }

    @Test
    void seedMarkerLivesInDatabase() throws IOException {
        Path dir = root.resolve("a");
        try (Storage storage = Storage.mysql(db, dir)) {
            assertFalse(storage.seeded("friends-seeded"));
            storage.markSeeded("friends-seeded");
            storage.markSeeded("friends-seeded");
            assertTrue(storage.seeded("friends-seeded"));
        }

        assertEquals("1", meta("friends-seeded"));
        assertFalse(Files.exists(dir.resolve("friends-seeded")));
        try (Storage reopened = Storage.mysql(db, dir)) {
            assertTrue(reopened.seeded("friends-seeded"));
        }
    }

    @Test
    void rowsWithoutBytesAreWarnedOnce() throws IOException {
        MySqlTestDb.insertUsers(db, "an");
        Path dir = root.resolve("a");
        String fileId = storeFile(dir);
        Files.delete(dir.resolve("files").resolve(fileId + ".bin"));

        LogCapture log = LogCapture.attach(ChatServer.LOG);
        try (Storage reopened = Storage.mysql(db, dir)) {
            assertEquals(List.of("[WARN] 1 file rows have no stored bytes"), log.messages());
        } finally {
            log.detach();
        }
    }

    private void assertRefused(Path dir) {
        IOException refused = assertThrows(IOException.class, () -> Storage.mysql(db, dir));
        assertEquals(MISMATCH + dir, refused.getMessage());
    }

    /** Binds {@code dataDir}, completes one upload by {@code an} in it and returns the file id. */
    private String storeFile(Path dataDir) throws IOException {
        String fileId = UUID.randomUUID().toString();
        try (Storage storage = Storage.mysql(db, dataDir)) {
            FileStore.Upload upload = storage.files().begin(new FileStore.FileMeta(fileId, "lobby", "an",
                    "secret-name.bin", "application/octet-stream", CONTENT.length, "file", null));
            upload.write(0, CONTENT);
            upload.complete();
        }
        return fileId;
    }

    private static Path storeId(Path dataDir) {
        return dataDir.resolve("files").resolve(".store-id");
    }

    /** Content that {@link FileStore} would sweep away if it ran against an index that does not know it. */
    private static Path storedContent(Path dataDir) throws IOException {
        Path files = Files.createDirectories(dataDir.resolve("files"));
        return Files.write(files.resolve(UUID.randomUUID() + ".bin"), CONTENT);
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
