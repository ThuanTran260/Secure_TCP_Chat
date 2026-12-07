package com.example.securechat.server;

import static com.example.securechat.server.ChatServer.LOG;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.JsonCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Group membership commands (add, remove, leave, rename). Each handler returns the error code to send
 * back, or null on success, and publishes the resulting {@code group_info} and notices itself.
 *
 * <p>Every change runs under one dedicated lock, from validation to the last delivery, so all members see
 * changes in the same order. The lock is never the {@link GroupStore} monitor: {@code ChatServer.publish}
 * takes the history lock and then reads the store, so holding the store monitor while publishing would
 * deadlock. Lock order is this lock, then history, then groups, and this lock, then the friends monitor,
 * and this lock, then the file store's monitor (the file store takes no other lock); never acquire
 * this lock while holding the friends, history or groups monitor.
 */
final class GroupCommands {

    private final ChatServer server;
    private final Object lock = new Object();

    GroupCommands(ChatServer server) {
        this.server = server;
    }

    /** Creates a group owned by the actor and sends its first {@code group_info} to the members. */
    String create(String actor, ChatMessage request) {
        String name = validName(request.getGroupName());
        if (name == null || request.getMembers() == null) return "INVALID_GROUP";
        synchronized (lock) {
            // Invited users keep the order the client sent; the creator joins first and is never listed twice.
            LinkedHashSet<String> invitedSet = new LinkedHashSet<>();
            for (String member : request.getMembers()) {
                String user = UserStore.normalize(member);
                if (!server.users().exists(user)) return "INVALID_GROUP";
                if (!user.equals(actor)) invitedSet.add(user);
            }
            // Every invited member must be a friend of the creator.
            for (String member : invitedSet) {
                if (!server.friends().areFriends(actor, member)) return "NOT_FRIENDS";
            }
            List<String> invited = List.copyOf(invitedSet);
            List<String> membership = new ArrayList<>();
            membership.add(actor);
            membership.addAll(invited);
            if (!fits(ChatMessage.groupInfo(ConversationIds.newGroupId(), name, membership, actor))) {
                return "INVALID_GROUP";
            }
            GroupStore.Group group;
            try {
                group = server.groups().create(name, actor, invited);
            } catch (IOException | IllegalArgumentException e) {
                // IllegalArgumentException: no invited member other than the creator.
                return storeFailure(e);
            }
            sendInfo(group);
            return null;
        }
    }

    /**
     * Hands the user's groups to {@code send}, one {@code group_info} each, under the same lock as every
     * change, so a concurrent change reaches the user either inside this snapshot or after it, never before
     * a stale copy of it. Returns false as soon as {@code send} does. Callers must not hold the friend
     * store's monitor, because this lock is taken before it.
     */
    boolean sendGroupsOf(String username, Predicate<ChatMessage> send) {
        synchronized (lock) {
            for (GroupStore.Group group : server.groups().groupsOf(username)) {
                if (!send.test(ChatMessage.groupInfo(group.id(), group.name(), group.members(), group.owner()))) {
                    return false;
                }
            }
            return true;
        }
    }

    /** Any member may add users who are the actor's own friends. */
    String add(String actor, ChatMessage request) {
        synchronized (lock) {
            GroupStore.Group group = find(request);
            String error = accessError(group, actor, false);
            if (error != null) return error;
            if (request.getMembers() == null || request.getMembers().isEmpty()) return "INVALID_GROUP";

            LinkedHashSet<String> requested = new LinkedHashSet<>();
            for (String name : request.getMembers()) requested.add(UserStore.normalize(name));
            for (String user : requested) {
                if (!server.users().exists(user)) return "USER_NOT_FOUND";
            }
            List<String> added = new ArrayList<>();
            for (String user : requested) {
                if (group.members().contains(user)) continue;
                if (!server.friends().areFriends(actor, user)) return "NOT_FRIENDS";
                added.add(user);
            }
            if (added.isEmpty()) return "INVALID_GROUP";

            List<String> members = new ArrayList<>(group.members());
            members.addAll(added);
            String text = displayName(actor) + " đã thêm " + String.join(", ", added.stream().map(this::displayName).toList())
                    + " vào nhóm";
            if (!fits(info(group, members, group.name())) || !fits(ChatMessage.groupNotice(group.id(), text))) return "INVALID_GROUP";

            GroupStore.Group updated;
            try {
                updated = server.groups().addMembers(group.id(), added);
            } catch (IOException | IllegalArgumentException e) {
                return storeFailure(e);
            }
            sendInfo(updated);
            publishNotice(updated.id(), text);
            return null;
        }
    }

