package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.common.TlsContexts;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import javax.net.ssl.SSLContext;

/** Command-line entry point: loads the keystore and the stores, starts {@link ChatServer} and waits for shutdown. */
public final class ServerMain {

    static final String PASSWORD_ENV = "CHAT_CERT_PASSWORD";
    static final String DB_PASSWORD_ENV = "CHAT_DB_PASSWORD";
    static final String DEFAULT_KEYSTORE = "certificates/server/server.p12";
    static final String DEFAULT_USERS = "config/users.properties";
    static final String DEFAULT_DB_URL = "jdbc:mysql://localhost:3306/securechat";
    static final String DEFAULT_DB_USER = "chatapp";
    private static final String JSON = "json";
    private static final String MYSQL = "mysql";
    private static final String CONFIG_FAILED = "Không thể đọc cấu hình TLS hoặc người dùng: ";
    static final String FRIENDS_SEEDED = "friends-seeded";

    private ServerMain() {}

    /** The command line; {@code dbUrl} and {@code dbUser} matter only when {@code storage} is {@code mysql}. */
    record Options(int port, Path keystore, Path users, Path data, String storage, String dbUrl, String dbUser) {}

    public static void main(String[] args) {
        Options options;
        try {
            options = parse(args);
        } catch (IllegalArgumentException e) {
            fail(e.getMessage());
            return;
        }
        boolean mysql = MYSQL.equals(options.storage());

        String password = System.getenv(PASSWORD_ENV);
        if (password == null || password.isBlank()) {
            fail("Thiếu " + PASSWORD_ENV);
        }
        if (!Files.isRegularFile(options.keystore())) {
            fail("Không tìm thấy " + options.keystore());
        }
        // With MySQL the users file is only the source of the first accounts, so it may be absent.
        if (!mysql && !Files.isRegularFile(options.users())) {
            fail("Không tìm thấy " + options.users());
        }
        String dbPassword = mysql ? System.getenv(DB_PASSWORD_ENV) : null;
        if (mysql && (dbPassword == null || dbPassword.isBlank())) {
            fail("Thiếu " + DB_PASSWORD_ENV);
        }

        SSLContext tls;
        UserStore jsonUsers;
        try {
            tls = TlsContexts.server(options.keystore(), password.toCharArray());
            jsonUsers = mysql ? null : UserStore.load(options.users());
        } catch (GeneralSecurityException | IOException e) {
            // Never print the password; the exception message does not contain it.
            fail(CONFIG_FAILED + e.getMessage());
            return;
        }

        Database db = mysql ? openDatabase(options, dbPassword.toCharArray()) : null;
        Storage storage = mysql ? openMySqlStorage(db, options) : openJsonStorage(jsonUsers, options.data());

        ServerOptions defaults = ServerOptions.defaults();
        ChatServer server = new ChatServer(tls, storage, options.port(), new ServerOptions(
                defaults.loginTimeout(), defaults.sendQueueCapacity(), defaults.throttle(), options.data()));
        CountDownLatch shutdown = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // The server first: its threads use the stores until it has stopped.
            server.stop();
            storage.close();
            if (db != null) db.close();
            shutdown.countDown();
        }, "chat-shutdown"));

        try {
            seedFriendsOnce(server, storage, List.of("an", "binh", "chi"));
        } catch (IOException e) {
            fail("Không thể lưu danh sách bạn bè mặc định: " + e.getMessage());
            return;
        }

        try {
            server.start();
        } catch (IOException | IllegalStateException e) {
            fail("Không thể mở cổng " + options.port() + ": " + e.getMessage());
        }

        try {
            // Keep the main thread alive until Ctrl+C runs the shutdown hook.
            shutdown.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Reads the command line; every flag takes one value.
     *
     * @throws IllegalArgumentException with the message to show the operator
     */
    static Options parse(String[] args) {
        int port = Protocol.DEFAULT_PORT;
        Path keystore = Path.of(DEFAULT_KEYSTORE);
        Path users = Path.of(DEFAULT_USERS);
        Path data = null;
        String storage = JSON;
        String dbUrl = DEFAULT_DB_URL;
        String dbUser = DEFAULT_DB_USER;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Thiếu giá trị cho " + arg);
            }
            String value = args[++i];
            switch (arg) {
                case "--port" -> port = parsePort(value);
                case "--keystore" -> keystore = Path.of(value);
                case "--users" -> users = Path.of(value);
                case "--data" -> data = Path.of(value);
                case "--storage" -> {
                    if (!JSON.equals(value) && !MYSQL.equals(value)) {
                        throw new IllegalArgumentException("Giá trị --storage không hợp lệ: " + value);
                    }
                    storage = value;
                }
                case "--db-url" -> dbUrl = value;
                case "--db-user" -> dbUser = value;
                default -> throw new IllegalArgumentException("Tham số không hợp lệ: " + arg);
            }
        }
        // Separate defaults, so the two backends never share files.
        if (data == null) {
            data = Path.of(MYSQL.equals(storage) ? "data-mysql" : "data");
        }
        return new Options(port, keystore, users, data, storage, dbUrl, dbUser);
    }

    /**
     * Copies the accounts of {@code usersFile} into a database that has none yet, all or nothing. Does
     * nothing when the database has accounts, and only warns when it has none and the file does not exist.
     */
    static void importUsersIfEmpty(Database db, Path usersFile) throws IOException {
        MySqlUserData accounts = new MySqlUserData(db);
        if (!accounts.load().isEmpty()) return;
        if (!Files.isRegularFile(usersFile)) {
            ChatServer.LOG.warning("No accounts: the users table is empty and " + usersFile + " was not found");
            return;
        }
        Map<String, String> fromFile = UserStore.load(usersFile).encodedHashes();
        accounts.insertAll(fromFile);
        ChatServer.LOG.info("Imported " + fromFile.size() + " accounts from " + usersFile);
    }

    private static Database openDatabase(Options options, char[] password) {
        try {
            return Database.open(options.dbUrl(), options.dbUser(), password);
        } catch (IOException e) {
            fail(e.getMessage());
            return null;
        }
    }

    private static Storage openMySqlStorage(Database db, Options options) {
        try {
            return mysqlStorage(db, options);
        } catch (IOException e) {
            db.close();
            fail(e.getMessage());
            return null;
        }
    }

    /**
     * Opens the MySQL storage. The first accounts are copied only once the data directory is accepted, so
     * that a refused start writes nothing, and before the stores are built: the account store reads the
     * table only once.
     */
    static Storage mysqlStorage(Database db, Options options) throws IOException {
        return Storage.mysql(db, options.data(), () -> {
            try {
                importUsersIfEmpty(db, options.users());
            } catch (IOException e) {
                throw new IOException(CONFIG_FAILED + e.getMessage(), e);
            }
        });
    }

    private static Storage openJsonStorage(UserStore users, Path data) {
        try {
            return Storage.json(users, data);
        } catch (IOException e) {
            fail("Không thể mở thư mục dữ liệu: " + e.getMessage());
            return null;
        } catch (UncheckedIOException e) {
            fail("Không thể mở thư mục dữ liệu: " + e.getCause().getMessage());
            return null;
        }
    }

    /**
     * Seeds the sample friendships only when {@code marker} does not exist yet, so a removed friendship
     * stays removed across restarts. The marker is written after seeding succeeded, so a failed start
     * seeds again next time. Returns true when this call seeded.
     */
    static boolean seedFriendsOnce(ChatServer server, Path marker, List<String> usernames) throws IOException {
        if (Files.exists(marker)) return false;
        server.seedFriends(usernames);
        Files.createFile(marker);
        return true;
    }

    /**
     * Same as the marker-file form, with the marker kept by the storage the server runs on. While none of
     * the sample accounts exists nothing is marked, so a later start that has them still seeds.
     */
    static boolean seedFriendsOnce(ChatServer server, Storage storage, List<String> usernames) throws IOException {
        if (storage.seeded(FRIENDS_SEEDED)) return false;
        if (usernames.stream().noneMatch(storage.users()::exists)) return false;
        server.seedFriends(usernames);
        storage.markSeeded(FRIENDS_SEEDED);
        return true;
    }

    private static int parsePort(String value) {
        try {
            int port = Integer.parseInt(value);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException e) {
            // Reported below, like a number out of range.
        }
        throw new IllegalArgumentException("Cổng không hợp lệ: " + value);
    }

    /** Prints the message to stderr as UTF-8 (the default Windows stderr charset cannot encode Vietnamese) and exits with status 1. */
    private static void fail(String message) {
        PrintStream err = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
        err.println(message);
        System.exit(1);
    }
}
