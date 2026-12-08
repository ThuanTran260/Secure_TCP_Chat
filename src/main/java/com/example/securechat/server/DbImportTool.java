package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.InvalidMessageException;
import com.example.securechat.model.JsonCodec;
import com.fasterxml.jackson.core.JacksonException;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Moves the data of a JSON server into an empty MySQL database and an empty data directory. The source is only
 * read. Rows go in with one transaction, so the database holds either everything or nothing.
 */
public final class DbImportTool {
    private static final String DB_NOT_EMPTY = "Cơ sở dữ liệu đã có dữ liệu, chỉ nhập vào cơ sở dữ liệu trống";
    private static final String TARGET_NOT_EMPTY = "Thư mục đích không trống: ";
    private static final String TARGET_IN_SOURCE = "Thư mục đích không được nằm trong thư mục nguồn: ";
    private static final String NOT_FOUND = "Không tìm thấy ";
    private static final String UNREADABLE = "Không đọc được ";
    private static final String UNKNOWN_RESULT =
            "Không rõ việc nhập đã hoàn tất hay chưa; kiểm tra cơ sở dữ liệu trước khi xóa ";

    private DbImportTool() {}

    /** Rows written per kind. */
    record Report(int users, int profiles, int friendships, int requests, int groups, int messages, int files) {}

    /** The report, and one line for each kind of item that was left in the source. */
    record Result(Report report, List<String> warnings) {}

    /** Runs the import transaction; replaced by tests that need it to fail at a chosen point. */
    @FunctionalInterface
    interface Commit {
        void run(Database db, Database.SqlWork<Void> work) throws IOException;
    }

    /** The command line. */
    private record Options(Path users, Path from, Path to, String dbUrl, String dbUser) {}

    /** A file to import: its metadata, its upload time and the content to copy. */
    private record Attachment(FileStore.StoredFile entry, Path content) {}

    /** A message and the conversation it belongs to. */
    private record Line(String conversationId, ChatMessage message) {}

    /** Everything read from the source. */
    private record Source(Map<String, String> users, List<ProfileStore.Profile> profiles,
                          List<FriendStore.Friendship> friendships, List<FriendStore.Request> requests,
                          List<GroupStore.Group> groups, List<Line> messages, List<Attachment> files,
                          boolean friendsSeeded, List<String> warnings) {
        Report report() {
            return new Report(users.size(), profiles.size(), friendships.size(), requests.size(), groups.size(),
                    messages.size(), files.size());
        }
    }

    public static void main(String[] args) {
        // UTF-8, because the default Windows console charset cannot encode Vietnamese.
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        System.exit(execute(args, System.getenv(), out, err));
    }

    /** Everything {@link #main} does except leaving the process; returns the exit status. */
    static int execute(String[] args, Map<String, String> environment, PrintStream out, PrintStream err) {
        try {
            Options options = parse(args);
            String password = environment.get(ServerMain.DB_PASSWORD_ENV);
            if (password == null || password.isBlank()) {
                err.println("Thiếu " + ServerMain.DB_PASSWORD_ENV);
                return 1;
            }
            Result result;
            char[] secret = password.toCharArray();
            Database db;
            try {
                db = Database.open(options.dbUrl(), options.dbUser(), secret);
            } finally {
                Arrays.fill(secret, '\0');
            }
            try (db) {
                result = importData(options.users(), options.from(), options.to(), db);
            }
            print(result, options.to(), out);
            return 0;
        } catch (FileSystemException e) {
            // Its message is only a path; the type says what is wrong with it.
            err.println(e.getClass().getSimpleName() + ": " + e.getMessage());
            return 1;
        } catch (IllegalArgumentException | IOException e) {
            err.println(e.getMessage());
            return 1;
        } catch (RuntimeException e) {
            // The message of an unforeseen failure could quote stored data.
            err.println("Lỗi không mong đợi: " + e.getClass().getSimpleName());
            return 1;
        }
    }

    static Report run(Path usersFile, Path sourceData, Path targetData, Database db) throws IOException {
        return importData(usersFile, sourceData, targetData, db).report();
    }

    static Result importData(Path usersFile, Path sourceData, Path targetData, Database db) throws IOException {
        return importData(usersFile, sourceData, targetData, db, Database::inTransaction);
    }

