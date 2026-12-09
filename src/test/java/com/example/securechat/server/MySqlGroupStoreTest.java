package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlGroupStoreTest extends GroupStoreContract {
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
    GroupData data() {
        return new MySqlGroupData(db);
    }

    @Override
    void addUsers(String... names) throws IOException {
        MySqlTestDb.insertUsers(db, names);
    }

    @Override
    void assertNothingStoredFor(String groupId) throws IOException {
        assertEquals(0, rows("SELECT COUNT(*) FROM chat_groups WHERE id = ?", groupId));
        assertEquals(0, rows("SELECT COUNT(*) FROM group_members WHERE group_id = ?", groupId));
    }

    /** The server may still be committing when the client gives up; the reload has to wait for the outcome. */
    @Test
    void writeStillCommittingIsSeenByTheReload() throws Exception {
        addUsers("an", "binh");
        GroupStore.Group created = open().create("Nhóm", "an", List.of("binh"));
        GroupData real = data();
        List<Thread> commits = new ArrayList<>();
        GroupStore store = new GroupStore(new GroupData() {
            @Override
            public List<GroupStore.Group> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                commits.add(MySqlTestDb.commitLater(c -> {
                    MySqlGroupData.saveRows(c, group);
                    return null;
                }, Duration.ofSeconds(1)));
                throw new IOException("read timed out");
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                throw new IOException("not used");
            }
        });
        try {
            assertEquals("Mới", store.rename(created.id(), "Mới").name());

            assertEquals("Mới", open().find(created.id()).orElseThrow().name());
        } finally {
            for (Thread commit : commits) commit.join();
        }
    }

    private int rows(String sql, String groupId) throws IOException {
        return db.query(c -> {
            try (PreparedStatement select = c.prepareStatement(sql)) {
                select.setString(1, groupId);
                try (ResultSet result = select.executeQuery()) {
                    result.next();
                    return result.getInt(1);
                }
            }
        });
    }
}
