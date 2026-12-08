package com.example.securechat.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The MySQL tables: creates the missing ones and refuses a database that does not match. */
public final class Schema {
    static final int VERSION = 1;

    /** Every table, listed so that each comes after the tables it references. */
    public static final List<String> TABLES = List.of(
            "server_meta", "users", "profiles", "friendships", "friend_requests",
            "chat_groups", "group_members", "messages", "files");

    static final String MISMATCH = "Cấu trúc cơ sở dữ liệu không khớp: ";

    private static final String RESOURCE = "/securechat/schema.sql";

    /** The columns schema.sql creates; a table changed by hand no longer matches. */
    private static final Map<String, Set<String>> COLUMNS = Map.of(
            "server_meta", Set.of("name", "value"),
            "users", Set.of("username", "password_hash", "created_at"),
            "profiles", Set.of("username", "display_name", "avatar_file_id", "cover_file_id",
                    "birth_date", "gender", "bio"),
            "friendships", Set.of("seq", "user_a", "user_b", "created_at"),
            "friend_requests", Set.of("seq", "from_user", "to_user", "created_at"),
            "chat_groups", Set.of("seq", "id", "name", "owner", "created_at"),
            "group_members", Set.of("group_id", "username", "join_order"),
            "messages", Set.of("id", "conversation_id", "type", "sender", "content", "sent_at", "payload"),
            "files", Set.of("seq", "file_id", "conversation_id", "uploader", "file_name", "mime",
                    "size", "kind", "caption", "uploaded_at"));

    private Schema() {}

    /**
     * Creates the missing tables, then checks the schema version and the columns of every table.
     *
     * @throws IOException if the database does not match this server
     */
    public static void ensure(Connection c) throws SQLException, IOException {
        try (Statement statement = c.createStatement()) {
            for (String sql : statements()) statement.execute(sql);
            statement.execute(
                    "INSERT IGNORE INTO server_meta (name, value) VALUES ('schema_version', '" + VERSION + "')");
            try (ResultSet row = statement.executeQuery(
                    "SELECT value FROM server_meta WHERE name = 'schema_version'")) {
                String found = row.next() ? row.getString(1) : null;
                if (!String.valueOf(VERSION).equals(found)) {
                    throw new IOException(MISMATCH + "schema_version là " + found + ", cần " + VERSION);
                }
            }
            checkColumns(statement);
        }
    }

    private static void checkColumns(Statement statement) throws SQLException, IOException {
        Map<String, Set<String>> actual = new HashMap<>();
        try (ResultSet rows = statement.executeQuery(
                "SELECT table_name, column_name FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE()")) {
            while (rows.next()) {
                actual.computeIfAbsent(rows.getString(1), table -> new HashSet<>()).add(rows.getString(2));
            }
        }
        List<String> differences = new ArrayList<>();
        for (String table : TABLES) {
            Set<String> expected = COLUMNS.get(table);
            Set<String> found = actual.getOrDefault(table, Set.of());
            Set<String> missing = new TreeSet<>(expected);
            missing.removeAll(found);
            if (!missing.isEmpty()) differences.add(table + ": thiếu " + String.join(", ", missing));
            Set<String> extra = new TreeSet<>(found);
            extra.removeAll(expected);
            if (!extra.isEmpty()) differences.add(table + ": thừa " + String.join(", ", extra));
        }
        if (!differences.isEmpty()) throw new IOException(MISMATCH + String.join("; ", differences));
    }

    private static List<String> statements() throws IOException {
        try (InputStream in = Schema.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IOException("Missing resource " + RESOURCE);
            String script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            List<String> statements = new ArrayList<>();
            for (String sql : script.split("(?m);[ \\t]*$")) {
                if (!sql.isBlank()) statements.add(sql.strip());
            }
            return statements;
        }
    }
}
