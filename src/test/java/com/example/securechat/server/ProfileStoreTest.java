package com.example.securechat.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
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

    private static ProfileStore.Change details(String birthDate, String gender, String bio) {
        return new ProfileStore.Change(null, null, birthDate, gender, bio, null);
    }

    @Test void storesDetails() throws Exception {
        Path file = dir.resolve("profiles.json");
        ProfileStore store = new ProfileStore(file);
        ProfileStore.Profile updated = store.update("an",
                new ProfileStore.Change(null, null, "2004-05-17", "female", "Xin chào", "cover-1"));
        ProfileStore.Profile reloaded = new ProfileStore(file).get("an");
        assertEquals(updated, reloaded);
        assertEquals("2004-05-17", reloaded.birthDate());
        assertEquals("female", reloaded.gender());
        assertEquals("Xin chào", reloaded.bio());
        assertEquals("cover-1", reloaded.coverFileId());
    }

    @Test void emptyStringClears() throws Exception {
        Path file = dir.resolve("profiles.json");
        ProfileStore store = new ProfileStore(file);
        store.update("an", details("2004-05-17", "female", "Xin chào"));
        ProfileStore.Profile cleared = store.update("an", details("", "", ""));
        assertNull(cleared.birthDate());
        assertNull(cleared.gender());
        assertNull(cleared.bio());
        assertEquals(cleared, new ProfileStore(file).get("an"));
    }

    @Test void nullKeepsValue() throws Exception {
        ProfileStore store = new ProfileStore(dir.resolve("profiles.json"));
        store.update("an", new ProfileStore.Change("An", "file-1", "2004-05-17", "female", "Xin chào", "cover-1"));
        ProfileStore.Profile kept = store.update("an", details(null, null, null));
        assertEquals(new ProfileStore.Profile("an", "An", "file-1", "2004-05-17", "female", "Xin chào", "cover-1"),
                kept);
        // The name/avatar-only update of the old protocol keeps the details too.
        assertEquals("Xin chào", store.update("an", "An Mới", null).bio());
    }

    @Test void oldProfilesFileLoads() throws Exception {
        Path file = dir.resolve("profiles.json");
        Files.writeString(file, "[{\"username\":\"an\",\"displayName\":\"An\",\"avatarFileId\":\"file-1\"}]");
        assertEquals(new ProfileStore.Profile("an", "An", "file-1", null, null, null, null),
                new ProfileStore(file).get("an"));
    }

    @Test void detailsRollBackOnWriteFailure() throws Exception {
        Path file = dir.resolve("profiles.json");
        ProfileStore store = new ProfileStore(file);
        store.update("an", details(null, null, "cũ"));
        // A non-empty directory in place of the file makes the atomic replace fail.
        Files.delete(file);
        Files.createDirectories(file.resolve("blocker"));
        assertThrows(java.io.IOException.class, () -> store.update("an", details("2004-05-17", "female", "mới")));
        assertThrows(java.io.IOException.class, () -> store.update("binh", details(null, null, "mới")));
        assertEquals("cũ", store.get("an").bio());
        assertNull(store.get("an").birthDate());
        assertNull(store.get("binh").bio());
    }

    /** A user whose only public change is a cover must still be announced at login. */
    @Test void coverMakesAProfileCustomButDetailsDoNot() throws Exception {
        ProfileStore store = new ProfileStore(dir.resolve("profiles.json"));
        store.update("an", details("2004-05-17", "female", "Xin chào"));
        store.update("binh", new ProfileStore.Change(null, null, null, null, null, "cover-1"));
        assertEquals(java.util.List.of("binh"),
                store.customProfiles().stream().map(ProfileStore.Profile::username).toList());
    }

    @Test void birthDateRules() {
        LocalDate today = LocalDate.of(2026, 12, 7);
        assertEquals("1900-01-01", ProfileStore.normalizeBirthDate("1900-01-01", today));
        assertEquals("2026-12-07", ProfileStore.normalizeBirthDate("2026-12-07", today));
        assertEquals("", ProfileStore.normalizeBirthDate("", today));
        for (String bad : new String[] {"1899-12-31", "2026-12-08", "2004-02-30", "17/05/2004", "+12004-05-17", "+02004-05-17", "+0000002004-05-17", null}) {
            assertThrows(IllegalArgumentException.class, () -> ProfileStore.normalizeBirthDate(bad, today), bad);
        }
    }

    @Test void genderRules() {
        for (String good : new String[] {"male", "female", "other"}) {
            assertEquals(good, ProfileStore.normalizeGender(good));
        }
        assertEquals("male", ProfileStore.normalizeGender(" male "));
        assertEquals("", ProfileStore.normalizeGender(""));
        for (String bad : new String[] {"MALE", "Nam", "x", null}) {
            assertThrows(IllegalArgumentException.class, () -> ProfileStore.normalizeGender(bad), bad);
        }
    }

    @Test void bioRules() {
        String hundred = "😀".repeat(100);
        assertEquals(hundred, ProfileStore.normalizeBio(hundred));
        assertThrows(IllegalArgumentException.class, () -> ProfileStore.normalizeBio("😀".repeat(101)));
        assertThrows(IllegalArgumentException.class, () -> ProfileStore.normalizeBio("a\u0007"));
        assertThrows(IllegalArgumentException.class, () -> ProfileStore.normalizeBio(null));
        assertEquals("hi", ProfileStore.normalizeBio("  hi  "));
        assertEquals("", ProfileStore.normalizeBio("   "));
    }

    @Test void searchKeyStripsVietnameseAccents() {
        assertEquals("duc binh", ProfileStore.searchKey("Đức Bình"));
        assertEquals("dang", ProfileStore.searchKey("đĂng"));
    }
}
