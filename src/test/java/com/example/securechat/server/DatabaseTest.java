package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class DatabaseTest {
    private static final String BUSY = "Đã có một server khác đang dùng cơ sở dữ liệu này";
    private static final String MISMATCH = "Cấu trúc cơ sở dữ liệu không khớp:";

    private Database db;
    /** Set by a test before it damages the schema, so that the next test gets a good one again. */
    private boolean schemaBroken;

    @BeforeEach
    void openEmptyDatabase() throws IOException {
        db = MySqlTestDb.open();
        MySqlTestDb.reset(db);
    }

    @AfterEach
    void closeAndRepair() throws IOException {
        if (db != null) db.close();
        if (schemaBroken) MySqlTestDb.reset();
    }

    @Test
    void ensureCreatesAllTablesAndIsIdempotent() throws IOException {
        db.query(c -> {
            ensure(c);
            ensure(c);
            return null;
        });

        Set<String> tables = db.query(c -> {
            Set<String> names = new HashSet<>();
            try (Statement statement = c.createStatement();
                    ResultSet rows = statement.executeQuery(
                            "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()")) {
                while (rows.next()) names.add(rows.getString(1));
            }
            return names;
        });
        assertEquals(Set.copyOf(Schema.TABLES), tables);
        assertEquals("1", scalar("SELECT value FROM server_meta WHERE name = 'schema_version'"));
    }

    @Test
    void connectionIsUtf8mb4() throws IOException {
        assertEquals("utf8mb4", scalar("SELECT @@character_set_connection"));
    }

    @Test
    void secondOpenIsRefused() throws IOException {
        IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
        assertEquals(BUSY, refused.getMessage());

        db.close();
        openAgain().close();
    }

    @Test
    void lockSurvivesAShortIdleTimeout() throws Exception {
        db.close();
        // Stands in for the server's wait_timeout (8 hours by default) expiring on the idle lock connection.
        String url = MySqlTestDb.url();
        String impatient = url + (url.contains("?") ? "&" : "?") + "sessionVariables=wait_timeout=1";
        db = Database.open(impatient, MySqlTestDb.user(), MySqlTestDb.password());
        Thread.sleep(2500);

        IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
        assertEquals(BUSY, refused.getMessage());
    }

    @Test
    void droppedColumnRefused() throws IOException {
        schemaBroken = true;
        execute("ALTER TABLE profiles DROP COLUMN bio");
        db.close();

        IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
        assertTrue(refused.getMessage().startsWith(MISMATCH), refused.getMessage());
        assertTrue(refused.getMessage().contains("profiles"), refused.getMessage());
    }

    /** Here the missing table cannot even be created, so MySQL reports the mismatch before any check runs. */
    @Test
    void tableThatBreaksAForeignKeyIsAMismatch() throws IOException {
        schemaBroken = true;
        execute("DROP TABLE profiles");
        execute("ALTER TABLE users RENAME COLUMN username TO login");
        db.close();

        IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
        assertTrue(refused.getMessage().startsWith(MISMATCH), refused.getMessage());
    }

    @Test
    void renamedMetaColumnIsAMismatch() throws IOException {
        schemaBroken = true;
        execute("ALTER TABLE server_meta RENAME COLUMN value TO val");
        db.close();

        IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
        assertTrue(refused.getMessage().startsWith(MISMATCH), refused.getMessage());
    }

    @Test
    void newerSchemaVersionRefused() throws IOException {
        schemaBroken = true;
        execute("UPDATE server_meta SET value = '2' WHERE name = 'schema_version'");
        db.close();

        // Twice: a refused open must release the lock, or the second attempt would report a busy server.
        for (int attempt = 0; attempt < 2; attempt++) {
            IOException refused = assertThrows(IOException.class, DatabaseTest::openAgain);
            assertTrue(refused.getMessage().startsWith(MISMATCH), refused.getMessage());
            assertTrue(refused.getMessage().contains("schema_version"), refused.getMessage());
        }
    }

    @Test
    void testHelperNeverDropsAMismatchedDatabase() throws IOException, SQLException {
        MySqlTestDb.insertUsers(db, "an");
        schemaBroken = true;
        execute("UPDATE server_meta SET value = '2' WHERE name = 'schema_version'");
        db.close();

        IOException refused = assertThrows(IOException.class, () -> MySqlTestDb.open().close());
        assertTrue(refused.getMessage().startsWith(MISMATCH), refused.getMessage());

        // The rows are still there: repair the version by hand and look.
        try (Connection c = DriverManager.getConnection(
                        MySqlTestDb.url(), MySqlTestDb.user(), new String(MySqlTestDb.password()));
                Statement statement = c.createStatement()) {
            statement.executeUpdate("UPDATE server_meta SET value = '1' WHERE name = 'schema_version'");
            try (ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM users")) {
                rows.next();
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    @Test
    void wrongPasswordMessageHidesPassword() {
        IOException refused = assertThrows(IOException.class, () -> Database.open(
                MySqlTestDb.url(), MySqlTestDb.user(), "sai-mat-khau-123".toCharArray()));
        assertTrue(refused.getMessage().startsWith("Không thể kết nối MySQL:"), refused.getMessage());
        assertFalse(refused.getMessage().contains("sai-mat-khau-123"));
    }

    @Test
    void inTransactionRollsBackOnFailure() throws IOException {
        IOException failure = assertThrows(IOException.class, () -> db.inTransaction(c -> {
            try (Statement statement = c.createStatement()) {
                statement.executeUpdate("INSERT INTO users (username, password_hash) VALUES ('an', 'x')");
            }
            throw new SQLException("boom");
        }));

        assertEquals("SQLException: boom", failure.getMessage());
        assertEquals("0", scalar("SELECT COUNT(*) FROM users"));
    }

    @Test
    void inTransactionCommitsResult() throws IOException {
        MySqlTestDb.insertUsers(db, "an", "binh");

        assertEquals("2", scalar("SELECT COUNT(*) FROM users"));
    }

    @Test
    void secondStorageOnSameDatabaseIsRefused() {
        db.acquireStorage();

        IllegalStateException refused = assertThrows(IllegalStateException.class, db::acquireStorage);
        assertEquals("Storage already open on this database", refused.getMessage());

        db.releaseStorage();
        db.acquireStorage();
    }

    private static Database openAgain() throws IOException {
        return Database.open(MySqlTestDb.url(), MySqlTestDb.user(), MySqlTestDb.password());
    }

    private static void ensure(Connection c) throws SQLException {
        try {
            Schema.ensure(c);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private void execute(String sql) throws IOException {
        db.query(c -> {
            try (Statement statement = c.createStatement()) {
                statement.execute(sql);
            }
            return null;
        });
    }

    private String scalar(String sql) throws IOException {
        return db.query(c -> {
            try (Statement statement = c.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
                rows.next();
                return rows.getString(1);
            }
        });
    }
}
