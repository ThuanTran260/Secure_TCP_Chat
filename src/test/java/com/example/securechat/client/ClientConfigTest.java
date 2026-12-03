package com.example.securechat.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.common.Protocol;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class ClientConfigTest {

    private static final Path DEFAULT_CERT = Path.of("certificates/client/server.crt");

    @Test
    void hostLocks() {
        ClientConfig c = ClientConfig.fromArgs(
                List.of("--host", "192.168.1.10", "--port", "5001", "--cert", "C:\\x\\server.crt"));
        assertEquals("192.168.1.10", c.host());
        assertEquals(5001, c.port());
        assertEquals(Path.of("C:\\x\\server.crt"), c.cert());
        assertTrue(c.locked());
        assertNull(c.warning());
    }

    @Test
    void hostAloneUsesDefaults() {
        ClientConfig c = ClientConfig.fromArgs(List.of("--host", "10.0.0.2"));
        assertEquals("10.0.0.2", c.host());
        assertEquals(Protocol.DEFAULT_PORT, c.port());
        assertEquals(DEFAULT_CERT, c.cert());
        assertTrue(c.locked());
        assertNull(c.warning());
    }

    @Test
    void noArgsKeepsTodaysDefaults() {
        ClientConfig c = ClientConfig.fromArgs(List.of());
        assertDefaultsUnlocked(c);
        assertNull(c.warning());
    }

    @Test
    void badArgsUnlockWithWarning() {
        for (List<String> args : List.of(
                List.of("--host", "h", "--port", "abc"),
                List.of("--host", "h", "--port", "70000"),
                List.of("--host"),
                List.of("--host", " "),
                List.of("--host", "h", "--cert", ""),
                List.of("--bogus"),
                List.of("stray"))) {
            ClientConfig c = ClientConfig.fromArgs(args);
            assertDefaultsUnlocked(c);
            assertNotNull(c.warning(), args.toString());
        }
    }

    @Test
    void portAloneDoesNotLock() {
        ClientConfig c = ClientConfig.fromArgs(List.of("--port", "1"));
        assertEquals("localhost", c.host());
        assertEquals(1, c.port());
        assertEquals(DEFAULT_CERT, c.cert());
        assertFalse(c.locked());
        assertNull(c.warning());
    }

    private static void assertDefaultsUnlocked(ClientConfig c) {
        assertEquals("localhost", c.host());
        assertEquals(Protocol.DEFAULT_PORT, c.port());
        assertEquals(DEFAULT_CERT, c.cert());
        assertFalse(c.locked());
    }
}
