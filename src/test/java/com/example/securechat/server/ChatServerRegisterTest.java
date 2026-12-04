package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import com.example.securechat.testsupport.LogCapture;
import com.example.securechat.testsupport.RawTlsClient;
import com.example.securechat.testsupport.TestUsers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Registration over a real TLS connection: success, every rejection, throttling and persistence. */
class ChatServerRegisterTest extends ServerFeatureTestSupport {
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);

    @Override
    @BeforeEach
    void startServer() throws Exception {
        restartWith(TestUsers.store());
    }

    void restartWith(UserStore store) throws Exception {
        if (server != null) server.stop();
        LoginThrottle registerThrottle = new LoginThrottle(clock, 5, Duration.ofMinutes(10), Duration.ofMinutes(10));
        server = new ChatServer(serverCtx, store, 0,
                new ServerOptions(Duration.ofSeconds(5), 256, LoginThrottle.defaults(), registerThrottle, dataDir), clock);
        port = server.start();
    }

    private ChatMessage register(RawTlsClient client, String username, String password) throws IOException {
        client.send(ChatMessage.register(username, password.toCharArray()));
        return await(client, m -> "register_result".equals(m.getType()));
    }

    private void assertRejected(RawTlsClient client, ChatMessage result, String expectedContent) {
        assertFalse(result.getSuccess());
        assertNull(result.getClientId());
        assertEquals(expectedContent, result.getContent());
        assertTrue(client.isClosedByPeer(CLOSE_WAIT), "Connection should be closed after a failed register");
    }

    /** Ends the session and waits until the server released the username. */
    private void disconnect(RawTlsClient client) throws IOException {
        client.send(ChatMessage.disconnect());
        assertTrue(client.isClosedByPeer(CLOSE_WAIT));
    }

    private ChatMessage loginAs(String username, String password) throws IOException {
        RawTlsClient client = connect();
        client.send(ChatMessage.login(username, password.toCharArray()));
        return await(client, m -> "login_result".equals(m.getType()));
    }

    @Test void registerLogsInAndAnnouncesRoster() throws Exception {
        RawTlsClient an = loginReady("an");
        RawTlsClient dung = connect();
        dung.send(ChatMessage.register("dung", "Dung@123".toCharArray()));
        ChatMessage result = await(dung, m -> "register_result".equals(m.getType()));
        assertTrue(result.getSuccess());
        assertNotNull(result.getClientId());
        assertNull(result.getContent());
        assertTrue(await(dung, m -> "user_list".equals(m.getType())).getMembers().contains("dung"));
        ready(dung, "dung");
        assertTrue(await(an, m -> "user_list".equals(m.getType())).getMembers().contains("dung"));
        await(an, m -> "presence".equals(m.getType()) && "dung".equals(m.getFrom()) && m.getOnline());
    }

    @Test void registeredAccountCanLogInAgain() throws Exception {
        RawTlsClient dung = connect();
        assertTrue(register(dung, "dung", "Dung@123").getSuccess());
        disconnect(dung);
        assertTrue(loginAs("dung", "Dung@123").getSuccess());
    }

    @Test void registerNormalizesUsername() throws Exception {
        RawTlsClient dung = connect();
        assertTrue(register(dung, "  Dung ", "Dung@123").getSuccess());
        assertTrue(await(dung, m -> "user_list".equals(m.getType())).getMembers().contains("dung"));
        disconnect(dung);
        assertTrue(server.users().exists("dung"));
        assertTrue(loginAs("DUNG", "Dung@123").getSuccess());
    }

    @Test void registerAcceptsUnicodePassword() throws Exception {
        RawTlsClient dung = connect();
        assertTrue(register(dung, "dung", "Mật khẩu 1").getSuccess());
        disconnect(dung);
        assertTrue(loginAs("dung", "Mật khẩu 1").getSuccess());
    }

    @Test void takenNameIsRejectedAndClosed() throws Exception {
        RawTlsClient client = connect();
        assertRejected(client, register(client, "AN", "Valid@123"), ClientHandler.REGISTER_TAKEN);
        // The existing account keeps its password.
        assertTrue(loginAs("an", "An@12345").getSuccess());
    }

    @Test void invalidUsernameIsRejected() throws Exception {
        RawTlsClient client = connect();
        assertRejected(client, register(client, "a:b", "Valid@123"), ClientHandler.REGISTER_INVALID_USERNAME);
        assertFalse(server.users().exists("a:b"));
    }

    @Test void weakPasswordIsRejected() throws Exception {
        RawTlsClient client = connect();
        assertRejected(client, register(client, "dung", "12345"), ClientHandler.REGISTER_WEAK_PASSWORD);
        assertFalse(server.users().exists("dung"));
    }

    @Test void registerWithoutPasswordIsRejected() throws Exception {
        RawTlsClient client = connect();
        client.sendRaw("{\"type\":\"register\",\"username\":\"dung\"}");
        ChatMessage result = await(client, m -> "register_result".equals(m.getType()));
        assertRejected(client, result, ClientHandler.REGISTER_WEAK_PASSWORD);
        assertFalse(server.users().exists("dung"));
    }

    @Test void sixthAttemptInWindowIsThrottled() throws Exception {
        String[][] attempts = {
                {"an", "Valid@123"}, {"a:b", "Valid@123"}, {"binh", "Valid@123"}, {"x", "Valid@123"}, {"chi", "Valid@123"},
        };
        for (String[] attempt : attempts) {
            RawTlsClient client = connect();
            ChatMessage result = register(client, attempt[0], attempt[1]);
            assertFalse(result.getSuccess());
            assertNotEquals(ClientHandler.REGISTER_THROTTLED, result.getContent());
            assertTrue(client.isClosedByPeer(CLOSE_WAIT));
        }
        RawTlsClient sixth = connect();
        assertRejected(sixth, register(sixth, "dung", "Dung@123"), ClientHandler.REGISTER_THROTTLED);
        assertFalse(server.users().exists("dung"));

        clock.advance(Duration.ofMinutes(10).plusSeconds(1));
        RawTlsClient later = connect();
        assertTrue(register(later, "dung", "Dung@123").getSuccess());
    }

    @Test void registerAfterLoginIsRejected() throws Exception {
        RawTlsClient an = loginReady("an");
        an.send(ChatMessage.register("dung", "Dung@123".toCharArray()));
        error(an, "ALREADY_AUTHENTICATED");
        assertFalse(an.isClosedByPeer(Duration.ofMillis(500)), "Connection should stay open");
        assertFalse(server.users().exists("dung"));
    }

    @Test void fullServerIsRejected() throws Exception {
        restartWith(UserStore.of(Map.of("an", PasswordHasher.hash("An@12345".toCharArray(), 1000)), 1));
        RawTlsClient client = connect();
        assertRejected(client, register(client, "dung", "Dung@123"), ClientHandler.REGISTER_FULL);
    }

    @Test void registeredAccountSurvivesRestart() throws Exception {
        Path file = dataDir.resolve("users.properties");
        Files.writeString(file, "an=" + PasswordHasher.hash("An@12345".toCharArray(), 1000) + "\n",
                StandardCharsets.UTF_8);
        restartWith(UserStore.load(file));
        RawTlsClient dung = connect();
        assertTrue(register(dung, "dung", "Dung@123").getSuccess());
        disconnect(dung);

        restartWith(UserStore.load(file));
        assertTrue(loginAs("dung", "Dung@123").getSuccess());
        assertTrue(loginAs("an", "An@12345").getSuccess());
    }

    @Test void passwordNeverLogged() throws Exception {
        LogCapture logs = LogCapture.attach(ChatServer.LOG);
        try {
            RawTlsClient ok = connect();
            assertTrue(register(ok, "dung", "Dung@123").getSuccess());
            ready(ok, "dung");
            RawTlsClient taken = connect();
            assertFalse(register(taken, "an", "Secret#99").getSuccess());
            assertTrue(taken.isClosedByPeer(CLOSE_WAIT));

            for (String line : logs.messages()) {
                assertFalse(line.contains("Dung@123"), line);
                assertFalse(line.contains("Secret#99"), line);
            }
            assertTrue(logs.contains("[PASS] Registered: client"), logs.messages().toString());
            assertTrue(logs.contains("[BLOCK] Register rejected (taken): client"), logs.messages().toString());
        } finally {
            logs.detach();
        }
    }
}
