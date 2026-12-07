package com.example.securechat.gui;

import com.example.securechat.client.ChatClient;
import com.example.securechat.common.Protocol;
import com.example.securechat.common.TlsContexts;
import com.example.securechat.model.ChatMessage;
import com.example.securechat.server.ChatServer;
import com.example.securechat.server.LoginThrottle;
import com.example.securechat.server.ServerOptions;
import com.example.securechat.testsupport.TestCerts;
import com.example.securechat.testsupport.TestUsers;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import javax.net.ssl.SSLContext;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(45)
class MediaCacheTest {
    private static SSLContext serverContext;
    private static SSLContext clientContext;
    @TempDir Path temporary;

    @BeforeAll static void tls(@TempDir Path certificates) throws Exception {
        TestCerts certs = TestCerts.create(certificates);
        serverContext = TlsContexts.server(certs.serverP12, TestCerts.PASSWORD.toCharArray());
        clientContext = TlsContexts.client(certs.serverCrt);
    }

    @Test void pathForSanitizesName() {
        MediaCache cache = new MediaCache(temporary);
        String id = UUID.randomUUID().toString();
        assertEquals(temporary.resolve(id + "_a.png"), cache.pathFor(id, "../a.png"));
        assertEquals(temporary.resolve(id + "_a.png"), cache.pathFor(id, "..\\..\\a.png"));
        assertTrue(cache.pathFor(id, "../../").startsWith(temporary));
        assertThrows(IllegalArgumentException.class, () -> cache.pathFor("../escape", "a.png"));
    }

    @Test void failedDownloadIsFetchedAgainByTheNextGet() throws Exception {
        ChatServer server = new ChatServer(serverContext, TestUsers.store(), 0,
                new ServerOptions(Duration.ofSeconds(10), 256, LoginThrottle.defaults(), temporary.resolve("data")));
        int port = server.start();
        try (ChatClient client = new ChatClient(clientContext)) {
            client.connect("localhost", port, Protocol.CONNECT_TIMEOUT_MS);
            assertTrue(Boolean.TRUE.equals(client.login("an", "An@12345".toCharArray()).getSuccess()));
            BlockingQueue<ChatMessage> inbox = new LinkedBlockingQueue<>();
            client.startReceiving(inbox::add, error -> { });
            byte[] source = new byte[10_000]; new Random(7).nextBytes(source);
            Path upload = temporary.resolve("sample.png"); Files.write(upload, source);
            String fileId = client.uploadFile("lobby", upload, "image");
            awaitAnnouncement(inbox, fileId);
            // Hiding the stored bytes makes the server refuse the first download.
            Path stored = temporary.resolve("data").resolve("files").resolve(fileId + ".bin");
            Path hidden = temporary.resolve("hidden.bin");
            Files.move(stored, hidden);
            MediaCache cache = new MediaCache(temporary.resolve("cache"));
            CompletableFuture<Path> failed = cache.get(client, fileId, "sample.png");
            assertThrows(ExecutionException.class, () -> failed.get(10, TimeUnit.SECONDS));
            Files.move(hidden, stored);
            // A waiter can wake just before the eviction callback has run.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            CompletableFuture<Path> retried = cache.get(client, fileId, "sample.png");
            while (retried == failed && System.nanoTime() < deadline) {
                Thread.sleep(10);
                retried = cache.get(client, fileId, "sample.png");
            }
            assertNotSame(failed, retried, "A failed download must not stay cached");
            assertArrayEquals(source, Files.readAllBytes(retried.get(10, TimeUnit.SECONDS)));
        } finally { server.stop(); }
    }

