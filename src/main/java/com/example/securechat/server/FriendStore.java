package com.example.securechat.server;

import com.example.securechat.server.FriendData.FriendDelta;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Friendships and pending friend requests, cached in memory and persisted through {@link FriendData}
 * (by default one atomically replaced JSON document).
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

    /** The full state, and the format of the JSON document. */
    record Snapshot(List<Friendship> friendships, List<Request> requests) {}

    private final FriendData data;
    private final Set<Friendship> friendships = new LinkedHashSet<>();
    private final Set<Request> requests = new LinkedHashSet<>();

    public FriendStore(Path file) throws IOException {
        this(new JsonFriendData(file));
    }

    FriendStore(FriendData data) throws IOException {
        this.data = data;
        Snapshot stored = data.load();
        replace(stored.friendships(), stored.requests());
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
        FriendDelta delta;
        if (current == Relation.INCOMING) {
            Request pending = new Request(to, from);
            Friendship pair = Friendship.of(from, to);
            requests.remove(pending);
            friendships.add(pair);
            delta = new FriendDelta(List.of(pair), List.of(), List.of(), List.of(pending));
        } else {
            Request sent = new Request(from, to);
            requests.add(sent);
            delta = new FriendDelta(List.of(), List.of(), List.of(sent), List.of());
        }
        writeOrRestore(delta, previousFriendships, previousRequests);
        return relation(from, to);
    }

    /** Answers a pending request; returns false when {@code requester} has not asked {@code me}. */
    public synchronized boolean respond(String me, String requester, boolean accept) throws IOException {
        Request pending = new Request(requester, me);
        if (!requests.contains(pending)) return false;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        requests.remove(pending);
        Friendship pair = Friendship.of(me, requester);
        boolean added = accept && friendships.add(pair);
        writeOrRestore(new FriendDelta(added ? List.of(pair) : List.of(), List.of(), List.of(), List.of(pending)),
                previousFriendships, previousRequests);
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
        List<Request> dropped = new ArrayList<>();
        for (Request pending : List.of(new Request(a, b), new Request(b, a))) {
            if (requests.remove(pending)) dropped.add(pending);
        }
        boolean added = friendships.add(pair);
        writeOrRestore(new FriendDelta(added ? List.of(pair) : List.of(), List.of(), List.of(), dropped),
                previousFriendships, previousRequests);
        return true;
    }

    /** Ends a friendship; returns false when they were not friends. Pending requests are left alone. */
    public synchronized boolean unfriend(String a, String b) throws IOException {
        Friendship pair = Friendship.of(a, b);
        if (!friendships.contains(pair)) return false;
        Set<Friendship> previousFriendships = new LinkedHashSet<>(friendships);
        Set<Request> previousRequests = new LinkedHashSet<>(requests);
        friendships.remove(pair);
        writeOrRestore(new FriendDelta(List.of(), List.of(pair), List.of(), List.of()),
                previousFriendships, previousRequests);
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

    /**
     * Persists a change already made in memory. On failure the previous state is restored and then
     * replaced by what the backend holds, because it may have stored the change before failing. When
     * it did, the call succeeds, so that the callers tell the users about the change.
     */
    private void writeOrRestore(FriendDelta delta, Set<Friendship> previousFriendships,
            Set<Request> previousRequests) throws IOException {
        Snapshot after = new Snapshot(List.copyOf(friendships), List.copyOf(requests));
        try {
            data.write(delta, after);
        } catch (IOException e) {
            replace(previousFriendships, previousRequests);
            try {
                Snapshot stored = data.load();
                replace(stored.friendships(), stored.requests());
                if (friendships.equals(Set.copyOf(after.friendships()))
                        && requests.equals(Set.copyOf(after.requests()))) {
                    ChatServer.LOG.warning("Friend write reported a failure but the change is stored: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                    return;
                }
            } catch (IOException reloadFailure) {
                e.addSuppressed(reloadFailure);
                ChatServer.LOG.warning("Friend reload failed, cached friendships may be out of date: "
                        + reloadFailure.getClass().getSimpleName() + ": " + reloadFailure.getMessage());
            }
            ChatServer.LOG.warning("Friend write failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
    }

    private void replace(Collection<Friendship> newFriendships, Collection<Request> newRequests) {
        friendships.clear();
        friendships.addAll(newFriendships);
        requests.clear();
        requests.addAll(newRequests);
    }
}
