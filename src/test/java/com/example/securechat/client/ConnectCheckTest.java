package com.example.securechat.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.securechat.common.TlsContexts;
import com.example.securechat.server.ChatServer;
import com.example.securechat.server.ServerOptions;
import com.example.securechat.testsupport.TestCerts;
import com.example.securechat.testsupport.TestUsers;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.ConnectException;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateNotYetValidException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class ConnectCheckTest {

    private static TestCerts certs;

    private final List<ChatServer> servers = new ArrayList<>();
    private final List<String> outputs = new ArrayList<>();
    private ByteArrayOutputStream buffer;
    @TempDir Path dataDir;

    @BeforeAll
    static void createCerts(@TempDir Path dir) {
        certs = TestCerts.create(dir);
    }

    @AfterEach
    void stopServers() {
        for (ChatServer s : servers) {
            s.stop();
        }
        // Every line ConnectCheck prints must survive any Windows console code page.
        for (String output : outputs) {
            assertAscii(output);
        }
    }

    @Test
    void goodServerReturnsZeroAndSaves(@TempDir Path dir) throws Exception {
        Path props = dir.resolve("client.properties");
        Files.writeString(props, "other=x\n");
        String port = port(certs.serverP12);

        assertEquals(0, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString(),
                "--save", props.toString()));

        assertTrue(out().startsWith("Ket noi thanh cong toi 127.0.0.1:" + port + " (TLS"), out());
        Properties p = load(props);
        assertEquals("127.0.0.1", p.getProperty("server.host"));
        assertEquals(port, p.getProperty("server.port"));
        assertEquals("x", p.getProperty("other"));
    }

    @Test
    void goodServerWithoutSaveWritesNothing(@TempDir Path dir) throws Exception {
        String port = port(certs.serverP12);

        assertEquals(0, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString()));

        try (var files = Files.list(dir)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void saveCreatesMissingFile(@TempDir Path dir) throws Exception {
        Path props = dir.resolve("client.properties");
        String port = port(certs.serverP12);

        assertEquals(0, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString(),
                "--save", props.toString()));

        assertEquals("127.0.0.1", load(props).getProperty("server.host"));
        try (var files = Files.list(dir)) {
            assertEquals(1, files.count(), "temporary file left behind");
        }
    }

    @Test
    void saveIntoMissingDirectoryFails(@TempDir Path dir) throws Exception {
        Path props = dir.resolve("missing").resolve("client.properties");
        String port = port(certs.serverP12);

        assertEquals(9, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString(),
                "--save", props.toString()));

        assertTrue(out().startsWith("Khong ghi duoc client.properties: "), out());
        assertFalse(Files.exists(props));
    }

    @Test
    void closedPortIsUnreachable() throws Exception {
        String port = closedPort();

        assertEquals(4, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString()));

        assertTrue(out().contains("Khong ket noi duoc"), out());
        assertTrue(out().contains("127.0.0.1:" + port), out());
    }

    @Test
    void silentListenerTimesOut() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            // Never accepts or answers: TCP completes from the backlog, the TLS handshake times out.
            assertEquals(5, run("127.0.0.1", "--port", String.valueOf(silent.getLocalPort()),
                    "--cert", certs.serverCrt.toString()));
        }
        assertTrue(out().startsWith("Het thoi gian cho."), out());
    }

    @Test
    void wrongHostCertIsNameMismatch() throws Exception {
        String port = port(certs.wrongHostP12);

        assertEquals(6, run("127.0.0.1", "--port", port, "--cert", certs.wrongHostCrt.toString()));

        assertTrue(out().contains("khong co IP 127.0.0.1"), out());
    }

    @Test
    void otherServerKeyIsUntrusted() throws Exception {
        String port = port(certs.untrustedP12);

        assertEquals(7, run("127.0.0.1", "--port", port, "--cert", certs.serverCrt.toString()));

        assertTrue(out().startsWith("Chung chi khong khop"), out());
    }

    @Test
    void expiredCertIsUntrusted() throws Exception {
        String port = port(certs.expiredP12);

        assertEquals(7, run("127.0.0.1", "--port", port, "--cert", certs.expiredCrt.toString()));
    }

    @Test
    void missingCertFile(@TempDir Path dir) {
        Path missing = dir.resolve("nope.crt");

        assertEquals(3, run("127.0.0.1", "--cert", missing.toString()));

        assertTrue(out().contains("nope.crt"), out());
    }

    @Test
    void unreadableCertFile(@TempDir Path dir) throws Exception {
        Path garbage = dir.resolve("garbage.crt");
        Files.writeString(garbage, "not a certificate");

        assertEquals(3, run("127.0.0.1", "--cert", garbage.toString()));
    }

    @Test
    void badArguments() {
        assertEquals(2, run());
        assertEquals(2, run("127.0.0.1", "--port", "abc"));
        assertEquals(2, run("127.0.0.1", "--port", "70000"));
        assertEquals(2, run("127.0.0.1", "--port", "0"));
        assertEquals(2, run("127.0.0.1", "--port"));
        assertEquals(2, run("127.0.0.1", "--bogus", "x"));
        assertEquals(2, run("127.0.0.1", "10.0.0.2"));
        assertEquals(2, run("127.0.0.1", "--port", "5000", "--port", "5001"));
        assertEquals(2, run(" "));
        assertTrue(out().startsWith("Dia chi IP/cong khong hop le."), out());
    }

    @Test
    void failureDoesNotWriteConfig(@TempDir Path dir) throws Exception {
        Path props = dir.resolve("client.properties");

        assertEquals(4, run("127.0.0.1", "--port", closedPort(), "--cert", certs.serverCrt.toString(),
                "--save", props.toString()));

        assertFalse(Files.exists(props));
    }

    @Test
    void outputIsAscii(@TempDir Path dir) throws Exception {
        // A Vietnamese path must not leak diacritics into the console line.
        Path missing = dir.resolve("chứng chỉ đúng.crt");

        assertEquals(3, run("127.0.0.1", "--cert", missing.toString()));

        assertTrue(out().contains("chung chi dung.crt"), out());
        assertAscii(out());
        assertEquals(1, out().lines().count(), "exactly one line");
    }

    @Test
    void classifyWalksCauseChain() {
        assertEquals(ConnectCheck.UNREACHABLE, ConnectCheck.classify(new UnknownHostException("x")));
        assertEquals(ConnectCheck.UNREACHABLE,
                ConnectCheck.classify(new IOException("wrap", new ConnectException("refused"))));
        assertEquals(ConnectCheck.TIMEOUT, ConnectCheck.classify(new SocketTimeoutException("t")));
        assertEquals(ConnectCheck.UNTRUSTED, ConnectCheck.classify(
                new SSLHandshakeException("h").initCause(new CertificateNotYetValidException("nyv"))));
        assertEquals(ConnectCheck.NAME_MISMATCH, ConnectCheck.classify(new SSLHandshakeException("h")
                .initCause(new CertificateException("No name matching example.com found"))));
        assertEquals(ConnectCheck.TLS_ERROR, ConnectCheck.classify(new SSLException("other")));
        assertEquals(ConnectCheck.TLS_ERROR, ConnectCheck.classify(new IOException("other")));
    }

    private int run(String... args) {
        buffer = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        int code = ConnectCheck.run(args, out);
        outputs.add(out());
        return code;
    }

    private String out() {
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private String port(Path keystore) throws Exception {
        ServerOptions defaults = ServerOptions.defaults();
        ServerOptions options = new ServerOptions(defaults.loginTimeout(), defaults.sendQueueCapacity(),
                defaults.throttle(), dataDir.resolve("server-" + servers.size()));
        ChatServer server = new ChatServer(TlsContexts.server(keystore, TestCerts.PASSWORD.toCharArray()),
                TestUsers.store(), 0, options);
        servers.add(server);
        return String.valueOf(server.start());
    }

    private static String closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            return String.valueOf(s.getLocalPort());
        }
    }

    private static Properties load(Path file) throws IOException {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        }
        return p;
    }

    private static void assertAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            assertTrue(text.charAt(i) < 128, "non-ASCII char at " + i + " in: " + text);
        }
    }
}
