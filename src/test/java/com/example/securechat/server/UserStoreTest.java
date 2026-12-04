package com.example.securechat.server;

import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.TestUsers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class UserStoreTest {
    @Test void verifyIsCaseInsensitiveOnUsername() {
        assertTrue(TestUsers.store().verify(" AN ", "An@12345".toCharArray()));
    }

    @Test void unknownUserFails() {
        assertFalse(TestUsers.store().verify("ghost", "An@12345".toCharArray()));
    }

    @Test void nullUsernameFails() {
        assertFalse(TestUsers.store().verify(null, "x".toCharArray()));
    }

    @Test void loadFromProperties(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("users.properties");
        Files.writeString(f, "an=" + PasswordHasher.hash("An@12345".toCharArray(), 1000) + "\n", StandardCharsets.UTF_8);
        UserStore store = UserStore.load(f);
        assertTrue(store.verify("an", "An@12345".toCharArray()));
        assertFalse(store.verify("an", "bad".toCharArray()));
    }

    @Test void registerPersistsAndReloads(@TempDir Path dir) throws IOException {
        Path f = seedFile(dir);
        UserStore store = UserStore.load(f);
        assertEquals(UserStore.RegisterOutcome.CREATED, store.register("dung", hash("Dung@123")));
        assertTrue(store.exists("DUNG"));
        UserStore reloaded = UserStore.load(f);
        assertTrue(reloaded.verify("dung", "Dung@123".toCharArray()));
        assertTrue(reloaded.verify("an", "An@12345".toCharArray()));
        assertEquals(List.of("an", "dung"),
                Files.readAllLines(f).stream().map(l -> l.substring(0, l.indexOf('='))).toList());
    }

    @Test void duplicateIsCaseInsensitive() {
        UserStore store = TestUsers.store();
        assertEquals(UserStore.RegisterOutcome.TAKEN, store.register(UserStore.normalize(" AN "), hash("x123456")));
    }

    @Test void fullWhenLimitReached() {
        UserStore store = UserStore.of(Map.of("an", hash("An@12345")), 2);
        assertEquals(UserStore.RegisterOutcome.CREATED, store.register("b1", hash("p123456")));
        assertEquals(UserStore.RegisterOutcome.FULL, store.register("b2", hash("p123456")));
        assertFalse(store.exists("b2"));
    }

    @Test void failedWriteLeavesStoreAndDirectoryClean(@TempDir Path dir) throws IOException {
        Path f = seedFile(dir);
        UserStore store = UserStore.load(f);
        // Moving the temp file onto a non-empty directory fails.
        Files.delete(f);
        Files.createDirectory(f);
        Files.writeString(f.resolve("block"), "x");
        String encoded = hash("Dung@123");
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(UserStore.RegisterOutcome.FAILED, store.register("dung", encoded));
            assertTrue(logs.contains("Account file write failed"), logs.messages().toString());
            assertTrue(logs.messages().stream().noneMatch(m -> m.contains(encoded) || m.contains("Dung@123")),
                    logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertFalse(store.exists("dung"));
        try (Stream<Path> s = Files.list(dir)) {
            assertTrue(s.noneMatch(p -> p.toString().endsWith(".tmp")));
        }
    }

    @Test void concurrentSameNameCreatesOnce(@TempDir Path dir) throws Exception {
        UserStore store = UserStore.load(seedFile(dir));
        String encoded = hash("Dung@123");
        List<UserStore.RegisterOutcome> outcomes = runConcurrently(8, i -> store.register("dung", encoded));
        assertEquals(1, outcomes.stream().filter(o -> o == UserStore.RegisterOutcome.CREATED).count());
        assertEquals(7, outcomes.stream().filter(o -> o == UserStore.RegisterOutcome.TAKEN).count());
    }

    @Test void concurrentDifferentNamesAllPersisted(@TempDir Path dir) throws Exception {
        Path f = seedFile(dir);
        UserStore store = UserStore.load(f);
        String encoded = hash("Pass@123");
        List<UserStore.RegisterOutcome> outcomes = runConcurrently(8, i -> store.register("u" + (i + 1), encoded));
        assertTrue(outcomes.stream().allMatch(o -> o == UserStore.RegisterOutcome.CREATED));
        UserStore reloaded = UserStore.load(f);
        assertTrue(reloaded.exists("an"));
        for (int i = 1; i <= 8; i++) {
            assertTrue(reloaded.exists("u" + i), "missing u" + i);
        }
        assertEquals(9, reloaded.usernames().size());
    }

    @Test void inMemoryStoreRegistersWithoutFile() {
        UserStore store = TestUsers.store();
        assertEquals(UserStore.RegisterOutcome.CREATED, store.register("dung", hash("Dung@123")));
        assertTrue(store.verify("dung", "Dung@123".toCharArray()));
        assertTrue(store.usernames().contains("dung"));
    }

    @Test void hashIterationsFollowsStoredHashes() {
        assertEquals(1000, TestUsers.store().hashIterations());
    }

    @Test void hashIterationsDefaultsWhenEmpty() {
        assertEquals(PasswordHasher.DEFAULT_ITERATIONS, UserStore.of(Map.of()).hashIterations());
    }

    @Test void maxUsersIsEighty() {
        assertEquals(80, UserStore.MAX_USERS);
    }

    private interface Registration {
        UserStore.RegisterOutcome run(int index);
    }

    private static List<UserStore.RegisterOutcome> runConcurrently(int threads, Registration registration)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<UserStore.RegisterOutcome>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return registration.run(index);
                }));
            }
            start.countDown();
            List<UserStore.RegisterOutcome> outcomes = new ArrayList<>();
            for (Future<UserStore.RegisterOutcome> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private static Path seedFile(Path dir) throws IOException {
        Path f = dir.resolve("users.properties");
        Files.writeString(f, "an=" + hash("An@12345") + "\n", StandardCharsets.UTF_8);
        return f;
    }

    private static String hash(String password) {
        return PasswordHasher.hash(password.toCharArray(), 1000);
    }
}
