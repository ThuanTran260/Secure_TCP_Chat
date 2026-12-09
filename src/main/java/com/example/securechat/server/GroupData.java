package com.example.securechat.server;

import java.io.IOException;
import java.util.List;

/** Where {@link GroupStore} keeps groups. */
interface GroupData {
    /** Every stored group, in creation order. */
    List<GroupStore.Group> load() throws IOException;

    /**
     * Stores one group, new or replacing the one with the same id, as a whole.
     *
     * @param after every group including the change, for a backend that rewrites everything
     */
    void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException;

    /**
     * Removes one group and its members.
     *
     * @param after every group left, for a backend that rewrites everything
     */
    void delete(String groupId, List<GroupStore.Group> after) throws IOException;
}
