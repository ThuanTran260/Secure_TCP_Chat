package com.example.securechat.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GroupStoreTest {
    @TempDir Path dir;

    @Test void groupPersistsAndListsByMember() throws Exception {
        Path file = dir.resolve("groups.json");
        var group = new GroupStore(file).create("Nhóm A", "an", List.of("binh"));
        GroupStore reloaded = new GroupStore(file);
        assertEquals(group, reloaded.find(group.id()).orElseThrow());
        assertEquals(List.of(group), reloaded.groupsOf("an"));
        assertTrue(reloaded.groupsOf("chi").isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> group.members().add("chi"));
    }

    @Test void createKeepsCreatorFirstAndOwns() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create(" Nhóm B ", "binh", List.of("chi", "an", "chi", "binh"));
        assertEquals("Nhóm B", group.name());
        assertEquals(List.of("binh", "chi", "an"), group.members());
        assertEquals("binh", group.owner());
    }

    @Test void createRejectsInvalidInput() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        assertThrows(IllegalArgumentException.class, () -> store.create(" ", "an", List.of("binh")));
        assertThrows(IllegalArgumentException.class, () -> store.create("x".repeat(51), "an", List.of("binh")));
        assertThrows(IllegalArgumentException.class, () -> store.create("Nhóm", "an", List.of()));
        assertThrows(IllegalArgumentException.class, () -> store.create("Nhóm", "an", List.of("an")));
        assertTrue(store.groupsOf("an").isEmpty());
    }

    @Test void controlCharactersInNamesRejected() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh"));
        // Also at either end, where trimming would otherwise drop them unnoticed.
        for (String name : new String[] {"a\u0007b", "a\nb", "a\u007Fb", "a\u0085b", "Tên\u0000", "\tTên"}) {
            assertThrows(IllegalArgumentException.class, () -> store.create(name, "an", List.of("chi")), name);
            assertThrows(IllegalArgumentException.class, () -> store.rename(group.id(), name), name);
        }
        assertEquals(List.of(group), store.groupsOf("an"));
    }

    @Test void storedNameWithControlCharacterStillLoads() throws Exception {
        Path file = dir.resolve("groups.json");
        String id = "group:" + java.util.UUID.randomUUID();
        Files.writeString(file, "[{\"id\":\"" + id + "\",\"name\":\"a\\u0007b\",\"members\":[\"an\",\"binh\"]}]");
        assertEquals("a\u0007b", new GroupStore(file).find(id).orElseThrow().name());
    }

    @Test void addMembersAppendsInOrder() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh"));
        var updated = store.addMembers(group.id(), List.of("dung", "binh", "chi", "dung"));
        assertEquals(List.of("an", "binh", "dung", "chi"), updated.members());
        assertEquals("an", updated.owner());
        assertEquals(updated, store.find(group.id()).orElseThrow());
    }

    @Test void addOnlyExistingMembersRejected() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh"));
        assertThrows(IllegalArgumentException.class, () -> store.addMembers(group.id(), List.of("binh", "an")));
        assertThrows(IllegalArgumentException.class, () -> store.addMembers(group.id(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> store.addMembers("group:" + java.util.UUID.randomUUID(), List.of("chi")));
        assertEquals(group, store.find(group.id()).orElseThrow());
    }

    @Test void removeOwnerTransfersToNextMember() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh", "chi"));
        var afterOwnerLeaves = store.removeMember(group.id(), "an").orElseThrow();
        assertEquals(List.of("binh", "chi"), afterOwnerLeaves.members());
        assertEquals("binh", afterOwnerLeaves.owner());
        var afterMemberLeaves = store.removeMember(group.id(), "chi").orElseThrow();
        assertEquals(List.of("binh"), afterMemberLeaves.members());
        assertEquals("binh", afterMemberLeaves.owner());
        assertTrue(store.groupsOf("an").isEmpty());
    }

    @Test void removeLastMemberDeletesGroup() throws Exception {
        Path file = dir.resolve("groups.json");
        GroupStore store = new GroupStore(file);
        var group = store.create("Nhóm", "an", List.of("binh"));
        assertTrue(store.removeMember(group.id(), "binh").isPresent());
        assertEquals(Optional.empty(), store.removeMember(group.id(), "an"));
        assertTrue(store.find(group.id()).isEmpty());
        assertTrue(new GroupStore(file).find(group.id()).isEmpty());
    }

    @Test void removeRejectsUnknownGroupOrNonMember() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh"));
        assertThrows(IllegalArgumentException.class, () -> store.removeMember(group.id(), "chi"));
        assertThrows(IllegalArgumentException.class, () -> store.removeMember("group:" + java.util.UUID.randomUUID(), "an"));
        assertEquals(group, store.find(group.id()).orElseThrow());
    }

    @Test void renameValidatesName() throws Exception {
        GroupStore store = new GroupStore(dir.resolve("groups.json"));
        var group = store.create("Nhóm", "an", List.of("binh"));
        assertThrows(IllegalArgumentException.class, () -> store.rename(group.id(), "  "));
        assertThrows(IllegalArgumentException.class, () -> store.rename(group.id(), "x".repeat(51)));
        assertThrows(IllegalArgumentException.class, () -> store.rename("group:" + java.util.UUID.randomUUID(), "Mới"));
        assertEquals("Nhóm", store.find(group.id()).orElseThrow().name());
        assertEquals("Tên mới", store.rename(group.id(), " Tên mới ").name());
        assertEquals("x".repeat(50), store.rename(group.id(), "x".repeat(50)).name());
    }

    @Test void changesSurviveReload() throws Exception {
        Path file = dir.resolve("groups.json");
        GroupStore store = new GroupStore(file);
        var group = store.create("Nhóm", "an", List.of("binh"));
        store.addMembers(group.id(), List.of("chi"));
        store.rename(group.id(), "Đổi tên");
        store.removeMember(group.id(), "an");
        var reloaded = new GroupStore(file).find(group.id()).orElseThrow();
        assertEquals("Đổi tên", reloaded.name());
        assertEquals(List.of("binh", "chi"), reloaded.members());
        assertEquals("binh", reloaded.owner());
    }

    @Test void legacyGroupWithoutOwnerUsesFirstMember() throws Exception {
        Path file = dir.resolve("groups.json");
        String id = "group:" + java.util.UUID.randomUUID();
        Files.writeString(file, "[{\"id\":\"" + id + "\",\"name\":\"Cũ\",\"members\":[\"binh\",\"an\"]}]");
        var group = new GroupStore(file).find(id).orElseThrow();
        assertEquals("binh", group.owner());
        assertEquals(List.of("binh", "an"), group.members());
    }

    @Test void failedWriteRollsBackEveryMutation() throws Exception {
        Path file = dir.resolve("groups.json");
        GroupStore store = new GroupStore(file);
        var group = store.create("Nhóm", "an", List.of("binh"));
        // A directory at the target path makes the atomic replace fail with an IOException.
        Files.delete(file);
        Files.createDirectory(file);
        Files.createFile(file.resolve("blocker"));
        assertThrows(java.io.IOException.class, () -> store.create("Khác", "an", List.of("chi")));
        assertThrows(java.io.IOException.class, () -> store.addMembers(group.id(), List.of("chi")));
        assertThrows(java.io.IOException.class, () -> store.rename(group.id(), "Khác"));
        assertThrows(java.io.IOException.class, () -> store.removeMember(group.id(), "an"));
        assertEquals(List.of(group), store.groupsOf("an"));
        assertEquals(group, store.find(group.id()).orElseThrow());
    }
}
