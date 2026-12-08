package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "CHAT_TEST_DB_URL", matches = ".+")
class MySqlProfileStoreTest extends ProfileStoreContract {
    private Database db;

    @BeforeEach
    void openEmptyDatabase() throws IOException {
        db = MySqlTestDb.open();
        MySqlTestDb.reset(db);
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Override
    ProfileData data() {
        return new MySqlProfileData(db);
    }

    @Override
    void addUsers(String... names) throws IOException {
        MySqlTestDb.insertUsers(db, names);
    }

    /** A round trip alone would hide a shift that reading undoes. */
    @Test
    void birthDateColumnHoldsTheSameDay() throws IOException {
        addUsers("an");

        open().update("an", new ProfileStore.Change(null, null, "2004-02-29", null, null, null));

        String stored = db.query(c -> {
            try (PreparedStatement select = c.prepareStatement(
                            "SELECT CAST(birth_date AS CHAR) FROM profiles WHERE username = 'an'");
                    ResultSet row = select.executeQuery()) {
                row.next();
                return row.getString(1);
            }
        });
        assertEquals("2004-02-29", stored);
    }

    @Test
    void ambiguousCommitLeavesCacheEqualToDatabase() throws IOException {
        addUsers("an");
        open().update("an", "An", null);
        ProfileStore store = new ProfileStore(losingTheAcknowledgement(data()));

        IOException thrown = assertThrows(IOException.class, () -> store.update("an", "Mới", null));

        assertEquals("simulated lost ack", thrown.getMessage());
        assertEquals("Mới", store.get("an").displayName());
        assertEquals(store.get("an"), open().get("an"));
    }

    /** Commits through {@code real}, then reports a failure, as a dropped connection would. */
    private static ProfileData losingTheAcknowledgement(ProfileData real) {
        return new ProfileData() {
            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                real.upsert(profile, after);
                throw new IOException("simulated lost ack");
            }
        };
    }
}
