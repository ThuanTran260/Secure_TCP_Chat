package com.example.securechat.server;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Groups in one JSON document, rewritten atomically on every change. */
final class JsonGroupData implements GroupData {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    /** Set once the file has been read or written; from then on a missing file is a failure, not "no data". */
    private boolean seen;

    JsonGroupData(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
    }

    @Override
    public List<GroupStore.Group> load() throws IOException {
        if (!seen && !JsonFiles.present(file)) return List.of();
        List<GroupStore.Group> stored = JSON.readValue(file.toFile(), new TypeReference<List<GroupStore.Group>>() {});
        seen = true;
        return stored;
    }

    @Override
    public void upsert(GroupStore.Group group, List<GroupStore.Group> after) throws IOException {
        write(after);
    }

    @Override
    public void delete(String groupId, List<GroupStore.Group> after) throws IOException {
        write(after);
    }

    private void write(List<GroupStore.Group> groups) throws IOException {
        JsonFiles.writeAtomically(file, "groups-", groups);
        seen = true;
    }
}
