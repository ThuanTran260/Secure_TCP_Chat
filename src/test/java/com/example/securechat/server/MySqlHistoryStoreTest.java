package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.JsonCodec;
import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlHistoryStoreTest extends HistoryStoreContract {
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
    HistoryData data() {
        return new MySqlHistoryData(db);
    }

    /** Replay reads only the payload, so a round trip would not notice an unwritten column. */
    @Test
    void columnsHoldTheMessageFields() throws IOException {
        ChatMessage message = ChatMessage.chatIn("dm:an:binh", 1, "an", "Chào 😀", 1_234_567_890_123L);
        ChatMessage system = ChatMessage.system("bảo trì");
        HistoryStore store = open();
        store.append("dm:an:binh", message);
        store.append("lobby", system);
        ChatMessage storedSystem = system.copy();
        storedSystem.setTo("lobby");

        List<List<Object>> rows = db.query(c -> {
            List<List<Object>> found = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT conversation_id, type, sender, content, sent_at, payload FROM messages ORDER BY id");
                    ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    found.add(Arrays.asList(row.getString(1), row.getString(2), row.getString(3), row.getString(4),
                            row.getObject(5, Long.class), row.getString(6)));
                }
            }
            return found;
        });

        assertEquals(List.of(
                Arrays.asList("dm:an:binh", "message", "an", "Chào 😀", 1_234_567_890_123L,
                        JsonCodec.encode(message)),
                Arrays.asList("lobby", "system", null, "bảo trì", null, JsonCodec.encode(storedSystem))), rows);
    }

    @Test
    void corruptPayloadRowSkipped() throws IOException {
        HistoryStore store = open();
        store.append("lobby", ChatMessage.chatIn("lobby", 1, "an", "trước", 1));
        db.inTransaction(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO messages (conversation_id, type, payload) VALUES ('lobby', 'message', '{')")) {
                insert.executeUpdate();
            }
            return null;
        });
        store.append("lobby", ChatMessage.chatIn("lobby", 2, "binh", "sau", 2));

        assertEquals(List.of("trước", "sau"),
                open().recent("lobby", 50).stream().map(ChatMessage::getContent).toList());
    }
}
