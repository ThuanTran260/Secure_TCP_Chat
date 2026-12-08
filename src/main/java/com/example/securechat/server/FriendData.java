package com.example.securechat.server;

import java.io.IOException;
import java.util.List;

/** Where {@link FriendStore} keeps friendships and pending requests. */
interface FriendData {
    /** The rows one mutation changed. A row is listed only if it really appeared or disappeared. */
    record FriendDelta(List<FriendStore.Friendship> addFriends, List<FriendStore.Friendship> removeFriends,
            List<FriendStore.Request> addRequests, List<FriendStore.Request> removeRequests) {}

    /** Everything stored, each list in insertion order. */
    FriendStore.Snapshot load() throws IOException;

    /**
     * Stores one change as a whole.
     *
     * @param after the full state including the change, for a backend that rewrites everything
     */
    void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException;
}