    @Test void concurrentGetSharesOneDownload() throws Exception {
        ChatServer server = new ChatServer(serverContext, TestUsers.store(), 0,
                new ServerOptions(Duration.ofSeconds(10), 256, LoginThrottle.defaults(), temporary.resolve("data")));
        int port = server.start();
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try (ChatClient client = new ChatClient(clientContext)) {
            client.connect("localhost", port, Protocol.CONNECT_TIMEOUT_MS);
            assertTrue(Boolean.TRUE.equals(client.login("an", "An@12345".toCharArray()).getSuccess()));
            BlockingQueue<ChatMessage> inbox = new LinkedBlockingQueue<>();
            client.startReceiving(inbox::add, error -> { });
            byte[] source = new byte[300_000]; new Random(42).nextBytes(source);
            Path upload = temporary.resolve("sample.png"); Files.write(upload, source);
            String fileId = client.uploadFile("lobby", upload, "image");
            awaitAnnouncement(inbox, fileId);
            MediaCache cache = new MediaCache(temporary.resolve("cache"));
            CyclicBarrier start = new CyclicBarrier(2);
            Callable<CompletableFuture<Path>> get = () -> { start.await(); return cache.get(client, fileId, "sample.png"); };
            Future<CompletableFuture<Path>> callerOne = callers.submit(get);
            Future<CompletableFuture<Path>> callerTwo = callers.submit(get);
            CompletableFuture<Path> first = callerOne.get(5, TimeUnit.SECONDS);
            CompletableFuture<Path> second = callerTwo.get(5, TimeUnit.SECONDS);
            assertSame(first, second, "Concurrent requests must share the one transfer future");
            Path firstPath = first.get(15, TimeUnit.SECONDS);
            assertEquals(firstPath, second.get(15, TimeUnit.SECONDS));
            assertArrayEquals(source, Files.readAllBytes(firstPath));
            try (var paths = Files.list(firstPath.getParent())) { assertEquals(List.of(firstPath), paths.toList()); }
            client.close();
            assertEquals(firstPath, new MediaCache(firstPath.getParent()).get(client, fileId, "sample.png").get(5, TimeUnit.SECONDS),
                    "Completed cache entries must work without another network request");
        } finally { callers.shutdownNow(); server.stop(); }
    }

    /** The server sends 4 files at once and holds 32 more; a large album asks for far more than that. */
    @Test void everyPhotoOfALargeAlbumArrivesWhenAllAreRequestedAtOnce() throws Exception {
        ChatServer server = new ChatServer(serverContext, TestUsers.store(), 0,
                new ServerOptions(Duration.ofSeconds(10), 256, LoginThrottle.defaults(), temporary.resolve("data")));
        int port = server.start();
        try (ChatClient client = new ChatClient(clientContext)) {
            client.connect("localhost", port, Protocol.CONNECT_TIMEOUT_MS);
            assertTrue(Boolean.TRUE.equals(client.login("an", "An@12345".toCharArray()).getSuccess()));
            BlockingQueue<ChatMessage> inbox = new LinkedBlockingQueue<>();
            client.startReceiving(inbox::add, error -> { });
            byte[] source = new byte[3 * 1024 * 1024]; new Random(11).nextBytes(source);
            Path photo = temporary.resolve("photo.png"); Files.write(photo, source);
            List<String> fileIds = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                String fileId = client.uploadAlbumPhoto(photo, null);
                awaitAnnouncement(inbox, fileId);
                fileIds.add(fileId);
            }

            MediaCache cache = new MediaCache(temporary.resolve("cache"));
            List<CompletableFuture<Path>> requested = fileIds.stream()
                    .map(fileId -> cache.get(client, fileId, "photo.png")).toList();

            List<String> failures = new ArrayList<>();
            for (CompletableFuture<Path> download : requested) {
                try { assertEquals(source.length, Files.size(download.get(60, TimeUnit.SECONDS))); }
                catch (ExecutionException e) { failures.add(e.getCause().getMessage()); }
            }
            assertEquals(List.of(), failures, failures.size() + " of " + requested.size() + " downloads failed");
        } finally { server.stop(); }
    }

    private static void awaitAnnouncement(BlockingQueue<ChatMessage> inbox, String fileId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            ChatMessage message = inbox.poll(200, TimeUnit.MILLISECONDS);
            if (message != null && fileId.equals(message.getFileId())) return;
        }
        fail("Server must finish storing upload before download");
    }
}
