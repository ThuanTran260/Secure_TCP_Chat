package com.example.securechat.server;

import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** File metadata in the {@code files} table; {@code seq} orders uploads that share a millisecond. */
final class MySqlFileIndex implements FileIndex {
    private static final String SELECT = "SELECT file_id, conversation_id, uploader, file_name, mime, size, kind, "
            + "caption, uploaded_at FROM files ";
    private final Database db;

    MySqlFileIndex(Database db) {
        this.db = db;
    }

    @Override
    public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
        db.inTransaction(c -> {
            insertRow(c, meta, uploadedAt);
            return null;
        });
    }

    /** Writes one file row on the caller's transaction. */
    static void insertRow(Connection c, FileStore.FileMeta meta, long uploadedAt) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO files (file_id, conversation_id, uploader, file_name, mime, size, kind, caption, "
                        + "uploaded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            insert.setString(1, meta.fileId());
            insert.setString(2, meta.conversationId());
            insert.setString(3, meta.uploader());
            insert.setString(4, meta.fileName());
            insert.setString(5, meta.mime());
            insert.setLong(6, meta.size());
            insert.setString(7, meta.kind());
            insert.setString(8, meta.caption());
            insert.setLong(9, uploadedAt);
            insert.executeUpdate();
        }
    }

    @Override
    public Optional<FileStore.StoredFile> find(String fileId) throws IOException {
        // The collation ignores trailing spaces, so only a well-formed id may reach SQL.
        if (!ConversationIds.isValidFileId(fileId)) return Optional.empty();
        return db.query(c -> {
            try (PreparedStatement select = c.prepareStatement(SELECT + "WHERE file_id = ?")) {
                select.setString(1, fileId);
                try (ResultSet row = select.executeQuery()) {
                    return row.next() ? Optional.of(read(row)) : Optional.empty();
                }
            }
        });
    }

    /** A locking read, which waits for an insert in progress. Downloads use {@link #find}, which takes no lock. */
    @Override
    public boolean stored(String fileId) throws IOException {
        if (!ConversationIds.isValidFileId(fileId)) return false;
        return db.inTransaction(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT 1 FROM files WHERE file_id = ? FOR UPDATE")) {
                select.setString(1, fileId);
                try (ResultSet row = select.executeQuery()) {
                    return row.next();
                }
            }
        });
    }

    @Override
    public List<FileStore.StoredFile> list(String conversationId, int limit) throws IOException {
        return db.query(c -> {
            List<FileStore.StoredFile> found = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                    SELECT + "WHERE conversation_id = ? ORDER BY uploaded_at DESC, seq DESC LIMIT ?")) {
                select.setString(1, conversationId);
                select.setInt(2, Math.max(limit, 0));
                try (ResultSet rows = select.executeQuery()) {
                    while (rows.next()) found.add(read(rows));
                }
            }
            return found;
        });
    }

    @Override
    public boolean remove(String fileId) throws IOException {
        if (!ConversationIds.isValidFileId(fileId)) return false;
        return db.inTransaction(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM files WHERE file_id = ?")) {
                delete.setString(1, fileId);
                return delete.executeUpdate() > 0;
            }
        });
    }

    @Override
    public Set<String> ids() throws IOException {
        return db.query(c -> {
            Set<String> ids = new HashSet<>();
            try (PreparedStatement select = c.prepareStatement("SELECT file_id FROM files");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) ids.add(rows.getString(1));
            }
            return ids;
        });
    }

    private static FileStore.StoredFile read(ResultSet row) throws SQLException {
        return new FileStore.StoredFile(new FileStore.FileMeta(row.getString(1), row.getString(2), row.getString(3),
                row.getString(4), row.getString(5), row.getLong(6), row.getString(7), row.getString(8)),
                row.getLong(9));
    }
}
