package com.example.securechat.server;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;

/** The default backend: the friends.json file. */
class JsonFriendStoreTest extends FriendStoreContract {
    @TempDir Path dir;

    @Override
    FriendData data() throws IOException {
        return new JsonFriendData(dir.resolve("friends.json"));
    }

    @Override
    void addUsers(String... names) {
        // friends.json holds names only; there are no accounts to create.
    }
}
