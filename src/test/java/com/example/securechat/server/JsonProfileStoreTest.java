package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The default backend: the profiles.json file. */
class JsonProfileStoreTest extends ProfileStoreContract {
    @TempDir Path dir;

    @Override
    ProfileData data() throws IOException {
        return new JsonProfileData(dir.resolve("profiles.json"));
    }

    @Override
    void addUsers(String... names) {
        // profiles.json holds names only; there are no accounts to create.
    }

    @Test
    void vanishedDirectoryAfterAWriteKeepsTheProfiles() throws IOException {
        Path file = dir.resolve("data").resolve("profiles.json");
        ProfileStore store = new ProfileStore(file);
        ProfileStore.Profile first = store.update("an", "An", "file-1");

        assertUpdateFailsAndKeepsTheCache(store, file, first);
    }

    @Test
    void vanishedDirectoryAfterARestartKeepsTheProfiles() throws IOException {
        Path file = dir.resolve("data").resolve("profiles.json");
        ProfileStore.Profile first = new ProfileStore(file).update("an", "An", "file-1");

        assertUpdateFailsAndKeepsTheCache(new ProfileStore(file), file, first);
    }

    /** An empty reload here would let the next successful write erase every stored profile. */
    private static void assertUpdateFailsAndKeepsTheCache(ProfileStore store, Path file, ProfileStore.Profile first)
            throws IOException {
        Files.delete(file);
        Files.delete(file.getParent());
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertThrows(IOException.class, () -> store.update("an", "Mới", null));
            assertTrue(logs.contains("Profile reload failed"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertEquals(first, store.get("an"));
    }
}
