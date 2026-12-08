package com.example.securechat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Friendships and requests in one JSON document, rewritten atomically on every change. */
final class JsonFriendData implements FriendData {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    /** Set once the file has been read or written; from then on a missing file is a failure, not "no data". */
    private boolean seen;

    JsonFriendData(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
    }

    @Override
    public FriendStore.Snapshot load() throws IOException {
        if (!seen && !JsonFiles.present(file)) return new FriendStore.Snapshot(List.of(), List.of());
        FriendStore.Snapshot stored = JSON.readValue(file.toFile(), FriendStore.Snapshot.class);
        seen = true;
        return new FriendStore.Snapshot(
                stored.friendships() != null ? stored.friendships() : List.of(),
                stored.requests() != null ? stored.requests() : List.of());
    }

    @Override
    public void write(FriendDelta delta, FriendStore.Snapshot after) throws IOException {
        JsonFiles.writeAtomically(file, "friends-", after);
        seen = true;
    }
}
