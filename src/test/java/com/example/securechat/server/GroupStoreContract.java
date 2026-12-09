package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.testsupport.LogCapture;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Behaviour every {@link GroupStore} backend must share. */
abstract class GroupStoreContract {
    /** A new data object over the current backend. */
    abstract GroupData data() throws IOException;

    /** Creates the accounts the backend requires before they can appear in a group. */
    abstract void addUsers(String... names) throws IOException;

    /** Fails if the backend still holds anything about the group. */
    abstract void assertNothingStoredFor(String groupId) throws IOException;

    /** A store over the current backend; calling it again simulates a restart. */
    GroupStore open() throws IOException {
        return new GroupStore(data());
    }

    @Test
    void createAddRemoveRenameSurviveRestart() throws IOException {
        addUsers("an", "binh", "chi", "dung");
        // Join order differs from name order, so a backend that sorts by name is caught.
        GroupStore.Group created = open().create("Nhóm A", "dung", List.of("binh"));
        assertEquals(Optional.of(created), open().find(created.id()));

        GroupStore.Group added = open().addMembers(created.id(), List.of("chi", "an"));
        assertEquals(List.of("dung", "binh", "chi", "an"), added.members());
        assertEquals(Optional.of(added), open().find(created.id()));

        GroupStore.Group removed = open().removeMember(created.id(), "chi").orElseThrow();
        assertEquals(List.of("dung", "binh", "an"), removed.members());
        assertEquals(Optional.of(removed), open().find(created.id()));

        GroupStore.Group renamed = open().rename(created.id(), "Đổi tên 🎉");
        GroupStore restarted = open();
        assertEquals(Optional.of(renamed), restarted.find(created.id()));
        assertEquals("Đổi tên 🎉", renamed.name());
        assertEquals(List.of(renamed), restarted.groupsOf("an"));
        assertTrue(restarted.groupsOf("chi").isEmpty());
    }

    @Test
    void ownerHandOverSurvivesRestart() throws IOException {
        addUsers("an", "binh", "chi");
        GroupStore.Group created = open().create("Nhóm", "chi", List.of("binh", "an"));

        open().removeMember(created.id(), "chi");

        GroupStore.Group reloaded = open().find(created.id()).orElseThrow();
        assertEquals("binh", reloaded.owner());
        assertEquals(List.of("binh", "an"), reloaded.members());

        // binh is also the first member, which a lost owner falls back to. With the old owner back in the
        // group, a stale stored owner would take the group again.
        open().addMembers(created.id(), List.of("chi"));
        assertEquals("binh", open().find(created.id()).orElseThrow().owner());
    }

    @Test
    void lastMemberLeavingDeletesGroupAndMembers() throws IOException {
        addUsers("an", "binh");
        GroupStore store = open();
        GroupStore.Group created = store.create("Nhóm", "an", List.of("binh"));
        GroupStore.Group other = store.create("Khác", "an", List.of("binh"));
        store.removeMember(created.id(), "an");

        assertEquals(Optional.empty(), store.removeMember(created.id(), "binh"));

        assertTrue(store.find(created.id()).isEmpty());
        GroupStore restarted = open();
        assertTrue(restarted.find(created.id()).isEmpty());
        assertEquals(List.of(other), restarted.groupsOf("an"));
        assertNothingStoredFor(created.id());
    }

    /** The backend can commit and still report a failure; the change is stored, so it is not a failed one. */
    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an", "binh");
        GroupStore.Group created = open().create("Nhóm", "an", List.of("binh"));
        GroupStore store = new GroupStore(losingTheAcknowledgement(data()));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            GroupStore.Group renamed = store.rename(created.id(), "Mới");

