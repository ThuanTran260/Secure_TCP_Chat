package com.example.securechat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persists friendships and pending friend requests as one atomically replaced JSON document.
 *
 * <p>Callers may {@code synchronized (store)} on the store instance to make a mutation and the notifications
 * derived from it atomic (see {@code ClientHandler}: friend requests, responses, removals, profile updates and the
 * login snapshot all rely on it). That is a contract, so every method of this class must keep using
 * {@code this} as its monitor; switching to a private lock would silently break those guarantees.
 */
public final class FriendStore {
    public enum Relation { NONE, OUTGOING, INCOMING, FRIENDS }

    /** A friendship stored as a sorted pair so (a, b) and (b, a) are the same entry. */
    record Friendship(String first, String second) {
        static Friendship of(String a, String b) {
            return a.compareTo(b) <= 0 ? new Friendship(a, b) : new Friendship(b, a);
        }
    }

    /** A pending request from one user to another. */
    record Request(String from, String to) {}

    private record Snapshot(List<Friendship> friendships, List<Request> requests) {}

    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    private final Set<Friendship> friendships = new LinkedHashSet<>();
    private final Set<Request> requests = new LinkedHashSet<>();

    public FriendStore(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
        if (Files.exists(this.file)) {
            Snapshot stored = JSON.readValue(this.file.toFile(), Snapshot.class);
            if (stored.friendships() != null) friendships.addAll(stored.friendships());
            if (stored.requests() != null) requests.addAll(stored.requests());
        }
    }

    public synchronized Relation relation(String me, String other) {
        if (friendships.contains(Friendship.of(me, other))) return Relation.FRIENDS;
        if (requests.contains(new Request(me, other))) return Relation.OUTGOING;
        if (requests.contains(new Request(other, me))) return Relation.INCOMING;
        return Relation.NONE;
    }

    /** Returns the relation from {@code from}'s view: OUTGOING, or FRIENDS when it completes a cross request. */
    public synchronized Relation request(String from, String to) throws IOException {
        if (from.equals(to)) throw new IllegalArgumentException("Cannot add yourself as a friend");
        Relation current = relation(from, to);
        if (current == Relation.FRIENDS || current == Relation.OUTGOING) return current;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        if (current == Relation.INCOMING) {
            requests.remove(new Request(to, from));
            friendships.add(Friendship.of(from, to));
        } else {
            requests.add(new Request(from, to));
        }
        persistOrRollback(previousFriendships, previousRequests);
        return relation(from, to);
    }

    /** Answers a pending request; returns false when {@code requester} has not asked {@code me}. */
    public synchronized boolean respond(String me, String requester, boolean accept) throws IOException {
        Request pending = new Request(requester, me);
        if (!requests.contains(pending)) return false;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        requests.remove(pending);
        if (accept) friendships.add(Friendship.of(me, requester));
        persistOrRollback(previousFriendships, previousRequests);
        return true;
    }

    /**
     * Makes two users friends without a request round trip and drops any pending request between them.
     * Returns false when they already were friends and nothing changed.
     */
    public synchronized boolean makeFriends(String a, String b) throws IOException {
        if (a.equals(b)) throw new IllegalArgumentException("Cannot add yourself as a friend");
        Friendship pair = Friendship.of(a, b);
        boolean pendingBetween = requests.contains(new Request(a, b)) || requests.contains(new Request(b, a));
        if (friendships.contains(pair) && !pendingBetween) return false;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        requests.remove(new Request(a, b));
        requests.remove(new Request(b, a));
        friendships.add(pair);
        persistOrRollback(previousFriendships, previousRequests);
        return true;
    }

    /** Ends a friendship; returns false when they were not friends. Pending requests are left alone. */
    public synchronized boolean unfriend(String a, String b) throws IOException {
        Friendship pair = Friendship.of(a, b);
        if (!friendships.contains(pair)) return false;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        friendships.remove(pair);
        persistOrRollback(previousFriendships, previousRequests);
        return true;
    }

    /** Every user who has a non-NONE relation with {@code me}, mapped to that relation. */
    public synchronized Map<String, Relation> relationsOf(String me) {
        Map<String, Relation> result = new LinkedHashMap<>();
        for (Friendship friendship : friendships) {
            if (friendship.first().equals(me)) result.put(friendship.second(), Relation.FRIENDS);
            else if (friendship.second().equals(me)) result.put(friendship.first(), Relation.FRIENDS);
        }
        for (Request request : requests) {
            if (request.from().equals(me)) result.put(request.to(), Relation.OUTGOING);
            else if (request.to().equals(me)) result.put(request.from(), Relation.INCOMING);
        }
        return result;
    }

    public synchronized boolean areFriends(String a, String b) {
        return friendships.contains(Friendship.of(a, b));
    }

    private void persistOrRollback(Set<Friendship> previousFriendships, Set<Request> previousRequests) throws IOException {
        try {
            persist();
        } catch (IOException e) {
            friendships.clear();
            friendships.addAll(previousFriendships);
            requests.clear();
            requests.addAll(previousRequests);
            throw e;
        }
    }

    private void persist() throws IOException {
        JsonFiles.writeAtomically(file, "friends-", new Snapshot(List.copyOf(friendships), List.copyOf(requests)));
    }
}
