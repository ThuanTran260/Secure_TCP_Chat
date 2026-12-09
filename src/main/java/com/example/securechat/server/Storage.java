package com.example.securechat.server;

import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * All the stores of one server, built on one backend: files in the data directory, or a MySQL database
 * with only the attachment contents in the data directory.
 *
 * <p>{@link FileStore} sets aside content its index does not know, so a data directory belongs to one index.
 * A directory used with MySQL carries the database's id in {@code files/.store-id}, and both factories
 * check it before they build the file store.
 */
public final class Storage implements AutoCloseable {
    static final String USED_BY_MYSQL =
            "Thư mục dữ liệu đang được dùng cho MySQL, hãy chọn thư mục khác cho chế độ JSON: ";
    private static final String DIR_MISMATCH = "Thư mục dữ liệu không khớp với cơ sở dữ liệu: ";
    private static final String STORE_ID_FILE = ".store-id";
    static final String STORE_ID_KEY = "files_store_id";

    private final UserStore users;
    private final HistoryStore history;
    private final GroupStore groups;
    private final ProfileStore profiles;
    private final FriendStore friends;
    private final FileStore files;
    private final Path dataDir;
    /** Null in JSON mode. */
    private final Database db;
    private boolean closed;

    private Storage(UserStore users, HistoryStore history, GroupStore groups, ProfileStore profiles,
                    FriendStore friends, FileStore files, Path dataDir, Database db) {
        this.users = users;
        this.history = history;
        this.groups = groups;
        this.profiles = profiles;
        this.friends = friends;
        this.files = files;
        this.dataDir = dataDir;
        this.db = db;
    }

    /**
     * Stores kept as files in {@code dataDir}; accounts come from {@code users}.
     *
     * @throws IOException if the directory cannot be opened or belongs to a MySQL database
     */
    static Storage json(UserStore users, Path dataDir) throws IOException {
        Objects.requireNonNull(users, "users");
        // Also refuses when it cannot be told whether the id is there.
        if (!Files.notExists(dataDir.resolve("files").resolve(STORE_ID_FILE))) {
            throw new IOException(USED_BY_MYSQL + dataDir);
        }
        return new Storage(users,
                new HistoryStore(dataDir.resolve("history")),
                new GroupStore(dataDir.resolve("groups.json")),
                new ProfileStore(dataDir.resolve("profiles.json")),
                new FriendStore(dataDir.resolve("friends.json")),
                new FileStore(dataDir.resolve("files")),
                dataDir, null);
    }

    /** Work on the database that must wait for the data directory to be accepted. */
    @FunctionalInterface
    interface Preparation {
        void run() throws IOException;
    }

    static Storage mysql(Database db, Path dataDir) throws IOException {
        return mysql(db, dataDir, () -> {});
    }

    /**
     * Stores kept in {@code db}, with attachment contents in {@code dataDir}. Only one can be open on a
     * database at a time; closing it does not close {@code db}. {@code preparation} runs after the directory
     * is accepted and before any store reads the database.
     *
     * @throws IOException if the database cannot be read or the directory belongs to something else
     * @throws IllegalStateException if the database already has an open storage
     */
    static Storage mysql(Database db, Path dataDir, Preparation preparation) throws IOException {
        return mysql(db, dataDir, preparation, Database::inTransaction);
    }

    /** {@code historyCommit} runs the message inserts; tests replace it to make them fail. */
    static Storage mysql(Database db, Path dataDir, Preparation preparation, MySqlHistoryData.Commit historyCommit)
            throws IOException {
        db.acquireStorage();
        boolean opened = false;
        try {
            Path filesDir = dataDir.resolve("files");
            // Must come first: the file store would empty a directory that is not this database's.
            bind(db, dataDir, filesDir);
            preparation.run();
            Storage storage = new Storage(UserStore.open(new MySqlUserData(db)),
                    new HistoryStore(new MySqlHistoryData(db, historyCommit)),
                    new GroupStore(new MySqlGroupData(db)),
                    new ProfileStore(new MySqlProfileData(db)),
                    new FriendStore(new MySqlFriendData(db)),
                    new FileStore(filesDir, new MySqlFileIndex(db)),
                    dataDir, db);
            opened = true;
            return storage;
        } finally {
            if (!opened) db.releaseStorage();
        }
    }

    UserStore users() { return users; }
    HistoryStore history() { return history; }
    GroupStore groups() { return groups; }
    ProfileStore profiles() { return profiles; }
    FriendStore friends() { return friends; }
    FileStore files() { return files; }

