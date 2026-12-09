package com.example.securechat.server;

import com.example.securechat.testsupport.TestUsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(value = 60, unit = TimeUnit.SECONDS)
class ServerMainSeedTest extends ServerFeatureTestSupport {
    private static final List<String> SAMPLE = List.of("an", "binh", "chi");

    @Test void seedRunsOncePerDataDirectory() throws Exception {
        Path marker = dataDir.resolve("friends-seeded");
        assertTrue(ServerMain.seedFriendsOnce(server, marker, SAMPLE));
        assertTrue(Files.exists(marker));
        assertTrue(server.friends().areFriends("an", "binh"));
        assertTrue(server.friends().areFriends("an", "chi"));
        assertTrue(server.friends().areFriends("binh", "chi"));

        assertTrue(server.friends().unfriend("an", "binh"));
        restartServer(256);
        assertFalse(ServerMain.seedFriendsOnce(server, marker, SAMPLE));
        assertFalse(server.friends().areFriends("an", "binh"));
        assertTrue(server.friends().areFriends("an", "chi"));
    }

    @Test void seedWaitsUntilThereIsAnAccount(@TempDir Path emptyDir) throws Exception {
        try (Storage storage = Storage.json(UserStore.of(Map.of()), emptyDir)) {
            ChatServer noAccounts = new ChatServer(serverCtx, storage, 0, new ServerOptions(
                    Duration.ofSeconds(5), 16, LoginThrottle.defaults(), emptyDir));

            assertFalse(ServerMain.seedFriendsOnce(noAccounts, storage, SAMPLE));

            assertFalse(storage.seeded("friends-seeded"));
        }
        // The accounts are there at the next start, so the sample friendships are still made.
        try (Storage storage = Storage.json(TestUsers.store(), emptyDir)) {
            ChatServer withAccounts = new ChatServer(serverCtx, storage, 0, new ServerOptions(
                    Duration.ofSeconds(5), 16, LoginThrottle.defaults(), emptyDir));

            assertTrue(ServerMain.seedFriendsOnce(withAccounts, storage, SAMPLE));

            assertTrue(storage.seeded("friends-seeded"));
            assertTrue(storage.friends().areFriends("an", "binh"));
        }
    }

    /** Other accounts exist, so the step is done even though nobody can be made a friend. */
    @Test void seedIsDoneOnceThereAreAccountsEvenWithoutTheSampleOnes(@TempDir Path otherDir) throws Exception {
        try (Storage storage = Storage.json(UserStore.of(Map.of("dung", "not-a-hash")), otherDir)) {
            ChatServer other = new ChatServer(serverCtx, storage, 0, new ServerOptions(
                    Duration.ofSeconds(5), 16, LoginThrottle.defaults(), otherDir));

            assertTrue(ServerMain.seedFriendsOnce(other, storage, SAMPLE));

            assertTrue(storage.seeded("friends-seeded"));
            assertFalse(ServerMain.seedFriendsOnce(other, storage, SAMPLE));
        }
    }

    @Test void failedSeedLeavesNoMarker() throws Exception {
        Path marker = dataDir.resolve("friends-seeded");
        // A non-empty directory in place of the friends file makes the write fail.
        Path blocked = Files.createDirectory(dataDir.resolve("friends.json"));
        Files.createFile(blocked.resolve("blocker"));
        assertThrows(IOException.class, () -> ServerMain.seedFriendsOnce(server, marker, SAMPLE));
        assertFalse(Files.exists(marker));
    }
}
