package com.example.securechat.server;

import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;

/** Accounts in the {@code users} table. */
final class MySqlUserData implements UserData {
    private final Database db;

    MySqlUserData(Database db) {
        this.db = db;
    }

    @Override
    public Map<String, String> load() throws IOException {
        return db.query(c -> {
            Map<String, String> users = new HashMap<>();
            try (PreparedStatement select = c.prepareStatement("SELECT username, password_hash FROM users");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) users.put(rows.getString(1), rows.getString(2));
            }
            return users;
        });
    }

    @Override
    public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
        db.inTransaction(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO users (username, password_hash) VALUES (?, ?)")) {
                insert.setString(1, username);
                insert.setString(2, encodedHash);
                insert.executeUpdate();
            }
            return null;
        });
    }
}
