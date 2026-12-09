package com.example.securechat.server;

import static com.example.securechat.server.FriendStore.Relation.OUTGOING;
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
class MySqlFriendStoreTest extends FriendStoreContract {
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
    FriendData data() {
        return new MySqlFriendData(db);
    }

    @Override
    void addUsers(String... names) throws IOException {
        MySqlTestDb.insertUsers(db, names);
    }

    /** The server may still be committing when the client gives up; the reload has to wait for the outcome. */
    @Test
    void writeStillCommittingIsSeenByTheReload() throws Exception {
        addUsers("an", "binh");
        FriendData real = data();
        List<Thread> commits = new ArrayList<>();
        FriendStore store = new FriendStore(new FriendData() {
            @Override
            public FriendStore.Snapshot load() throws IOException {
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                commits.add(MySqlTestDb.commitLater(c -> {
                    MySqlFriendData.insertRequest(c, new FriendStore.Request("an", "binh"));
                    return null;
                }, Duration.ofSeconds(1)));
                throw new IOException("read timed out");
            }
        });
        try {
            assertEquals(OUTGOING, store.request("an", "binh"));

            assertEquals(Map.of("binh", OUTGOING), open().relationsOf("an"));
        } finally {
            for (Thread commit : commits) commit.join();
        }
    }

    @Test
    void friendshipRowIsSortedPair() throws IOException {
        addUsers("an", "binh");
        FriendStore store = open();
        store.request("binh", "an");
        store.respond("an", "binh", true);

        List<String> rows = db.query(c -> {
            List<String> found = new ArrayList<>();
            try (Statement statement = c.createStatement();
                    ResultSet result = statement.executeQuery("SELECT user_a, user_b FROM friendships")) {
                while (result.next()) found.add(result.getString("user_a") + "," + result.getString("user_b"));
            }
            return found;
        });
        assertEquals(List.of("an,binh"), rows);
    }
}
