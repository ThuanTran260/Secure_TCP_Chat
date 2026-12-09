package com.example.securechat.server;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Profiles in the {@code profiles} table. */
final class MySqlProfileData implements ProfileData {
    private final Database db;

    MySqlProfileData(Database db) {
        this.db = db;
    }

    /**
     * Reads under a shared lock in its own transaction, which waits for a commit still in flight: after a
     * failed write the reload must give the final answer. Nothing else writes at start-up, so the lock costs
     * nothing there.
     */
    @Override
    public List<ProfileStore.Profile> load() throws IOException {
        return db.inTransaction(c -> {
            List<ProfileStore.Profile> profiles = new ArrayList<>();
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT username, display_name, avatar_file_id, birth_date, gender, bio, cover_file_id "
                                    + "FROM profiles FOR SHARE");
                    ResultSet rows = select.executeQuery()) {
                while (rows.next()) {
                    // LocalDate both ways, so no time zone can move the day.
                    LocalDate birthDate = rows.getObject(4, LocalDate.class);
                    profiles.add(new ProfileStore.Profile(rows.getString(1), rows.getString(2), rows.getString(3),
                            birthDate == null ? null : birthDate.toString(),
                            rows.getString(5), rows.getString(6), rows.getString(7)));
                }
            }
            return profiles;
        });
    }

    @Override
    public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
        db.inTransaction(c -> {
            saveRow(c, profile);
            return null;
        });
    }

    /** Writes one profile row on the caller's transaction. */
    static void saveRow(Connection c, ProfileStore.Profile profile) throws SQLException {
        try (PreparedStatement save = c.prepareStatement(
                "INSERT INTO profiles "
                        + "(username, display_name, avatar_file_id, birth_date, gender, bio, cover_file_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) "
                        + "ON DUPLICATE KEY UPDATE display_name = ?, avatar_file_id = ?, birth_date = ?, "
                        + "gender = ?, bio = ?, cover_file_id = ?")) {
            save.setString(1, profile.username());
            bindColumns(save, 2, profile);
            bindColumns(save, 8, profile);
            save.executeUpdate();
        }
    }

    /** Binds every column but the username, in statement order, starting at parameter {@code first}. */
    private static void bindColumns(PreparedStatement save, int first, ProfileStore.Profile profile)
            throws SQLException {
        save.setString(first, profile.displayName());
        save.setString(first + 1, profile.avatarFileId());
        save.setObject(first + 2, profile.birthDate() == null ? null : LocalDate.parse(profile.birthDate()));
        save.setString(first + 3, profile.gender());
        save.setString(first + 4, profile.bio());
        save.setString(first + 5, profile.coverFileId());
    }
}
