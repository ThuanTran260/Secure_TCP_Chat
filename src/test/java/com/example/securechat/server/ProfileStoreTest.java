package com.example.securechat.server;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProfileStoreTest {
    @TempDir Path dir;

    @Test void defaultProfileUsesUsername() throws Exception {
        ProfileStore.Profile profile = new ProfileStore(dir.resolve("profiles.json")).get("an");
        assertEquals("an", profile.username());
        assertEquals("an", profile.displayName());
        assertNull(profile.avatarFileId());
    }

    @Test void updatePersistsAcrossReload() throws Exception {
        Path file = dir.resolve("profiles.json");
        ProfileStore store = new ProfileStore(file);
        ProfileStore.Profile updated = store.update("an", "  Nguyễn An  ", "file-1");
        assertEquals("Nguyễn An", updated.displayName());
        assertEquals(updated, new ProfileStore(file).get("an"));
        assertEquals("file-1", new ProfileStore(file).get("an").avatarFileId());
    }

    @Test void nullFieldsKeepCurrentValues() throws Exception {
        ProfileStore store = new ProfileStore(dir.resolve("profiles.json"));
        store.update("an", "An", "file-1");
        ProfileStore.Profile kept = store.update("an", null, null);
        assertEquals("An", kept.displayName());
        assertEquals("file-1", kept.avatarFileId());
    }

    @Test void rejectsBlankOrTooLongOrControlCharName() throws Exception {
        ProfileStore store = new ProfileStore(dir.resolve("profiles.json"));
        assertThrows(IllegalArgumentException.class, () -> store.update("an", "   ", null));
        assertThrows(IllegalArgumentException.class, () -> store.update("an", "x".repeat(31), null));
        assertThrows(IllegalArgumentException.class, () -> store.update("an", "a\u0007", null));
        assertEquals("an", store.get("an").displayName());
        assertEquals("x".repeat(30), store.update("an", "x".repeat(30), null).displayName());
    }

    @Test void displayNameLengthCountsCodePointsNotUtf16Units() throws Exception {
        ProfileStore store = new ProfileStore(dir.resolve("profiles.json"));
        String thirty = "😀".repeat(30);
        assertEquals(60, thirty.length());
        assertEquals(thirty, store.update("an", thirty, null).displayName());
        assertThrows(IllegalArgumentException.class, () -> store.update("an", "😀".repeat(31), null));
        assertEquals(thirty, store.get("an").displayName());
    }

    @Test void searchKeyStripsVietnameseAccents() {
        assertEquals("duc binh", ProfileStore.searchKey("Đức Bình"));
        assertEquals("dang", ProfileStore.searchKey("đĂng"));
    }
}
