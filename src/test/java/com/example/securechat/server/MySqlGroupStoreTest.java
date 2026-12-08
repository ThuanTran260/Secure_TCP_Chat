package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
