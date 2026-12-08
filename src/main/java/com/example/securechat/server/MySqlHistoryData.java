package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.InvalidMessageException;
import com.example.securechat.model.JsonCodec;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** History in the {@code messages} table; {@code payload} is the record, the other columns describe it. */
final class MySqlHistoryData implements HistoryData {
    private final Database db;

    MySqlHistoryData(Database db) {
        this.db = db;
    }

    @Override
    public void append(String conversationId, ChatMessage stored) throws IOException {
        db.inTransaction(c -> {
            insertRow(c, conversationId, stored);
            return null;
        });
    }

    /** Writes one message row on the caller's transaction; a conversation is read back in insertion order. */
    static void insertRow(Connection c, String conversationId, ChatMessage stored) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO messages (conversation_id, type, sender, content, sent_at, payload) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, conversationId);
            insert.setString(2, stored.getType());
            insert.setString(3, stored.getFrom());
            insert.setString(4, stored.getContent());
            insert.setObject(5, stored.getTimestamp());
            insert.setString(6, JsonCodec.encode(stored));
            insert.executeUpdate();
        }
    }

    @Override
    public List<ChatMessage> recent(String conversationId, int limit) throws IOException {
        return db.query(c -> {
            List<ChatMessage> newestFirst = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT payload FROM messages WHERE conversation_id = ? "
                            + "AND type IN ('message', 'group_notice') ORDER BY id DESC LIMIT ?")) {
                select.setString(1, conversationId);
                select.setInt(2, limit);
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) {
                        try {
                            newestFirst.add(JsonCodec.decode(rows.getString(1)));
                        } catch (InvalidMessageException ignored) {
                            // A damaged record must not hide the rest of the history.
                        }
                    }
                }
            }
            Collections.reverse(newestFirst);
            return List.copyOf(newestFirst);
        });
    }
}
