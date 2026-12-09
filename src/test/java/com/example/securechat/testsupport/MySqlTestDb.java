package com.example.securechat.testsupport;

import com.example.securechat.server.Database;
import com.example.securechat.server.Schema;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

/** The throwaway MySQL database behind the tests gated on {@code CHAT_TEST_DB_URL}. */
public final class MySqlTestDb {
    private static final String DUMMY_HASH = "test-only-not-a-password-hash";

    private MySqlTestDb() {}

    public static String url() {
        String url = env("CHAT_TEST_DB_URL");
        requireTestDatabase(url);
        return url;
    }

    public static String user() {
        return env("CHAT_TEST_DB_USER");
    }

    public static char[] password() {
        return env("CHAT_TEST_DB_PASSWORD").toCharArray();
    }

    /** Opens the test database as it is: a mismatched schema fails here and nothing is dropped. */
    public static Database open() throws IOException {
        return Database.open(url(), user(), password());
    }

    /** Drops every application table and creates them again, empty. */
    public static void reset(Database db) throws IOException {
        db.query(c -> {
            dropTables(c);
            try {
                Schema.ensure(c);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            return null;
        });
    }

    /** Same as {@link #reset(Database)}, for a schema so damaged that {@link #open()} refuses it. */
    public static void reset() throws IOException {
        try (Connection c = DriverManager.getConnection(url(), user(), new String(password()))) {
            dropTables(c);
            Schema.ensure(c);
        } catch (SQLException e) {
            throw new IOException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    public static void insertUsers(Database db, String... usernames) throws IOException {
        db.inTransaction(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO users (username, password_hash) VALUES (?, ?)")) {
                for (String username : usernames) {
                    insert.setString(1, username);
                    insert.setString(2, DUMMY_HASH);
                    insert.executeUpdate();
                }
            }
            return null;
        });
    }

    /**
     * Runs {@code work} on its own connection now and commits it only after {@code delay}, like a commit the
     * server is still carrying out after the client gave up on it. Join the returned thread before the test ends.
     */
    public static Thread commitLater(Database.SqlWork<?> work, Duration delay) throws IOException {
        try {
            Connection c = DriverManager.getConnection(url(), user(), new String(password()));
            c.setAutoCommit(false);
            work.run(c);
            Thread commit = new Thread(() -> {
                try (c) {
                    Thread.sleep(delay.toMillis());
                    c.commit();
                } catch (SQLException | InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }, "late-commit");
            commit.start();
            return commit;
        } catch (SQLException e) {
            throw new IOException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
    }

    /** Throws unless the database named in {@code url} ends with {@code _test}. */
    static void requireTestDatabase(String url) {
        String address = url.split("\\?", 2)[0];
        int hostStart = address.indexOf("//");
        int pathStart = hostStart < 0 ? -1 : address.indexOf('/', hostStart + 2);
        requireTestName(pathStart < 0 ? "" : address.substring(pathStart + 1));
    }

    private static void requireTestName(String database) {
        if (database == null || !database.endsWith("_test")) {
            throw new IllegalStateException(
                    "Refusing to run tests: the database name must end with _test, got '" + database + "'");
        }
    }

    private static void dropTables(Connection c) throws SQLException {
        try (Statement statement = c.createStatement()) {
            // Ask the server which database is really selected before destroying anything.
            try (ResultSet selected = statement.executeQuery("SELECT DATABASE()")) {
                selected.next();
                requireTestName(selected.getString(1));
            }
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (String table : Schema.TABLES) statement.execute("DROP TABLE IF EXISTS " + table);
            } finally {
                statement.execute("SET FOREIGN_KEY_CHECKS=1");
            }
        }
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is not set");
        return value;
    }
}
