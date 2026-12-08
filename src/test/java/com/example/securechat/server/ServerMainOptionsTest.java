package com.example.securechat.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.securechat.common.Protocol;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class ServerMainOptionsTest {

    @Test
    void defaultsAreJson() {
        ServerMain.Options options = parse();

        assertEquals("json", options.storage());
        assertEquals(Protocol.DEFAULT_PORT, options.port());
        assertEquals(Path.of("certificates/server/server.p12"), options.keystore());
        assertEquals(Path.of("config/users.properties"), options.users());
        assertEquals(Path.of("data"), options.data());
    }

    @Test
    void mysqlDefaultsUseSeparateDataDir() {
        ServerMain.Options options = parse("--storage", "mysql");

        assertEquals("mysql", options.storage());
        assertEquals(Path.of("data-mysql"), options.data());
        assertEquals("jdbc:mysql://localhost:3306/securechat", options.dbUrl());
        assertEquals("chatapp", options.dbUser());
    }

    @Test
    void explicitDataWins() {
        // Order must not matter: the default depends on --storage, which may come later.
        assertEquals(Path.of("elsewhere"), parse("--data", "elsewhere", "--storage", "mysql").data());
        assertEquals(Path.of("elsewhere"), parse("--storage", "json", "--data", "elsewhere").data());
    }

    @Test
    void everyFlagIsRead() {
        ServerMain.Options options = parse("--port", "6000", "--keystore", "k.p12", "--users", "u.properties",
                "--db-url", "jdbc:mysql://db:3307/other", "--db-user", "someone");

        assertEquals(6000, options.port());
        assertEquals(Path.of("k.p12"), options.keystore());
        assertEquals(Path.of("u.properties"), options.users());
        assertEquals("jdbc:mysql://db:3307/other", options.dbUrl());
        assertEquals("someone", options.dbUser());
    }

    @Test
    void unknownStorageRejected() {
        assertRejected("Giá trị --storage không hợp lệ: sqlite", "--storage", "sqlite");
        assertRejected("Giá trị --storage không hợp lệ: MySQL", "--storage", "MySQL");
    }

    @Test
    void badArgumentsKeepTheirMessages() {
        assertRejected("Thiếu giá trị cho --port", "--port");
        assertRejected("Tham số không hợp lệ: --nope", "--nope", "1");
        assertRejected("Cổng không hợp lệ: 0", "--port", "0");
        assertRejected("Cổng không hợp lệ: 65536", "--port", "65536");
        assertRejected("Cổng không hợp lệ: abc", "--port", "abc");
    }

    private static ServerMain.Options parse(String... args) {
        return ServerMain.parse(args);
    }

    private static void assertRejected(String message, String... args) {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () -> parse(args));
        assertEquals(message, refused.getMessage());
    }
}
