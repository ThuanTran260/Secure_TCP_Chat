package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlUserStoreTest extends UserStoreContract {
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

    @Override
    UserData data() {
        return new MySqlUserData(db);
    }

    @Override
    void addUsers(String... names) throws IOException {
        MySqlTestDb.insertUsers(db, names);
    }

    @Override
    int storedRows() throws IOException {
        return db.query(c -> {
            try (Statement statement = c.createStatement();
                    ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM users")) {
                rows.next();
                return rows.getInt(1);
            }
        });
    }

    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        UserStore store = UserStore.open(losingTheAcknowledgement(data()));
        String encoded = hash("Dung@123");
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", encoded));
            assertTrue(logs.contains("Account database write failed"), logs.messages().toString());
            assertTrue(logs.messages().stream().noneMatch(m -> m.contains(encoded)), logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertTrue(store.exists("dung"));
        assertEquals(UserStore.RegisterOutcome.TAKEN, store.register("dung", encoded));
        assertEquals(1, storedRows());
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static UserData losingTheAcknowledgement(UserData real) {
        return new UserData() {
            @Override
            public Map<String, String> load() throws IOException {
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                real.insert(username, encodedHash, after);
                throw new IOException("simulated lost ack");
            }
        };
    }
}