    static Result importData(Path usersFile, Path sourceData, Path targetData, Database db, Commit commit)
            throws IOException {
        checkSource(usersFile, sourceData);
        // Before the target: after an import that did finish, the full target must not look like the problem.
        requireEmpty(db);
        checkTarget(sourceData, targetData);
        Source source = read(usersFile, sourceData);
        check(source, usersFile);

        // The id is on disk before the database learns it: a stop in between leaves an empty database and a
        // directory that the server and this tool both refuse, so deleting that directory is enough.
        String storeId = UUID.randomUUID().toString();
        List<Path> created = new ArrayList<>();
        try {
            copyFiles(source.files(), targetData.resolve("files"), storeId, created);
        } catch (IOException | RuntimeException e) {
            throw abandon(created, "Không thể ghi vào " + targetData + ": " + describe(e), e);
        }

        try {
            commit.run(db, c -> {
                MySqlUserData.insertRows(c, source.users());
                for (ProfileStore.Profile profile : source.profiles()) MySqlProfileData.saveRow(c, profile);
                for (FriendStore.Friendship f : source.friendships()) MySqlFriendData.insertFriendship(c, f);
                for (FriendStore.Request r : source.requests()) MySqlFriendData.insertRequest(c, r);
                for (GroupStore.Group group : source.groups()) MySqlGroupData.saveRows(c, group);
                for (Line line : source.messages()) {
                    MySqlHistoryData.insertRow(c, line.conversationId(), line.message());
                }
                for (Attachment file : source.files()) {
                    MySqlFileIndex.insertRow(c, file.entry().meta(), file.entry().uploadedAt());
                }
                Storage.insertStoreId(c, storeId);
                if (source.friendsSeeded()) Storage.markSeededRow(c, ServerMain.FRIENDS_SEEDED);
                return null;
            });
        } catch (IOException | RuntimeException e) {
            // A failure can be reported although the commit landed, so ask the database.
            String stored;
            try {
                stored = committedStoreId(db);
            } catch (IOException | RuntimeException unknown) {
                StringBuilder causes = new StringBuilder(describe(e)).append("; ").append(describe(unknown));
                for (Throwable suppressed : e.getSuppressed()) causes.append("; ").append(suppressed);
                IOException failure =
                        new IOException(UNKNOWN_RESULT + targetData + "\nNguyên nhân: " + causes, e);
                failure.addSuppressed(unknown);
                throw failure;
            }
            if (!storeId.equals(stored)) {
                throw abandon(created, "Không thể ghi vào cơ sở dữ liệu, chưa có gì được nhập: " + describe(e), e);
            }
        }
        return new Result(source.report(), source.warnings());
    }

