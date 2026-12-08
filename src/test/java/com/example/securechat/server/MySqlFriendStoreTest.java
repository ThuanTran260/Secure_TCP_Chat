package com.example.securechat.server;

import static com.example.securechat.server.FriendStore.Relation.OUTGOING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.Statement;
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

    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an", "binh");
        FriendStore store = new FriendStore(losingTheAcknowledgement(data()));

        IOException thrown = assertThrows(IOException.class, () -> store.request("an", "binh"));

        assertEquals("simulated lost ack", thrown.getMessage());
        assertEquals(Map.of("binh", OUTGOING), store.relationsOf("an"));
        assertEquals(Map.of("binh", OUTGOING), open().relationsOf("an"));
        // The cache knows the row exists, so asking again does not insert it twice.
        assertEquals(OUTGOING, store.request("an", "binh"));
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

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static FriendData losingTheAcknowledgement(FriendData real) {
        return new FriendData() {
            @Override
            public FriendStore.Snapshot load() throws IOException {
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                real.write(delta, after);
                throw new IOException("simulated lost ack");
            }
        };
    }
}
