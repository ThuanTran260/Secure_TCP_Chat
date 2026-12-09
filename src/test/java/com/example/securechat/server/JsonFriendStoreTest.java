package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryPermission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The default backend: the friends.json file. */
class JsonFriendStoreTest extends FriendStoreContract {
    @TempDir Path dir;

    @Override
    FriendData data() throws IOException {
        return new JsonFriendData(dir.resolve("friends.json"));
    }

    @Override
    void addUsers(String... names) {
        // friends.json holds names only; there are no accounts to create.
    }

    @Test
    void vanishedDirectoryAfterAWriteKeepsTheFriendships() throws IOException {
        Path file = dir.resolve("data").resolve("friends.json");
        FriendStore store = new FriendStore(file);
        store.makeFriends("an", "binh");

        assertUnfriendFailsAndKeepsTheCache(store, file);
    }

    @Test
    void vanishedDirectoryAfterARestartKeepsTheFriendships() throws IOException {
        Path file = dir.resolve("data").resolve("friends.json");
        new FriendStore(file).makeFriends("an", "binh");

        assertUnfriendFailsAndKeepsTheCache(new FriendStore(file), file);
    }

    /** Starting empty here would let the first write replace the file with that one change. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void friendsFileThatCannotBeExaminedIsNotTakenForNoData() throws Exception {
        Path data = Files.createDirectories(dir.resolve("data"));
        Path file = Files.writeString(data.resolve("friends.json"), "kept");

        // Denying both ways of asking leaves "is it there?" unanswered. The folder is given back first.
        try (AutoCloseable attributes = JsonStorageTest.deny(file, AclEntryPermission.READ_ATTRIBUTES);
                AutoCloseable listing = JsonStorageTest.deny(data, AclEntryPermission.LIST_DIRECTORY)) {
            assertFalse(Files.exists(file));
            assertFalse(Files.notExists(file));

            IOException refused = assertThrows(IOException.class, () -> new FriendStore(file));

            assertTrue(refused.getMessage().contains("friends.json"), refused.getMessage());
        }
        assertEquals("kept", Files.readString(file));
    }

    /** An empty reload here would let the next successful write erase every stored relation. */
    private static void assertUnfriendFailsAndKeepsTheCache(FriendStore store, Path file) throws IOException {
        Files.delete(file);
        Files.delete(file.getParent());
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertThrows(IOException.class, () -> store.unfriend("an", "binh"));
            assertTrue(logs.contains("Friend reload failed"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertTrue(store.areFriends("an", "binh"));
    }
}
