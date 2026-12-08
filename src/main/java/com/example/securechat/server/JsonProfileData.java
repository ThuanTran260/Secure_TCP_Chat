package com.example.securechat.server;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Profiles in one JSON document, rewritten atomically on every change. */
final class JsonProfileData implements ProfileData {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    /** Set once the file has been read or written; from then on a missing file is a failure, not "no data". */
    private boolean seen;

    JsonProfileData(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
    }

    @Override
    public List<ProfileStore.Profile> load() throws IOException {
        if (!seen && !JsonFiles.present(file)) return List.of();
        List<ProfileStore.Profile> stored =
                JSON.readValue(file.toFile(), new TypeReference<List<ProfileStore.Profile>>() {});
        seen = true;
        return stored;
    }

    @Override
    public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
        JsonFiles.writeAtomically(file, "profiles-", after);
        seen = true;
    }
}
