package com.example.securechat.server;

import java.io.IOException;
import java.util.List;

/** Where {@link ProfileStore} keeps profiles. */
interface ProfileData {
    /** Every stored profile. */
    List<ProfileStore.Profile> load() throws IOException;

    /**
     * Stores one profile, new or replacing the one of the same user, as a whole.
     *
     * @param after every profile including the change, for a backend that rewrites everything
     */
    void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException;
}
