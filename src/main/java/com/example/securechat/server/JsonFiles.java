package com.example.securechat.server;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Finds JSON documents, and writes them by replacing the target file atomically. */
final class JsonFiles {
    private static final ObjectMapper JSON = new ObjectMapper();

    static final String UNREADABLE = "Không đọc được ";

    private JsonFiles() {}

    /**
     * Whether {@code path} is there.
     *
     * @throws IOException if that cannot be told, which must not be taken for "no data"
     */
    static boolean present(Path path) throws IOException {
        if (Files.notExists(path)) return false;
        if (!Files.exists(path)) throw new IOException(UNREADABLE + path);
        return true;
    }

    /** Serialises {@code value} to a temp file beside {@code file}, then moves it over the target. */
    static void writeAtomically(Path file, String tempPrefix, Object value) throws IOException {
        Path temporary = Files.createTempFile(file.getParent(), tempPrefix, ".tmp");
        try {
            JSON.writeValue(temporary.toFile(), value);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temporary); }
    }
}
