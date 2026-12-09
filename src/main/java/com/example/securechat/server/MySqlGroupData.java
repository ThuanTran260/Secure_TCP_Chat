package com.example.securechat.server;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Groups in the {@code chat_groups} and {@code group_members} tables. */
final class MySqlGroupData implements GroupData {
    private final Database db;

    MySqlGroupData(Database db) {
        this.db = db;
    }

    /**
     * Reads under a shared lock in its own transaction, which waits for a commit still in flight: after a
     * failed write the reload must give the final answer. Nothing else writes at start-up, so the lock costs
     * nothing there.
     */
    @Override
    public List<GroupStore.Group> load() throws IOException {
        return db.inTransaction(c -> {
            // Same table order as the writes (group row, then member rows), so a reload cannot deadlock with
            // a write still in flight.
            List<String[]> groupRows = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT id, name, owner FROM chat_groups ORDER BY seq FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    groupRows.add(new String[] {rows.getString(1), rows.getString(2), rows.getString(3)});
                }
            }
            Map<String, List<String>> members = new LinkedHashMap<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT group_id, username FROM group_members ORDER BY group_id, join_order FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    members.computeIfAbsent(rows.getString(1), id -> new ArrayList<>()).add(rows.getString(2));
                }
            }
            List<GroupStore.Group> groups = new ArrayList<>();
            for (String[] row : groupRows) {
                groups.add(new GroupStore.Group(row[0], row[1], members.getOrDefault(row[0], List.of()), row[2]));
            }
            return groups;
        });
    }

    /** Writes the group row, which keeps its place in creation order, and replaces its member rows. */
    @Override
    public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
        db.inTransaction(c -> {
            saveRows(c, group);
            return null;
        });
    }

    /** Writes the group row and its member rows on the caller's transaction. */
    static void saveRows(Connection c, GroupStore.Group group) throws SQLException {
        try (PreparedStatement save = c.prepareStatement(
                "INSERT INTO chat_groups (id, name, owner) VALUES (?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE name = ?, owner = ?")) {
            save.setString(1, group.id());
            save.setString(2, group.name());
            save.setString(3, group.owner());
            save.setString(4, group.name());
            save.setString(5, group.owner());
            save.executeUpdate();
        }
        try (PreparedStatement clear = c.prepareStatement("DELETE FROM group_members WHERE group_id = ?")) {
            clear.setString(1, group.id());
            clear.executeUpdate();
        }
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO group_members (group_id, username, join_order) VALUES (?, ?, ?)")) {
            for (int order = 0; order < group.members().size(); order++) {
                insert.setString(1, group.id());
                insert.setString(2, group.members().get(order));
                insert.setInt(3, order);
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /** The member rows go with the group through {@code ON DELETE CASCADE}. */
    @Override
    public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
        db.inTransaction(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM chat_groups WHERE id = ?")) {
                delete.setString(1, groupId);
                delete.executeUpdate();
            }
            return null;
        });
    }
}
