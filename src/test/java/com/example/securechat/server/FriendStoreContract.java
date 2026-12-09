package com.example.securechat.server;

import static com.example.securechat.server.FriendStore.Relation.FRIENDS;
import static com.example.securechat.server.FriendStore.Relation.INCOMING;
import static com.example.securechat.server.FriendStore.Relation.NONE;
import static com.example.securechat.server.FriendStore.Relation.OUTGOING;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link FriendStore} backend must share. */
abstract class FriendStoreContract {
    /** A new data object over the current backend. */
    abstract FriendData data() throws IOException;

    /** Creates the accounts the backend requires before they can appear in a relation. */
    abstract void addUsers(String... names) throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    FriendStore open() throws IOException {
        return new FriendStore(data());
    }

    @Test
    void requestAcceptSurvivesRestart() throws IOException {
        addUsers("an", "binh");
        assertEquals(OUTGOING, open().request("an", "binh"));

        FriendStore pending = open();
        assertEquals(INCOMING, pending.relation("binh", "an"));
        assertTrue(pending.respond("binh", "an", true));

        FriendStore restarted = open();
        assertEquals(Map.of("binh", FRIENDS), restarted.relationsOf("an"));
        assertEquals(Map.of("an", FRIENDS), restarted.relationsOf("binh"));
    }

    @Test
    void declineSurvivesRestart() throws IOException {
        addUsers("an", "binh");
        open().request("an", "binh");
        assertTrue(open().respond("binh", "an", false));

        assertEquals(NONE, open().relation("an", "binh"));
    }

    @Test
    void crossRequestBecomesOneFriendship() throws IOException {
        addUsers("an", "binh");
        FriendStore store = open();
        store.request("an", "binh");
        assertEquals(FRIENDS, store.request("binh", "an"));

        FriendStore restarted = open();
        assertEquals(Map.of("binh", FRIENDS), restarted.relationsOf("an"));
        assertEquals(Map.of("an", FRIENDS), restarted.relationsOf("binh"));
    }

    @Test
    void unfriendSurvivesRestart() throws IOException {
        addUsers("an", "binh", "chi");
        FriendStore store = open();
        store.makeFriends("an", "binh");
        store.makeFriends("an", "chi");
        assertTrue(open().unfriend("binh", "an"));

        assertEquals(Map.of("chi", FRIENDS), open().relationsOf("an"));
    }

    @Test
    void makeFriendsClearsPendingBothWays() throws IOException {
        addUsers("an", "binh", "chi");
        FriendStore store = open();
        store.request("an", "binh");
        store.request("chi", "an");
        assertTrue(store.makeFriends("an", "binh"));
        assertTrue(store.makeFriends("an", "chi"));

        assertEquals(Map.of("binh", FRIENDS, "chi", FRIENDS), open().relationsOf("an"));
    }

    @Test
    void makeFriendsDropsStrayRequestBesideAFriendship() throws IOException {
        addUsers("an", "binh");
        // The store never creates this state itself, so put it into the backend directly.
        FriendStore.Friendship pair = FriendStore.Friendship.of("an", "binh");
        FriendStore.Request stray = new FriendStore.Request("binh", "an");
        data().write(new FriendData.FriendDelta(List.of(pair), List.of(), List.of(stray), List.of()),
                new FriendStore.Snapshot(List.of(pair), List.of(stray)));

        assertTrue(open().makeFriends("an", "binh"));

        assertEquals(Map.of("binh", FRIENDS), open().relationsOf("an"));
    }

    @Test
    void relationsOfKeepsInsertionOrderAfterRestart() throws IOException {
        addUsers("an", "binh", "chi", "dung");
        FriendStore store = open();
        store.makeFriends("an", "binh");
        store.makeFriends("an", "chi");
        store.makeFriends("an", "dung");

        assertArrayEquals(new String[] {"binh", "chi", "dung"}, open().relationsOf("an").keySet().toArray());

        // A re-added friendship moves to the end, before and after a restart.
        store.unfriend("an", "binh");
        store.makeFriends("an", "binh");
        assertArrayEquals(new String[] {"chi", "dung", "binh"}, store.relationsOf("an").keySet().toArray());
        assertArrayEquals(new String[] {"chi", "dung", "binh"}, open().relationsOf("an").keySet().toArray());
    }

