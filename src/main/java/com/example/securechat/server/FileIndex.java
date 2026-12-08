package com.example.securechat.server;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Where {@link FileStore} records which files exist. The bytes are not here: an entry may outlive them,
 * and {@link FileStore} hides such an entry.
 */
interface FileIndex {
    /** Adds an entry; fails, keeping the old one, when the file id already has an entry. */
    void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException;

    Optional<FileStore.StoredFile> find(String fileId) throws IOException;

    /**
     * Whether the id has an entry, asked to settle an insert that reported a failure. The answer must be final:
     * an insert that is still being committed or rolled back is waited for.
     */
    boolean stored(String fileId) throws IOException;

    /** Entries of one conversation, newest first, at most {@code limit}. */
    List<FileStore.StoredFile> list(String conversationId, int limit) throws IOException;

    /** Removes an entry; false when there is none. */
    boolean remove(String fileId) throws IOException;

    /** The file ids of all entries, including ones that cannot be read. */
    Set<String> ids() throws IOException;
}
