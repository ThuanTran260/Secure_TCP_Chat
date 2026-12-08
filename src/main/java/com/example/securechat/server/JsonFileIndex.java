package com.example.securechat.server;

import com.example.securechat.model.ConversationIds;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One {@code <id>.json} sidecar next to each {@code <id>.bin}. The upload time is not stored in it: it is
 * the content file's last-modified time, or 0 when the content is gone.
 */
final class JsonFileIndex implements FileIndex {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SUFFIX = ".json";
    private final Path dir;

    JsonFileIndex(Path dir) {
        this.dir = dir.toAbsolutePath().normalize();
    }

    @Override
    public void insert(FileStore.FileMeta meta, long uploadedAt) throws IOException {
        if (!ConversationIds.isValidFileId(meta.fileId())) throw new IllegalArgumentException("Invalid file id");
        Path file = dir.resolve(meta.fileId() + SUFFIX);
        byte[] json = JSON.writeValueAsBytes(meta);
        // Opening fails when something is already there, and then nothing of it may be removed.
        OutputStream out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        boolean written = false;
        try {
            try (out) {
                out.write(json);
            }
            written = true;
        } finally {
            // Do not leave half an entry behind.
            if (!written) Files.deleteIfExists(file);
        }
    }

    @Override
    public Optional<FileStore.StoredFile> find(String fileId) throws IOException {
        if (!ConversationIds.isValidFileId(fileId)) return Optional.empty();
        Path file = dir.resolve(fileId + SUFFIX);
        if (!Files.isRegularFile(file)) return Optional.empty();
        FileStore.FileMeta meta = readMeta(fileId);
        if (!fileId.equals(meta.fileId())) return Optional.empty();
        Path content = dir.resolve(fileId + ".bin");
        long uploadedAt = Files.isRegularFile(content) ? Files.getLastModifiedTime(content).toMillis() : 0;
        return Optional.of(new FileStore.StoredFile(meta, uploadedAt));
    }

    @Override
    public boolean stored(String fileId) throws IOException {
        // A write is over when insert returns, so the ordinary lookup is already final.
        return find(fileId).isPresent();
    }

    /**
     * The sidecar of a valid file id, as written. A file that cannot be read fails with a plain
     * {@link IOException}, one that does not parse with a Jackson exception.
     */
    FileStore.FileMeta readMeta(String fileId) throws IOException {
        return JSON.readValue(dir.resolve(fileId + SUFFIX).toFile(), FileStore.FileMeta.class);
    }

    /** Newest first, ties by file id. Unreadable or mismatched entries are skipped, not fatal. */
    @Override
    public List<FileStore.StoredFile> list(String conversationId, int limit) throws IOException {
        List<FileStore.StoredFile> found = new ArrayList<>();
        for (String id : ids()) {
            try {
                Optional<FileStore.StoredFile> entry = find(id);
                if (entry.isPresent() && entry.get().meta().conversationId().equals(conversationId)) {
                    found.add(entry.get());
                }
            } catch (IOException | RuntimeException e) {
                // A damaged or concurrently removed entry must not hide the other files.
            }
        }
        found.sort(Comparator.comparingLong(FileStore.StoredFile::uploadedAt).reversed()
                .thenComparing(f -> f.meta().fileId()));
        return found.subList(0, Math.min(Math.max(limit, 0), found.size()));
    }

    @Override
    public boolean remove(String fileId) throws IOException {
        return ConversationIds.isValidFileId(fileId) && Files.deleteIfExists(dir.resolve(fileId + SUFFIX));
    }

    @Override
    public Set<String> ids() throws IOException {
        Set<String> ids = new HashSet<>();
        try (var paths = Files.list(dir)) {
            for (Path path : paths.toList()) {
                String name = path.getFileName().toString();
                if (!name.endsWith(SUFFIX)) continue;
                String id = name.substring(0, name.length() - SUFFIX.length());
                if (ConversationIds.isValidFileId(id)) ids.add(id);
            }
        }
        return ids;
    }
}
