package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.securechat.testsupport.MySqlTestDb;
import java.io.IOException;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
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
    /** The server may still be committing when the client gives up; the reload has to wait for the outcome. */
    @Test
    void writeStillCommittingIsSeenByTheReload() throws Exception {
        addUsers("an");
        open().update("an", "An", null);
        ProfileData real = data();
        List<Thread> commits = new ArrayList<>();
        ProfileStore store = new ProfileStore(new ProfileData() {
            @Override
            public List<ProfileStore.Profile> load() throws IOException {
                return real.load();
            }

            @Override
            public void upsert(ProfileStore.Profile profile, List<ProfileStore.Profile> after) throws IOException {
                commits.add(MySqlTestDb.commitLater(c -> {
                    MySqlProfileData.saveRow(c, profile);
                    return null;
                }, Duration.ofSeconds(1)));
                throw new IOException("read timed out");
            }
        });
        try {
            assertEquals("Mới", store.update("an", "Mới", null).displayName());

            assertEquals("Mới", open().get("an").displayName());
        } finally {
            for (Thread commit : commits) commit.join();
        }
    }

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
}
