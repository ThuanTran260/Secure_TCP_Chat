package com.example.securechat.gui;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.model.ConversationIds;
import com.example.securechat.model.MessageType;
import java.util.*;

/** UI-independent state; mutations and listeners belong to the UI owner thread. */
public final class ChatState {
    public record Conversation(String id, String title, boolean group, List<String> members) {
        public Conversation { members = List.copyOf(members); }
    }
    /** A known user; {@code relation} is the wire value: none, outgoing, incoming or friends. */
    public record Person(String username, String displayName, String avatarFileId, String relation) {}
    public record Entry(ChatMessage message, boolean mine) {}
    /** One completed upload listed by the server for a conversation; {@code uploader} is a username. */
    public record SharedFile(String fileId, String fileName, String mime, long size, String kind,
                             String uploader, long timestamp, String caption) {}
    /** One profile page as last answered by the server; details are null when I may not see them. */
    public record ProfileInfo(String username, String displayName, String avatarFileId, String coverFileId,
                              String relation, String birthDate, String gender, String bio) {}
    private record MessageKey(Long timestamp, String from, String content, String fileId) {}
    private final String me;
    private final Map<String, Conversation> conversations = new LinkedHashMap<>();
    private final Map<String, List<Entry>> messages = new HashMap<>();
    private final Map<String, Set<MessageKey>> seen = new HashMap<>();
    private final Set<String> online = new HashSet<>();
    private final Map<String, Integer> unread = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, List<SharedFile>> sharedFiles = new HashMap<>();
    /** File lines received since the last file_list_end, per conversation. */
    private final Map<String, List<SharedFile>> pendingFiles = new HashMap<>();
    private final List<Runnable> listeners = new ArrayList<>();
    private final Map<String, Person> people = new LinkedHashMap<>();
    private final Map<String, ProfileInfo> profiles = new HashMap<>();
    /** Users whose DM was removed by an unfriend in this session, until they are friends again. */
    private final Set<String> exFriends = new HashSet<>();
    private final List<Person> pendingSearch = new ArrayList<>();
    private List<Person> searchResults = List.of();
    /** True when the previous search cycle has ended, so the next result starts a new list. */
    private boolean searchCycleEnded = true;
    private String opened;

    public ChatState(String me) {
        this.me = Objects.requireNonNull(me).trim().toLowerCase(Locale.ROOT);
    }

