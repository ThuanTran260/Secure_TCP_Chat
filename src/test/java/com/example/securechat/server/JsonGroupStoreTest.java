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
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The default backend: the groups.json file. */
class JsonGroupStoreTest extends GroupStoreContract {
    @TempDir Path dir;

    @Override
    GroupData data() throws IOException {
        return new JsonGroupData(dir.resolve("groups.json"));
    }

    @Override
    void addUsers(String... names) {
        // groups.json holds names only; there are no accounts to create.
    }

    @Override
    void assertNothingStoredFor(String groupId) throws IOException {
        assertFalse(Files.readString(dir.resolve("groups.json")).contains(groupId));
    }

    @Test
    void vanishedDirectoryAfterAWriteKeepsTheGroups() throws IOException {
        Path file = dir.resolve("data").resolve("groups.json");
        GroupStore store = new GroupStore(file);
        GroupStore.Group created = store.create("Nhóm", "an", List.of("binh"));

        assertRenameFailsAndKeepsTheCache(store, file, created);
    }

    @Test
    void vanishedDirectoryAfterARestartKeepsTheGroups() throws IOException {
        Path file = dir.resolve("data").resolve("groups.json");
        GroupStore.Group created = new GroupStore(file).create("Nhóm", "an", List.of("binh"));

        assertRenameFailsAndKeepsTheCache(new GroupStore(file), file, created);
    }

    /** Starting empty here would let the first write replace the file with that one change. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void groupsFileThatCannotBeExaminedIsNotTakenForNoData() throws Exception {
        Path data = Files.createDirectories(dir.resolve("data"));
        Path file = Files.writeString(data.resolve("groups.json"), "kept");

        // Denying both ways of asking leaves "is it there?" unanswered. The folder is given back first.
        try (AutoCloseable attributes = JsonStorageTest.deny(file, AclEntryPermission.READ_ATTRIBUTES);
                AutoCloseable listing = JsonStorageTest.deny(data, AclEntryPermission.LIST_DIRECTORY)) {
            assertFalse(Files.exists(file));
            assertFalse(Files.notExists(file));

            IOException refused = assertThrows(IOException.class, () -> new GroupStore(file));

            assertTrue(refused.getMessage().contains("groups.json"), refused.getMessage());
        }
        assertEquals("kept", Files.readString(file));
    }

    /** An empty reload here would let the next successful write erase every stored group. */
    private static void assertRenameFailsAndKeepsTheCache(GroupStore store, Path file, GroupStore.Group created)
            throws IOException {
        Files.delete(file);
        Files.delete(file.getParent());
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertThrows(IOException.class, () -> store.rename(created.id(), "Mới"));
            assertTrue(logs.contains("Group reload failed"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertEquals("Nhóm", store.find(created.id()).orElseThrow().name());
    }
}
