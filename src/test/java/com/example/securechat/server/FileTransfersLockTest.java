package com.example.securechat.server;

import com.example.securechat.model.ChatMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.file.Files;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Friend commands hold the friends monitor while sending, and a full send queue then drops the session
 * through {@link FileTransfers#sessionClosed}. So starting an upload must never wait for the friends
 * monitor while it holds the transfer monitor.
 */
@Timeout(30)
class FileTransfersLockTest extends ServerFeatureTestSupport {

    @Test void sessionsCloseWhileAnUploadStartWaitsForTheFriendsMonitor() throws Exception {
        loginReady("an");
        ClientSession session = server.registry().sessionOf("an").orElseThrow();
        Thread starter = uploadStarter(session, UUID.randomUUID().toString());
        synchronized (server.friends()) {
            starter.start();
            awaitBlockedOnThisThread(starter);
            assertTimeoutPreemptively(Duration.ofSeconds(3), () -> server.fileTransfers().sessionClosed(999));
        }
        starter.join(WAIT.toMillis());
        assertFalse(starter.isAlive());
    }

    @Test void uploadIsNotKeptForASessionRemovedDuringTheAccessCheck() throws Exception {
        // Friends, so the access check passes and the start reaches the registration check under the lock.
        server.friends().makeFriends("an", "binh");
        loginReady("an");
        ClientSession session = server.registry().sessionOf("an").orElseThrow();
        String fileId = UUID.randomUUID().toString();
        Thread starter = uploadStarter(session, fileId);
        synchronized (server.friends()) {
            starter.start();
            awaitBlockedOnThisThread(starter);
            assertTimeoutPreemptively(Duration.ofSeconds(8), () -> server.removeClient(session.id(), "test"));
        }
        starter.join(WAIT.toMillis());
        assertFalse(starter.isAlive());
        assertFalse(Files.exists(dataDir.resolve("files").resolve(fileId + ".part")), "Upload leaked");
    }

    /** A DM upload start, whose access check needs the friends monitor. */
    private Thread uploadStarter(ClientSession session, String fileId) {
        ChatMessage start = ChatMessage.fileStart(fileId, "dm:an:binh", "a.txt", "text/plain", 3, "file");
        Thread thread = new Thread(() -> server.fileTransfers().onStart(session, start), "test-upload-start");
        thread.setDaemon(true);
        return thread;
    }

    private static void awaitBlockedOnThisThread(Thread thread) throws IOException {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (System.nanoTime() < deadline) {
            ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
            if (info != null && info.getLockOwnerId() == Thread.currentThread().getId()) return;
            Thread.onSpinWait();
        }
        throw new AssertionError("The upload start never blocked on the friends monitor: " + thread.getState());
    }
}