            assertEquals("Mới", renamed.name());
            assertStoredDespiteFailureLogged(logs);
        } finally {
            logs.detach();
        }
        assertEquals("Mới", store.find(created.id()).orElseThrow().name());
        assertEquals(store.groupsOf("an"), open().groupsOf("an"));
    }

    @Test
    void ambiguousCommitOfTheLastMemberLeavingDeletesTheGroup() throws IOException {
        addUsers("an", "binh");
        GroupStore setup = open();
        GroupStore.Group created = setup.create("Nhóm", "an", List.of("binh"));
        setup.removeMember(created.id(), "an");
        GroupStore store = new GroupStore(losingTheAcknowledgement(data()));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertEquals(Optional.empty(), store.removeMember(created.id(), "binh"));

            assertStoredDespiteFailureLogged(logs);
        } finally {
            logs.detach();
        }
        assertTrue(store.find(created.id()).isEmpty());
        assertTrue(open().find(created.id()).isEmpty());
        assertNothingStoredFor(created.id());
    }

    @Test
    void lastMemberLeavingWithAFailedWriteKeepsTheGroup() throws IOException {
        addUsers("an", "binh");
        GroupStore setup = open();
        GroupStore.Group created = setup.create("Nhóm", "an", List.of("binh"));
        GroupStore.Group left = setup.removeMember(created.id(), "an").orElseThrow();
        IOException writeFailure = new IOException("simulated write failure");
        GroupStore store = new GroupStore(refusingWrites(data(), writeFailure));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            assertSame(writeFailure,
                    assertThrows(IOException.class, () -> store.removeMember(created.id(), "binh")));

            assertTrue(logs.contains("Group write failed: IOException: simulated write failure"),
                    logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(Optional.of(left), store.find(created.id()));
        assertEquals(Optional.of(left), open().find(created.id()));
    }

    @Test
    void failedWriteThatStoredSomethingElseIsReported() throws IOException {
        addUsers("an", "binh");
        GroupStore.Group created = open().create("Nhóm", "an", List.of("binh"));
        IOException writeFailure = new IOException("simulated write failure");
        GroupData real = data();
        GroupStore store = new GroupStore(new GroupData() {
            @Override
            public List<GroupStore.Group> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                GroupStore.Group other = new GroupStore.Group(group.id(), "Khác", group.members(), group.owner());
                real.upsert(other, List.of(other));
                throw writeFailure;
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                throw writeFailure;
            }
        });

        assertSame(writeFailure, assertThrows(IOException.class, () -> store.rename(created.id(), "Mới")));

        assertEquals("Khác", store.find(created.id()).orElseThrow().name());
    }

    @Test
    void groupsOfKeepsCreationOrderAfterRestart() throws IOException {
        addUsers("an", "binh", "chi");
        GroupStore store = open();
        for (String name : List.of("một", "hai", "ba", "bốn", "năm")) store.create(name, "an", List.of("binh"));
        // Changing the oldest group must not move it.
        String oldest = store.groupsOf("an").get(0).id();
        store.addMembers(oldest, List.of("chi"));
        store.rename(oldest, "đầu tiên");

        List<String> expected = List.of("đầu tiên", "hai", "ba", "bốn", "năm");
        assertEquals(expected, names(store.groupsOf("an")));
        assertEquals(expected, names(open().groupsOf("an")));
    }

    @Test
    void invalidStoredIdIsRefused() throws IOException {
        addUsers("an", "binh");
        GroupStore.Group bad = new GroupStore.Group("group:not-a-uuid", "Nhóm", List.of("an", "binh"), "an");
        data().upsert(bad, List.of(bad));

        IOException thrown = assertThrows(IOException.class, this::open);

        assertEquals("Invalid stored group id", thrown.getMessage());
    }

    @Test
    void failedReloadKeepsThePreviousStateAndIsLogged() throws IOException {
        addUsers("an", "binh");
        GroupStore.Group created = open().create("Nhóm", "an", List.of("binh"));
        IOException writeFailure = new IOException("simulated write failure");
        GroupStore store = new GroupStore(failingAfterFirstLoad(data(), writeFailure));
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            IOException thrown = assertThrows(IOException.class, () -> store.rename(created.id(), "Mới"));

            assertSame(writeFailure, thrown);
            assertEquals(1, thrown.getSuppressed().length);
            assertEquals("simulated reload failure", thrown.getSuppressed()[0].getMessage());
            assertEquals(2, logs.messages().size(), logs.messages().toString());
            assertTrue(logs.contains("Group write failed: IOException: simulated write failure"),
                    logs.messages().toString());
            assertTrue(logs.contains("Group reload failed"), logs.messages().toString());
            assertTrue(logs.contains("IOException: simulated reload failure"), logs.messages().toString());
        } finally {
            logs.detach();
        }

        assertEquals(List.of(created), store.groupsOf("an"));
    }

    private static List<String> names(List<GroupStore.Group> groups) {
        return groups.stream().map(GroupStore.Group::name).toList();
    }

    /** Loads once, so the store can open; after that both the write and the reload fail. */
    private static GroupData failingAfterFirstLoad(GroupData real, IOException writeFailure) {
        return new GroupData() {
            private boolean loaded;

            @Override
            public List<GroupStore.Group> load() throws IOException {
                if (loaded) throw new IOException("simulated reload failure");
                loaded = true;
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                throw writeFailure;
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                throw writeFailure;
            }
        };
    }

    private static void assertStoredDespiteFailureLogged(LogCapture logs) {
        assertTrue(logs.contains("Group write reported a failure but the change is stored: "
                + "IOException: simulated lost ack"), logs.messages().toString());
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static GroupData losingTheAcknowledgement(GroupData real) {
        return new GroupData() {
            @Override
            public List<GroupStore.Group> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                real.upsert(group, after);
                throw new IOException("simulated lost ack");
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                real.delete(groupId, after);
                throw new IOException("simulated lost ack");
            }
        };
    }

    private static GroupData refusingWrites(GroupData real, IOException writeFailure) {
        return new GroupData() {
            @Override
            public List<GroupStore.Group> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
                throw writeFailure;
            }

            @Override
            public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
                throw writeFailure;
            }
        };
    }
}
