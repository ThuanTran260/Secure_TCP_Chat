package com.example.securechat.server;

import com.example.securechat.common.Protocol;
import com.example.securechat.model.ConversationIds;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * UUID-addressed attachments with exact-length, sequential uploads. The bytes are {@code <id>.bin} files and
 * the metadata is in a {@link FileIndex}; a file exists only when both do.
 */
public final class FileStore {
    public record FileMeta(String fileId, String conversationId, String uploader, String fileName,
                           String mime, long size, String kind, String caption) {}
    /** A completed upload with the time it finished (epoch millis). */
    public record StoredFile(FileMeta meta, long uploadedAt) {}
    /** Folder for content the index does not know. */
    private static final String ORPHANED = "orphaned";
    private static final int MAX_NAME_LENGTH = 120;
    private final Path dir;
    private final FileIndex index;
    private final int danglingRows;

    public FileStore(Path dir) throws IOException {
        this(dir, new JsonFileIndex(dir));
    }

    FileStore(Path dir, FileIndex index) throws IOException {
        this.dir = dir.toAbsolutePath().normalize();
        this.index = index;
        Files.createDirectories(this.dir);
        // Read the index first: when that fails, no stored content may be touched.
        Set<String> known = index.ids();
        int orphans = 0;
        try (var paths = Files.list(this.dir)) {
            for (Path p : paths.toList()) {
                String name = p.getFileName().toString();
                // No upload can survive a process restart; remove abandoned temporary data.
                if (name.endsWith(".part")) {
                    Files.deleteIfExists(p);
                } else if (isUnindexedContent(name, known)) {
                    // Unreachable, but never deleted: the index may be the side that is wrong.
                    setAside(p);
                    orphans++;
                }
            }
        }
        if (orphans > 0) {
            ChatServer.LOG.warning("[WARN] " + orphans + " stored files without an index entry were moved to "
                    + ORPHANED + "/");
        }
        // Entries without content are kept: the cause may be a wrong data directory.
        this.danglingRows = (int) known.stream().filter(id -> !hasContent(id)).count();
        if (danglingRows > 0) {
            ChatServer.LOG.warning("[WARN] " + danglingRows + " file rows have no stored bytes");
        }
    }

    /** Moves content into the orphaned folder, numbering the name rather than replacing an earlier file. */
    private void setAside(Path content) throws IOException {
        Path folder = Files.createDirectories(dir.resolve(ORPHANED));
        String name = content.getFileName().toString();
        Path target = folder.resolve(name);
        for (int copy = 1; Files.exists(target); copy++) target = folder.resolve(name + "." + copy);
        // Without REPLACE_EXISTING the move fails rather than overwrite.
        Files.move(content, target);
    }

    private static boolean isUnindexedContent(String name, Set<String> known) {
        if (!name.endsWith(".bin")) return false;
        String id = name.substring(0, name.length() - ".bin".length());
        return ConversationIds.isValidFileId(id) && !known.contains(id);
    }

    /** How many index entries had no content when this store was opened. */
    int danglingRows() { return danglingRows; }

    public synchronized Upload begin(FileMeta meta) throws IOException {
        path(meta.fileId(), ".part");
        if (meta.size() <= 0 || meta.size() > Protocol.MAX_FILE_BYTES
                || Files.exists(path(meta.fileId(), ".part")) || Files.exists(path(meta.fileId(), ".bin"))
                || index.find(meta.fileId()).isPresent()) throw new IllegalArgumentException("Invalid upload");
        String name = sanitizeName(meta.fileName());
        FileMeta clean = new FileMeta(meta.fileId(), meta.conversationId(), meta.uploader(), name, meta.mime(), meta.size(), meta.kind(),
                meta.caption());
        return new Upload(clean, Files.newOutputStream(path(meta.fileId(), ".part"), StandardOpenOption.CREATE_NEW));
    }

    public synchronized Optional<FileMeta> meta(String fileId) throws IOException {
        if (!ConversationIds.isValidFileId(fileId) || !hasContent(fileId)) return Optional.empty();
        return index.find(fileId).map(StoredFile::meta);
    }

    /** Completed files of one conversation, newest first in the index's order, at most {@code limit}. */
    public synchronized List<StoredFile> list(String conversationId, int limit) throws IOException {
        if (limit <= 0) return List.of();
        List<StoredFile> entries = index.list(conversationId, limit);
        List<StoredFile> found = withContent(entries);
        // Hidden entries must not take places from files that can be shown.
        if (found.size() < entries.size() && entries.size() == limit) {
            found = withContent(index.list(conversationId, Integer.MAX_VALUE));
        }
        return found.subList(0, Math.min(limit, found.size()));
    }

    private List<StoredFile> withContent(List<StoredFile> entries) {
        return entries.stream().filter(f -> hasContent(f.meta().fileId())).toList();
    }

