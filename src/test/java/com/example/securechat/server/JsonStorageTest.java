package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.TestUsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class JsonStorageTest {
    @TempDir Path dir;

    @Test
    void jsonModeRefusesMysqlDir() throws IOException {
        Path files = Files.createDirectories(dir.resolve("files"));
        // Content without a JSON sidecar, which the JSON file store would sweep away.
        byte[] content = {1, 2, 3, 4};
        Path stored = Files.write(files.resolve(UUID.randomUUID() + ".bin"), content);
        Files.writeString(files.resolve(".store-id"), UUID.randomUUID().toString());

        IOException refused = assertThrows(IOException.class, () -> Storage.json(TestUsers.store(), dir));

        assertEquals("Thư mục dữ liệu đang được dùng cho MySQL, hãy chọn thư mục khác cho chế độ JSON: " + dir,
                refused.getMessage());
        assertArrayEquals(content, Files.readAllBytes(stored));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void jsonModeRefusesWhenItCannotTellWhetherTheStoreIdExists() throws Exception {
        Path files = Files.createDirectories(dir.resolve("files"));
        String id = UUID.randomUUID().toString();
        Path storeId = Files.writeString(files.resolve(".store-id"), id);

        // Denying both ways of asking leaves "is it there?" unanswered. The folder is given back first.
        try (AutoCloseable attributes = deny(storeId, AclEntryPermission.READ_ATTRIBUTES);
                AutoCloseable listing = deny(files, AclEntryPermission.LIST_DIRECTORY)) {
            assertFalse(Files.exists(storeId));
            assertFalse(Files.notExists(storeId));

            IOException refused = assertThrows(IOException.class, () -> Storage.json(TestUsers.store(), dir));

            assertEquals("Thư mục dữ liệu đang được dùng cho MySQL, hãy chọn thư mục khác cho chế độ JSON: " + dir,
                    refused.getMessage());
        }
        assertEquals(id, Files.readString(storeId));
    }

    /** A marker that cannot be examined must not pass for "not seeded": seeding again would undo removals. */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void seedMarkerThatCannotBeExaminedStopsTheSeeding() throws Exception {
        try (Storage storage = Storage.json(TestUsers.store(), dir)) {
            Path marker = Files.createFile(dir.resolve("friends-seeded"));

            try (AutoCloseable attributes = deny(marker, AclEntryPermission.READ_ATTRIBUTES);
                    AutoCloseable listing = deny(dir, AclEntryPermission.LIST_DIRECTORY)) {
                assertFalse(Files.exists(marker));
                assertFalse(Files.notExists(marker));

                assertThrows(IOException.class, () -> storage.seeded("friends-seeded"));
            }
            assertTrue(storage.seeded("friends-seeded"));
        }
    }

    /** Denies the current user one permission on {@code path} until closed. */
    static AutoCloseable deny(Path path, AclEntryPermission permission) throws IOException {
        AclFileAttributeView view = Files.getFileAttributeView(path, AclFileAttributeView.class);
        List<AclEntry> before = view.getAcl();
        List<AclEntry> denied = new ArrayList<>(before);
        denied.add(0, AclEntry.newBuilder().setType(AclEntryType.DENY)
                .setPrincipal(path.getFileSystem().getUserPrincipalLookupService()
                        .lookupPrincipalByName(System.getProperty("user.name")))
                .setPermissions(permission).build());
        view.setAcl(denied);
        return () -> view.setAcl(before);
    }

    @Test
    void storesKeepTheirPlacesInTheDataDirectory() throws IOException {
        UserStore users = TestUsers.store();
        try (Storage storage = Storage.json(users, dir)) {
            assertEquals(users, storage.users());
            storage.friends().makeFriends("an", "binh");
            storage.groups().create("Nhóm", "an", List.of("binh"));
            storage.profiles().update("an", "An", null);
            storage.history().append("lobby", ChatMessage.chatIn("lobby", 1, "an", "chào", 1L));
        }

        assertTrue(Files.isRegularFile(dir.resolve("friends.json")));
        assertTrue(Files.isRegularFile(dir.resolve("groups.json")));
        assertTrue(Files.isRegularFile(dir.resolve("profiles.json")));
        assertTrue(Files.isDirectory(dir.resolve("history")));
        assertTrue(Files.isDirectory(dir.resolve("files")));
    }

    @Test
    void seedMarkerIsAFileInTheDataDirectory() throws IOException {
        try (Storage storage = Storage.json(TestUsers.store(), dir)) {
            assertFalse(storage.seeded("friends-seeded"));
            storage.markSeeded("friends-seeded");
            storage.markSeeded("friends-seeded");
            assertTrue(storage.seeded("friends-seeded"));
        }

        assertTrue(Files.isRegularFile(dir.resolve("friends-seeded")));
        try (Storage reopened = Storage.json(TestUsers.store(), dir)) {
            assertTrue(reopened.seeded("friends-seeded"));
        }
    }
}