    /** Whether the one-time setup step {@code key} has already run on this storage. */
    boolean seeded(String key) throws IOException {
        // A marker that cannot be examined must not pass for a missing one: seeding again undoes removals.
        if (db == null) return JsonFiles.present(dataDir.resolve(key));
        return meta(db, key) != null;
    }

    void markSeeded(String key) throws IOException {
        if (db == null) {
            try {
                Files.createFile(dataDir.resolve(key));
            } catch (FileAlreadyExistsException alreadyMarked) {
                // Marking twice changes nothing.
            }
            return;
        }
        db.inTransaction(c -> {
            markSeededRow(c, key);
            return null;
        });
    }

    /** Records in {@code server_meta}, on the caller's transaction, that the setup step {@code key} has run. */
    static void markSeededRow(Connection c, String key) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT INTO server_meta (name, value) VALUES (?, '1') ON DUPLICATE KEY UPDATE value = '1'")) {
            insert.setString(1, key);
            insert.executeUpdate();
        }
    }

    /** Writes, on the caller's transaction, the id that ties the database to its data directory. */
    static void insertStoreId(Connection c, String id) throws SQLException {
        try (PreparedStatement insert = c.prepareStatement("INSERT INTO server_meta (name, value) VALUES (?, ?)")) {
            insert.setString(1, STORE_ID_KEY);
            insert.setString(2, id);
            insert.executeUpdate();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (db != null) db.releaseStorage();
    }

    /**
     * Ties the data directory to the database through an id kept in both, or refuses the pair. A missing id
     * file is written again only while no file is stored on either side, which covers a stop between the
     * two writes; later, an empty directory is more likely the wrong one.
     */
    private static void bind(Database db, Path dataDir, Path filesDir) throws IOException {
        String dbId = meta(db, STORE_ID_KEY);
        String fileId = readStoreId(filesDir);
        if (fileId != null && !ConversationIds.isValidFileId(fileId)) {
            throw new IOException(DIR_MISMATCH + dataDir + " (.store-id hỏng)");
        }
        if (dbId == null && fileId == null) {
            if (holdsContent(filesDir) || holdsJsonData(dataDir)) throw new IOException(DIR_MISMATCH + dataDir);
            String id = UUID.randomUUID().toString();
            db.inTransaction(c -> {
                insertStoreId(c, id);
                return null;
            });
            writeStoreId(filesDir, id);
        } else if (dbId != null && fileId == null && !holdsContent(filesDir) && !holdsJsonData(dataDir)
                && new MySqlFileIndex(db).ids().isEmpty()) {
            writeStoreId(filesDir, dbId);
        } else if (dbId == null || !dbId.equals(fileId)) {
            throw new IOException(DIR_MISMATCH + dataDir);
        }
    }

    private static String meta(Database db, String name) throws IOException {
        return db.query(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT value FROM server_meta WHERE name = ?")) {
                select.setString(1, name);
                try (ResultSet row = select.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        });
    }

    /** Null only when there is no id file; one that cannot be read is an error, a damaged one is returned. */
    private static String readStoreId(Path filesDir) throws IOException {
        try {
            // Unlike readString, this does not fail on bytes that are not text.
            return new String(Files.readAllBytes(filesDir.resolve(STORE_ID_FILE)), StandardCharsets.UTF_8).strip();
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    /**
     * Writes beside the target, flushes to disk and then moves into place: a half-written or empty id would
     * lock the directory out of its database.
     */
    static void writeStoreId(Path filesDir, String id) throws IOException {
        Files.createDirectories(filesDir);
        Path temporary = Files.createTempFile(filesDir, "store-id-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer bytes = ByteBuffer.wrap(id.getBytes(StandardCharsets.UTF_8));
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            Path target = filesDir.resolve(STORE_ID_FILE);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Whether a JSON server has used the directory, or it cannot be told that none has. */
    private static boolean holdsJsonData(Path dataDir) {
        return Stream.of("friends.json", "groups.json", "profiles.json", "history", ServerMain.FRIENDS_SEEDED)
                .anyMatch(name -> !Files.notExists(dataDir.resolve(name)));
    }

    private static boolean holdsContent(Path filesDir) throws IOException {
        if (Files.notExists(filesDir)) return false;
        try (var paths = Files.list(filesDir)) {
            return paths.anyMatch(p -> p.getFileName().toString().endsWith(".bin"));
        }
    }
}