    /** Only the owner may remove a member, and never the owner themself (they leave instead). */
    String remove(String actor, ChatMessage request) {
        synchronized (lock) {
            GroupStore.Group group = find(request);
            String error = accessError(group, actor, true);
            if (error != null) return error;
            List<String> targets = request.getMembers();
            String target = targets == null || targets.size() != 1 ? "" : UserStore.normalize(targets.get(0));
            if (!group.members().contains(target) || target.equals(group.owner())) return "INVALID_GROUP";

            Optional<GroupStore.Group> updated;
            try {
                updated = server.groups().removeMember(group.id(), target);
            } catch (IOException | IllegalArgumentException e) {
                return storeFailure(e);
            }
            // The owner is never removed here, so the group still has at least the owner.
            GroupStore.Group after = updated.orElseThrow();
            sendInfo(after);
            sendInfoTo(target, after);
            publishNotice(after.id(), displayName(actor) + " đã xóa " + displayName(target) + " khỏi nhóm");
            return null;
        }
    }

    /** Anyone may leave; ownership passes to the next member, and the last one out deletes the group. */
    String leave(String actor, ChatMessage request) {
        synchronized (lock) {
            GroupStore.Group group = find(request);
            String error = accessError(group, actor, false);
            if (error != null) return error;

            Optional<GroupStore.Group> updated;
            try {
                updated = server.groups().removeMember(group.id(), actor);
            } catch (IOException | IllegalArgumentException e) {
                return storeFailure(e);
            }
            if (updated.isEmpty()) {
                deleteFiles(group.id());
                // The group is gone; the leaver learns that from an empty member list.
                server.sendToUser(actor, ChatMessage.groupInfo(group.id(), group.name(), List.of(), null));
                return null;
            }
            GroupStore.Group after = updated.get();
            sendInfo(after);
            sendInfoTo(actor, after);
            publishNotice(after.id(), displayName(actor) + " đã rời nhóm");
            if (actor.equals(group.owner())) {
                publishNotice(after.id(), displayName(after.owner()) + " trở thành trưởng nhóm");
            }
            return null;
        }
    }

    /** Only the owner may rename; the name follows the same rule as group creation. */
    String rename(String actor, ChatMessage request) {
        synchronized (lock) {
            GroupStore.Group group = find(request);
            String error = accessError(group, actor, true);
            if (error != null) return error;
            String name = validName(request.getGroupName());
            if (name == null) return "INVALID_GROUP";
            // A longer name could push a nearly full group_info past the line limit.
            if (!fits(info(group, group.members(), name))) return "INVALID_GROUP";

            GroupStore.Group updated;
            try {
                updated = server.groups().rename(group.id(), name);
            } catch (IOException | IllegalArgumentException e) {
                return storeFailure(e);
            }
            sendInfo(updated);
            publishNotice(updated.id(), displayName(actor) + " đã đổi tên nhóm thành \"" + name + "\"");
            return null;
        }
    }

    /** The name as {@link GroupStore} would keep it, or null when it refuses it. */
    private static String validName(String name) {
        try {
            return GroupStore.validName(name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private GroupStore.Group find(ChatMessage request) {
        return request.getTo() == null ? null : server.groups().find(request.getTo()).orElse(null);
    }

    /** Unknown group, then not a member, then (for owner-only actions) not the owner. */
    private static String accessError(GroupStore.Group group, String actor, boolean ownerOnly) {
        if (group == null) return "UNKNOWN_CONVERSATION";
        if (!group.members().contains(actor)) return "NOT_MEMBER";
        if (ownerOnly && !actor.equals(group.owner())) return "NOT_OWNER";
        return null;
    }

    private static ChatMessage info(GroupStore.Group group, List<String> members, String name) {
        return ChatMessage.groupInfo(group.id(), name, members, group.owner());
    }

    private static boolean fits(ChatMessage message) {
        return Protocol.fitsLine(JsonCodec.encode(message));
    }

    private String displayName(String username) {
        return server.profiles().get(username).displayName();
    }

    /** Sends the group's current state to every member that is online. */
    private void sendInfo(GroupStore.Group group) {
        server.deliver(group.id(), JsonCodec.encode(ChatMessage.groupInfo(group.id(), group.name(), group.members(), group.owner())));
    }

    /** The removed or leaving user is no longer a member, so {@code deliver} would skip them. */
    private void sendInfoTo(String username, GroupStore.Group group) {
        server.sendToUser(username, ChatMessage.groupInfo(group.id(), group.name(), group.members(), group.owner()));
    }

    /** Nobody can reach a deleted group's files again. The group is already gone, so a failure is only logged. */
    private void deleteFiles(String groupId) {
        try {
            server.files().deleteConversation(groupId);
        } catch (IOException e) {
            LOG.warning("Files of deleted " + groupId + " not removed: " + e.getClass().getSimpleName());
        }
    }

    /** The change is already stored, so a failed notice is only logged. */
    private void publishNotice(String groupId, String text) {
        ChatMessage notice = ChatMessage.groupNotice(groupId, text);
        notice.setTimestamp(server.clock().millis());
        try {
            if (!server.publish(notice)) LOG.warning("Group notice too large and dropped");
        } catch (IOException e) {
            LOG.warning("Group notice not stored: " + e.getClass().getSimpleName());
        }
    }

    private static String storeFailure(Exception e) {
        LOG.warning("Group change failed: " + e.getClass().getSimpleName());
        return "INVALID_GROUP";
    }
}
