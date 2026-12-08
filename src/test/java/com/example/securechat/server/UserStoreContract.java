package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link UserStore} backend must share. */
abstract class UserStoreContract {
    /** A new data object over the current backend. */
    abstract UserData data() throws IOException;

    /** Puts accounts into the backend behind the store's back. */
    abstract void addUsers(String... names) throws IOException;

    /** Number of accounts the backend holds. */
    abstract int storedRows() throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    UserStore open() throws IOException {
        return UserStore.open(data());
    }

    @Test
    void loadsAccountsAlreadyStored() throws IOException {
        addUsers("an", "binh");

        assertEquals(List.of("an", "binh"), open().usernames());
    }

    @Test
    void registerThenVerifyAfterRestart() throws IOException {
        assertEquals(UserStore.RegisterOutcome.CREATED, open().register("dung", hash("Dung@123")));

        UserStore restarted = open();
        assertTrue(restarted.verify("DUNG", "Dung@123".toCharArray()));
        assertFalse(restarted.verify("dung", "bad".toCharArray()));
    }

    @Test
    void duplicateIsTaken() throws IOException {
        assertEquals(UserStore.RegisterOutcome.CREATED, open().register("dung", hash("Dung@123")));

        UserStore restarted = open();
        assertEquals(UserStore.RegisterOutcome.TAKEN, restarted.register("dung", hash("Other@123")));
        assertTrue(restarted.verify("dung", "Dung@123".toCharArray()));
        assertEquals(1, storedRows());
    }

    @Test
    void fullAtLimit() throws IOException {
        UserStore store = UserStore.open(data(), 2);
        assertEquals(UserStore.RegisterOutcome.CREATED, store.register("b1", hash("p123456")));
        assertEquals(UserStore.RegisterOutcome.CREATED, store.register("b2", hash("p123456")));
        assertEquals(UserStore.RegisterOutcome.FULL, store.register("b3", hash("p123456")));

        assertFalse(store.exists("b3"));
        assertEquals(2, storedRows());
    }

    @Test
    void concurrentSameNameCreatesOnce() throws Exception {
        UserStore store = open();
        String encoded = hash("Dung@123");
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<UserStore.RegisterOutcome> outcomes = new ArrayList<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<UserStore.RegisterOutcome>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return store.register("dung", encoded);
                }));
            }
            start.countDown();
            for (Future<UserStore.RegisterOutcome> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, outcomes.stream().filter(o -> o == UserStore.RegisterOutcome.CREATED).count());
        assertEquals(7, outcomes.stream().filter(o -> o == UserStore.RegisterOutcome.TAKEN).count());
        assertEquals(1, storedRows());
    }

    /** The backend can commit and still report a failure; the account is stored, so it was created. */
    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        UserStore store = UserStore.open(losingTheAcknowledgement(data()));
        String encoded = hash("Dung@123");
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(UserStore.RegisterOutcome.CREATED, store.register("dung", encoded));

            assertTrue(logs.contains("write reported a failure but the change is stored: "
                    + "IOException: simulated lost ack"), logs.messages().toString());
            assertTrue(logs.messages().stream().noneMatch(m -> m.contains(encoded)), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertTrue(store.verify("dung", "Dung@123".toCharArray()));
        assertEquals(UserStore.RegisterOutcome.TAKEN, store.register("dung", encoded));
        assertEquals(1, storedRows());
    }

    @Test
    void failedWriteThatStoredNothingIsReported() throws IOException {
        UserData real = data();
        UserStore store = UserStore.open(new UserData() {
            @Override
            public Map<String, String> load() throws IOException {
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                throw new IOException("simulated write failure");
            }
        });

        assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", hash("Dung@123")));

        assertFalse(store.exists("dung"));
        assertEquals(0, storedRows());
    }

    @Test
    void failedWriteThatStoredAnotherHashIsReported() throws IOException {
        UserData real = data();
        UserStore store = UserStore.open(new UserData() {
            @Override
            public Map<String, String> load() throws IOException {
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                String other = hash("Other@123");
                real.insert(username, other, Map.of(username, other));
                throw new IOException("simulated write failure");
            }
        });

        assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", hash("Dung@123")));

        assertFalse(store.verify("dung", "Dung@123".toCharArray()));
    }

    @Test
    void failedReloadKeepsTheCacheAndIsLogged() throws IOException {
        addUsers("an");
        UserStore store = UserStore.open(failingAfterFirstLoad(data()));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", hash("Dung@123")));
            assertTrue(logs.contains("Account reload failed"), logs.messages().toString());
            assertTrue(logs.contains("IOException: simulated reload failure"), logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(List.of("an"), store.usernames());
    }

    /** Loads once, so the store can open; after that both the write and the reload fail. */
    private static UserData failingAfterFirstLoad(UserData real) {
        return new UserData() {
            private boolean loaded;

            @Override
            public Map<String, String> load() throws IOException {
                if (loaded) throw new IOException("simulated reload failure");
                loaded = true;
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                throw new IOException("simulated write failure");
            }
        };
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static UserData losingTheAcknowledgement(UserData real) {
        return new UserData() {
            @Override
            public Map<String, String> load() throws IOException {
                return real.load();
            }

            @Override
            public void insert(String username, String encodedHash, Map<String, String> after) throws IOException {
                real.insert(username, encodedHash, after);
                throw new IOException("simulated lost ack");
            }
        };
    }

    static String hash(String password) {
        return PasswordHasher.hash(password.toCharArray(), 1000);
    }
}
