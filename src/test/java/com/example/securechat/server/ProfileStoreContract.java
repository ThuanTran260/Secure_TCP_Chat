package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link ProfileStore} backend must share. */
abstract class ProfileStoreContract {
    private static final String AVATAR = "11111111-1111-1111-1111-111111111111";
    private static final String COVER = "22222222-2222-2222-2222-222222222222";
    private static final String NEW_AVATAR = "33333333-3333-3333-3333-333333333333";
    private static final String NEW_COVER = "44444444-4444-4444-4444-444444444444";

    /** A new data object over the current backend. */
    abstract ProfileData data() throws IOException;

    /** Creates the accounts the backend requires before they can have a profile. */
    abstract void addUsers(String... names) throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    ProfileStore open() throws IOException {
        return new ProfileStore(data());
    }

    @Test
    void detailsSurviveRestart() throws IOException {
        addUsers("an");
        String bio = "😀".repeat(100);

        open().update("an", new ProfileStore.Change("An Nguyễn", AVATAR, "2004-02-29", "female", bio, COVER));

        ProfileStore.Profile reloaded = open().get("an");
        assertEquals("an", reloaded.username());
        assertEquals("An Nguyễn", reloaded.displayName());
        assertEquals(AVATAR, reloaded.avatarFileId());
        assertEquals(COVER, reloaded.coverFileId());
        assertEquals("2004-02-29", reloaded.birthDate());
        assertEquals("female", reloaded.gender());
        assertEquals(bio, reloaded.bio());
    }

    @Test
    void everyFieldOfAStoredProfileCanChange() throws IOException {
        addUsers("an", "binh");
        ProfileStore store = open();
        ProfileStore.Profile other = store.update("binh",
                new ProfileStore.Change("Bình", AVATAR, "1999-12-31", "male", "của Bình", COVER));
        store.update("an", new ProfileStore.Change("An", AVATAR, "2004-02-29", "female", "cũ", COVER));

        open().update("an",
                new ProfileStore.Change("An Mới", NEW_AVATAR, "1900-01-01", "other", "mới", NEW_COVER));

        ProfileStore restarted = open();
        ProfileStore.Profile reloaded = restarted.get("an");
        assertEquals("An Mới", reloaded.displayName());
        assertEquals(NEW_AVATAR, reloaded.avatarFileId());
        assertEquals(NEW_COVER, reloaded.coverFileId());
        assertEquals("1900-01-01", reloaded.birthDate());
        assertEquals("other", reloaded.gender());
        assertEquals("mới", reloaded.bio());
        assertEquals(List.of(reloaded, other), restarted.customProfiles());
    }

    @Test
    void clearingWithEmptyStringStoresNull() throws IOException {
        addUsers("an");
        open().update("an", new ProfileStore.Change("An", AVATAR, "2004-02-29", "female", "Xin chào", COVER));

        open().update("an", new ProfileStore.Change(null, null, "", "", "", null));

        assertEquals(new ProfileStore.Profile("an", "An", AVATAR, null, null, null, COVER), open().get("an"));
    }

    @Test
    void vietnameseAndEmojiRoundTrip() throws IOException {
        addUsers("an");
        String name = "Đặng Thị Ánh 😀";
        String bio = "Xin chào 👋🏽 thế giới";

        open().update("an", new ProfileStore.Change(name, null, null, null, bio, null));

        ProfileStore.Profile reloaded = open().get("an");
        assertEquals(name, reloaded.displayName());
        assertEquals(bio, reloaded.bio());
        assertNull(reloaded.avatarFileId());
        assertNull(reloaded.birthDate());
    }

    /** The backend can commit and still report a failure; the change is stored, so it is not a failed one. */
    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an");
        open().update("an", "An", null);
        ProfileStore store = new ProfileStore(losingTheAcknowledgement(data()));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            ProfileStore.Profile updated = store.update("an", "Mới", null);

            assertEquals("Mới", updated.displayName());
            assertTrue(logs.contains("Profile write reported a failure but the change is stored: "
                    + "IOException: simulated lost ack"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertEquals("Mới", store.get("an").displayName());
        assertEquals(store.get("an"), open().get("an"));
    }

    @Test
    void failedWriteThatStoredNothingOrSomethingElseIsReported() throws IOException {
        addUsers("an", "binh");
        ProfileStore.Profile created = open().update("an", "An", null);
        IOException writeFailure = new IOException("simulated write failure");
        ProfileData real = data();
        ProfileStore store = new ProfileStore(new ProfileData() {
            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                throw writeFailure;
            }
        });

        // A change to a stored profile, and a first one.
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertSame(writeFailure, assertThrows(IOException.class, () -> store.update("an", "Mới", null)));
            assertSame(writeFailure, assertThrows(IOException.class, () -> store.update("binh", "Bình", null)));

            assertEquals(2, logs.messages().stream()
                    .filter(m -> m.equals("Profile write failed: IOException: simulated write failure")).count(),
                    logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(created, store.get("an"));
        assertEquals(List.of(created), store.customProfiles());
        assertEquals(List.of(created), open().customProfiles());

        ProfileStore different = new ProfileStore(new ProfileData() {
            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                ProfileStore.Profile other = new ProfileStore.Profile("an", "Khác", null, null, null, null, null);
                real.upsert(other, List.of(other));
                throw writeFailure;
            }
        });

        assertSame(writeFailure, assertThrows(IOException.class, () -> different.update("an", "Mới", null)));
        assertEquals("Khác", different.get("an").displayName());
    }

    @Test
    void failedReloadKeepsThePreviousStateAndIsLogged() throws IOException {
        addUsers("an", "binh");
        ProfileStore.Profile created = open().update("an", "An", AVATAR);
        IOException writeFailure = new IOException("simulated write failure");
        ProfileStore store = new ProfileStore(failingAfterFirstLoad(data(), writeFailure));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            IOException thrown = assertThrows(IOException.class, () -> store.update("an", "Mới", NEW_AVATAR));

            assertSame(writeFailure, thrown);
            assertEquals(1, thrown.getSuppressed().length);
            assertEquals("simulated reload failure", thrown.getSuppressed()[0].getMessage());
            assertEquals(2, logs.messages().size(), logs.messages().toString());
            assertTrue(logs.contains("Profile write failed: IOException: simulated write failure"),
                    logs.messages().toString());
            assertTrue(logs.contains("Profile reload failed"), logs.messages().toString());
            assertTrue(logs.contains("IOException: simulated reload failure"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        // A first profile must not stay cached either.
        assertThrows(IOException.class, () -> store.update("binh", "Bình", null));

        assertEquals(created, store.get("an"));
        assertEquals(List.of(created), store.customProfiles());
    }

    /** Loads once, so the store can open; after that both the write and the reload fail. */
    private static ProfileData failingAfterFirstLoad(ProfileData real, IOException writeFailure) {
        return new ProfileData() {
            private boolean loaded;

            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                if (loaded) throw new IOException("simulated reload failure");
                loaded = true;
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                throw writeFailure;
            }
        };
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static ProfileData losingTheAcknowledgement(ProfileData real) {
        return new ProfileData() {
            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                real.upsert(profile, after);
                throw new IOException("simulated lost ack");
            }
        };
    }
}
