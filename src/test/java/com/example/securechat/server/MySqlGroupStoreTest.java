package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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

    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an", "binh");
        GroupStore.Group created = open().create("Nhóm", "an", List.of("binh"));
        GroupStore store = new GroupStore(losingTheAcknowledgement(data()));

        IOException thrown = assertThrows(IOException.class, () -> store.rename(created.id(), "Mới"));

        assertEquals("simulated lost ack", thrown.getMessage());
        assertEquals("Mới", store.find(created.id()).orElseThrow().name());
        assertEquals(store.groupsOf("an"), open().groupsOf("an"));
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

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static GroupData losingTheAcknowledgement(GroupData real) {
        return new GroupData() {
            @Override
            public List<GroupStore.Group> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                real.upsert(group, after);
                throw new IOException("simulated lost ack");
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                real.delete(groupId, after);
                throw new IOException("simulated lost ack");
            }
        };
    }
}
