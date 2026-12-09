package com.example.securechat.server;

import java.io.IOException;
import java.util.Map;

/** Where {@link UserStore} keeps its accounts. */
interface UserData {
    /** Every stored account: username to encoded password hash. */
    Map<String, String> load() throws IOException;

    /**
     * Stores one new account.
     *
     * @param after every account including the new one, for a backend that rewrites everything
     */
    void insert(String username, String encodedHash, Map<String, String> after) throws IOException;
}
