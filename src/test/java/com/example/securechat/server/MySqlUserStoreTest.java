package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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

    /** The server may still be committing when the client gives up; the reload has to wait for the outcome. */
    @Test
    void writeStillCommittingIsSeenByTheReload() throws Exception {
        UserData real = data();
        List<Thread> commits = new ArrayList<>();
        UserStore store = UserStore.open(new UserData() {
            @Override
            public Map<String, String> load() throws IOException {
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                commits.add(MySqlTestDb.commitLater(c -> {
                    MySqlUserData.insertRows(c, Map.of(username, encodedHash));
                    return null;
                }, Duration.ofSeconds(1)));
                throw new IOException("read timed out");
            }
        });
        try {
            assertEquals(UserStore.RegisterOutcome.CREATED, store.register("dung", hash("Dung@123")));

            assertEquals(1, storedRows());
        } finally {
            for (Thread commit : commits) commit.join();
        }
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
}
