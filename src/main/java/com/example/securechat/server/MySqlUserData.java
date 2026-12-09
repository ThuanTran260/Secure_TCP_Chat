package com.example.securechat.server;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** Accounts in the {@code users} table. */
final class MySqlUserData implements UserData {
    private final Database db;

    MySqlUserData(Database db) {
        this.db = db;
    }

    /**
     * Reads under a shared lock in its own transaction, which waits for a commit still in flight: after a
     * failed write the reload must give the final answer. Nothing else writes at start-up, so the lock costs
     * nothing there.
     */
    @Override
    public Map<String, String> load() throws IOException {
        return db.inTransaction(c -> {
            Map<String, String> users = new HashMap<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT username, password_hash FROM users FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) users.put(rows.getString(1), rows.getString(2));
            }
            return users;
        });
    }

    @Override
    public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
        insertAll(Map.of(username, encodedHash));
    }

    /** Stores several new accounts, all or none. */
    void insertAll(Map<String, String> usernameToEncoded) throws IOException {
        db.inTransaction(c -> {
            insertRows(c, usernameToEncoded);
            return null;
        });
    }

    /** Writes the account rows on the caller's connection and transaction. */
    static void insertRows(Connection c, Map<String, String> usernameToEncoded) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO users (username, password_hash) VALUES (?, ?)")) {
            for (Map.Entry<String, String> account : usernameToEncoded.entrySet()) {
                insert.setString(1, account.getKey());
                insert.setString(2, account.getValue());
                insert.executeUpdate();
            }
        }
    }
}
