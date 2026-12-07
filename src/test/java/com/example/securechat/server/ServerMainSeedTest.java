package com.example.securechat.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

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

    @Test void failedSeedLeavesNoMarker() throws Exception {
        Path marker = dataDir.resolve("friends-seeded");
        // A non-empty directory in place of the friends file makes the write fail.
        Path blocked = Files.createDirectory(dataDir.resolve("friends.json"));
        Files.createFile(blocked.resolve("blocker"));
        assertThrows(IOException.class, () -> ServerMain.seedFriendsOnce(server, marker, SAMPLE));
        assertFalse(Files.exists(marker));
    }
}