    public void apply(ChatMessage message) {
        MessageType type = message.messageType().orElse(null);
        if (type == null) return;
        switch (type) {
            case USER_LIST -> {
                online.clear();
                if (message.getOnlineUsers() != null) online.addAll(message.getOnlineUsers());
            }
            case PRESENCE -> {
                if (message.getFrom() == null) return;
                if (Boolean.TRUE.equals(message.getOnline())) online.add(message.getFrom());
                else online.remove(message.getFrom());
            }
            case USER_LEFT -> online.remove(message.getFrom());
            case GROUP_INFO -> {
                String id = message.getTo();
                if (!ConversationIds.isGroup(id)) return;
                List<String> members = message.getMembers();
                // A group_info that no longer lists me means I was removed or have left.
                if (members == null || members.isEmpty() || !members.contains(me)) {
                    dropConversation(id);
                } else {
                    conversations.put(id, new Conversation(id, message.getGroupName(), true, members));
                    owners.put(id, message.getOwner() != null ? message.getOwner() : members.get(0));
                }
            }
            case GROUP_NOTICE -> {
                String id = message.getTo();
                if (id == null || !conversations.containsKey(id)) return;
                if (!store(id, message, false)) return;
            }
            case FILE_INFO -> {
                if (message.getTo() == null) return;
                pendingFiles.computeIfAbsent(message.getTo(), unused -> new ArrayList<>()).add(new SharedFile(
                        message.getFileId(), message.getFileName(), message.getMime(),
                        message.getSize() == null ? 0L : message.getSize(), message.getKind(),
                        message.getFrom(), timestamp(message), message.getCaption()));
                return; // Published at file_list_end; nothing to redraw yet.
            }
            case FILE_LIST_END -> {
                if (message.getTo() == null) return;
                List<SharedFile> collected = pendingFiles.remove(message.getTo());
                sharedFiles.put(message.getTo(), collected == null ? List.of() : List.copyOf(collected));
            }
            case FILE_DELETED -> {
                String fileId = message.getFileId();
                if (fileId == null) return;
                // A list still being received may hold the photo too.
                pendingFiles.values().forEach(files -> files.removeIf(f -> fileId.equals(f.fileId())));
                sharedFiles.replaceAll((id, files) ->
                        files.stream().filter(f -> !fileId.equals(f.fileId())).toList());
            }
            case PROFILE_INFO -> {
                String user = personName(message);
                if (user == null) return;
                profiles.put(user, new ProfileInfo(user, message.getDisplayName(), message.getAvatarFileId(),
                        message.getCoverFileId(), message.getRelation() == null ? "none" : message.getRelation(),
                        message.getBirthDate(), message.getGender(), message.getBio()));
            }
            case FRIEND -> {
                String user = personName(message);
                if (user == null) return;
                String relation = message.getRelation() == null ? "none" : message.getRelation();
                Person previous = people.put(user,
                        new Person(user, message.getDisplayName(), message.getAvatarFileId(), relation));
                if ("friends".equals(relation)) { exFriends.remove(user); addDm(user); }
                else if (previous != null && "friends".equals(previous.relation())) dropDm(user);
                refreshDmTitle(user);
            }
            case PROFILE -> {
                String user = personName(message);
                if (user == null) return;
                Person known = people.get(user);
                people.put(user, new Person(user, message.getDisplayName(), message.getAvatarFileId(),
                        known == null ? "none" : known.relation()));
                // The public part of a cached profile page changes with it; relation and details do not.
                profiles.computeIfPresent(user, (name, cached) -> new ProfileInfo(name, message.getDisplayName(),
                        message.getAvatarFileId(), message.getCoverFileId(), cached.relation(),
                        cached.birthDate(), cached.gender(), cached.bio()));
                refreshDmTitle(user);
            }
            case SEARCH_RESULT -> {
                String user = personName(message);
                if (user == null) return;
                if (searchCycleEnded) { pendingSearch.clear(); searchCycleEnded = false; }
                pendingSearch.add(new Person(user, message.getDisplayName(), message.getAvatarFileId(),
                        message.getRelation() == null ? "none" : message.getRelation()));
                return; // Published at search_end; nothing to redraw yet.
            }
            case SEARCH_END -> {
                searchResults = searchCycleEnded ? List.of() : List.copyOf(pendingSearch);
                pendingSearch.clear();
                searchCycleEnded = true;
            }
            case ERROR -> {
                // The server answers an unusable query with an error and no search_end, so the previous
                // query's rows would otherwise stay under the new text.
                if (!"INVALID_QUERY".equals(message.getContent())) return;
                resetSearch();
            }
            case MESSAGE -> {
                String id = message.getTo();
                // The GUI has no lobby: broadcast lines and lobby traffic are not shown.
                if (id == null || ConversationIds.LOBBY.equals(id)) return;
                // Avatar, cover and album uploads are not chat content.
                if (ConversationIds.isAvatar(id) || ConversationIds.isAlbum(id)) return;
                if (!conversations.containsKey(id) && ConversationIds.isDm(id)) {
                    // A late line from an ex-friend must not bring the DM back. Any other peer is let
                    // through: at login a line (and a profile) may arrive before the friend list.
                    if (ConversationIds.dmMembers(id).stream().anyMatch(exFriends::contains)) return;
                    for (String member : ConversationIds.dmMembers(id)) addDm(member);
                }
                if (!store(id, message, me.equals(message.getFrom()))) return;
            }
            default -> { return; }
        }
        notifyListeners();
    }

    /** Adds a line unless it was already seen (returns false); live lines from others count as unread. */
    private boolean store(String id, ChatMessage message, boolean mine) {
        MessageKey key = new MessageKey(message.getTimestamp(), message.getFrom(),
                message.getContent(), message.getFileId());
        if (!seen.computeIfAbsent(id, unused -> new HashSet<>()).add(key)) return false;
        messages.computeIfAbsent(id, unused -> new ArrayList<>()).add(new Entry(message.copy(), mine));
        messages.get(id).sort(Comparator.comparingLong(e -> timestamp(e.message())));
        if (!mine && !id.equals(opened) && !Boolean.TRUE.equals(message.getHistory())) {
            unread.merge(id, 1, Integer::sum);
        }
        return true;
    }

    /** Forgets the DM with someone who is no longer a friend. */
    private void dropDm(String user) {
        if (me.equals(user)) return;
        exFriends.add(user);
        try {
            dropConversation(ConversationIds.dm(me, user));
        } catch (IllegalArgumentException ignored) {
            // Malformed remote state must not break the receiving callback.
        }
    }

    /** Forgets a conversation I can no longer use, together with everything cached for it. */
    private void dropConversation(String id) {
        conversations.remove(id);
        messages.remove(id);
        seen.remove(id);
        unread.remove(id);
        owners.remove(id);
        sharedFiles.remove(id);
        pendingFiles.remove(id);
        if (id.equals(opened)) opened = null;
    }

    /** Forgets the shown and half-received search results, e.g. when a new search is sent. */
    public void clearSearchResults() {
        resetSearch();
        notifyListeners();
    }

