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
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
