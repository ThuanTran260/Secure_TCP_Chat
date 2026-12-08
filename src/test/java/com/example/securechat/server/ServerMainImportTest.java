package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** The one-time copy of the users file into an empty {@code users} table. */
@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class ServerMainImportTest {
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
    void emptyTableTakesTheAccountsOfTheFile() throws IOException {
        Path file = usersFile("An=hash-of-an\nbinh=hash-of-binh  \n");

        ServerMain.importUsersIfEmpty(db, file);

        // Names normalized as UserStore does; hashes copied, not hashed again.
        assertEquals(Map.of("an", "hash-of-an", "binh", "hash-of-binh"), storedAccounts());
    }

    @Test
    void tableWithAccountsIsLeftAlone() throws IOException {
        new MySqlUserData(db).insert("dung", "hash-of-dung", Map.of());

        ServerMain.importUsersIfEmpty(db, usersFile("an=hash-of-an\n"));

        assertEquals(Map.of("dung", "hash-of-dung"), storedAccounts());
    }

    @Test
    void missingFileImportsNothing() throws IOException {
        ServerMain.importUsersIfEmpty(db, root.resolve("absent.properties"));

        assertEquals(Map.of(), storedAccounts());
    }

    @Test
    void failedImportLeavesTheTableEmpty() throws IOException {
        // The second hash does not fit its column; a partial import would never be completed later.
        Path file = usersFile("an=hash-of-an\nbinh=" + "x".repeat(300) + "\nchi=hash-of-chi\n");

        assertThrows(IOException.class, () -> ServerMain.importUsersIfEmpty(db, file));

        assertEquals(Map.of(), storedAccounts());
    }

    private Path usersFile(String content) throws IOException {
        return Files.writeString(root.resolve("users.properties"), content);
    }

    private Map<String, String> storedAccounts() throws IOException {
        return new MySqlUserData(db).load();
    }
}