    /** The backend can commit and still report a failure; the change is stored, so it is not a failed one. */
    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an", "binh");
        FriendStore store = new FriendStore(losingTheAcknowledgement(data()));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(OUTGOING, store.request("an", "binh"));

            assertTrue(logs.contains("Friend write reported a failure but the change is stored: "
                    + "IOException: simulated lost ack"), logs.messages().toString());
        } finally {
            logs.detach();
        }
        assertEquals(Map.of("binh", OUTGOING), store.relationsOf("an"));
        assertEquals(Map.of("binh", OUTGOING), open().relationsOf("an"));
        // The cache knows the row exists, so asking again does not insert it twice.
        assertEquals(OUTGOING, store.request("an", "binh"));
    }

    @Test
    void failedWriteThatStoredNothingIsReported() throws IOException {
        addUsers("an", "binh", "chi");
        open().makeFriends("an", "chi");
        IOException writeFailure = new IOException("simulated write failure");
        FriendStore store = new FriendStore(refusingWrites(data(), writeFailure));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertSame(writeFailure, assertThrows(IOException.class, () -> store.request("an", "binh")));
            assertSame(writeFailure, assertThrows(IOException.class, () -> store.unfriend("an", "chi")));

            // The operator sees why the change failed, not only that the connection dropped.
            assertEquals(2, logs.messages().stream()
                    .filter(m -> m.equals("Friend write failed: IOException: simulated write failure")).count(),
                    logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(Map.of("chi", FRIENDS), store.relationsOf("an"));
        assertEquals(Map.of("chi", FRIENDS), open().relationsOf("an"));
    }

    @Test
    void failedWriteThatStoredSomethingElseIsReported() throws IOException {
        addUsers("an", "binh", "chi");
        IOException writeFailure = new IOException("simulated write failure");
        FriendData real = data();
        FriendStore store = new FriendStore(new FriendData() {
            @Override
            public FriendStore.Snapshot load() throws IOException {
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                FriendStore.Request other = new FriendStore.Request("an", "chi");
                real.write(new FriendDelta(List.of(), List.of(), List.of(other), List.of()),
                        new FriendStore.Snapshot(List.of(), List.of(other)));
                throw writeFailure;
            }
        });

        assertSame(writeFailure, assertThrows(IOException.class, () -> store.request("an", "binh")));

        assertEquals(Map.of("chi", OUTGOING), store.relationsOf("an"));
    }

    @Test
    void failedReloadKeepsThePreviousStateAndIsLogged() throws IOException {
        addUsers("an", "binh");
        open().request("an", "binh");
        IOException writeFailure = new IOException("simulated write failure");
        FriendStore store = new FriendStore(failingAfterFirstLoad(data(), writeFailure));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            IOException thrown = assertThrows(IOException.class, () -> store.respond("binh", "an", true));

            assertSame(writeFailure, thrown);
            assertEquals(1, thrown.getSuppressed().length);
            assertEquals("simulated reload failure", thrown.getSuppressed()[0].getMessage());
            assertEquals(2, logs.messages().size(), logs.messages().toString());
            assertTrue(logs.contains("Friend write failed: IOException: simulated write failure"),
                    logs.messages().toString());
            assertTrue(logs.contains("Friend reload failed"), logs.messages().toString());
            assertTrue(logs.contains("IOException: simulated reload failure"), logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(Map.of("binh", OUTGOING), store.relationsOf("an"));
        assertEquals(Map.of("an", INCOMING), store.relationsOf("binh"));
    }

    /** Loads once, so the store can open; after that both the write and the reload fail. */
    private static FriendData failingAfterFirstLoad(FriendData real, IOException writeFailure) {
        return new FriendData() {
            private boolean loaded;

            @Override
            public FriendStore.Snapshot load() throws IOException {
                if (loaded) throw new IOException("simulated reload failure");
                loaded = true;
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                throw writeFailure;
            }
        };
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static FriendData losingTheAcknowledgement(FriendData real) {
        return new FriendData() {
            @Override
            public FriendStore.Snapshot load() throws IOException {
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                real.write(delta, after);
                throw new IOException("simulated lost ack");
            }
        };
    }

    private static FriendData refusingWrites(FriendData real, IOException writeFailure) {
        return new FriendData() {
            @Override
            public FriendStore.Snapshot load() throws IOException {
                return real.load();
            }

            @Override
            public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
                throw writeFailure;
            }
        };
    }
}
