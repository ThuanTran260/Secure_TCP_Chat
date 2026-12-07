package com.example.securechat.server;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Persists display names, avatars, covers and personal details as one atomically replaced JSON document. */
public final class ProfileStore {
    public record Profile(String username, String displayName, String avatarFileId, String birthDate,
                          String gender, String bio, String coverFileId) {}

    /** A requested change: null keeps the current value, and "" clears birthDate, gender or bio. */
    public record Change(String displayName, String avatarFileId, String birthDate, String gender, String bio,
                         String coverFileId) {}

    static final int MAX_DISPLAY_NAME = 30;
    static final int MAX_BIO = 100;
    private static final LocalDate MIN_BIRTH_DATE = LocalDate.of(1900, 1, 1);
    private static final Set<String> GENDERS = Set.of("male", "female", "other");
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
        return stored != null ? stored : new Profile(username, username, null, null, null, null, null);
    }

    /** Profiles of every user who customised their display name, avatar or cover, sorted by username. */
    public synchronized List<Profile> customProfiles() {
        return profiles.values().stream()
                .filter(profile -> !isDefault(profile))
                .sorted(Comparator.comparing(Profile::username))
                .toList();
    }

    /** True when the public fields are what {@link #get} would invent for a user who never edited them. */
    static boolean isDefault(Profile profile) {
        return profile.avatarFileId() == null && profile.coverFileId() == null
                && profile.username().equals(profile.displayName());
    }

    /** A null displayName or avatarFileId keeps the current value; an invalid name is rejected. */
    public synchronized Profile update(String username, String displayName, String avatarFileId) throws IOException {
        return update(username, new Change(displayName, avatarFileId, null, null, null, null));
    }

    /**
     * Applies a change. An invalid display name is rejected here; the other fields are stored as given,
     * so callers pass details through the {@code normalize} methods first.
     */
    public synchronized Profile update(String username, Change change) throws IOException {
        Profile current = get(username);
        Profile updated = new Profile(username,
                change.displayName() == null ? current.displayName() : normalizeDisplayName(change.displayName()),
                change.avatarFileId() == null ? current.avatarFileId() : change.avatarFileId(),
                changedDetail(change.birthDate(), current.birthDate()),
                changedDetail(change.gender(), current.gender()),
                changedDetail(change.bio(), current.bio()),
                change.coverFileId() == null ? current.coverFileId() : change.coverFileId());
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

    /** Returns an ISO {@code yyyy-MM-dd} date from 1900-01-01 to {@code today}, or "" to clear. */
    public static String normalizeBirthDate(String value, LocalDate today) {
        if (value == null) throw new IllegalArgumentException("Birth date is required");
        if (value.isEmpty()) return "";
        LocalDate date;
        try {
            date = LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid birth date", e);
        }
        // parse() also takes signed, zero-padded years such as +02004, which are not yyyy-MM-dd.
        if (!value.equals(date.toString())) throw new IllegalArgumentException("Invalid birth date");
        if (date.isBefore(MIN_BIRTH_DATE) || date.isAfter(today)) {
            throw new IllegalArgumentException("Birth date out of range");
        }
        return value;
    }

    /** Returns the trimmed {@code male}, {@code female} or {@code other}, or "" to clear. */
    public static String normalizeGender(String value) {
        if (value == null) throw new IllegalArgumentException("Gender is required");
        String gender = value.strip();
        if (!gender.isEmpty() && !GENDERS.contains(gender)) throw new IllegalArgumentException("Invalid gender");
        return gender;
    }

    /** Trims the bio and enforces at most 100 code points without control characters; blank clears it. */
    public static String normalizeBio(String value) {
        if (value == null) throw new IllegalArgumentException("Bio is required");
        String bio = value.strip();
        if (bio.codePointCount(0, bio.length()) > MAX_BIO || bio.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid bio");
        }
        return bio;
    }

    /** Lower-cases and strips accents so Vietnamese names can be searched without diacritics. */
    public static String searchKey(String text) {
        String lower = text.toLowerCase(Locale.ROOT).replace('đ', 'd');
        return Normalizer.normalize(lower, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    private static String changedDetail(String requested, String current) {
        if (requested == null) return current;
        return requested.isEmpty() ? null : requested;
    }

    private void persist() throws IOException {
        JsonFiles.writeAtomically(file, "profiles-", List.copyOf(profiles.values()));
    }
}