    /**
     * The stored directory id, or null. A locking read: it waits for a transaction that is still committing
     * instead of reporting the row as absent.
     */
    private static String committedStoreId(Database db) throws IOException {
        return db.inTransaction(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT value FROM server_meta WHERE name = ? FOR UPDATE")) {
                select.setString(1, Storage.STORE_ID_KEY);
                try (ResultSet row = select.executeQuery()) {
                    return row.next() ? row.getString(1) : null;
                }
            }
        });
    }

    private static Options parse(String[] args) {
        Path users = Path.of(ServerMain.DEFAULT_USERS);
        Path from = Path.of("data");
        Path to = Path.of("data-mysql");
        String dbUrl = ServerMain.DEFAULT_DB_URL;
        String dbUser = ServerMain.DEFAULT_DB_USER;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (i + 1 >= args.length) throw new IllegalArgumentException("Thiếu giá trị cho " + arg);
            String value = args[++i];
            switch (arg) {
                case "--users" -> users = Path.of(value);
                case "--from" -> from = Path.of(value);
                case "--to" -> to = Path.of(value);
                case "--db-url" -> dbUrl = value;
                case "--db-user" -> dbUser = value;
                default -> throw new IllegalArgumentException("Tham số không hợp lệ: " + arg);
            }
        }
        return new Options(users, from, to, dbUrl, dbUser);
    }

    private static void print(Result result, Path target, PrintStream out) {
        Report report = result.report();
        out.println("Đã nhập dữ liệu vào cơ sở dữ liệu. Thư mục dữ liệu MySQL: " + target);
        out.println("Tài khoản: " + report.users());
        out.println("Hồ sơ: " + report.profiles());
        out.println("Cặp bạn bè: " + report.friendships());
        out.println("Lời mời kết bạn: " + report.requests());
        out.println("Nhóm: " + report.groups());
        out.println("Tin nhắn: " + report.messages());
        out.println("File: " + report.files());
        result.warnings().forEach(out::println);
    }

    private static void checkSource(Path usersFile, Path sourceData) throws IOException {
        if (!Files.isRegularFile(usersFile)) throw new IOException(NOT_FOUND + usersFile);
        if (!Files.isDirectory(sourceData)) throw new IOException(NOT_FOUND + sourceData);
        // Also refuses when it cannot be told whether the id is there.
        if (!Files.notExists(sourceData.resolve("files").resolve(".store-id"))) {
            throw new IOException(Storage.USED_BY_MYSQL + sourceData);
        }
    }

    private static void checkTarget(Path sourceData, Path targetData) throws IOException {
        if (!Files.notExists(targetData) && !isEmptyDirectory(targetData)) {
            throw new IOException(TARGET_NOT_EMPTY + targetData);
        }
        if (resolved(targetData).startsWith(sourceData.toRealPath())) {
            throw new IOException(TARGET_IN_SOURCE + targetData);
        }
    }

    private static boolean isEmptyDirectory(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return false;
        try (var paths = Files.list(dir)) {
            return paths.findAny().isEmpty();
        }
    }

    /** The real path of a directory that may not exist yet: links are followed as far as it exists. */
    private static Path resolved(Path path) throws IOException {
        Path absolute = path.toAbsolutePath().normalize();
        Path existing = absolute;
        while (existing.getParent() != null && !Files.exists(existing)) existing = existing.getParent();
        return existing.toRealPath().resolve(existing.relativize(absolute));
    }

    /** Opening the database records the schema version; anything else means it has been used. */
    private static void requireEmpty(Database db) throws IOException {
        boolean used = db.query(c -> {
            for (String table : Schema.TABLES) {
                String sql = "SELECT 1 FROM " + table
                        + ("server_meta".equals(table) ? " WHERE name <> 'schema_version'" : "") + " LIMIT 1";
                try (PreparedStatement select = c.prepareStatement(sql); ResultSet row = select.executeQuery()) {
                    if (row.next()) return true;
                }
            }
            return false;
        });
        if (used) throw new IOException(DB_NOT_EMPTY);
    }

    /**
     * Reads what the JSON server would show. Stores are not built on the source: opening some of them moves,
     * deletes or creates files.
     */
    private static Source read(Path usersFile, Path sourceData) throws IOException {
        Path dir = sourceData.toRealPath();
        List<String> warnings = new ArrayList<>();

        Map<String, String> users = readDocument(usersFile, () -> UserStore.load(usersFile).encodedHashes());

        Path friendsFile = dir.resolve("friends.json");
        FriendStore.Snapshot friends = !present(friendsFile)
                ? new FriendStore.Snapshot(List.of(), List.of())
                : readDocument(friendsFile, () -> new JsonFriendData(friendsFile).load());
        Set<FriendStore.Friendship> friendships = new LinkedHashSet<>(friends.friendships());
        Set<FriendStore.Request> requests = new LinkedHashSet<>(friends.requests());

        // Keyed like the stores' caches: a repeated key keeps its first place and its last value.
        Path groupsFile = dir.resolve("groups.json");
        Map<String, GroupStore.Group> groups = new LinkedHashMap<>();
        if (present(groupsFile)) {
            for (GroupStore.Group group : readDocument(groupsFile, () -> new JsonGroupData(groupsFile).load())) {
                if (!GroupStore.hasValidId(group)) {
                    throw new IOException(groupsFile + " có mã nhóm không hợp lệ");
                }
                groups.put(group.id(), group);
            }
        }
        Path profilesFile = dir.resolve("profiles.json");
        Map<String, ProfileStore.Profile> profiles = new LinkedHashMap<>();
        if (present(profilesFile)) {
            for (ProfileStore.Profile profile
                    : readDocument(profilesFile, () -> new JsonProfileData(profilesFile).load())) {
                profiles.put(profile.username(), profile);
            }
        }

        List<Line> messages = readHistory(dir.resolve("history"), warnings);
        List<Attachment> files = readFiles(dir.resolve("files"), warnings);

        return new Source(users, List.copyOf(profiles.values()), List.copyOf(friendships), List.copyOf(requests),
                List.copyOf(groups.values()), messages, files,
                present(dir.resolve(ServerMain.FRIENDS_SEEDED)), warnings);
    }

    /** False only when the path is surely absent; one that cannot be examined must not pass for no data. */
    private static boolean present(Path path) throws IOException {
        if (Files.notExists(path)) return false;
        if (!Files.exists(path)) throw new IOException(UNREADABLE + path);
        return true;
    }

    @FunctionalInterface
    private interface Reading<T> {
        T read() throws IOException;
    }

    private static <T> T readDocument(Path file, Reading<T> reading) throws IOException {
        try {
            return reading.read();
        } catch (IOException | RuntimeException e) {
            throw unreadable(file, e);
        }
    }

    /** Names the file and the failure type only: a parser message can quote the document. */
    private static IOException unreadable(Path file, Exception e) {
        return new IOException(UNREADABLE + file + " (" + e.getClass().getSimpleName() + ")", e);
    }

    /** The lines the JSON server replays, in file order, so each conversation keeps its order. */
    private static List<Line> readHistory(Path dir, List<String> warnings) throws IOException {
        List<Line> messages = new ArrayList<>();
        if (!present(dir)) return messages;
        // The directory exists, so this creates nothing.
        JsonHistoryData history = new JsonHistoryData(dir);
        int damaged = 0;
        int otherType = 0;
        int misplaced = 0;
        List<Path> files;
        try (var paths = Files.list(dir)) {
            files = paths.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)
                    .endsWith(".jsonl")).sorted().toList();
        }
        for (Path file : files) {
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                String text;
                while ((text = reader.readLine()) != null) {
                    if (text.isBlank()) continue;
                    ChatMessage message;
                    try {
                        message = JsonCodec.decode(text);
                    } catch (InvalidMessageException e) {
                        damaged++;
                        continue;
                    }
                    String to = message.getTo();
                    if (!JsonHistoryData.isReplayed(message)) {
                        otherType++;
                    } else if (!HistoryStore.isConversationId(to) || !history.fileFor(to).equals(file)) {
                        misplaced++;
                    } else {
                        messages.add(new Line(to, message));
                    }
                }
            } catch (IOException e) {
                throw unreadable(file, e);
            }
        }
        warn(warnings, damaged, "dòng lịch sử bị hỏng");
        warn(warnings, otherType, "dòng lịch sử không phải tin nhắn hoặc thông báo nhóm");
        warn(warnings, misplaced, "dòng lịch sử không thuộc cuộc trò chuyện của file chứa nó");
        return messages;
    }

    /**
     * Files that have both metadata and content. Oldest first and, within one millisecond, by descending id: the
     * database lists the newest row first, which then gives the order of the JSON index.
     */
    private static List<Attachment> readFiles(Path dir, List<String> warnings) throws IOException {
        List<Attachment> files = new ArrayList<>();
        if (!present(dir)) return files;
        JsonFileIndex index = new JsonFileIndex(dir);
        Set<String> ids = index.ids();
        int dangling = 0;
        int damaged = 0;
        // Only a document that does not parse is left out. Any other read failure may be temporary, so it stops
        // the import: a file skipped now could not be imported later into the then non-empty database.
        for (String id : ids) {
            FileStore.FileMeta meta;
            try {
                meta = index.readMeta(id);
            } catch (JacksonException e) {
                meta = null;
            } catch (IOException e) {
                throw unreadable(dir.resolve(id + ".json"), e);
            }
            if (meta == null || !id.equals(meta.fileId()) || meta.conversationId() == null
                    || meta.uploader() == null || meta.fileName() == null) {
                damaged++;
                continue;
            }
            Path content = dir.resolve(id + ".bin");
            BasicFileAttributes attributes;
            try {
                attributes = Files.readAttributes(content, BasicFileAttributes.class);
            } catch (NoSuchFileException absent) {
                dangling++;
                continue;
            } catch (IOException e) {
                throw unreadable(content, e);
            }
            if (!attributes.isRegularFile()) throw new IOException(UNREADABLE + content + " (không phải file)");
            // The upload time, as the JSON index tells it.
            files.add(new Attachment(
                    new FileStore.StoredFile(meta, attributes.lastModifiedTime().toMillis()), content));
        }
        int orphans = 0;
        try (var paths = Files.list(dir)) {
            for (Path path : paths.toList()) {
                String name = path.getFileName().toString();
                if (!name.endsWith(".bin")) continue;
                String id = name.substring(0, name.length() - ".bin".length());
                if (ConversationIds.isValidFileId(id) && !ids.contains(id)) orphans++;
            }
        }
        Comparator<Attachment> oldestFirst = Comparator.comparingLong(a -> a.entry().uploadedAt());
        files.sort(oldestFirst.thenComparing(a -> a.entry().meta().fileId(), Comparator.reverseOrder()));
        warn(warnings, dangling, "file có thông tin nhưng mất nội dung");
        warn(warnings, damaged, "file có thông tin bị hỏng");
        warn(warnings, orphans, "file có nội dung nhưng không có thông tin");
        return files;
    }

    private static void warn(List<String> warnings, int count, String what) {
        if (count > 0) warnings.add("Cảnh báo: bỏ qua " + count + " " + what);
    }

    /** Refuses, with a message that says what to fix, data the tables cannot hold. */
    private static void check(Source source, Path usersFile) throws IOException {
        Set<String> unknown = new TreeSet<>();
        for (FriendStore.Friendship f : source.friendships()) {
            require(source, unknown, f.first(), f.second());
        }
        for (FriendStore.Request r : source.requests()) {
            require(source, unknown, r.from(), r.to());
        }
        for (GroupStore.Group group : source.groups()) {
            require(source, unknown, group.members());
            if (group.owner() != null) require(source, unknown, group.owner());
        }
        for (ProfileStore.Profile profile : source.profiles()) {
            require(source, unknown, profile.username());
        }
        for (Attachment file : source.files()) {
            require(source, unknown, file.entry().meta().uploader());
        }
        if (!unknown.isEmpty()) {
            throw new IOException("Dữ liệu nhắc đến tài khoản không có trong " + usersFile + ": "
                    + String.join(", ", unknown));
        }

        for (FriendStore.Friendship f : source.friendships()) {
            if (f.first().compareTo(f.second()) >= 0) {
                throw new IOException("friends.json có cặp bạn bè không đúng thứ tự: "
                        + f.first() + ", " + f.second());
            }
        }
        for (FriendStore.Request r : source.requests()) {
            if (r.from().equals(r.to())) {
                throw new IOException("friends.json có lời mời kết bạn gửi cho chính mình: " + r.from());
            }
        }
        for (GroupStore.Group group : source.groups()) {
            if (group.members().isEmpty() || Set.copyOf(group.members()).size() != group.members().size()
                    || group.name() == null) {
                throw new IOException("groups.json có nhóm thiếu tên, không có thành viên hoặc trùng thành viên: "
                        + group.id());
            }
        }
        for (ProfileStore.Profile profile : source.profiles()) {
            if (profile.displayName() == null
                    || (profile.gender() != null && !ProfileStore.GENDERS.contains(profile.gender()))
                    || !isDate(profile.birthDate())) {
                throw new IOException("profiles.json có hồ sơ không hợp lệ của " + profile.username());
            }
        }
    }

    private static void require(Source source, Set<String> unknown, String... names) {
        require(source, unknown, Arrays.asList(names));
    }

    private static void require(Source source, Set<String> unknown, Collection<String> names) {
        for (String name : names) {
            if (name == null || !source.users().containsKey(name)) unknown.add(String.valueOf(name));
        }
    }

    private static boolean isDate(String value) {
        if (value == null) return true;
        try {
            LocalDate.parse(value);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /**
     * Copies the content of every file and writes the directory id, flushing each to disk before the database
     * refers to it. Every path this makes is added to {@code created}.
     */
    private static void copyFiles(List<Attachment> files, Path filesDir, String storeId, List<Path> created)
            throws IOException {
        Path dir = filesDir.toAbsolutePath().normalize();
        createDirectories(dir, created);
        for (Attachment file : files) {
            Path copy = dir.resolve(file.entry().meta().fileId() + ".bin");
            created.add(copy);
            Files.copy(file.content(), copy);
            try (FileChannel channel = FileChannel.open(copy, StandardOpenOption.WRITE)) {
                channel.force(true);
            }
        }
        created.add(dir.resolve(".store-id"));
        Storage.writeStoreId(dir, storeId);
    }

    private static void createDirectories(Path dir, List<Path> created) throws IOException {
        if (Files.isDirectory(dir)) return;
        if (dir.getParent() != null) createDirectories(dir.getParent(), created);
        Files.createDirectory(dir);
        created.add(dir);
    }

    /**
     * Removes what was created, newest first, and returns the failure to throw. A directory that has gained
     * something else stays and is named for the operator.
     */
    private static IOException abandon(List<Path> created, String message, Exception cause) {
        List<Path> left = new ArrayList<>();
        for (int i = created.size() - 1; i >= 0; i--) {
            try {
                Files.deleteIfExists(created.get(i));
            } catch (IOException e) {
                left.add(created.get(i));
                cause.addSuppressed(e);
            }
        }
        if (!left.isEmpty()) {
            message += ". Hãy xóa bằng tay: " + String.join(", ", left.stream().map(Path::toString).toList());
        }
        return new IOException(message, cause);
    }

    private static String describe(Exception e) {
        // Database failures arrive with the exception type already in the message.
        return e instanceof IOException && e.getCause() instanceof SQLException
                ? e.getMessage() : e.getClass().getSimpleName() + ": " + e.getMessage();
    }
}
