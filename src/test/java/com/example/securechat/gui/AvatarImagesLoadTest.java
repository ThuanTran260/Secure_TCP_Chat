package com.example.securechat.gui;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.application.Platform;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AvatarImagesLoadTest {
    @BeforeAll static void startToolkit() {
        try { Platform.startup(() -> {}); } catch (IllegalStateException alreadyStarted) { }
    }

    @Test void loadListenersRunWhenAnAvatarFinishesLoading(@TempDir Path dir) throws Exception {
        String fileId = UUID.randomUUID().toString();
        MediaCache cache = new MediaCache(dir);
        // Pre-populate the cache so no client is needed to "download" the avatar.
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", cache.pathFor(fileId, "avatar.png").toFile());
        AtomicInteger primary = new AtomicInteger(); AtomicInteger extra = new AtomicInteger();
        CountDownLatch loaded = new CountDownLatch(2);
        runFx(() -> {
            AvatarImages avatars = new AvatarImages(null, cache, () -> { primary.incrementAndGet(); loaded.countDown(); });
            avatars.addLoadListener(() -> { extra.incrementAndGet(); loaded.countDown(); });
            assertNull(avatars.image(fileId), "first use only starts the download");
            // Later calls from a listener see the photo.
            avatars.addLoadListener(() -> assertNotNull(avatars.image(fileId)));
        });
        assertTrue(loaded.await(10, TimeUnit.SECONDS));
        assertEquals(1, primary.get());
        assertEquals(1, extra.get());
    }

    @Test void removedLoadListenerNoLongerRuns(@TempDir Path dir) throws Exception {
        String fileId = UUID.randomUUID().toString();
        MediaCache cache = new MediaCache(dir);
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", cache.pathFor(fileId, "avatar.png").toFile());
        AtomicInteger removed = new AtomicInteger();
        CountDownLatch loaded = new CountDownLatch(1);
        runFx(() -> {
            AvatarImages avatars = new AvatarImages(null, cache, () -> { });
            Runnable listener = removed::incrementAndGet;
            avatars.addLoadListener(listener);
            avatars.removeLoadListener(listener);
            // Registered last, so it runs after every listener that is still there.
            avatars.addLoadListener(loaded::countDown);
            avatars.image(fileId);
        });
        assertTrue(loaded.await(10, TimeUnit.SECONDS));
        assertEquals(0, removed.get());
    }

    private static void runFx(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        Throwable[] failure = new Throwable[1];
        Platform.runLater(() -> { try { action.run(); } catch (Throwable t) { failure[0] = t; } finally { done.countDown(); } });
        assertTrue(done.await(10, TimeUnit.SECONDS));
        if (failure[0] != null) throw new AssertionError(failure[0]);
    }
}
