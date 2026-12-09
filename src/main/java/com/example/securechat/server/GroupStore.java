package com.example.securechat.server;

import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Groups (name, owner and members in join order), cached in memory and persisted through {@link GroupData}
 * (by default one atomically replaced JSON document).
 * The store only keeps the data valid; who may change a group is decided by the callers.
 */
public final class GroupStore {
    /** Members are in join order; a missing or foreign {@code owner} falls back to the first member. */
    public record Group(String id, String name, List<String> members, String owner) {
        public Group {
            members = List.copyOf(members);
            if (owner == null || !members.contains(owner)) owner = members.isEmpty() ? null : members.get(0);
        }
    }
    private static final int MAX_NAME_LENGTH = 50;
    private final GroupData data;
    private final Map<String, Group> groups = new LinkedHashMap<>();

    public GroupStore(Path file) throws IOException {
        this(new JsonGroupData(file));
    }

    GroupStore(GroupData data) throws IOException {
        this.data = data;
        replace(loadValid());
    }

    /** Creates a group owned by {@code owner}; members are the owner followed by {@code invited}, distinct, in order. */
    public synchronized Group create(String name, String owner, List<String> invited) throws IOException {
        String trimmed = validName(name);
        if (owner == null || owner.isBlank() || invited == null) throw new IllegalArgumentException("Invalid group");
        LinkedHashSet<String> members = new LinkedHashSet<>();
        members.add(owner);
        members.addAll(invited);
        if (members.size() < 2) throw new IllegalArgumentException("A group needs at least one invited member");
        Group group = new Group(ConversationIds.newGroupId(), trimmed, List.copyOf(members), owner);
        return commit(group);
    }

    /** Appends the usernames that are not members yet; fails when none is new. */
    public synchronized Group addMembers(String id, List<String> usernames) throws IOException {
        Group group = existing(id);
        LinkedHashSet<String> members = new LinkedHashSet<>(group.members());
        if (usernames != null) members.addAll(usernames);
        if (members.size() == group.members().size()) throw new IllegalArgumentException("No new member");
        return commit(new Group(group.id(), group.name(), List.copyOf(members), group.owner()));
    }

    /**
     * Removes a member. When the owner goes, the next member in join order owns the group; when nobody is
     * left the group is deleted and the result is empty.
     */
    public synchronized Optional<Group> removeMember(String id, String username) throws IOException {
        Group group = existing(id);
        if (!group.members().contains(username)) throw new IllegalArgumentException("Not a member");
        List<String> members = new ArrayList<>(group.members());
        members.remove(username);
        if (members.isEmpty()) {
            Map<String, Group> before = new LinkedHashMap<>(groups);
            groups.remove(id);
            writeOrRestore(() -> data.delete(id, List.copyOf(groups.values())), before, id);
            return Optional.empty();
        }
        // An owner that is no longer a member makes the compact constructor pick the first remaining member.
        return Optional.of(commit(new Group(group.id(), group.name(), members, group.owner())));
    }

    public synchronized Group rename(String id, String name) throws IOException {
        Group group = existing(id);
        return commit(new Group(group.id(), validName(name), group.members(), group.owner()));
    }

    public synchronized Optional<Group> find(String id) { return Optional.ofNullable(groups.get(id)); }
    public synchronized List<Group> groupsOf(String username) {
        return groups.values().stream().filter(g -> g.members().contains(username)).toList();
    }

    /**
     * The trimmed name, 1-50 characters, or {@link IllegalArgumentException}. Control characters are looked for
     * before trimming, which would otherwise drop those at either end unnoticed. Stored names are not checked.
     */
    static String validName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid group name");
        }
        return trimmed;
    }

    private Group existing(String id) {
        Group group = groups.get(id);
        if (group == null) throw new IllegalArgumentException("Unknown group");
        return group;
    }

    /** Stores {@code group} (new or replacing the same id) in memory and in the backend. */
    private Group commit(Group group) throws IOException {
        Map<String, Group> before = new LinkedHashMap<>(groups);
        groups.put(group.id(), group);
        writeOrRestore(() -> data.upsert(group, List.copyOf(groups.values())), before, group.id());
        return group;
    }

    /** One call to the backend that stores a change. */
    @FunctionalInterface
    private interface Write {
        void run() throws IOException;
    }

    /**
     * Persists a change already made in memory to the group {@code id}. On failure the previous state is
     * restored and then replaced by what the backend holds, because it may have stored the change before
     * failing. When it did, the call succeeds, so that the callers tell the members about the change.
     */
    private void writeOrRestore(Write write, Map<String, Group> before, String id) throws IOException {
        Group intended = groups.get(id); // Null after a deletion.
        try {
            write.run();
        } catch (IOException e) {
            groups.clear();
            groups.putAll(before);
            try {
                replace(loadValid());
                if (Objects.equals(groups.get(id), intended)) {
                    ChatServer.LOG.warning("Group write reported a failure but the change is stored: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                    return;
                }
            } catch (IOException reloadFailure) {
                e.addSuppressed(reloadFailure);
                ChatServer.LOG.warning("Group reload failed, cached groups may be out of date: "
                        + reloadFailure.getClass().getSimpleName() + ": " + reloadFailure.getMessage());
            }
            ChatServer.LOG.warning("Group write failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
    }

    /** Everything the backend holds, refused as a whole when any group id is malformed. */
    private List<Group> loadValid() throws IOException {
        List<Group> stored = data.load();
        for (Group group : stored) {
            if (!hasValidId(group)) throw new IOException("Invalid stored group id");
        }
        return stored;
    }

    /** Whether a stored group may be loaded at all. */
    static boolean hasValidId(Group group) {
        return ConversationIds.isGroup(group.id());
    }

    private void replace(List<Group> stored) {
        groups.clear();
        for (Group group : stored) groups.put(group.id(), group);
    }
}
