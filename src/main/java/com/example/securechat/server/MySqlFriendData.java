package com.example.securechat.server;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Friendships and requests in the {@code friendships} and {@code friend_requests} tables. */
final class MySqlFriendData implements FriendData {
    private final Database db;

    MySqlFriendData(Database db) {
        this.db = db;
    }

    /**
     * Reads under a shared lock in its own transaction, which waits for a commit still in flight: after a
     * failed write the reload must give the final answer. Nothing else writes at start-up, so the lock costs
     * nothing there.
     */
    @Override
    public FriendStore.Snapshot load() throws IOException {
        return db.inTransaction(c -> {
            // Requests first: accepting one deletes the request row before it inserts the friendship, and
            // reading in that order keeps a reload from deadlocking with a write still in flight.
            List<FriendStore.Request> requests = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT from_user, to_user FROM friend_requests ORDER BY seq FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) requests.add(new FriendStore.Request(rows.getString(1), rows.getString(2)));
            }
            List<FriendStore.Friendship> friendships = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT user_a, user_b FROM friendships ORDER BY seq FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    friendships.add(new FriendStore.Friendship(rows.getString(1), rows.getString(2)));
                }
            }
            return new FriendStore.Snapshot(friendships, requests);
        });
    }

    /** Applies only the changed rows; removals go first. */
    @Override
    public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
        db.inTransaction(c -> {
            for (FriendStore.Friendship f : delta.removeFriends()) {
                update(c, "DELETE FROM friendships WHERE user_a = ? AND user_b = ?", f.first(), f.second());
            }
            for (FriendStore.Request r : delta.removeRequests()) {
                update(c, "DELETE FROM friend_requests WHERE from_user = ? AND to_user = ?", r.from(), r.to());
            }
            for (FriendStore.Friendship f : delta.addFriends()) insertFriendship(c, f);
            for (FriendStore.Request r : delta.addRequests()) insertRequest(c, r);
            return null;
        });
    }

    /** Writes one friendship row on the caller's transaction; rows are read back in insertion order. */
    static void insertFriendship(Connection c, FriendStore.Friendship f) throws SQLException {
        update(c, "INSERT INTO friendships (user_a, user_b) VALUES (?, ?)", f.first(), f.second());
    }

    /** Writes one request row on the caller's transaction; rows are read back in insertion order. */
    static void insertRequest(Connection c, FriendStore.Request r) throws SQLException {
        update(c, "INSERT INTO friend_requests (from_user, to_user) VALUES (?, ?)", r.from(), r.to());
    }

    private static void update(Connection c, String sql, String first, String second) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            statement.setString(1, first);
            statement.setString(2, second);
            statement.executeUpdate();
        }
    }
}
