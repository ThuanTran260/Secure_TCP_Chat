package com.example.securechat.server;

import java.io.IOException;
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

/**
 * Display names, avatars, covers and personal details, cached in memory and persisted through {@link ProfileData}
 * (by default one atomically replaced JSON document).
 */
public final class ProfileStore {
    public record Profile(String username, String displayName, String avatarFileId, String birthDate,
                          String gender, String bio, String coverFileId) {}

    /** A requested change: null keeps the current value, and "" clears birthDate, gender or bio. */
    public record Change(String displayName, String avatarFileId, String birthDate, String gender, String bio,
                         String coverFileId) {}

    static final int MAX_DISPLAY_NAME = 30;
    static final int MAX_BIO = 100;
    private static final LocalDate MIN_BIRTH_DATE = LocalDate.of(1900, 1, 1);
    static final Set<String> GENDERS = Set.of("male", "female", "other");
    private final ProfileData data;
    private final Map<String, Profile> profiles = new LinkedHashMap<>();

    public ProfileStore(Path file) throws IOException {
        this(new JsonProfileData(file));
    }

    ProfileStore(ProfileData data) throws IOException {
        this.data = data;
        replace(data.load());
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
        commit(updated);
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

    /**
     * Stores {@code profile} in memory and in the backend. On failure the previous state is restored and then
     * replaced by what the backend holds, because it may have stored the change before failing. When it did,
     * the call succeeds, so that the callers tell the other users about the change.
     */
    private void commit(Profile profile) throws IOException {
        Map<String, Profile> before = new LinkedHashMap<>(profiles);
        profiles.put(profile.username(), profile);
        try {
            data.upsert(profile, List.copyOf(profiles.values()));
        } catch (IOException e) {
            profiles.clear();
            profiles.putAll(before);
            try {
                replace(data.load());
                if (profile.equals(profiles.get(profile.username()))) {
                    ChatServer.LOG.warning("Profile write reported a failure but the change is stored: "
                            + e.getClass().getSimpleName() + ": " + e.getMessage());
                    return;
                }
            } catch (IOException reloadFailure) {
                e.addSuppressed(reloadFailure);
                ChatServer.LOG.warning("Profile reload failed, cached profiles may be out of date: "
                        + reloadFailure.getClass().getSimpleName() + ": " + reloadFailure.getMessage());
            }
            ChatServer.LOG.warning("Profile write failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            throw e;
        }
    }

    private void replace(List<Profile> stored) {
        profiles.clear();
        for (Profile profile : stored) profiles.put(profile.username(), profile);
    }
}
