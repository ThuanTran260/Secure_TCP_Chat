package com.example.securechat.server;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Username to password-hash store. Usernames are case-insensitive. New accounts can be registered;
 * a store loaded from a file rewrites that file atomically on every registration.
 */
public final class UserStore {
    public static final int MAX_USERS = 80;

    public enum RegisterOutcome { CREATED, TAKEN, FULL, FAILED }

    private final Map<String, String> users;
    /** Backing file, or null for an in-memory store. */
    private final Path file;
    private final int maxUsers;
    private final int hashIterations;
    /** Serializes registrations so the check, the file write and the insert happen as one step. */
    private final Object writeLock = new Object();
    /** Verified against when the user is unknown, so timing does not reveal which usernames exist. */
    private final String dummyHash;

    private UserStore(Map<String, String> users, Path file, int maxUsers) {
        this.users = new ConcurrentHashMap<>(users);
        this.file = file;
        this.maxUsers = maxUsers;
        int iterations = PasswordHasher.DEFAULT_ITERATIONS;
        for (String encoded : users.values()) {
            int n = PasswordHasher.iterationsOf(encoded);
            if (n > 0) {
                iterations = n;
                break;
            }
        }
        this.hashIterations = iterations;
        this.dummyHash = PasswordHasher.hash("dummy-password-for-timing".toCharArray(), iterations);
    }

    public static UserStore load(Path propertiesFile) throws IOException {
        return load(propertiesFile, MAX_USERS);
    }

    static UserStore load(Path propertiesFile, int maxUsers) throws IOException {
        Properties props = new Properties();
        try (Reader r = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
            props.load(r);
        }
        Map<String, String> m = new HashMap<>();
        for (String name : props.stringPropertyNames()) {
            m.put(name, props.getProperty(name).trim());
        }
        return new UserStore(normalizeKeys(m), propertiesFile, maxUsers);
    }

    /** In-memory store: registration works but nothing is written to disk. */
    public static UserStore of(Map<String, String> usernameToEncoded) {
        return of(usernameToEncoded, MAX_USERS);
    }

    static UserStore of(Map<String, String> usernameToEncoded, int maxUsers) {
        return new UserStore(normalizeKeys(usernameToEncoded), null, maxUsers);
    }

    private static Map<String, String> normalizeKeys(Map<String, String> usernameToEncoded) {
        Map<String, String> normalized = new HashMap<>();
        usernameToEncoded.forEach((k, v) -> normalized.put(normalize(k), v));
        return normalized;
    }

    public boolean verify(String username, char[] password) {
        String key = normalize(username);
        String encoded = key.isEmpty() ? null : users.get(key);
        if (encoded == null) {
            PasswordHasher.verify(password, dummyHash);
            return false;
        }
        return PasswordHasher.verify(password, encoded);
    }

    /**
     * Adds an account. The caller has already validated {@code normalizedUsername}. When the store
     * is backed by a file, the account only becomes visible after the file was rewritten.
     */
    public RegisterOutcome register(String normalizedUsername, String encodedHash) {
        synchronized (writeLock) {
            if (users.containsKey(normalizedUsername)) return RegisterOutcome.TAKEN;
            if (users.size() >= maxUsers) return RegisterOutcome.FULL;
            if (file != null) {
                Map<String, String> next = new TreeMap<>(users);
                next.put(normalizedUsername, encodedHash);
                try {
                    write(next);
                } catch (IOException e) {
                    // Only the exception type and message; never the hash or a password.
                    ChatServer.LOG.warning("Account file write failed: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                    return RegisterOutcome.FAILED;
                }
            }
            users.put(normalizedUsername, encodedHash);
            return RegisterOutcome.CREATED;
        }
    }

    /** Writes every entry to a temp file next to {@link #file}, then moves it into place. */
    private void write(Map<String, String> sortedUsers) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Path tmp = dir.resolve(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                for (Map.Entry<String, String> e : sortedUsers.entrySet()) {
                    w.write(e.getKey() + "=" + e.getValue() + "\n");
                }
            }
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    public boolean exists(String username) {
        String key = normalize(username);
        return !key.isEmpty() && users.containsKey(key);
    }

    /** PBKDF2 iterations to use for new hashes, matching the accounts already stored. */
    public int hashIterations() { return hashIterations; }

    public static String normalize(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    public List<String> usernames() { return users.keySet().stream().sorted().toList(); }
}
