package com.example.securechat.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/** File helpers for tests. */
public final class TestFiles {
    private TestFiles() { }

    /**
     * Deletes a directory tree, waiting for readers to let go of it; fails if one still holds a file after
     * 10 s. Windows cannot delete an open file, and a JavaFX background {@code Image} keeps its file open until
     * it is decoded, even after its window is closed. Tests that show cached pictures delete the cache with this
     * before JUnit removes the temporary directory.
     */
    public static void deleteWhenReleased(Path root) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (Files.exists(root)) {
            try (Stream<Path> found = Files.walk(root)) {
                for (Path path : found.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            } catch (IOException | UncheckedIOException stillInUse) {
                if (System.nanoTime() > deadline) throw stillInUse;
                Thread.sleep(20);
            }
        }
    }
}
