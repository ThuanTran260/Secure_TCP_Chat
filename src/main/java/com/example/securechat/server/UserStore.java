package com.example.securechat.server;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Username to password-hash store. Usernames are case-insensitive. New accounts can be registered;
 * a store with a {@link UserData} backend persists each one before it becomes visible.
 */
public final class UserStore {
    public static final int MAX_USERS = 80;

    public enum RegisterOutcome { CREATED, TAKEN, FULL, FAILED }

    /** Read without a lock; replaced as a whole when reloaded, so readers never see a partial map. */
    private volatile Map<String, String> users;
    /** Backend, or null for an in-memory store. */
    private final UserData data;
    private final int maxUsers;
    private final int hashIterations;
    /** Serializes registrations so the check, the backend write and the insert happen as one step. */
    private final Object writeLock = new Object();
    /** Verified against when the user is unknown, so timing does not reveal which usernames exist. */
    private final String dummyHash;

    private UserStore(Map<String, String> users, UserData data, int maxUsers) {
        this.users = new ConcurrentHashMap<>(users);
        this.data = data;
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
        return open(new PropertiesUserData(propertiesFile), maxUsers);
    }

    static UserStore open(UserData data) throws IOException {
        return open(data, MAX_USERS);
    }

    static UserStore open(UserData data, int maxUsers) throws IOException {
        return new UserStore(normalizeKeys(data.load()), data, maxUsers);
    }

    /** In-memory store: registration works but nothing is persisted. */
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
     * has a backend, the account only becomes visible after it was persisted.
     */
    public RegisterOutcome register(String normalizedUsername, String encodedHash) {
        synchronized (writeLock) {
            if (users.containsKey(normalizedUsername)) return RegisterOutcome.TAKEN;
            if (users.size() >= maxUsers) return RegisterOutcome.FULL;
            if (data != null) {
                Map<String, String> after = new HashMap<>(users);
                after.put(normalizedUsername, encodedHash);
                try {
                    data.insert(normalizedUsername, encodedHash, after);
                } catch (IOException e) {
                    // The backend may have stored the account before failing, so ask it.
                    reload();
                    // Only the exception type and message; never the hash or a password.
                    String target = data instanceof PropertiesUserData ? "file" : "database";
                    String cause = e.getClass().getSimpleName() + ": " + e.getMessage();
                    if (encodedHash.equals(users.get(normalizedUsername))) {
                        ChatServer.LOG.warning("Account " + target
                                + " write reported a failure but the change is stored: " + cause);
                        return RegisterOutcome.CREATED;
                    }
                    ChatServer.LOG.warning("Account " + target + " write failed: " + cause);
                    return RegisterOutcome.FAILED;
                }
            }
            users.put(normalizedUsername, encodedHash);
            return RegisterOutcome.CREATED;
        }
    }

    /** Replaces the cache with what the backend holds; keeps it if the backend cannot be read. */
    private void reload() {
        try {
            users = new ConcurrentHashMap<>(normalizeKeys(data.load()));
        } catch (IOException e) {
            // Nothing is thrown to the caller, so this line is the only trace of a stale cache.
            ChatServer.LOG.warning("Account reload failed, cached accounts may be out of date: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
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

    /** A copy of every account, username to encoded hash, for moving them to another backend. */
    Map<String, String> encodedHashes() { return Map.copyOf(users); }
}
