package com.example.securechat.server;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Persists display names and avatars as one atomically replaced JSON document. */
public final class ProfileStore {
    public record Profile(String username, String displayName, String avatarFileId) {}

    static final int MAX_DISPLAY_NAME = 30;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;
    private final Map<String, Profile> profiles = new LinkedHashMap<>();

    public ProfileStore(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        Files.createDirectories(this.file.getParent());
        if (Files.exists(this.file)) {
            List<Profile> stored = JSON.readValue(this.file.toFile(), new TypeReference<List<Profile>>() {});
            for (Profile profile : stored) profiles.put(profile.username(), profile);
        }
    }

    /** Returns the stored profile, or a default one whose display name is the username. */
    public synchronized Profile get(String username) {
        Profile stored = profiles.get(username);
        return stored != null ? stored : new Profile(username, username, null);
    }

    /** Profiles of every user who customised their display name or avatar, sorted by username. */
    public synchronized List<Profile> customProfiles() {
        return profiles.values().stream()
                .filter(profile -> !isDefault(profile))
                .sorted(Comparator.comparing(Profile::username))
                .toList();
    }

    /** True when the profile is what {@link #get} would invent for a user who never edited it. */
    static boolean isDefault(Profile profile) {
        return profile.avatarFileId() == null && profile.username().equals(profile.displayName());
    }

    /** A null displayName or avatarFileId keeps the current value; an invalid name is rejected. */
    public synchronized Profile update(String username, String displayName, String avatarFileId) throws IOException {
        Profile current = get(username);
        String name = displayName == null ? current.displayName() : normalizeDisplayName(displayName);
        String avatar = avatarFileId == null ? current.avatarFileId() : avatarFileId;
        Profile updated = new Profile(username, name, avatar);
        Profile previous = profiles.put(username, updated);
        try {
            persist();
        } catch (IOException e) {
            if (previous == null) profiles.remove(username); else profiles.put(username, previous);
            throw e;
        }
        return updated;
    }

    /** Trims the name and enforces 1-30 Unicode code points (as the profile dialog does) without control characters. */
    public static String normalizeDisplayName(String displayName) {
        if (displayName == null) throw new IllegalArgumentException("Display name is required");
        String name = displayName.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > MAX_DISPLAY_NAME
                || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid display name");
        }
        return name;
    }

    /** Lower-cases and strips accents so Vietnamese names can be searched without diacritics. */
    public static String searchKey(String text) {
        String lower = text.toLowerCase(Locale.ROOT).replace('đ', 'd');
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    private void persist() throws IOException {
        JsonFiles.writeAtomically(file, "profiles-", List.copyOf(profiles.values()));
    }
}