    private void resetSearch() {
        pendingSearch.clear();
        searchResults = List.of();
        searchCycleEnded = true;
    }

    private void addDm(String user) {
        if (user == null || me.equals(user)) return;
        try {
            String id = ConversationIds.dm(me, user);
            conversations.putIfAbsent(id, new Conversation(id, displayName(user), false, ConversationIds.dmMembers(id)));
        } catch (IllegalArgumentException ignored) {
            // Malformed remote state must not break the receiving callback.
        }
    }

    /** Username a friend/profile/search line is about; null when absent. */
    private static String personName(ChatMessage message) {
        String user = message.getUsername() != null ? message.getUsername() : message.getFrom();
        return user == null || user.isBlank() ? null : user.trim().toLowerCase(Locale.ROOT);
    }

    /** Re-titles an existing DM after the other user's display name may have changed. */
    private void refreshDmTitle(String user) {
        if (me.equals(user)) return;
        try {
            String id = ConversationIds.dm(me, user);
            Conversation existing = conversations.get(id);
            if (existing != null) {
                conversations.put(id, new Conversation(id, displayName(user), false, existing.members()));
            }
        } catch (IllegalArgumentException ignored) {
            // Malformed remote state must not break the receiving callback.
        }
    }

    /** Drops an incoming request locally; the server tells only the requester about a decline. */
    public void declined(String requester) {
        if (requester == null) return;
        Person known = people.get(requester.trim().toLowerCase(Locale.ROOT));
        if (known == null || !"incoming".equals(known.relation())) return;
        people.put(known.username(), new Person(known.username(), known.displayName(), known.avatarFileId(), "none"));
        notifyListeners();
    }

    public Optional<Person> person(String username) {
        return username == null ? Optional.empty() : Optional.ofNullable(people.get(username.trim().toLowerCase(Locale.ROOT)));
    }
    public Optional<ProfileInfo> profileInfo(String username) {
        return username == null ? Optional.empty() : Optional.ofNullable(profiles.get(username.trim().toLowerCase(Locale.ROOT)));
    }
    /** True when the relation changed since the cached profile was answered, so it should be requested again. */
    public boolean profileStale(String username) {
        ProfileInfo cached = profileInfo(username).orElse(null);
        // My own entry in the people list never carries "self", and my relation to myself cannot change.
        if (cached == null || "self".equals(cached.relation())) return false;
        return person(username).map(p -> !p.relation().equals(cached.relation())).orElse(false);
    }
    /** Number of my groups that also contain {@code username}. */
    public int sharedGroupCount(String username) {
        return (int) conversations.values().stream().filter(c -> c.group() && c.members().contains(username)).count();
    }
    public String displayName(String username) {
        return person(username).map(Person::displayName).filter(n -> n != null && !n.isBlank()).orElse(username);
    }
    public List<Person> friends() { return withRelation("friends"); }
    public List<Person> incomingRequests() { return withRelation("incoming"); }
    public List<Person> searchResults() { return searchResults; }
    private List<Person> withRelation(String relation) {
        return people.values().stream().filter(p -> relation.equals(p.relation())).toList();
    }

    public List<Conversation> conversations() {
        List<Conversation> result = new ArrayList<>(conversations.values());
        result.sort(Comparator.comparingLong((Conversation c) ->
                        last(c.id()).map(e -> timestamp(e.message())).orElse(0L)).reversed()
                .thenComparing(c -> !c.group()).thenComparing(Conversation::title));
        return List.copyOf(result);
    }
    public Optional<String> groupOwner(String groupId) { return Optional.ofNullable(owners.get(groupId)); }
    /** Files of a conversation from the last completed file_list_end; empty when none was requested yet. */
    public List<SharedFile> sharedFiles(String conversationId) { return sharedFiles.getOrDefault(conversationId, List.of()); }
    public List<Entry> messages(String id) { return List.copyOf(messages.getOrDefault(id, List.of())); }
    public boolean isOnline(String username) { return online.contains(username); }
    public int unread(String id) { return unread.getOrDefault(id, 0); }
    /** The signed-in username, lower-cased like every other username here. */
    public String me() { return me; }
    public String opened() { return opened; }
    public void open(String id) { opened = id; unread.remove(id); notifyListeners(); }
    public Optional<Entry> last(String id) {
        List<Entry> entries = messages.get(id);
        return entries == null || entries.isEmpty() ? Optional.empty() : Optional.of(entries.get(entries.size() - 1));
    }
    public void addListener(Runnable listener) { listeners.add(Objects.requireNonNull(listener)); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }
    private void notifyListeners() { List.copyOf(listeners).forEach(Runnable::run); }
    private static long timestamp(ChatMessage message) { return message.getTimestamp() == null ? 0L : message.getTimestamp(); }
}