    private boolean hasContent(String fileId) {
        return ConversationIds.isValidFileId(fileId) && Files.isRegularFile(path(fileId, ".bin"));
    }

    /**
     * Removes a completed file; false when there is none. The metadata goes first, so a delete that fails
     * halfway already leaves the file unlisted and undownloadable.
     */
    public synchronized boolean delete(String fileId) throws IOException {
        if (meta(fileId).isEmpty() || !index.remove(fileId)) return false;
        Files.deleteIfExists(path(fileId, ".bin"));
        return true;
    }

    /**
     * Removes every completed file of one conversation, each as {@link #delete} does; returns how many. A file
     * that cannot be removed does not stop the others: the first failure is thrown afterwards, with the later
     * ones suppressed in it.
     */
    public synchronized int deleteConversation(String conversationId) throws IOException {
        int deleted = 0;
        IOException failure = null;
        for (StoredFile file : list(conversationId, Integer.MAX_VALUE)) {
            try {
                if (delete(file.meta().fileId())) deleted++;
            } catch (IOException e) {
                if (failure == null) failure = e;
                else failure.addSuppressed(e);
            }
        }
        if (failure != null) throw failure;
        return deleted;
    }

    /**
     * Moves a finished upload into place and records it. When recording fails, the index is asked whether the
     * entry is there after all: the content is removed only when it surely is not.
     */
    private synchronized void store(FileMeta meta) throws IOException {
        Path content = path(meta.fileId(), ".bin");
        Files.move(path(meta.fileId(), ".part"), content);
        boolean keep = false;
        try {
            index.insert(meta, System.currentTimeMillis());
            keep = true;
        } catch (IOException e) {
            try {
                keep = index.stored(meta.fileId());
            } catch (IOException | RuntimeException lookup) {
                // Unknown: keep the content. The next start sets it aside if there is no entry.
                keep = true;
                ChatServer.LOG.warning("[WARN] Unknown whether file " + meta.fileId() + " was recorded, "
                        + "keeping its content: " + lookup.getClass().getSimpleName() + ": " + lookup.getMessage());
                throw new UnconfirmedWriteException(e, lookup);
            }
            if (!keep) throw e;
            ChatServer.LOG.warning("[WARN] File " + meta.fileId() + " is stored although recording it failed: "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            // If this delete fails too, the next start sets the unindexed content aside.
            if (!keep) content.toFile().delete();
        }
    }

    public InputStream open(String fileId) throws IOException { return Files.newInputStream(path(fileId, ".bin")); }

    private Path path(String id, String suffix) {
        if (!ConversationIds.isValidFileId(id)) throw new IllegalArgumentException("Invalid file id");
        return dir.resolve(id + suffix);
    }

    static String sanitizeName(String input) {
        String name = input == null ? "file" : input.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cntrl}]", "_");
        if (name.isBlank() || name.equals(".") || name.equals("..")) name = "file";
        if (name.length() <= MAX_NAME_LENGTH) return name;
        // Half a surrogate pair is not text: the database would store '?' and a history file refuses it.
        int end = Character.isHighSurrogate(name.charAt(MAX_NAME_LENGTH - 1)) ? MAX_NAME_LENGTH - 1 : MAX_NAME_LENGTH;
        return name.substring(0, end);
    }

    /** Content check run on a completed upload before it is stored. */
    @FunctionalInterface
    public interface PartCheck {
        void check(Path part) throws IOException;
    }

    public final class Upload {
        private final FileMeta meta;
        private final OutputStream out;
        private long written;
        private int nextIndex;
        private boolean closed;
        private Upload(FileMeta meta, OutputStream out) { this.meta = meta; this.out = out; }
        public FileMeta metadata() { return meta; }

        public synchronized void write(int index, byte[] bytes) throws IOException {
            if (closed || index != nextIndex || bytes == null || bytes.length == 0
                    || bytes.length > Protocol.FILE_CHUNK_BYTES || written + bytes.length > meta.size()) {
                throw new IllegalStateException("Invalid upload chunk");
            }
            out.write(bytes);
            written += bytes.length;
            nextIndex++;
        }

        public FileMeta complete() throws IOException {
            return complete(part -> { });
        }

        /**
         * Finishes the upload after {@code check} has accepted the fully written temporary file. When the
         * check throws {@link IllegalStateException} nothing is stored; the caller then aborts the upload,
         * which deletes the temporary file.
         */
        public synchronized FileMeta complete(PartCheck check) throws IOException {
            if (closed || written != meta.size()) throw new IllegalStateException("Incomplete upload");
            out.close();
            check.check(path(meta.fileId(), ".part"));
            store(meta);
            closed = true;
            return meta;
        }

        public synchronized void abort() {
            if (closed) return;
            closed = true;
            try { out.close(); } catch (IOException ignored) { }
            try { Files.deleteIfExists(path(meta.fileId(), ".part")); } catch (IOException ignored) { }
        }
    }
}
