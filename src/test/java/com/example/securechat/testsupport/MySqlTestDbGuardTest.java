package com.example.securechat.testsupport;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class MySqlTestDbGuardTest {
    @Test
    void refusesNonTestDatabase() {
        assertThrows(IllegalStateException.class,
                () -> MySqlTestDb.requireTestDatabase("jdbc:mysql://localhost:3306/securechat"));
        // A parameter must not be mistaken for the database name.
        assertThrows(IllegalStateException.class,
                () -> MySqlTestDb.requireTestDatabase("jdbc:mysql://localhost:3306/securechat?x=/a_test"));
        assertThrows(IllegalStateException.class,
                () -> MySqlTestDb.requireTestDatabase("jdbc:mysql://db_test"));
    }

    @Test
    void acceptsTestDatabase() {
        assertDoesNotThrow(() -> MySqlTestDb.requireTestDatabase(
                "jdbc:mysql://localhost:3306/securechat_test?serverTimezone=UTC"));
    }
}
