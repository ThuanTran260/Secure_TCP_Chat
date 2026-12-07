package com.example.securechat.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.example.securechat.server.FriendStore.Relation.*;
import static org.junit.jupiter.api.Assertions.*;

class FriendStoreTest {
    @TempDir Path dir;

    @Test void requestThenAcceptMakesFriends() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertEquals(NONE, store.relation("an", "binh"));
        assertEquals(OUTGOING, store.request("an", "binh"));
        assertEquals(OUTGOING, store.relation("an", "binh"));
        assertEquals(INCOMING, store.relation("binh", "an"));
        assertFalse(store.respond("an", "binh", true));
        assertTrue(store.respond("binh", "an", true));
        assertEquals(FRIENDS, store.relation("an", "binh"));
        assertTrue(store.areFriends("binh", "an"));
        assertEquals(FRIENDS, store.request("an", "binh"));
    }

    @Test void crossRequestBecomesFriends() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        store.request("an", "binh");
        assertEquals(FRIENDS, store.request("binh", "an"));
        assertTrue(store.areFriends("an", "binh"));
        assertFalse(store.respond("an", "binh", true));
    }

    @Test void duplicateRequestIsNoOp() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertEquals(OUTGOING, store.request("an", "binh"));
        assertEquals(OUTGOING, store.request("an", "binh"));
        assertEquals(Map.of("binh", OUTGOING), store.relationsOf("an"));
    }

    @Test void declineRemovesRequest() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        store.request("an", "binh");
        assertTrue(store.respond("binh", "an", false));
        assertEquals(NONE, store.relation("an", "binh"));
        assertEquals(NONE, store.relation("binh", "an"));
        assertFalse(store.areFriends("an", "binh"));
        assertTrue(store.relationsOf("an").isEmpty());
    }

    @Test void relationsSurviveReload() throws Exception {
        Path file = dir.resolve("friends.json");
        FriendStore store = new FriendStore(file);
        store.request("an", "binh");
        store.respond("binh", "an", true);
        store.request("chi", "an");
        store.request("an", "dung");
        FriendStore reloaded = new FriendStore(file);
        assertEquals(Map.of("binh", FRIENDS, "chi", INCOMING, "dung", OUTGOING), reloaded.relationsOf("an"));
        assertEquals(FRIENDS, reloaded.relation("binh", "an"));
    }

    @Test void selfRequestRejected() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertThrows(IllegalArgumentException.class, () -> store.request("an", "an"));
    }

    @Test void makeFriendsIsIdempotent() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertTrue(store.makeFriends("an", "binh"));
        assertFalse(store.makeFriends("an", "binh"));
        assertFalse(store.makeFriends("binh", "an"));
        assertTrue(store.areFriends("an", "binh"));
    }

    @Test void makeFriendsClearsPendingRequest() throws Exception {
        Path file = dir.resolve("friends.json");
        FriendStore store = new FriendStore(file);
        store.request("an", "binh");
        assertTrue(store.makeFriends("an", "binh"));
        assertEquals(FRIENDS, store.relation("binh", "an"));
        assertEquals(Map.of("binh", FRIENDS), store.relationsOf("an"));
        FriendStore reloaded = new FriendStore(file);
        assertEquals(FRIENDS, reloaded.relation("binh", "an"));
        assertEquals(Map.of("binh", FRIENDS), reloaded.relationsOf("an"));
    }

    @Test void makeFriendsRejectsSelf() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertThrows(IllegalArgumentException.class, () -> store.makeFriends("an", "an"));
    }

    @Test void unfriendRemovesBothDirections() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        store.makeFriends("an", "binh");
        store.makeFriends("an", "chi");
        assertTrue(store.unfriend("binh", "an"));
        assertEquals(NONE, store.relation("an", "binh"));
        assertEquals(NONE, store.relation("binh", "an"));
        assertEquals(Map.of("chi", FRIENDS), store.relationsOf("an"));
    }

    @Test void unfriendPersistsAcrossReload() throws Exception {
        Path file = dir.resolve("friends.json");
        FriendStore store = new FriendStore(file);
        store.makeFriends("an", "binh");
        assertTrue(store.unfriend("an", "binh"));
        assertFalse(new FriendStore(file).areFriends("an", "binh"));
    }

    @Test void unfriendNonFriendsReturnsFalse() throws Exception {
        FriendStore store = new FriendStore(dir.resolve("friends.json"));
        assertFalse(store.unfriend("an", "binh"));
        // A pending request is not a friendship, so it must survive.
        store.request("an", "binh");
        assertFalse(store.unfriend("an", "binh"));
        assertFalse(store.unfriend("binh", "an"));
        assertEquals(OUTGOING, store.relation("an", "binh"));
    }

    @Test void unfriendRollsBackOnWriteFailure() throws Exception {
        Path file = dir.resolve("friends.json");
        FriendStore store = new FriendStore(file);
        store.makeFriends("an", "binh");
        // A non-empty directory in place of the data file makes the atomic replace fail.
        Files.delete(file);
        Files.createDirectory(file);
        Files.createFile(file.resolve("blocker"));
        assertThrows(IOException.class, () -> store.unfriend("an", "binh"));
        assertTrue(store.areFriends("an", "binh"));
    }

    @Test void concurrentCrossRequestsEndAsOneFriendship() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 100; round++) {
                FriendStore store = new FriendStore(dir.resolve("round-" + round + ".json"));
                CountDownLatch start = new CountDownLatch(1);
                Future<?> first = pool.submit(() -> { start.await(); return store.request("an", "binh"); });
                Future<?> second = pool.submit(() -> { start.await(); return store.request("binh", "an"); });
                start.countDown();
                first.get();
                second.get();
                assertEquals(FRIENDS, store.relation("an", "binh"));
                assertEquals(Map.of("binh", FRIENDS), store.relationsOf("an"));
                assertEquals(Map.of("an", FRIENDS), store.relationsOf("binh"));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
